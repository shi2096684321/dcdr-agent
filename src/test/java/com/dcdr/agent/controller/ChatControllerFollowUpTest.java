package com.dcdr.agent.controller;

import com.dcdr.agent.agent.ActiveChatRegistry;
import com.dcdr.agent.agent.AgentOrchestrator;
import com.dcdr.agent.agent.log.LlmCallLogWriter;
import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.prompt.ContextLimitPreference;
import com.dcdr.agent.agent.router.IntentRouter;
import com.dcdr.agent.agent.session.SessionManager;
import com.dcdr.agent.agent.suggestion.FollowUpSuggestionService;
import com.dcdr.agent.agent.workflow.WorkflowEngine;
import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.auth.ownership.ResourceType;
import com.dcdr.agent.common.Result;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.common.util.SseKeepAlive;
import com.dcdr.agent.config.FollowUpProperties;
import com.dcdr.agent.config.V3Properties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 追问建议端点：缺参 400、越权 404、超时降级、开关关闭仍 200。
 *
 * <p>这里验的是 Controller 的契约与兜底，不碰真实模型与数据库 —— 生成逻辑在
 * {@code FollowUpSuggestionServiceTest}。
 */
class ChatControllerFollowUpTest {

    private final FollowUpSuggestionService suggestionService = mock(FollowUpSuggestionService.class);
    private final OwnershipGuard ownershipGuard = mock(OwnershipGuard.class);
    private final FollowUpProperties properties = new FollowUpProperties();

    private ChatController controller;
    private ServerWebExchange exchange;

    @BeforeEach
    void setUp() {
        controller = new ChatController(
                mock(AgentOrchestrator.class),
                mock(ActiveChatRegistry.class),
                mock(IntentRouter.class),
                mock(WorkflowEngine.class),
                mock(SessionManager.class),
                mock(ChatMemory.class),
                mock(V3Properties.class),
                mock(LlmCallLogWriter.class),
                ownershipGuard,
                mock(ContextLimitPreference.class),
                mock(SseKeepAlive.class),
                suggestionService,
                properties);
        exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/api/chat/follow-ups").build());
    }

    @Test
    @DisplayName("缺 sessionId: 400")
    void blankSessionIdIsBadRequest() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> controller.followUps(new ChatController.FollowUpRequest("  "), exchange));

        assertTrue(error.getMessage().contains("sessionId"));
    }

    @Test
    @DisplayName("越权/不存在: 404 继续冒泡, 不被降级吞掉")
    void ownershipFailurePropagates() {
        doThrow(new BusinessException(404, "会话不存在")).when(ownershipGuard)
                .checkRead(ResourceType.SESSION, "s1", exchange);

        BusinessException error = assertThrows(BusinessException.class,
                () -> controller.followUps(new ChatController.FollowUpRequest("s1"), exchange).block());

        assertTrue(error.getMessage().contains("会话不存在"));
    }

    @Test
    @DisplayName("正常: 返回 200 + 建议数组, 且校验过归属")
    void returnsSuggestions() {
        when(suggestionService.suggest(any(), eq("s1"))).thenReturn(List.of("认证失败怎么排查？"));

        Result<List<String>> result = controller.followUps(new ChatController.FollowUpRequest("s1"), exchange).block();

        assertEquals(List.of("认证失败怎么排查？"), result.getData());
        verify(ownershipGuard).checkRead(ResourceType.SESSION, "s1", exchange);
    }

    @Test
    @DisplayName("开关关闭: 仍 200, 返回空数组")
    void disabledReturnsEmptyList() {
        properties.setEnabled(false);
        when(suggestionService.suggest(any(), eq("s1"))).thenReturn(List.of());

        Result<List<String>> result = controller.followUps(new ChatController.FollowUpRequest("s1"), exchange).block();

        assertEquals(List.of(), result.getData());
    }

    @Test
    @DisplayName("生成超时: 降级为空数组而不是挂住前端")
    void timeoutDegradesToEmpty() throws Exception {
        properties.setTimeoutSeconds(1);
        when(suggestionService.suggest(any(), eq("s1"))).thenAnswer(invocation -> {
            Thread.sleep(2500);
            return List.of("认证失败怎么排查？");
        });

        long startedAt = System.currentTimeMillis();
        Result<List<String>> result = controller.followUps(new ChatController.FollowUpRequest("s1"), exchange).block();

        assertEquals(List.of(), result.getData());
        assertTrue(System.currentTimeMillis() - startedAt < 2400, "超时应在 1s 左右返回, 而不是等生成结束");
    }
}
