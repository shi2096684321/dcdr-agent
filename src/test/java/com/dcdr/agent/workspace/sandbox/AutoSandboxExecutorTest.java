package com.dcdr.agent.workspace.sandbox;

import com.dcdr.agent.workspace.WorkspaceProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code backend=auto} 的降级语义(V4.0 批 5④)。
 *
 * <p>这一项最糟的交付是"文档说在容器里跑, 实际跑在宿主上而没人知道"。
 * 所以这里锁的是: <b>一旦降级, 结果首行必须写出来</b>; 而"跑到一半失败"绝不允许降级重跑。
 */
class AutoSandboxExecutorTest {

    private static final Path CWD = Paths.get("/data/workspaces/ws_1");

    @Test
    @DisplayName("容器可用: 用容器, 不加任何降级提示")
    void usesContainerWhenAvailable() {
        AutoSandboxExecutor executor = new AutoSandboxExecutor(
                fixed("container", new SandboxExecutor.ExecOutcome(bytes("ok"), 0, false, 3, "container", null)),
                fixed("host", holder()));

        SandboxExecutor.ExecOutcome outcome = executor.exec(CWD, "npm test", 60);

        assertEquals("container", outcome.venue());
        assertNull(outcome.notice());
    }

    @Test
    @DisplayName("容器不可用: 退回宿主, 但结果里必须写明(不能让用户以为在容器里跑)")
    void fallsBackToHostWithNotice() {
        AutoSandboxExecutor executor = new AutoSandboxExecutor(
                failing("opensandbox-server 不可达(localhost:18080)"),
                fixed("host", new SandboxExecutor.ExecOutcome(bytes("ok"), 0, false, 3, "host", null)));

        SandboxExecutor.ExecOutcome outcome = executor.exec(CWD, "npm test", 60);

        assertEquals("host", outcome.venue(), "实际执行位置要如实回填, 审计靠它回答'在哪跑的'");
        assertTrue(outcome.notice().startsWith("宿主执行（容器不可用"), outcome.notice());
        assertTrue(outcome.notice().contains("localhost:18080"), "原因要带上, 否则用户没法修");
    }

    @Test
    @DisplayName("容器跑到一半失败: 上报, 不在宿主上重跑一遍(否则同一条命令改两次文件)")
    void doesNotFallBackAfterStart() {
        AutoSandboxExecutor executor = new AutoSandboxExecutor(
                new SandboxExecutor() {
                    @Override
                    public String id() {
                        return "container";
                    }

                    @Override
                    public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
                        // 已经开始了 —— 不是 SandboxUnavailableException, 所以不允许降级
                        throw new IllegalStateException("execd 断了");
                    }
                },
                fixed("host", holder()));

        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> executor.exec(CWD, "npm test", 60));
        assertTrue(e.getMessage().contains("execd"), e.getMessage());
    }

    @Test
    @DisplayName("降级文案: 没有原因也不能出现空括号")
    void noticeWithoutReason() {
        assertEquals("宿主执行（容器不可用：原因见服务端日志）", AutoSandboxExecutor.hostNotice("  "));
    }

    @Test
    @DisplayName("容器后端配置默认不放网(要开必须显式配置)")
    void networkDisabledByDefault() {
        assertFalse(new WorkspaceProperties.ContainerConfig().isNetworkEnabled());
    }

    // ===== 假实现 =====

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static SandboxExecutor.ExecOutcome holder() {
        return new SandboxExecutor.ExecOutcome(new byte[0], 0, false, 1, "host", null);
    }

    private static SandboxExecutor fixed(String id, SandboxExecutor.ExecOutcome outcome) {
        return new SandboxExecutor() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
                return outcome;
            }
        };
    }

    private static SandboxExecutor failing(String reason) {
        return new SandboxExecutor() {
            @Override
            public String id() {
                return "container";
            }

            @Override
            public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
                throw new SandboxUnavailableException(reason);
            }
        };
    }
}
