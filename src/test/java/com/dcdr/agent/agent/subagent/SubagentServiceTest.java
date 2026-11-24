package com.dcdr.agent.agent.subagent;

import com.dcdr.agent.agent.governance.CostSource;
import com.dcdr.agent.agent.governance.CostTracker;
import com.dcdr.agent.config.SubagentProperties;
import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.tool.FrameworkToolExecutorBridge;
import com.dcdr.agent.tool.ToolInfo;
import com.dcdr.agent.workspace.WorkspacePromptProvider;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子智能体执行器的行为测试（V4.0 批 4）。
 *
 * <p>覆盖四条验收判据里靠单测能守住的三条：
 * <ul>
 *   <li>子任务的 token <b>累加进父任务计数器</b>（否则父的单任务上限与单会话预算同时失守）；</li>
 *   <li>父回合取消后<b>不再发起下一轮</b>（工具执行中途取消 → 下一轮模型调用不发生）；</li>
 *   <li>白名单外的工具<b>拒绝且不执行</b>（不能只是"没注入"）。</li>
 * </ul>
 * 第四条（子任务消息不进父历史）由结构保证：本类不持有 {@code ChatMemory}，一次 {@code save} 都没有，
 * 父会话只会多出一条 tool 消息 —— 见 {@code AgentOrchestrator#runSubagentRound}。
 */
class SubagentServiceTest {

    private static SubagentProperties props(boolean enabled) {
        SubagentProperties p = new SubagentProperties();
        p.setEnabled(enabled);
        return p;
    }

    private static ToolSpecification spec(String name) {
        return ToolSpecification.builder().name(name).description(name).build();
    }

    /** 父会话能拿到的两个文件工具（子任务白名单的默认值覆盖它们） */
    private static List<ToolSpecification> parentSpecs() {
        return List.of(spec("workspace_read"), spec("workspace_edit"));
    }

    private static SubagentTaskRequest request(ChatModelProvider provider, AtomicLong tokens) {
        ChatRequest parent = new ChatRequest();
        parent.setSessionId("s1");
        parent.setModel("m1");
        return SubagentTaskRequest.of("s1", "u1", "统一日志", "把 src/A.java 的日志改成 log.info",
                provider, parent, parentSpecs(), List.of(), null,
                tokens, 0, 0, 0);
    }

    private static SubagentService service(SubagentProperties props, FrameworkToolExecutorBridge bridge,
                                           CostTracker costTracker) {
        return new SubagentService(props, bridge, costTracker, mock(WorkspacePromptProvider.class));
    }

    @Test
    @DisplayName("开关关闭: 一次模型调用都不发, 也要回一份明确的失败报告")
    void disabledServiceDoesNotRun() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        FrameworkToolExecutorBridge bridge = mock(FrameworkToolExecutorBridge.class);
        SubagentService service = service(props(false), bridge, mock(CostTracker.class));

        String report = service.run(request(provider, new AtomicLong())).blockLast();

        assertNotNull(report);
        assertTrue(report.contains("子智能体未启用"), report);
        verifyNoInteraction(provider, bridge);
    }

    @Test
    @DisplayName("token 累加进父任务计数器, 并以 SUBAGENT 来源落库(父会话 ID)")
    void tokenCountsIntoParentBudget() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        when(provider.getName()).thenReturn("mock-model");
        when(provider.stream(any(), anyList(), anyBoolean()))
                .thenReturn(Flux.just(ChatChunk.usage(10, 5, 15), ChatChunk.chunk("日志已统一。")));
        CostTracker costTracker = mock(CostTracker.class);
        SubagentService service = service(props(true),
                mock(FrameworkToolExecutorBridge.class), costTracker);
        AtomicLong tokens = new AtomicLong();

        String report = service.run(request(provider, tokens)).blockLast();

        assertEquals(15, tokens.get(), "子任务的 token 必须进父任务的 taskTokens, 否则上限永不触发");
        assertTrue(report.contains("token 15"), report);
        assertTrue(report.contains("结论：日志已统一。"), report);
        assertTrue(report.contains("轮次 1"), report);
        verify(costTracker).record(any(), eq("s1"), any(), eq(CostSource.SUBAGENT),
                eq("mock-model"), any());
        assertFalse(service.isRunning("s1"), "结束后不能残留运行句柄");
    }

    @Test
    @DisplayName("两轮工具循环: 结果回灌、改动清单与统计都对, token 跨轮累加")
    void toolRoundsAreExecutedAndReported() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        when(provider.getName()).thenReturn("mock-model");
        when(provider.stream(any(), anyList(), anyBoolean())).thenReturn(
                Flux.just(ChatChunk.usage(10, 10, 20),
                        ChatChunk.toolCall("c1", "workspace_edit", "{\"path\":\"src/A.java\"}")),
                Flux.just(ChatChunk.usage(5, 5, 10), ChatChunk.chunk("改完了")));
        FrameworkToolExecutorBridge bridge = mock(FrameworkToolExecutorBridge.class);
        when(bridge.executeWithInfo(any(), any()))
                .thenReturn(ToolInfo.text("[workspace_edit] src/A.java 已修改"));
        SubagentService service = service(props(true), bridge, mock(CostTracker.class));
        AtomicLong tokens = new AtomicLong();

        String report = service.run(request(provider, tokens)).blockLast();

        assertEquals(30, tokens.get(), "两轮 usage 都要累加: 20 + 10");
        verify(bridge, times(1)).executeWithInfo(any(), any());
        assertTrue(report.contains("轮次 2"), report);
        assertTrue(report.contains("src/A.java（修改）"), "改动清单来自真实工具调用, 不是模型自述");
        assertTrue(report.contains("workspace_edit×1"), report);
        assertTrue(report.contains("token 30"), report);
    }

    @Test
    @DisplayName("白名单外的工具被拒绝且不执行(越权不等于'没注入就完了')")
    void outsideWhitelistIsRejected() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        when(provider.getName()).thenReturn("mock-model");
        when(provider.stream(any(), anyList(), anyBoolean())).thenReturn(
                Flux.just(ChatChunk.usage(10, 10, 20),
                        ChatChunk.toolCall("c1", "workspace_delete", "{\"path\":\"src/A.java\"}")),
                Flux.just(ChatChunk.usage(5, 5, 10), ChatChunk.chunk("删不了, 已说明原因")));
        FrameworkToolExecutorBridge bridge = mock(FrameworkToolExecutorBridge.class);
        SubagentService service = service(props(true), bridge, mock(CostTracker.class));

        String report = service.run(request(provider, new AtomicLong())).blockLast();

        verify(bridge, never()).executeWithInfo(any(), any());
        assertTrue(report.contains("被拒绝"), "越权必须如实写进报告, 而不是静默当成成功:\n" + report);
        assertTrue(report.contains("workspace_delete"), report);
    }

    @Test
    @DisplayName("取消传播: 工具执行中途被取消, 下一轮模型调用不再发起, 报告写「已终止」")
    void cancelStopsNextRound() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        when(provider.getName()).thenReturn("mock-model");
        when(provider.stream(any(), anyList(), anyBoolean())).thenReturn(
                Flux.just(ChatChunk.usage(10, 10, 20),
                        ChatChunk.toolCall("c1", "workspace_read", "{\"path\":\"src/A.java\"}")),
                Flux.just(ChatChunk.usage(5, 5, 10), ChatChunk.chunk("不该跑到这里")));

        // 模拟"父回合在子任务执行工具时被用户点停止"(此时没有在途模型请求, 只有标志位能生效)
        SubagentService[] holder = new SubagentService[1];
        FrameworkToolExecutorBridge bridge = mock(FrameworkToolExecutorBridge.class);
        when(bridge.executeWithInfo(any(), any())).thenAnswer(inv -> {
            holder[0].cancel("s1");
            return ToolInfo.text("[workspace_read] 读到内容");
        });
        SubagentService service = new SubagentService(props(true), bridge, mock(CostTracker.class),
                mock(WorkspacePromptProvider.class));
        holder[0] = service;

        String report = service.run(request(provider, new AtomicLong())).blockLast();

        verify(provider, times(1)).stream(any(), anyList(), anyBoolean());
        assertNotNull(report);
        assertTrue(report.contains("已终止"), report);
        assertTrue(report.contains("父回合被中断"), report);
        assertFalse(service.isRunning("s1"), "取消后不能残留运行句柄");
    }

    @Test
    @DisplayName("没有可用的子工具(未绑空间)时直接说明, 不烧模型调用")
    void noToolsFailsFast() {
        ChatModelProvider provider = mock(ChatModelProvider.class);
        FrameworkToolExecutorBridge bridge = mock(FrameworkToolExecutorBridge.class);
        SubagentService service = service(props(true), bridge, mock(CostTracker.class));
        ChatRequest parent = new ChatRequest();
        parent.setSessionId("s1");
        SubagentTaskRequest req = SubagentTaskRequest.of("s1", "u1", "查调用链", "看 src/A.java 谁在调它",
                provider, parent, List.of(), List.of(), null, new AtomicLong(), 0, 0, 0);

        String report = service.run(req).blockLast();

        assertTrue(report.contains("没有可以交给子智能体的工具"), report);
        verifyNoInteraction(provider, bridge);
    }

    private static void verifyNoInteraction(ChatModelProvider provider, FrameworkToolExecutorBridge bridge) {
        verify(provider, never()).stream(any(), anyList(), anyBoolean());
        verify(bridge, never()).executeWithInfo(any(), any());
    }
}
