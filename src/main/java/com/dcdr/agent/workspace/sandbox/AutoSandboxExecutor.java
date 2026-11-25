package com.dcdr.agent.workspace.sandbox;

import lombok.extern.slf4j.Slf4j;

import java.nio.file.Path;

/**
 * {@code backend=auto} 的路由: 优先容器, 不可用时退回宿主, 并<b>在结果首行明示</b>。
 *
 * <h2>为什么要把"明示"做进代码而不是做进文案</h2>
 * 这一项最糟的交付形态是: 文档写着"已验证在容器里跑", 上线一跑却退化成宿主进程, 而没人知道。
 * 用户以为命令被隔离了, 于是拿它跑 {@code rm -rf build} —— 真实后果落在宿主上。
 * 所以降级<b>必须</b>出现在工具结果里(模型据此写总结, 用户据此判断), 而不是一行日志。
 *
 * <h2>什么时候允许退回宿主</h2>
 * 只有 {@link SandboxUnavailableException} —— 即"命令一个字都还没跑"。
 * 执行中/执行后失败一律直接上报: 那时容器里可能已经改过文件, 再在宿主上跑一遍等于把改动做两次。
 */
@Slf4j
public class AutoSandboxExecutor implements SandboxExecutor {

    /** 后端标识: 只出现在日志里(工具结果用的是每次实际执行位置) */
    public static final String ID = "auto";

    private final SandboxExecutor container;
    private final SandboxExecutor host;

    public AutoSandboxExecutor(SandboxExecutor container, SandboxExecutor host) {
        this.container = container;
        this.host = host;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
        try {
            return container.exec(cwd, command, timeoutSeconds);
        } catch (SandboxUnavailableException e) {
            log.warn("容器后端不可用, 本次退回宿主执行: {}", e.getMessage());
            ExecOutcome outcome = host.exec(cwd, command, timeoutSeconds);
            return new ExecOutcome(outcome.output(), outcome.exitCode(), outcome.timedOut(),
                    outcome.durationMs(), host.id(), hostNotice(e.getMessage()));
        }
    }

    /**
     * 首行文案。措辞要能让"只看结果的人"立刻明白两件事: 这次<b>没</b>在容器里跑, 以及为什么。
     * 不放 emoji、不写"建议" —— 这不是提示, 是事实声明。
     */
    static String hostNotice(String reason) {
        String detail = reason == null || reason.isBlank() ? "原因见服务端日志" : reason.strip();
        return "宿主执行（容器不可用：" + detail + "）";
    }
}
