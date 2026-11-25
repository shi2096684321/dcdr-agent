package com.dcdr.agent.workspace.sandbox;

/**
 * 容器后端<b>在命令开始执行之前</b>就不可用(探测失败 / 沙箱创建失败 / 镜像缺失 / 挂载被拒)。
 *
 * <h2>为什么单开一个异常类型</h2>
 * 它是 {@link AutoSandboxExecutor} 唯一允许"退回宿主"的信号。若把"执行到一半失败"也用同一个异常,
 * 会出现"容器里跑了一半, 宿主上又跑一遍"—— 同一条 {@code npm run build} 重复改两遍文件,
 * 比直接报错糟得多。所以: <b>跑之前的失败 → 本异常(可降级); 跑之中/之后的失败 → 普通异常(直接上报)</b>。
 */
public class SandboxUnavailableException extends RuntimeException {

    public SandboxUnavailableException(String message) {
        super(message);
    }

    public SandboxUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
