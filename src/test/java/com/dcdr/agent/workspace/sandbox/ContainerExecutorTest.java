package com.dcdr.agent.workspace.sandbox;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.workspace.WorkspaceProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 容器后端(V4.0 批 5④)的行为锁定。
 *
 * <p>锁三件"出错不报错"的事:
 * <ul>
 *   <li>探测失败必须是 {@link SandboxUnavailableException}(只有它允许降级;
 *       若把执行中失败也归成它, 同一条构建会在容器和宿主各跑一遍);</li>
 *   <li><b>任何路径下容器都要被销毁</b> —— 成功、失败、超时、run 抛异常, 一个都不能漏;</li>
 *   <li>cwd 与超时要原样交给会话, 不能在校验层被改写。</li>
 * </ul>
 */
class ContainerExecutorTest {

    private static final Path CWD = Paths.get("/data/workspaces/ws_1");

    @Test
    @DisplayName("正常执行: 返回容器结果, venue=container, 且会话被销毁")
    void runsInContainerAndDestroys() {
        FakeSession session = new FakeSession(
                new SandboxSession.Output("build ok", 0, false, 12));
        ContainerExecutor executor = executor(new FakeFactory(true, null, session), 2);

        SandboxExecutor.ExecOutcome outcome = executor.exec(CWD, "npm run build", 60);

        assertEquals("container", outcome.venue());
        assertEquals(0, outcome.exitCode());
        assertNull(outcome.notice(), "容器内执行不该有任何降级提示");
        assertTrue(new String(outcome.output()).contains("build ok"));
        assertTrue(session.destroyed.get(), "容器必须销毁: 只掐 exec 会留下一个还在跑的沙箱");
        assertEquals(CWD, session.runCwd.get());
        assertEquals(60, session.runTimeout);
        assertEquals(List.of("npm run build"), session.commands);
    }

    @Test
    @DisplayName("超时: 如实标记 timedOut, 容器照样销毁")
    void destroysOnTimeout() {
        FakeSession session = new FakeSession(new SandboxSession.Output("half", -1, true, 60_000));
        ContainerExecutor executor = executor(new FakeFactory(true, null, session), 2);

        SandboxExecutor.ExecOutcome outcome = executor.exec(CWD, "npm test", 60);

        assertTrue(outcome.timedOut());
        assertEquals(-1, outcome.exitCode());
        assertTrue(session.destroyed.get(), "超时后容器还在跑, 是这一项最容易漏的坑");
    }

    @Test
    @DisplayName("执行中抛异常: 异常照常上报, 但容器必须先销毁")
    void destroysOnFailure() {
        FakeSession session = new FakeSession(new SandboxSession.Output(null, -1, false, 1));
        session.failWith = new IllegalStateException("execd 断了");
        ContainerExecutor executor = executor(new FakeFactory(true, null, session), 2);

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> executor.exec(CWD, "npm test", 60));

        assertTrue(e.getMessage().contains("execd"), e.getMessage());
        assertTrue(session.destroyed.get());
    }

    @Test
    @DisplayName("探测失败: 不创建沙箱, 抛 SandboxUnavailableException 并带原因")
    void probeFailureDoesNotOpen() {
        FakeSession session = new FakeSession(new SandboxSession.Output("", 0, false, 1));
        FakeFactory factory = new FakeFactory(false, "Windows 桌面形态下宿主路径无法与容器内路径一致", session);
        ContainerExecutor executor = executor(factory, 2);

        SandboxUnavailableException e = assertThrows(SandboxUnavailableException.class,
                () -> executor.exec(CWD, "npm test", 60));

        assertTrue(e.getMessage().contains("Windows"), e.getMessage());
        assertFalse(factory.opened.get(), "探测失败还去创建沙箱, 等于每执行一次命令就多一次失败的重试");
        assertFalse(session.destroyed.get());
    }

    @Test
    @DisplayName("创建沙箱失败: 归为可降级(命令一个字都没跑)")
    void openFailureIsUnavailable() {
        FakeFactory factory = new FakeFactory(true, null, null);
        factory.openError = new SandboxUnavailableException("沙箱创建失败: 镜像缺失");
        ContainerExecutor executor = executor(factory, 2);

        assertThrows(SandboxUnavailableException.class, () -> executor.exec(CWD, "npm test", 60));
    }

    @Test
    @DisplayName("并发上限: 争不到配额直接拒绝, 不排队")
    void rejectsWhenBusy() throws Exception {
        FakeSession blocking = new FakeSession(new SandboxSession.Output("", 0, false, 1));
        blocking.gate = new java.util.concurrent.CountDownLatch(1);
        ContainerExecutor executor = executor(new FakeFactory(true, null, blocking), 1);

        Thread occupied = new Thread(() -> executor.exec(CWD, "npm run build", 60), "occupied-slot");
        occupied.setDaemon(true);
        occupied.start();
        // 等第一条命令真的进到会话里, 否则"占满 1 个配额"这件事还没发生
        assertTrue(blocking.entered.await(5, java.util.concurrent.TimeUnit.SECONDS));

        BusinessException e = assertThrows(BusinessException.class,
                () -> executor.exec(CWD, "npm test", 60));
        assertTrue(e.getMessage().contains("繁忙"), e.getMessage());

        blocking.gate.countDown();
        occupied.join(5000);
    }

    // ===== 假实现 =====

    private static ContainerExecutor executor(SandboxSessionFactory factory, int maxConcurrent) {
        WorkspaceProperties.ContainerConfig config = new WorkspaceProperties.ContainerConfig();
        config.setMaxConcurrent(maxConcurrent);
        return new ContainerExecutor(factory, config);
    }

    /** 假会话: 记录 cwd/超时/是否销毁, 并可按需阻塞或抛错 */
    private static final class FakeSession implements SandboxSession {

        private final Output output;
        private final AtomicBoolean destroyed = new AtomicBoolean(false);
        private final AtomicReference<Path> runCwd = new AtomicReference<>();
        private final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        private java.util.concurrent.CountDownLatch gate;
        private RuntimeException failWith;

        private FakeSession(Output output) {
            this.output = output;
        }

        private int runTimeout;
        private final List<String> commands = new ArrayList<>();

        @Override
        public Output run(Path cwd, String command, int timeoutSeconds) {
            runCwd.set(cwd);
            runTimeout = timeoutSeconds;
            commands.add(command);
            entered.countDown();
            if (gate != null) {
                try {
                    gate.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failWith != null) throw failWith;
            return output;
        }

        @Override
        public void destroy() {
            destroyed.set(true);
        }
    }

    /** 假工厂: 探测结论与创建行为都可控 */
    private static final class FakeFactory implements SandboxSessionFactory {

        private final boolean available;
        private final String reason;
        private final FakeSession session;
        private final AtomicBoolean opened = new AtomicBoolean(false);
        private RuntimeException openError;

        private FakeFactory(boolean available, String reason, FakeSession session) {
            this.available = available;
            this.reason = reason;
            this.session = session;
        }

        @Override
        public boolean available(StringBuilder target) {
            if (!available && reason != null) target.append(reason);
            return available;
        }

        @Override
        public SandboxSession open(Path workspaceRoot, int timeoutSeconds) {
            opened.set(true);
            if (openError != null) throw openError;
            return session;
        }
    }
}
