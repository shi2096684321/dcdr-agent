package com.dcdr.agent.tool.result;

import com.dcdr.agent.model.provider.ChatModelProvider;

/**
 * V3.1 F-47 工具结果治理的 ThreadLocal 上下文。
 * <p>
 * 工具结果落盘需要按<b>会话</b>分目录, 而工具自身的 {@code execute(params)} 只能拿到模型给的参数 ——
 * 与 {@link com.dcdr.agent.rag.tool.KnowledgeSearchContextHolder} /
 * {@link com.dcdr.agent.tool.sandbox.SandboxContextHolder} 同一模式:
 * 在 {@code AgentOrchestrator.executeTools} 执行前注入, 工具执行时读取, 执行后清除。
 * <p>
 * <b>安全意义</b>: 落盘文件按会话目录隔离, {@code tool_result_read} 只允许读取<b>当前会话</b>目录内的文件,
 * 否则一个"读文件"工具就等于把同主机其他会话的工具结果(可能含私有知识库内容)暴露给任意用户。
 * <p>
 * <b>线程安全</b>: executeTools 在 boundedElastic 线程同步执行, 工具调用同线程,
 * 生命周期与单次工具往返一致 (finally 中 clear, 防线程复用串号)。
 */
public final class ToolResultContextHolder {

    private static final ThreadLocal<String> USER_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> SESSION_ID = new ThreadLocal<>();

    /**
     * 本轮主对话实际使用的模型。
     * <p>工具结果摘要留空({@code summary.model})时跟随它 —— "用户本轮选的是哪个模型,
     * 辅助调用就用哪个", 而不是无条件落到部署默认模型(那会让自定义模型用户看到
     * 后台在调另一个平台的账单)。持有实例而非名字: 自定义模型不在 ModelRegistry 里,
     * 按名字查会 404; 且实例可以直接复用, 不必每轮重建客户端。
     */
    private static final ThreadLocal<ChatModelProvider> PROVIDER = new ThreadLocal<>();

    /**
     * 注入当前用户、会话与本轮模型(执行工具前调用)。
     *
     * @param provider 本轮主对话的 provider, 供摘要等辅助调用跟随; 传 {@code null} 表示未知(回落部署默认)
     */
    public static void set(String userId, String sessionId, ChatModelProvider provider) {
        USER_ID.set(userId);
        SESSION_ID.set(sessionId);
        PROVIDER.set(provider);
    }

    /** 只注入身份、不指定本轮模型(摘要等辅助调用回落部署默认模型); 无模型上下文的调用方与测试使用 */
    public static void set(String userId, String sessionId) {
        set(userId, sessionId, null);
    }

    public static String userId() {
        return USER_ID.get();
    }

    public static String sessionId() {
        return SESSION_ID.get();
    }

    /** 本轮主对话的 provider; {@code null} = 注入方未知(摘要等辅助调用回落部署默认模型) */
    public static ChatModelProvider provider() {
        return PROVIDER.get();
    }

    /** 清除上下文(必须在 executeTools 的 finally 中调用) */
    public static void clear() {
        USER_ID.remove();
        SESSION_ID.remove();
        PROVIDER.remove();
    }

    private ToolResultContextHolder() {}
}
