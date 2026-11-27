package com.dcdr.agent.agent.memory;

import java.util.List;

/**
 * 对话记忆接口 - 管理对话历史和上下文
 */
public interface ChatMemory {

    /**
     * 加载会话历史(全量)。
     * <p>V3.4 起本接口只负责<b>存储</b>: "发给模型哪些"由
     * {@code com.dcdr.agent.agent.memory.strategy.ContextStrategy} 决定 ——
     * 原先的窗口裁剪({@code loadWindow})已迁到 {@code SlidingWindowStrategy}。
     */
    List<Message> load(String sessionId);

    /** 保存消息(用户消息 + 助手回复) */
    void save(String sessionId, String userMessage, String assistantMessage, String model);

    /** 保存单条消息 */
    void save(String sessionId, Message message);

    /** 清空会话记忆 */
    void clear(String sessionId);

    /**
     * 删除会话中 seq >= fromSeq 的消息(用于编辑/重试时截断历史)。
     *
     * @return 实际删除的条数。调用方据此判断截断是否真的发生 ——
     * 这个接口曾经返回 void, 于是"删了 0 条"与"删成功"在调用方看来完全一样,
     * 重试时截断失效只能靠事后翻库发现(见 BUGS.md「重新生成堆积重复问答」)
     */
    int deleteFrom(String sessionId, int fromSeq);

    /**
     * 改写某条工具结果的内容(V4.0 批 2 命令审批用)。
     * <p>
     * 用途: 上一轮"待确认"的命令在用户批准/拒绝后, 旧结果要变成"已批准 / 已拒绝"。
     * 不改写的话前端会一直从那条结果里解析出审批卡片 —— 刷新后像是批准没生效。
     * <p>
     * 默认空实现: 只有持久化实现需要它, 测试/内存替身不必强行实现。
     *
     * @param sessionId  会话 ID
     * @param toolCallId assistant 消息里那次调用的 id
     * @param content    新的结果文本
     */
    default void updateToolResult(String sessionId, String toolCallId, String content) {
        // 非持久化实现无需处理
    }
}
