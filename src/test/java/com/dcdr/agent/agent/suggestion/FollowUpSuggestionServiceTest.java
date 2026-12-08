package com.dcdr.agent.agent.suggestion;

import com.dcdr.agent.agent.governance.CostSource;
import com.dcdr.agent.agent.governance.CostTracker;
import com.dcdr.agent.agent.prompt.PromptTemplateLoader;
import com.dcdr.agent.config.FollowUpProperties;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.dto.ChatResponse;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.registry.ModelRegistry;
import com.dcdr.agent.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 追问建议服务：验证「关掉就完全不动」「失败全部退化成空列表」「过滤器真的挡得住废话」。
 *
 * <p>超时不在本测试：那由 Controller 的响应式 {@code timeout} 兜底（Service 内不自建线程池），
 * 在 T3 的端点测试里验。
 */
class FollowUpSuggestionServiceTest {

    private final FollowUpProperties properties = new FollowUpProperties();
    private final MessageRepository messageRepository = mock(MessageRepository.class);
    private final PromptTemplateLoader promptTemplateLoader = mock(PromptTemplateLoader.class);
    private final ModelRegistry modelRegistry = mock(ModelRegistry.class);
    private final CostTracker costTracker = mock(CostTracker.class);
    private final ChatModelProvider provider = mock(ChatModelProvider.class);

    private FollowUpSuggestionService service;

    @BeforeEach
    void setUp() {
        properties.setEnabled(true);
        when(promptTemplateLoader.load(anyString())).thenReturn("PROMPT");
        when(modelRegistry.getDefaultChatProvider()).thenReturn(provider);
        when(provider.getName()).thenReturn("test-provider");
        service = new FollowUpSuggestionService(properties, messageRepository, promptTemplateLoader, modelRegistry, costTracker);
    }

    @Test
    @DisplayName("开关关闭: 连查库和模型都不碰")
    void disabledTouchesNothing() {
        properties.setEnabled(false);

        assertTrue(service.suggest("u1", "s1").isEmpty());
        verifyNoInteractions(messageRepository, modelRegistry, provider, costTracker);
    }

    @Test
    @DisplayName("正常: 返回 3 条并按 follow_up 来源记账")
    void returnsSuggestionsAndRecordsCost() {
        givenDialog("文件上传总是失败", "先看后端日志里有没有 413 …");
        givenModelReturns("""
                {"suggestions": ["认证失败怎么排查？", "能换成本地模型吗？", "日志在哪个目录？"]}""");

        List<String> items = service.suggest("u1", "s1");

        assertEquals(List.of("认证失败怎么排查？", "能换成本地模型吗？", "日志在哪个目录？"), items);
        verify(costTracker).record(eq("u1"), eq("s1"), isNull(), eq(CostSource.FOLLOW_UP), eq("test-provider"), any());
    }

    @Test
    @DisplayName("本轮没有助手回答: 不发调用")
    void missingAssistantDoesNotCallModel() {
        when(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc("s1", "user"))
                .thenReturn(Optional.of(message("user", "在吗")));
        when(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc("s1", "assistant"))
                .thenReturn(Optional.empty());

        assertTrue(service.suggest("u1", "s1").isEmpty());
        verify(provider, never()).invoke(any(ChatRequest.class), anyList());
    }

    @Test
    @DisplayName("模型抛异常: 吞掉并返回空列表")
    void providerFailureReturnsEmpty() {
        givenDialog("问题", "回答");
        when(provider.invoke(any(ChatRequest.class), anyList())).thenThrow(new RuntimeException("upstream 500"));

        assertTrue(service.suggest("u1", "s1").isEmpty());
    }

    @Test
    @DisplayName("非 JSON: 返回空列表")
    void nonJsonReturnsEmpty() {
        givenDialog("问题", "回答");
        givenModelReturns("抱歉，我不太确定用户接着会问什么。");

        assertTrue(service.suggest("u1", "s1").isEmpty());
    }

    @Test
    @DisplayName("JSON 结构不符: 返回空列表")
    void wrongShapeReturnsEmpty() {
        givenDialog("问题", "回答");
        givenModelReturns("{\"items\": [\"认证失败怎么排查？\"]}");

        assertTrue(service.suggest("u1", "s1").isEmpty());
    }

    @Test
    @DisplayName("容忍顶层数组与 markdown 代码块包裹")
    void toleratesTopLevelArrayAndFence() {
        givenDialog("问题", "回答");
        givenModelReturns("```json\n[\"认证失败怎么排查？\",\"能换成本地模型吗？\"]\n```");

        assertEquals(List.of("认证失败怎么排查？", "能换成本地模型吗？"), service.suggest("u1", "s1"));
    }

    @Test
    @DisplayName("过滤器: 评价性 / 助手口吻 / 占位词 / 多句 / 过短 / 重复 全部丢掉")
    void filtersNoise() {
        givenDialog("问题", "回答");
        givenModelReturns("""
                {"suggestions": ["这个方案很好", "我可以继续帮你", "done",
                                 "先改 A。再改 B", "认证失败怎么排查？", "认证失败怎么排查？", "改吧"]}""");

        assertEquals(List.of("认证失败怎么排查？"), service.suggest("u1", "s1"));
    }

    @Test
    @DisplayName("超长条目截断到 max-chars")
    void truncatesLongSuggestion() {
        givenDialog("问题", "回答");
        givenModelReturns("{\"suggestions\": [\"abcdefghijklmnopqrstuvwxyz0123\"]}");

        List<String> items = service.suggest("u1", "s1");

        assertEquals(1, items.size());
        assertEquals(16, items.get(0).length());
    }

    @Test
    @DisplayName("条数上限: 超过 count 的只留前 count 条")
    void capsAtConfiguredCount() {
        properties.setCount(2);
        givenDialog("问题", "回答");
        givenModelReturns("""
                {"suggestions": ["认证失败怎么排查？", "能换成本地模型吗？", "日志在哪个目录？"]}""");

        assertEquals(2, service.suggest("u1", "s1").size());
    }

    // ==================== 桩 ====================

    private void givenDialog(String question, String answer) {
        when(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc("s1", "user"))
                .thenReturn(Optional.of(message("user", question)));
        when(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc("s1", "assistant"))
                .thenReturn(Optional.of(message("assistant", answer)));
    }

    private void givenModelReturns(String content) {
        ChatResponse response = new ChatResponse();
        response.setContent(content);
        when(provider.invoke(any(ChatRequest.class), anyList())).thenReturn(response);
    }

    private static MessageEntity message(String role, String content) {
        MessageEntity entity = new MessageEntity();
        entity.setSessionId("s1");
        entity.setRole(role);
        entity.setContent(content);
        return entity;
    }
}
