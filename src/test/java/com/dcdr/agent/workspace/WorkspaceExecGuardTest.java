package com.dcdr.agent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命令静态拒绝规则(V4.0 第 3 道闸)。
 * <p>
 * 这里同时守两类错误:
 * <ul>
 *   <li><b>漏放</b> —— {@code rm -rf} 这类已知破坏性形态必须拦下(它删的东西回收区救不回来);</li>
 *   <li><b>误杀</b> —— {@code npm run format} 里也有 "format" 字样。
 *       按"段 + 首词"判定就是为了这个, 误杀会让模型把本来正常的命令换个写法绕, 反而更容易出事。</li>
 * </ul>
 */
class WorkspaceExecGuardTest {

    private static String check(String command) {
        return WorkspaceExecGuard.rejection(command, List.of());
    }

    @Test
    @DisplayName("常见正常命令放行(不能因为命令里有敏感字样就误杀)")
    void normalCommandsPass() {
        assertNull(check("npm run build"));
        assertNull(check("npm test"));
        assertNull(check("npm run format"), "`format` 是参数不是命令, 按整串匹配就会误杀");
        assertNull(check("git status --short"));
        assertNull(check("git push origin main"));
        assertNull(check("mvn -q -DskipTests compile"));
        assertNull(check("rm build/tmp.txt"), "删单个文件是正常操作, 只拦递归强删");
        assertNull(check("del a.txt"));
    }

    @Test
    @DisplayName("递归强删 / 递归删目录 / 擦盘格式化一律拒绝")
    void destructiveDeletesRejected() {
        assertNotNull(check("rm -rf build"));
        assertNotNull(check("rm -fr build"));
        assertNotNull(check("rm -r -f build"));
        assertNotNull(check("sudo rm -rf /"));
        assertNotNull(check("del /s /q *"));
        assertNotNull(check("rd /s /q dist"));
        assertNotNull(check("format D:"));
        assertNotNull(check("mkfs.ext4 /dev/sda1"));
        assertNotNull(check("shutdown /s /t 0"));
        assertNotNull(check("find . -name '*.log' -delete"), "find -delete 等价于递归删除, 是 rm -rf 的常见绕过写法");
    }

    @Test
    @DisplayName("git 改写历史 / 丢弃改动 拒绝, 普通 git 命令放行")
    void gitGuards() {
        assertNotNull(check("git push --force origin main"));
        assertNotNull(check("git push -f"));
        assertNotNull(check("git reset --hard HEAD~3"));
        assertNotNull(check("git clean -fdx"));
        assertNull(check("git commit -m \"fix force push\""));
    }

    @Test
    @DisplayName("多段命令逐段判定: 危险段在 && 后面同样拦得住")
    void checksEverySegment() {
        assertNotNull(check("npm test && rm -rf .."));
        assertNotNull(check("echo ok; git reset --hard"));
        assertNotNull(check("npm run build | rm -rf dist"));
    }

    @Test
    @DisplayName("部署方追加的黑名单生效(子串匹配)")
    void extraDenyPatterns() {
        assertNotNull(WorkspaceExecGuard.rejection("curl http://example.com", List.of("curl")));
        assertNull(WorkspaceExecGuard.rejection("git status", List.of("curl")));
    }

    @Test
    @DisplayName("个人目录(桌面/下载/文档/家目录)的清理类操作拒绝")
    void personalDirCleanupRejected() {
        String home = System.getProperty("user.home").replace('\\', '/');
        assertNotNull(WorkspaceExecGuard.rejection("rm -r " + home + "/Desktop/old", List.of()),
                "桌面下的递归删除是最容易误伤的一类");
        assertTrue(WorkspaceExecGuard.rejection("Remove-Item " + home + "/Downloads/*", List.of()) != null);
        // 只读地看一下不算清理
        assertNull(WorkspaceExecGuard.rejection("ls " + home + "/Downloads", List.of()));
    }

    @Test
    @DisplayName("空命令拒绝(避免把空串丢给壳层)")
    void blankCommandRejected() {
        assertNotNull(WorkspaceExecGuard.rejection("   ", List.of()));
        assertNotNull(WorkspaceExecGuard.rejection(null, List.of()));
    }
}
