package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.sandbox.HostProcessExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * {@code workspace_exec} 执行体(V4.0 第 7 节)的闸与执行语义。
 * <p>
 * 锁的是四件"出错不报错"的事:
 * <ul>
 *   <li>三层授权任一不满足必须拒绝(命令不可撤回, 不能靠界面自觉);</li>
 *   <li>黑名单命中要拒绝且<b>留审计</b>("有人试过 rm -rf"是审计要回答的问题);</li>
 *   <li>超时必须真的杀进程并如实标记, 否则模型会把半截输出当完整结果;</li>
 *   <li>输出编码与截断: 中文乱码会让模型反复重试同一条命令, 截断不标记会让它以为命令成功跑完了。</li>
 * </ul>
 */
class WorkspaceExecServiceTest {

    @TempDir
    Path workspaceDir;

    private final AuditService auditService = mock(AuditService.class);
    private final WorkspaceProperties properties = new WorkspaceProperties();

    /**
     * 默认关掉审批门: 这些用例测的是「闸与执行语义」, 审批由下面的两个专门用例覆盖。
     * 不关的话每个用例都会先撞上"需要用户确认", 测试就测不到真正想测的东西。
     */
    @org.junit.jupiter.api.BeforeEach
    void disableApprovalForNonApprovalCases() {
        properties.getExec().setRequireApproval(false);
    }

    /** 留存服务在本类里只做旁路: 输出留存的正确性由 ExecOutputServiceTest 覆盖 */
    private final ExecOutputService outputService = mock(ExecOutputService.class);

    /**
     * 默认注入宿主后端 —— 这一批把"起进程"从执行体搬到了 {@link HostProcessExecutor},
     * 下面所有用例仍然是在锁"搬完之后行为没变"(编码/截断/杀树/审计逐条不动)。
     */
    private WorkspaceExecService service() {
        return new WorkspaceExecService(properties, auditService, outputService, new HostProcessExecutor());
    }

    private WorkspaceEntity workspace(WorkspaceAccess access, boolean execEnabled) {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setName("demo");
        ws.setRootPath(workspaceDir.toString());
        ws.setAccessLevel(access);
        ws.setExecEnabled(execEnabled);
        return ws;
    }

    @Test
    @DisplayName("部署级总闸关闭: 任何空间都拒绝")
    void deploymentSwitchOff() {
        properties.getExec().setEnabled(false);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.FULL, true), "echo hi", null));
        assertTrue(e.getMessage().contains("未启用"), e.getMessage());
    }

    @Test
    @DisplayName("空间没开命令开关: 拒绝并告诉模型怎么开")
    void spaceSwitchOff() {
        properties.getExec().setEnabled(true);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.WRITE, false), "echo hi", null));
        assertTrue(e.getMessage().contains("未开启命令执行"), e.getMessage());
    }

    @Test
    @DisplayName("只读档即使开了命令开关也不放行(命令等效于写权限)")
    void readLevelRejected() {
        properties.getExec().setEnabled(true);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.READ, true), "echo hi", null));
        assertTrue(e.getMessage().contains("可写档"), e.getMessage());
    }

    @Test
    @DisplayName("黑名单命中: 拒绝且留审计(拒绝也要可追溯)")
    void dangerousCommandRejectedAndAudited() {
        properties.getExec().setEnabled(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.WRITE, true), "rm -rf build", null));
        assertTrue(e.getMessage().contains("rm -rf") || e.getMessage().contains("递归强删"), e.getMessage());

        ArgumentCaptor<Object> detail = ArgumentCaptor.forClass(Object.class);
        verify(auditService).record(eq("workspace_exec"), eq("workspace"), eq("ws_1"), detail.capture(), any());
        assertTrue(((Map<?, ?>) detail.getValue()).containsKey("reason"), "被拒绝的命令必须写清原因");
        assertEquals(true, ((Map<?, ?>) detail.getValue()).get("rejected"));
    }

    @Test
    @DisplayName("正常命令: 返回退出码与输出, 审计只留摘要")
    void executesAndAuditsDigestOnly() {
        properties.getExec().setEnabled(true);

        WorkspaceExecService.ExecResult result = service()
                .execute(workspace(WorkspaceAccess.WRITE, true), "echo hello-exec", null);

        assertFalse(result.timedOut());
        assertEquals(0, result.exitCode());
        assertTrue(result.output().contains("hello-exec"), result.output());

        ArgumentCaptor<Object> detail = ArgumentCaptor.forClass(Object.class);
        verify(auditService).record(eq("workspace_exec"), eq("workspace"), eq("ws_1"), detail.capture(), any());
        Map<?, ?> captured = (Map<?, ?>) detail.getValue();
        String hash = String.valueOf(captured.get("commandHash"));
        assertEquals(16, hash.length(), "命令哈希只留前 16 位");
        assertTrue(String.valueOf(captured.get("commandSnippet")).startsWith("echo hello-exec"));
        assertEquals(0, captured.get("exitCode"));
    }

    @Test
    @DisplayName("输出超限: 保留头尾并标记 truncated")
    void truncatesLongOutput() {
        properties.getExec().setEnabled(true);
        properties.getExec().setMaxOutputChars(10);

        WorkspaceExecService.ExecResult result = service()
                .execute(workspace(WorkspaceAccess.WRITE, true), "echo 1234567890abcdefghij", null);

        assertTrue(result.truncated(), "超限必须标记, 否则模型会把半截输出当完整结果");
        assertTrue(result.output().contains("已截断"), result.output());
    }

    @Test
    @DisplayName("超时: 强制终止并如实标记(不能把半截输出当成功)")
    void killsOnTimeout() {
        properties.getExec().setEnabled(true);
        properties.getExec().setTimeoutSeconds(1);

        String slow = isWindows() ? "ping -n 5 127.0.0.1" : "sleep 5";
        WorkspaceExecService.ExecResult result = service()
                .execute(workspace(WorkspaceAccess.WRITE, true), slow, null);

        assertTrue(result.timedOut());
        assertEquals(-1, result.exitCode());
    }

    @Test
    @DisplayName("超时按配置上限封顶: 模型要 9999 秒也只给 max")
    void timeoutClamped() {
        properties.getExec().setEnabled(true);
        properties.getExec().setMaxTimeoutSeconds(300);

        WorkspaceExecService.ExecResult result = service()
                .execute(workspace(WorkspaceAccess.WRITE, true), "echo hi", 9999);

        assertEquals(300, result.timeoutSeconds());
    }

    @Test
    @DisplayName("GBK 输出按平台编码解码, 不乱码")
    void decodesGbkOutput() {
        Charset gbk = Charset.forName("GBK");
        byte[] bytes = "构建成功".getBytes(gbk);

        assertEquals("构建成功", WorkspaceExecService.decode(bytes, gbk));
    }

    @Test
    @DisplayName("UTF-8 输出不被平台编码误伤(现代 CLI 多数输出 UTF-8)")
    void prefersValidUtf8() {
        byte[] bytes = "构建成功".getBytes(StandardCharsets.UTF_8);

        assertEquals("构建成功", WorkspaceExecService.decode(bytes, Charset.forName("GBK")));
    }

    @Test
    @DisplayName("审批门开着且没有凭证: 拒绝执行(执行期复核, 挡住不经过工具的调用路径)")
    void approvalRequiredWithoutCredential() {
        properties.getExec().setEnabled(true);
        properties.getExec().setRequireApproval(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.WRITE, true), "echo hi", null));
        assertTrue(e.getMessage().contains("确认"), e.getMessage());
    }

    @Test
    @DisplayName("凭证一次性: 同一份批准执行一次后失效")
    void approvalCredentialIsSingleUse() {
        properties.getExec().setEnabled(true);
        properties.getExec().setRequireApproval(true);
        WorkspaceEntity ws = workspace(WorkspaceAccess.WRITE, true);
        String hash = ExecApprovalGate.hash("echo approved", ws.getRootPath());

        ExecApprovalHolder.set(new java.util.HashSet<>(java.util.Set.of(hash)), java.util.Set.of());
        try {
            assertEquals(0, service().execute(ws, "echo approved", null).exitCode());

            // 第二份请求没有凭证(上一份已被 consume 掉): 必须再次问人, 而不是再跑一遍
            BusinessException e = assertThrows(BusinessException.class,
                    () -> service().execute(ws, "echo approved", null));
            assertTrue(e.getMessage().contains("确认"), e.getMessage());
        } finally {
            ExecApprovalHolder.clear();
        }
    }

    @Test
    @DisplayName("空间级关闭审批: 部署级开着也直接执行(两个开关正交)")
    void spaceApprovalOffSkipsGate() {
        properties.getExec().setEnabled(true);
        properties.getExec().setRequireApproval(true);
        WorkspaceEntity ws = workspace(WorkspaceAccess.WRITE, true);
        ws.setExecRequireApproval(false);

        assertEquals(0, service().execute(ws, "echo hi", null).exitCode());
    }

    @Test
    @DisplayName("空命令拒绝")
    void blankCommandRejected() {
        properties.getExec().setEnabled(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().execute(workspace(WorkspaceAccess.WRITE, true), "   ", null));
        assertNotNull(e.getMessage());
        assertTrue(e.getMessage().contains("命令"), e.getMessage());
        verify(auditService, org.mockito.Mockito.never()).record(anyString(), anyString(), anyString(), any(), any());
    }

    @Test
    @DisplayName("降级提示必须在结果首行: 否则用户会以为命令跑在容器里")
    void noticeGoesFirst() {
        String notice = "宿主执行（容器不可用：opensandbox-server 不可达(localhost:18080)）";
        WorkspaceExecService.ExecResult result = new WorkspaceExecService.ExecResult(
                "ok", 0, false, false, 5, 60, null, "host", notice);

        String text = WorkspaceExecService.renderResult("npm run build", result);

        assertEquals(notice, text.substring(0, text.indexOf('\n')), "提示必须独占首行");
        assertTrue(text.contains("命令: npm run build"), text);
    }

    @Test
    @DisplayName("宿主后端(默认)不多任何前缀: 与批 4 文案逐字一致")
    void hostResultHasNoBanner() {
        WorkspaceExecService.ExecResult result = new WorkspaceExecService.ExecResult(
                "ok", 0, false, false, 5, 60, null, "host", null);

        assertTrue(WorkspaceExecService.renderResult("echo hi", result).startsWith("命令: echo hi"));
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
