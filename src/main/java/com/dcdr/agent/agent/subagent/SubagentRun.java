package com.dcdr.agent.agent.subagent;

import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 一次子任务运行的取消通道（V4.0 批 4）。
 *
 * <p><b>为什么需要它</b>：父回合被用户点"停止"时必须把子任务一起掐掉。父链路靠
 * {@code ActiveChatRegistry#ChatHandle#cancelUpstream} dispose 掉 {@code upstreamSub}，
 * 子链路虽然挂在同一条链上能被动收到取消，但那只是 Reactor 的传播 —— 它只在
 * "下一个信号到来时"生效。工具执行是同步的（一次磁盘写入/一次遍历），期间没有任何信号，
 * 所以必须有一个<b>显式的取消标志</b>，让子任务在每轮边界自己检查一次。
 *
 * <p><b>为什么要跟踪 inFlight</b>：模型调用是一条独立的子流。只置标志的话，那一轮仍在跑的
 * 模型请求要等它自己返回才会停；把它的订阅句柄登记进来，{@link #cancel()} 可以直接 cancel，
 * 立刻停止继续向外发块（与父链路 dispose {@code upstreamSub} 是同一手法）。
 *
 * <p><b>线程安全</b>：{@code cancel()} 从 SSE 侧线程调用，循环跑在 boundedElastic 线程，
 * 两边必须无锁 —— 所以全部用 {@link AtomicBoolean} / {@link AtomicReference}。
 */
@Slf4j
public final class SubagentRun {

    /** 运行 ID：{@code sub_} 前缀，只用于日志与排查（⚠ 不是会话 ID，不落库、不解析工作区） */
    private final String runId;

    private final String parentSessionId;

    private final AtomicBoolean cancelled = new AtomicBoolean(false);

    /** 当前正在跑的模型流订阅；为空表示此刻没有在途请求 */
    private final AtomicReference<Disposable> inFlight = new AtomicReference<>();

    public SubagentRun(String runId, String parentSessionId) {
        this.runId = runId;
        this.parentSessionId = parentSessionId;
    }

    public String runId() {
        return runId;
    }

    public String parentSessionId() {
        return parentSessionId;
    }

    /**
     * 登记"当前这一步"的取消句柄（每轮覆盖）。
     * <p>传 {@code Subscription::cancel} 即可：{@link Disposable} 是单方法接口。
     */
    public void track(Disposable handle) {
        if (handle == null) return;
        Disposable old = inFlight.getAndSet(handle);
        // 旧句柄通常已随上一轮完成而失效，这里不 dispose 它 —— 对已完成的订阅 cancel 虽无害，
        // 但在个别 Provider 上会触发一次多余的上游取消日志，排查时干扰视线。
        if (old == null) {
            log.debug("子任务 {} 开始一轮新的调用", runId);
        }
    }

    /** 一轮结束：清掉在途句柄，避免 cancel() 去取消一个已经完成的订阅 */
    public void clearInFlight() {
        inFlight.set(null);
    }

    /**
     * 取消：先置标志（保证后续轮次不再启动），再立即 cancel 在途请求。
     * <p>幂等 —— 正常完成、用户中断、客户端断开三条路径都会调用它。
     */
    public void cancel() {
        cancelled.set(true);
        Disposable handle = inFlight.getAndSet(null);
        if (handle != null && !handle.isDisposed()) {
            try {
                handle.dispose();
            } catch (Exception e) {
                // 取消失败不该让"停止"这个动作本身报错：父回合已经在收尾了
                log.debug("子任务 {} 取消在途调用失败: {}", runId, e.getMessage());
            }
        }
    }

    public boolean isCancelled() {
        return cancelled.get();
    }
}
