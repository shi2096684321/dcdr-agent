package com.dcdr.agent.agent.todo;

/**
 * 任务清单工具的会话上下文(V4.0 批 2)。
 * <p>
 * 与 {@code WorkspaceContextHolder} 同一模式: 工具接口只拿得到模型给的参数，
 * "这份清单属于哪个会话"必须由编排层注入。为什么不复用 WorkspaceContextHolder：
 * 那个类的语义是"空间授权"，而清单是会话级、与有没有空间无关 ——
 * 借用一个不该借的上下文，等哪天空间上下文只在 agent 模式注入，清单就会在对话模式静默失效。
 */
public final class TodoContextHolder {

    private static final ThreadLocal<String> SESSION = new ThreadLocal<>();

    public static void set(String sessionId) {
        SESSION.set(sessionId);
    }

    public static String sessionId() {
        return SESSION.get();
    }

    public static void clear() {
        SESSION.remove();
    }

    private TodoContextHolder() {
    }
}
