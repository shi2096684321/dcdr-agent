package com.dcdr.agent.agent.session;

import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.entity.MessageEntity;

/**
 * 一条消息会不会在对话列表里渲染成气泡 —— 唯一真值源。
 * <p>
 * 三类消息对用户不可见: {@code system}(内部约束)、{@code tool} 结果、以及只带 {@code tool_calls}
 * 而没有正文/思考的 assistant(模型"决定调工具"的内部决策)。它们照常落库, 因为刷新后模型要靠
 * 它们恢复工具往返上下文。
 * <p>
 * <b>为什么单独成类</b>: 消息列表接口用它过滤, 撤回报告用它算"删除了几条对话"。两处各写一份必然
 * 漂移 —— 漂移的表现就是提示"删除 6 条消息"而界面上只消失 2 个气泡。
 */
public final class MessageVisibility {

    private MessageVisibility() {
    }

    /** 内存态消息(对话列表读的是这一套) */
    public static boolean isVisible(Message m) {
        if (m == null) return false;
        return !isHidden(m.getRole(), m.getToolCalls() != null && !m.getToolCalls().isEmpty(),
                m.getContent(), m.getReasoningContent());
    }

    /** 持久化态消息(撤回统计、无记忆回退路径读的是这一套) */
    public static boolean isVisible(MessageEntity m) {
        if (m == null) return false;
        String toolCalls = m.getToolCallsJson();
        return !isHidden(m.getRole(), toolCalls != null && !toolCalls.isBlank(),
                m.getContent(), m.getReasoningContent());
    }

    private static boolean isHidden(String role, boolean hasToolCalls, String content, String reasoning) {
        if ("system".equals(role) || "tool".equals(role)) return true;
        // 有正文或思考的 assistant 即使带 tool_calls 也是给用户看的回答, 不能隐藏
        return "assistant".equals(role) && hasToolCalls
                && (content == null || content.isBlank())
                && (reasoning == null || reasoning.isBlank());
    }
}
