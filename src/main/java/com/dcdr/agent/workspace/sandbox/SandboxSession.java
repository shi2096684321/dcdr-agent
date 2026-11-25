package com.dcdr.agent.workspace.sandbox;

import java.nio.file.Path;

/**
 * 一次"沙箱会话" —— 创建 → 执行 → <b>销毁</b> 的最小生命周期。
 *
 * <h2>为什么再抽一层端口</h2>
 * {@link ContainerExecutor} 要能被单测覆盖(超时是否销毁容器、cwd 是否传对、失败是否会重复执行),
 * 而 OpenSandbox SDK 是 Kotlin 的 final 类, 直接 mock 只能测出"有没有调", 测不出语义。
 * 把 SDK 关在 {@link OpenSandboxSessionFactory} 里, ContainerExecutor 就只跟两个方法和 tests 里的假实现打交道。
 *
 * <h2>销毁必须是显式的</h2>
 * SDK 的 {@code close()} 只释放本地句柄, <b>不会终止远端容器</b>(见 {@code OpenSandboxService} 注释) ——
 * 所以这里不提供"优雅关闭", 只有一个 {@link #destroy()}: 删掉沙箱实例。
 */
public interface SandboxSession extends AutoCloseable {

    /**
     * 在会话内执行一条命令。
     * <p>失败语义见 {@link SandboxExecutor}: 只有"还没跑起来"才允许降级, 跑起来之后的失败一律当错误上报。
     */
    Output run(Path cwd, String command, int timeoutSeconds);

    /** 销毁沙箱(容器)。幂等: 重复调用只打日志, 不抛。 */
    void destroy();

    @Override
    default void close() {
        destroy();
    }

    /**
     * 容器内一次执行的结果。
     *
     * @param text      stdout(+stderr) 文本; 容器内一定是 UTF-8
     * @param exitCode  退出码, 未知或超时为 -1
     * @param timedOut  是否超时(到点 execd 掐掉 exec, 容器由调用方 {@link #destroy()} 收掉)
     * @param durationMs 端到端耗时
     */
    record Output(String text, int exitCode, boolean timedOut, long durationMs) {
    }
}
