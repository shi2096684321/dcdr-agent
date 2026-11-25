package com.dcdr.agent.workspace.sandbox;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.workspace.WorkspaceProperties;
import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.Semaphore;

/**
 * 容器执行后端(V4.0 批 5④) —— 命令跑在容器里, 空间根 bind mount 到容器内同一路径。
 *
 * <h2>它降低什么, 不降低什么</h2>
 * 降低的是"**误伤宿主**": 命令写绝对路径、删家目录、改系统配置, 破坏面限于容器 + 挂进来的空间根。
 * <b>不降低</b>"命令做错事": 挂进来的空间根被 {@code rm -rf} 一样没救。因此审批门(批 2)不因它而取消。
 *
 * <h2>超时: 连容器一起销毁</h2>
 * 三条路径缺一不可, 详见 {@link SandboxSession#destroy()} 与 {@link SandboxSessionFactory#open}:
 * <ol>
 *   <li>命令级: {@code RunCommandRequest.timeout(…)} 让 execd 到点掐掉 exec;</li>
 *   <li><b>沙箱级(本类负责)</b>: {@code finally} 里无条件 {@code destroy()} —— 只掐 exec 会留下一个
 *       还在跑的容器, 它继续占着 CPU/内存/端口, 而且下一次执行还会撞上它;</li>
 *   <li>服务端兜底: 沙箱存活超时({@code Sandbox.builder().timeout})到期自动回收, 覆盖 JVM 崩溃/网络断开。</li>
 * </ol>
 *
 * <h2>并发</h2>
 * 每个沙箱 = 一个容器, 争不到配额直接拒绝而不是排队 —— 排队会让用户看到"卡住", 拒绝会告诉他原因。
 */
@Slf4j
public class ContainerExecutor implements SandboxExecutor {

    /** 后端标识: 写进审计, 让"这条命令在哪跑的"事后可查 */
    public static final String ID = "container";

    private final SandboxSessionFactory sessions;
    private final WorkspaceProperties.ContainerConfig config;
    private final Semaphore concurrency;

    public ContainerExecutor(SandboxSessionFactory sessions, WorkspaceProperties.ContainerConfig config) {
        this.sessions = sessions;
        this.config = config;
        this.concurrency = new Semaphore(Math.max(1, config.getMaxConcurrent()));
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
        // 探测放在最前面: 探测失败时命令一个字都没跑过, 此时降级是安全的(AutoSandboxExecutor 依赖这一点)
        StringBuilder reason = new StringBuilder();
        if (!sessions.available(reason)) {
            throw new SandboxUnavailableException(reason.toString());
        }
        if (!concurrency.tryAcquire()) {
            throw new BusinessException(503,
                    "容器执行繁忙(并发上限 " + config.getMaxConcurrent() + "), 请稍后重试");
        }

        SandboxSession session = null;
        try {
            session = sessions.open(cwd, timeoutSeconds);
            SandboxSession.Output output = session.run(cwd, command, timeoutSeconds);
            byte[] bytes = output.text() == null
                    ? new byte[0]
                    : output.text().getBytes(StandardCharsets.UTF_8);
            log.info("容器内命令完成: exit={}, {}ms", output.exitCode(), output.durationMs());
            return new ExecOutcome(bytes, output.exitCode(), output.timedOut(),
                    output.durationMs(), ID, null);
        } finally {
            // 无论成功、失败、超时、中断都要销毁: 留下容器比留下宿主进程更难发现(它不在用户的任务管理器里)
            if (session != null) session.destroy();
            concurrency.release();
        }
    }
}
