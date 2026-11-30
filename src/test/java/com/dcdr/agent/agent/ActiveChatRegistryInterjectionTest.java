package com.dcdr.agent.agent;

import com.dcdr.agent.dto.ChatChunk;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 插话队列挂在回合句柄上这件事（V4.0 批 5）。
 * <p>
 * 守的是两个边界：<b>没有进行中的对话就排不上</b>（前端据此退化成普通发送），
 * <b>回合结束/被停止后队列必须作废</b>（否则漏到下一次提问里）。
 */
class ActiveChatRegistryInterjectionTest {

    /** 造一个能拿到的 FluxSink；Disposable 用永不结束的订阅占位 */
    private static ActiveChatRegistry.ChatHandle newHandle() {
        final FluxSink<ChatChunk>[] holder = new FluxSink[1];
        Flux.<ChatChunk>create(sink -> holder[0] = sink).subscribe();
        assertNotNull(holder[0]);
        return new ActiveChatRegistry.ChatHandle(holder[0], Flux.never().subscribe());
    }

    @Test
    @DisplayName("有进行中的对话: 排得上, 并能被轮次边界取走")
    void interjectQueuesWhenActive() {
        ActiveChatRegistry registry = new ActiveChatRegistry();
        ActiveChatRegistry.ChatHandle handle = newHandle();
        registry.register("s1", handle);

        assertTrue(registry.interject("s1", "顺便把 README 补一句"));
        assertTrue(handle.hasInterjection());
        String text = handle.drainInterjections();
        assertTrue(text != null && text.contains("顺便把 README 补一句"));
        assertFalse(handle.hasInterjection());
    }

    @Test
    @DisplayName("没有进行中的对话 / 未注册的会话: 排不上(false 而不是异常)")
    void interjectRejectedWithoutActiveChat() {
        ActiveChatRegistry registry = new ActiveChatRegistry();
        assertFalse(registry.interject("missing", "随便说一句"));
        assertFalse(registry.interject(null, "随便说一句"));

        registry.register("s2", newHandle());
        registry.unregister("s2");
        assertFalse(registry.interject("s2", "回合已结束"), "unregister 之后队列不存在了");
    }

    @Test
    @DisplayName("回合正常结束: 队列清空(不残留到下一次提问)")
    void markFinishedClearsQueue() {
        ActiveChatRegistry.ChatHandle handle = newHandle();
        assertTrue(handle.offerInterjection("这句来不及并进去"));
        handle.markFinished();
        assertFalse(handle.hasInterjection());
        assertNull(handle.drainInterjections());
        assertFalse(handle.offerInterjection("收尾之后不该再排上"));
    }

    @Test
    @DisplayName("停止: 队列作废 —— 停止是终止, 不是继续")
    void interruptClearsQueue() {
        ActiveChatRegistry.ChatHandle handle = newHandle();
        assertTrue(handle.offerInterjection("这句应该被丢弃"));
        handle.interrupt();
        assertFalse(handle.hasInterjection());
        assertNull(handle.drainInterjections());
    }

    @Test
    @DisplayName("中断原因先于 dispose 记录 —— 否则调用链已先把该轮记成没有原因的「已中断」")
    void cancelReasonRecordedBeforeDispose() {
        final FluxSink<ChatChunk>[] holder = new FluxSink[1];
        Flux.<ChatChunk>create(sink -> holder[0] = sink).subscribe();
        List<String> events = new ArrayList<>();
        ActiveChatRegistry.ChatHandle handle = new ActiveChatRegistry.ChatHandle(holder[0], () -> events.add("dispose"));
        handle.setOnCancelReason(events::add);

        handle.interrupt();

        assertEquals(List.of("用户主动停止(/api/chat/stop)", "dispose"), events,
                "dispose 会同步触发该轮的 doOnCancel, 原因必须排在它前面");
    }

    @Test
    @DisplayName("同一会话新回合顶掉旧句柄: 旧队列里的补充不会串到新回合")
    void newHandleReplacesOldQueue() {
        ActiveChatRegistry registry = new ActiveChatRegistry();
        ActiveChatRegistry.ChatHandle oldHandle = newHandle();
        registry.register("s3", oldHandle);
        assertTrue(registry.interject("s3", "旧回合的补充"));

        ActiveChatRegistry.ChatHandle fresh = newHandle();
        registry.register("s3", fresh);
        assertFalse(fresh.hasInterjection(), "新回合必须从空队列开始");
    }
}
