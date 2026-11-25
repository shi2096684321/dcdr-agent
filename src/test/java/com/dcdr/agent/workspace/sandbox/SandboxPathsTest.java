package com.dcdr.agent.workspace.sandbox;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 容器内外路径换算(V4.0 批 5④)。
 *
 * <p>这套换算存在的唯一原因: Windows 上容器内不可能与宿主同路径（Docker 要求 POSIX 绝对 cwd）。
 * 换算错了的表现很隐蔽 —— 命令能跑，但模型拿着 {@code /workspace/...} 去读文件读不到，
 * 于是它反复重试、用户看到的是"沙箱坏了"。所以这里对边界逐条锁死。
 */
class SandboxPathsTest {

    /** 用相对于当前目录的绝对路径构造，保证 Linux/Windows 语义都成立 */
    private static Path root() {
        return Paths.get("target", "sandbox-root").toAbsolutePath().normalize();
    }

    @Test
    @DisplayName("进容器: 空间根 → 挂载点, 子目录拼相对路径")
    void containerPathMapsRelative() {
        Path root = root();
        String target = "/workspace";

        assertEquals("/workspace", SandboxPaths.containerPath(root, root, target));
        assertEquals("/workspace/src", SandboxPaths.containerPath(root, root.resolve("src"), target));
        assertEquals("/workspace/a/b", SandboxPaths.containerPath(root, root.resolve("a").resolve("b"), target));
    }

    @Test
    @DisplayName("进容器: cwd 在空间根之外时退回挂载点, 不拒绝执行")
    void containerPathFallsBackOutsideRoot() {
        Path root = root();

        assertEquals("/workspace", SandboxPaths.containerPath(root, root.getParent(), "/workspace"),
                "越界目录在容器里本来就不存在, 退到根比直接报错有用");
        assertEquals("/workspace", SandboxPaths.containerPath(null, root, "/workspace"));
    }

    @Test
    @DisplayName("出容器: /workspace 前缀换回宿主路径")
    void toHostPathRewritesPrefix() {
        Path root = root();
        String host = root.toString();

        String out = SandboxPaths.toHostPath("/workspace/src/a.js\n", "/workspace", root);
        assertTrue(out.startsWith(host), out);
        assertTrue(out.endsWith("a.js\n"), out);
        assertFalse(out.contains("/workspace"), "没换干净的话模型会拿 /workspace 去读宿主文件: " + out);

        String bare = SandboxPaths.toHostPath("cd /workspace", "/workspace", root);
        assertTrue(bare.startsWith("cd " + host), bare);
    }

    @Test
    @DisplayName("出容器: 同前缀但不同目录不误伤")
    void toHostPathDoesNotTouchSibling() {
        Path root = root();

        String text = "/workspace2/a.js";
        assertEquals(text, SandboxPaths.toHostPath(text, "/workspace", root),
                "/workspace2 是另一个目录, 替换了就把路径改错了");
    }

    @Test
    @DisplayName("宿主路径传挂载: Windows 转正斜杠, 其它平台原样")
    void hostPathForMountIsStable() {
        String value = SandboxPaths.hostPathForMount(root());
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
        if (windows) {
            assertFalse(value.contains("\\"), "反斜杠要过 TOML/JSON/命令行多层转义, 统一成正斜杠: " + value);
        } else {
            assertTrue(value.startsWith("/"), value);
        }
    }
}
