package com.dcdr.agent.agent;

import com.dcdr.agent.agent.memory.Message;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 上游报错后正常收尾的标记判定。
 *
 * <p>这类轮次的正文会照常落库（error 块 + complete 走的是正常收尾），
 * 不标记的话刷新后看起来就是一条完整回答 —— 用户以为"后半段丢了"。
 */
class AgentOrchestratorTruncationTest {

    @Test
    @DisplayName("已有正文 + 上游报错: 标记为不完整, 但保留用户当时看到的正文")
    void partialWithModelErrorIsMarked() {
        Message message = Message.assistant("前半段回答", "思考过程", "test-provider", 100);

        assertTrue(AgentOrchestrator.isTruncatedByModelError("上游 500", message, false));
        message.setError(true);

        assertEquals("前半段回答", message.getContent());
        assertTrue(message.getError());
    }

    @Test
    @DisplayName("空回答 + 上游报错: 交给空回答兜底分支写错误文案, 这里不重复标记")
    void emptyAnswerIsLeftToFallback() {
        Message message = Message.assistant("", "", "test-provider", 100);

        assertFalse(AgentOrchestrator.isTruncatedByModelError("上游 500", message, false));
    }

    @Test
    @DisplayName("正常回答: 不标记")
    void normalAnswerIsNotMarked() {
        Message message = Message.assistant("完整回答", "", "test-provider", 100);

        assertFalse(AgentOrchestrator.isTruncatedByModelError(null, message, false));
        assertFalse(AgentOrchestrator.isTruncatedByModelError("  ", message, false));
    }

    @Test
    @DisplayName("提问挂起轮: 正文只是占位文案, 不标记")
    void askRoundIsNotMarked() {
        Message message = Message.assistant("我需要先向你确认几个问题。", "", "test-provider", 100);

        assertFalse(AgentOrchestrator.isTruncatedByModelError("上游 500", message, true));
    }
}
