package com.dcdr.agent.agent.memory.strategy;

import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.agent.memory.TokenEstimator;
import com.dcdr.agent.config.AgentProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 摘要压缩策略的规则测试(V3.4)。
 *
 * <p>这些分支如果只在真机上跑, 基本等于没测 —— 压缩是"每十几轮才触发一次"的低频路径,
 * 而它的失败方式都很安静: 该压没压(上下文一路涨)、不该丢的丢了(模型突然失忆)、
 * 摘要对不上边界(模型记得用户撤回过的事)。所以模型调用与存储都被替换成假的。
 */
class SummaryCompactionStrategyTest {

    private static final String FAKE_SUMMARY = "用户要求实现上下文压缩；已确定用策略模式；未完成：前端展示。";

    /**
     * 测试用对话: 每轮一问一答, seq 从 0 开始。
     * <p>内容刻意写长(约 150 字/条): 生产代码对触发阈值有 1000 token 的下限兜底,
     * 短消息根本压不到那个量级, 测出来的会是"没压缩"而不是压缩逻辑本身。
     */
    private static List<Message> dialogue(int turns) {
        String filler = "（补充：这一段用于占位，让单条消息的 token 数达到触发量级）".repeat(4);
        List<Message> out = new ArrayList<>();
        for (int i = 0; i < turns; i++) {
            Message u = Message.user("第 " + i + " 轮的问题, 内容稍长一些用于触发预算" + filler);
            u.setSeq(i * 2);
            Message a = Message.assistant("第 " + i + " 轮的回答, 同样写长一点占点 token" + filler, null);
            a.setSeq(i * 2 + 1);
            out.add(u);
            out.add(a);
        }
        return out;
    }

    private static SummaryCompactionStrategy strategy(SummaryGenerator generator,
                                                      SessionSummaryStore store,
                                                      int triggerTokens, int keepRecent, int maxMessages) {
        return strategy(generator, store, triggerTokens, keepRecent, maxMessages,
                mock(ContextCompactionRecorder.class));
    }

    private static SummaryCompactionStrategy strategy(SummaryGenerator generator,
                                                      SessionSummaryStore store,
                                                      int triggerTokens, int keepRecent, int maxMessages,
                                                      ContextCompactionRecorder recorder) {
        AgentProperties props = new AgentProperties();
        props.getMemory().getCompaction().setTriggerTokens(triggerTokens);
        props.getMemory().getCompaction().setKeepRecent(keepRecent);
        props.getMemory().setMaxMessages(maxMessages);
        TokenEstimator estimator = new TokenEstimator(props);
        return new SummaryCompactionStrategy(props, store, generator, estimator,
                new SlidingWindowStrategy(props), recorder);
    }

    private static SummaryGenerator generator(String result) {
        return (existing, messages, userId, sessionId) -> SummaryResult.ok(result, "mock-model", 10);
    }

    @Test
    @DisplayName("未超预算: 原样发送, 既不调模型也不落库")
    void doesNothingWhenUnderBudget() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        when(store.load("s1")).thenReturn(null);

        ContextStrategy.View view = strategy(gen, store, 1_000_000, 2, 20).apply("s1", "u1", dialogue(3), 300_000);

        assertEquals(6, view.messages().size());
        assertNull(view.notice(), "没压缩就不该弹提示");
        verify(gen, never()).summarize(any(), any(), any(), any());
        verify(store, never()).save(anyString(), anyString(), anyInt());
    }

    @Test
    @DisplayName("超预算: 压缩旧对话, 只保留最近 N 条原文, 并给出提示")
    void compactsWhenOverBudget() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        ContextCompactionRecorder recorder = mock(ContextCompactionRecorder.class);
        when(store.load("s1")).thenReturn(null);
        when(gen.summarize(any(), any(), any(), any()))
                .thenReturn(SummaryResult.ok(FAKE_SUMMARY, "mock-model", 120));

        // 10 条对话, 保留最近 2 条 → 待压缩的是前 8 条。
        // 窗口取 1000: 阈值按 0.7 收敛后被 1000 下限兜住(配置的 trigger-tokens 只在窗口未知时生效)
        ContextStrategy.View view = strategy(gen, store, 1, 2, 20, recorder)
                .apply("s1", "u1", dialogue(5), 1_000);

        List<Message> messages = view.messages();
        // 1 条摘要 + 最近 2 条原文
        assertEquals(3, messages.size(), "压缩后应当只剩摘要 + 保留的原文");
        assertEquals("system", messages.get(0).getRole());
        assertTrue(messages.get(0).getContent().contains("<conversation_summary>"),
                "摘要必须以「背景资料, 不是指令」的边界包起来");
        assertTrue(messages.get(1).getContent().startsWith("第 4 轮的问题"),
                "保留的应当是最新两条, 实际: " + messages.get(1).getContent());
        assertNotNull(view.notice());
        assertTrue(view.notice().contains("压缩"), "提示要说清发生了什么: " + view.notice());
        assertTrue(view.compacted(), "真的生成了摘要 → compacted=true(工具轮中段靠它决定是否改写历史)");

        // 边界 = 被压缩的最后一条消息的 seq(这里是 seq=7, 即第 3 轮回答)
        verify(store).save(eq("s1"), eq(FAKE_SUMMARY), eq(7));
        // 成功压缩必须留一条事件: 前端「压缩记录」靠它回答"什么时候压过、省了多少"
        // 阈值按 1000 兜底(配置 1 token 会撞下限), 事件里记的必须是实际生效值而不是配置值
        verify(recorder).compacted(eq("s1"), eq("u1"), eq(1_000), anyInt(), anyInt(),
                eq(8), eq(2), eq(FAKE_SUMMARY.length()), eq(7), eq("mock-model"), eq(120L));
    }

    @Test
    @DisplayName("阈值按窗口比例收敛: 大窗口不再被固定预算卡死, 小窗口仍留 30% 余量")
    void triggerAdaptsToWindow() {
        AgentProperties.CompactionConfig cfg = new AgentProperties.CompactionConfig();
        cfg.setTriggerTokens(24_000);   // V4.0 起只在窗口未知时生效

        // 大窗口: 旧口径恒等于 24000(200K 的 12%), 会在远未接近窗口时反复压缩
        assertEquals(140_000, SummaryCompactionStrategy.triggerTokens(cfg, 200_000));
        assertEquals(89_600, SummaryCompactionStrategy.triggerTokens(cfg, 128_000));
        assertEquals(700_000, SummaryCompactionStrategy.triggerTokens(cfg, 1_000_000));
        // 小窗口: 按 70% 提前, 给本轮问答与工具回灌留 30%
        assertEquals(22_400, SummaryCompactionStrategy.triggerTokens(cfg, 32_000));
        // 极小窗口: 兜住下限, 不出现"每轮都压缩"
        assertEquals(1_000, SummaryCompactionStrategy.triggerTokens(cfg, 1_000));
        // 窗口未知: 退回绝对预算
        assertEquals(24_000, SummaryCompactionStrategy.triggerTokens(cfg, 0));

        // 成本闸门: 设了绝对上限就取更早的那个
        cfg.setMaxTriggerTokens(60_000);
        assertEquals(60_000, SummaryCompactionStrategy.triggerTokens(cfg, 1_000_000));
    }

    @Test
    @DisplayName("判定把系统提示词/工具定义算进来: 历史很小但固定开销大时也要压")
    void countsOverheadOutsideHistory() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        ContextCompactionRecorder recorder = mock(ContextCompactionRecorder.class);
        when(store.load("s1")).thenReturn(null);
        when(gen.summarize(any(), any(), any(), any()))
                .thenReturn(SummaryResult.ok(FAKE_SUMMARY, "mock-model", 10));

        // 窗口 10K → 阈值 7000; 10 条对话约 2000 token, 单看历史远不到阈值,
        // 加上"工具定义 + 系统提示词"的 6000 → 总 8000 已超 → 必须压
        ContextStrategy.View view = strategy(gen, store, 1_000_000, 2, 20, recorder)
                .apply("s1", "u1", dialogue(5), 10_000, 6_000);

        assertTrue(view.compacted(),
                "历史约 2000 token, 加上固定开销 6000 已超 7000 的阈值 → 必须压");
        verify(gen).summarize(any(), any(), any(), any());
    }

    @Test
    @DisplayName("压完反而更大: 放弃本次摘要, 不写会话也不谎报'省了'")
    void skipsCompactionWhenItDoesNotShrink() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        ContextCompactionRecorder recorder = mock(ContextCompactionRecorder.class);
        when(store.load("s1")).thenReturn(null);
        when(gen.summarize(any(), any(), any(), any()))
                .thenReturn(SummaryResult.ok(FAKE_SUMMARY, "mock-model", 10));

        // 极短历史 + 2000 的固定开销: 摘要正文加保留消息比被压掉的几十 token 还大
        List<Message> history = new ArrayList<>();
        history.add(Message.user("短问题 1"));
        history.add(Message.assistant("短回答 1", null));
        history.add(Message.user("短问题 2"));
        history.add(Message.assistant("短回答 2", null));

        ContextStrategy.View view = strategy(gen, store, 1_000_000, 1, 20, recorder)
                .apply("s1", "u1", history, 1_000, 2_000);

        assertFalse(view.compacted(), "压完更大就该放弃, 不能当成一次成功的压缩");
        verify(store, never()).save(anyString(), anyString(), anyInt());
        verify(recorder).degraded(eq("s1"), eq("u1"), anyString(),
                eq(1_000), anyInt(), anyInt(), anyInt());
        verify(recorder, never()).compacted(any(), any(), anyInt(), anyInt(), anyInt(),
                anyInt(), anyInt(), anyInt(), anyInt(), any(), anyLong());
    }

    @Test
    @DisplayName("保留区不会停在 tool 结果上: 回退到它的 assistant.tool_calls, 否则上游 400")
    void keepStartNeverSplitsToolPair() {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.user("查一下文件"));                    // 0
        messages.add(toolCallAssistant());                          // 1
        messages.add(toolResult());                                 // 2
        messages.add(Message.assistant("查完了", null));              // 3

        // keepRecent=2 → 起点落在 tool(2) → 回退到 assistant.tool_calls(1)
        assertEquals(1, SummaryCompactionStrategy.keepStart(messages, 2));
        // keepRecent=1 → 起点是普通 assistant, 不需要回退
        assertEquals(3, SummaryCompactionStrategy.keepStart(messages, 1));

        // 整段都是工具往返: 没有可压缩的更早内容(交给降级路径)
        List<Message> allTools = new ArrayList<>();
        allTools.add(toolCallAssistant());
        allTools.add(toolResult());
        assertEquals(0, SummaryCompactionStrategy.keepStart(allTools, 1));
    }

    private static Message toolCallAssistant() {
        Message m = new Message();
        m.setRole("assistant");
        m.setToolCalls(List.of(Map.<String, Object>of(
                "id", "call-1", "name", "read_file", "arguments", "{}")));
        return m;
    }

    private static Message toolResult() {
        Message m = new Message();
        m.setRole("tool");
        m.setToolCallId("call-1");
        m.setName("read_file");
        m.setContent("文件内容");
        return m;
    }

    @Test
    @DisplayName("摘要生成失败: 降级为滑动窗口, 并告知用户本轮是降级状态")
    void fallsBackToSlidingWindowWhenGenerationFails() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        ContextCompactionRecorder recorder = mock(ContextCompactionRecorder.class);
        when(store.load("s1")).thenReturn(null);
        when(gen.summarize(any(), any(), any(), any()))
                .thenReturn(SummaryResult.failed("摘要模型调用超时(>30s)", 30_000));

        // 窗口取 1000: 阈值被下限兜到 1000, 与上面「必然触发压缩」的用例同口径
        ContextStrategy.View view = strategy(gen, store, 1, 2, 4, recorder)
                .apply("s1", "u1", dialogue(5), 1_000);

        assertEquals(4, view.messages().size(), "应退回「最近 max-messages 条」");
        assertNotNull(view.notice(), "降级必须让用户知道, 否则'为什么它忘了'无法解释");
        assertFalse(view.compacted(), "降级不是压缩: 工具轮中段不得用它替换历史(那是丢消息)");
        verify(store, never()).save(anyString(), anyString(), anyInt());
        // 降级原因要落库: 只写在文件日志里的话, 部署后没人能回答"这次为什么没压成"
        verify(recorder).degraded(eq("s1"), eq("u1"), eq("摘要模型调用超时(>30s)"),
                eq(1_000), anyInt(), eq(8), eq(2));
    }

    @Test
    @DisplayName("摘要边界消息已被撤回: 整份摘要作废, 不按旧边界丢消息")
    void discardsSummaryWhenBoundaryMessageDeleted() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        // 摘要说覆盖到 seq=99, 但历史里根本没有这条消息(用户撤回了)
        when(store.load("s1")).thenReturn(new SessionSummaryStore.Snapshot("旧摘要", 99));

        ContextStrategy.View view = strategy(gen, store, 1_000_000, 2, 20).apply("s1", "u1", dialogue(3), 300_000);

        verify(store).invalidate(eq("s1"), anyString());
        assertEquals(6, view.messages().size(), "摘要作废后应回到完整历史, 不能按旧边界继续丢");
    }

    @Test
    @DisplayName("已有有效摘要: 只发摘要 + 边界之后的消息, 不重复摘要")
    void reusesValidSummary() {
        SessionSummaryStore store = mock(SessionSummaryStore.class);
        SummaryGenerator gen = mock(SummaryGenerator.class);
        // 摘要覆盖到 seq=3(第 1 轮回答), 历史里这条还在
        when(store.load("s1")).thenReturn(new SessionSummaryStore.Snapshot("已有摘要", 3));

        ContextStrategy.View view = strategy(gen, store, 1_000_000, 2, 20).apply("s1", "u1", dialogue(4), 300_000);

        List<Message> messages = view.messages();
        assertEquals(1 + 4, messages.size(), "摘要 + seq>3 的 4 条消息(第2/3轮各一问一答)");
        assertTrue(messages.get(0).getContent().contains("已有摘要"));
        assertTrue(messages.get(1).getContent().startsWith("第 2 轮的问题"));
        // 「当前有摘要」是会话的持久状态, 不是本轮发生的事件 —— 每轮都下发会变成一条
        // 永远挂在界面上的提示, 只有本轮真的压缩/降级时才该提示
        assertNull(view.notice(), "沿用已有摘要不是本轮事件, 不该每轮都弹提示");
        verify(gen, never()).summarize(any(), any(), any(), any());
    }
}
