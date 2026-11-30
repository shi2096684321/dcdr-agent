package com.dcdr.agent.agent;

import com.dcdr.agent.dto.ChatChunk;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.FluxSink;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 活跃对话注册表 - 按 sessionId 持有进行中的对话句柄，用于支持"中断会话"。
 * <p>
 * 关键点:
 * 1. 客户端断开 SSE 连接或调用 stop 接口时, 通过 {@link ChatHandle#cancelUpstream(String)}
 *    取消上游 WebClient 订阅, 真正中断底层 HTTP 请求(大模型调用)。
 * 2. 主动停止时通过 {@link ChatHandle#interrupt(FluxSink)} 向前端下发 interrupted 信号。
 * 3. V4.0 批 5: 流式中途的「插话」也挂在这里 —— 队列随句柄生灭(见 {@link #interject})。
 */
@Slf4j
@Component
public class ActiveChatRegistry {

    private final ConcurrentHashMap<String, ChatHandle> handles = new ConcurrentHashMap<>();

    /**
     * 注册一个活跃对话。若同一 session 已有进行中的对话, 先取消旧的(避免孤儿流)。
     */
    public void register(String sessionId, ChatHandle handle) {
        ChatHandle old = handles.put(sessionId, handle);
        if (old != null && !old.isFinished()) {
            log.warn("会话 {} 已有进行中的对话, 取消旧对话: 原因=同会话新请求顶替", sessionId);
            old.cancelUpstream("同会话新请求顶替");
        }
    }

    /** 注销(对话正常结束 / 客户端断开时调用) */
    public void unregister(String sessionId) {
        handles.remove(sessionId);
    }

    /**
     * 主动中断会话。返回是否真的有进行中的对话被中断。
     */
    public boolean stop(String sessionId) {
        ChatHandle handle = handles.get(sessionId);
        if (handle == null || handle.isFinished()) {
            return false;
        }
        log.info("会话 {} 对话被中断: 原因=用户主动停止(/api/chat/stop)", sessionId);
        handle.interrupt();
        return true;
    }

    /** 查询会话是否正在对话中 */
    public boolean isActive(String sessionId) {
        ChatHandle handle = handles.get(sessionId);
        return handle != null && !handle.isFinished();
    }

    /**
     * 流式中途插话(V4.0 批 5): 把用户这句话排进本回合的队列, <b>不中断</b>当前模型调用。
     *
     * <p><b>为什么不放在独立 map 里</b>: 队列的语义是"这一回合的补充", 生命周期必须与回合严格一致。
     * 句柄本身就是回合对象 —— 正常完成 / 出错 / 主动停止 / 客户端断开四个出口都会
     * {@link #unregister}, 新回合 {@link #register} 又会顶掉旧句柄, 队列跟着一起消失,
     * "回合结束后队列必须清空"由对象生命周期保证。独立 map 要自己挂四个清理点,
     * 漏一个的表现就是"下一个问题莫名多出一段用户发言"。
     *
     * @return false 表示没排上(没有进行中的对话 / 流已结束 / 队列满) ——
     *         调用方据此退化成普通发送, 而不是假装成功
     */
    public boolean interject(String sessionId, String text) {
        if (sessionId == null) {
            return false;
        }
        ChatHandle handle = handles.get(sessionId);
        if (handle == null || handle.isFinished()) {
            return false;
        }
        return handle.offerInterjection(text);
    }

    /**
     * 单个对话句柄: 同时持有下游 SSE 的 FluxSink 与上游模型调用的 Disposable。
     */
    public static class ChatHandle {
        private final FluxSink<ChatChunk> sink;
        private final Disposable upstream;
        private final AtomicBoolean finished = new AtomicBoolean(false);
        /** 中断时由调用方注入的回调: 负责下发 interrupted + 带(估算)token 的 done + complete */
        private Runnable onInterrupt;
        /** 取消原因回调: 必须在 dispose 之前触发, 否则调用链已先把该轮记成"中断"、原因来不及带上 */
        private volatile Consumer<String> onCancelReason;
        /**
         * 本回合的插话队列(V4.0 批 5)。跟着句柄生灭: 句柄被 {@link #register} 顶掉或被
         * {@link #unregister} 移除时, 残留的插话随之消失 —— 不会漏到下一个问题里。
         */
        private final com.dcdr.agent.agent.interject.InterjectionQueue interjections =
                new com.dcdr.agent.agent.interject.InterjectionQueue();

        public ChatHandle(FluxSink<ChatChunk> sink, Disposable upstream) {
            this.sink = sink;
            this.upstream = upstream;
        }

        /** 排队一条插话; 流已结束(或正在结束)时返回 false */
        public boolean offerInterjection(String text) {
            if (finished.get()) {
                return false;
            }
            return interjections.offer(text);
        }

        /** 队列里还有没有待并入的补充(轮次边界据此决定要不要多跑一轮) */
        public boolean hasInterjection() {
            return !interjections.isEmpty();
        }

        /** 取走并合并(带标记); 空队列返回 null */
        public String drainInterjections() {
            return interjections.drainMarked();
        }

        public void setOnInterrupt(Runnable onInterrupt) {
            this.onInterrupt = onInterrupt;
        }

        /** 注册取消原因回调(在 dispose 之前调用) */
        public void setOnCancelReason(Consumer<String> listener) {
            this.onCancelReason = listener;
        }

        /** 仅取消上游(客户端断开连接时使用, 不再向已关闭的通道写数据) */
        public void cancelUpstream(String reason) {
            if (finished.compareAndSet(false, true)) {
                notifyCancelReason(reason);
                // 流已经没了, 队列里的补充再也不会有人取 —— 留着只会变成"下一轮凭空多出一条用户发言"
                interjections.clear();
                if (!upstream.isDisposed()) {
                    upstream.dispose();
                }
            }
        }

        /** 主动中断: 取消上游 + 向前端下发 interrupted 信号并结束流 */
        public void interrupt() {
            if (finished.compareAndSet(false, true)) {
                notifyCancelReason("用户主动停止(/api/chat/stop)");
                // 停止是终止: 用户已经明确不要这一轮了, 排队中的补充一并作废
                interjections.clear();
                if (!upstream.isDisposed()) {
                    upstream.dispose();
                }
                try {
                    if (onInterrupt != null) {
                        // 由调用方决定下发内容(含估算 token 的 done), 保证中断也能统计 token
                        onInterrupt.run();
                    } else {
                        sink.next(ChatChunk.interrupted());
                        sink.complete();
                    }
                } catch (Exception e) {
                    log.warn("下发中断信号失败(连接可能已关闭)", e);
                }
            }
        }

        private void notifyCancelReason(String reason) {
            Consumer<String> listener = onCancelReason;
            if (listener == null) {
                return;
            }
            try {
                listener.accept(reason);
            } catch (Exception e) {
                log.warn("记录中断原因失败(不影响取消): {}", reason, e);
            }
        }

        /** 对话正常完成, 标记结束(避免后续 stop/cancel 重复处理) */
        public void markFinished() {
            finished.set(true);
            // 正常收尾同样清空: 收尾已经写完了最终回答, 队列里的补充属于"这一轮没赶上",
            // 让它留到下一次提问就是无中生有
            interjections.clear();
        }

        public boolean isFinished() {
            return finished.get();
        }
    }
}
