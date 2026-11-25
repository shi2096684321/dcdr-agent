package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.entity.ExecApprovalRequestEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.ExecApprovalRequestRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 命令审批 B 形态(V4.0 批 3)。
 *
 * <p>锁四件事:
 * <ul>
 *   <li>inline 形态下一行也不落(关掉等于批 2) —— 否则回退开关形同虚设;</li>
 *   <li>挂起发生在执行之前, 同轮只登记第一条, 其余调用一条都不跑;</li>
 *   <li>恢复用落库的原始参数执行, 且只执行一次(并发双击只有一个赢家);</li>
 *   <li>哈希对不上就拒绝恢复 —— 库被改过不能照着改过的命令去跑。</li>
 * </ul>
 */
class ExecApprovalRequestServiceTest {

    private static final String ROOT = "D:/proj/demo";
    private static final String SID = "s1";
    private static final String UID = "u1";

    private final ExecApprovalRequestRepository repository = mock(ExecApprovalRequestRepository.class);
    private final ExecApprovalProperties approvalProperties = new ExecApprovalProperties();
    private final WorkspaceProperties workspaceProperties = new WorkspaceProperties();
    private final WorkspaceContextResolver resolver = mock(WorkspaceContextResolver.class);
    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final WorkspaceExecService execService = mock(WorkspaceExecService.class);
    private final ChatMemory memory = mock(ChatMemory.class);

    private final ExecApprovalRequestService service = new ExecApprovalRequestService(
            repository, approvalProperties, workspaceProperties, resolver,
            workspaceService, execService, memory, new ObjectMapper());

    @AfterEach
    void clearHolders() {
        WorkspaceContextHolder.clear();
        ExecApprovalHolder.clear();
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setUserId(UID);
        w.setRootPath(ROOT);
        w.setExecEnabled(true);
        w.setExecRequireApproval(true);
        return w;
    }

    private static ChatChunk execCall(String id, String command) {
        ChatChunk c = new ChatChunk();
        c.setType("tool_call");
        c.setId(id);
        c.setTool(WorkspaceAccess.EXEC_TOOL_NAME);
        c.setArgs("{\"command\":\"" + command + "\",\"timeoutSeconds\":120}");
        return c;
    }

    private void enteringToolScope() {
        WorkspaceContextHolder.set(UID, SID);
        ExecApprovalHolder.set(new java.util.HashSet<>(), new java.util.HashSet<>());
        when(resolver.current()).thenReturn(workspace());
    }

    @Test
    @DisplayName("inline 形态: 不挂起、不落库 —— 关掉等于批 2")
    void inlineNeverHalts() {
        approvalProperties.setApprovalMode("inline");
        enteringToolScope();

        ExecApprovalRequestService.Halt halt = service.haltIfNeeded(List.of(execCall("call_1", "npm run build")));

        assertFalse(halt.halted());
        verify(repository, never()).save(any());
    }

    @Test
    @DisplayName("resume 形态: 执行前挂起并落一条 pending, 卡片项带主键")
    void resumeHaltsBeforeExecution() {
        approvalProperties.setApprovalMode("resume");
        enteringToolScope();
        when(repository.findFirstBySessionIdAndToolCallIdAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(inv -> {
            ExecApprovalRequestEntity e = inv.getArgument(0);
            e.setId(7L);
            return e;
        });

        ExecApprovalRequestService.Halt halt = service.haltIfNeeded(List.of(execCall("call_1", "npm run build")));

        assertTrue(halt.halted());
        assertEquals("call_1", halt.toolCallId());
        assertTrue(halt.modelResult().contains("没有执行"), "给模型的结果必须说清没执行");
        assertEquals(1, halt.items().size());
        assertEquals(7L, halt.items().get(0).get("id"));
        assertEquals(ExecApprovalGate.hash("npm run build", ROOT), halt.items().get(0).get("hash"));
        assertEquals(120, halt.items().get(0).get("timeoutSeconds"), "超时取模型给的值(用户在卡片上看到的就是它)");
        // 关键: 一条命令都没执行
        verify(execService, never()).execute(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("同轮两条待确认: 只登记第一条, 第二条不会被执行也不会多出一张卡")
    void onlyFirstCallIsHeld() {
        approvalProperties.setApprovalMode("resume");
        enteringToolScope();
        when(repository.findFirstBySessionIdAndToolCallIdAndStatus(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(inv -> {
            ExecApprovalRequestEntity e = inv.getArgument(0);
            e.setId(8L);
            return e;
        });

        ExecApprovalRequestService.Halt halt = service.haltIfNeeded(
                List.of(execCall("call_1", "npm run build"), execCall("call_2", "npm test")));

        assertTrue(halt.halted());
        assertEquals("call_1", halt.toolCallId());
        assertEquals(1, halt.items().size());
        verify(repository).save(any());
    }

    @Test
    @DisplayName("允许: 按落库参数执行一次, 结果补写进历史")
    void allowExecutesOnceWithStoredArgs() {
        ExecApprovalRequestEntity row = pendingRow(11L, "npm run build", ExecApprovalGate.hash("npm run build", ROOT));
        when(repository.findByIdAndSessionId(11L, SID)).thenReturn(Optional.of(row));
        when(repository.compareAndSetStatus(eq(11L), eq("pending"), eq("approved"), any(), eq(UID))).thenReturn(1);
        when(workspaceService.requireOwned("ws_1", UID, false)).thenReturn(workspace());
        when(execService.execute(any(), eq("npm run build"), eq(120)))
                .thenReturn(new WorkspaceExecService.ExecResult("done", 0, false, false, 12, 120,
                        null, "host", null));
        when(memory.load(SID)).thenReturn(List.of(toolMessage("call_11")));

        ExecApprovalRequestService.Resumed resumed = service.decide(SID, 11L, "allow", UID, false);

        assertTrue(resumed.allowed());
        assertTrue(resumed.resultText().contains("退出码: 0"));
        verify(execService).execute(any(), eq("npm run build"), eq(120));
        verify(repository).finish(11L, "approved", "consumed", null);
        verify(memory).updateToolResult(eq(SID), eq("call_11"), anyString());
    }

    @Test
    @DisplayName("恢复失败(空间被删): 状态置 failed, 历史里也要从「待确认」改成「未执行」")
    void failureAlsoSettlesHistory() {
        ExecApprovalRequestEntity row = pendingRow(15L, "npm run build",
                ExecApprovalGate.hash("npm run build", ROOT));
        when(repository.findByIdAndSessionId(15L, SID)).thenReturn(Optional.of(row));
        when(repository.compareAndSetStatus(eq(15L), eq("pending"), eq("approved"), any(), eq(UID))).thenReturn(1);
        when(workspaceService.requireOwned("ws_1", UID, false))
                .thenThrow(new BusinessException(403, "无权使用该空间"));
        when(memory.load(SID)).thenReturn(List.of(toolMessage("call_15")));

        assertThrows(BusinessException.class, () -> service.decide(SID, 15L, "allow", UID, false));

        // 状态：CAS 成功后执行失败 → failed（不是留在 approved）
        verify(repository).finish(eq(15L), eq("approved"), eq("failed"), anyString());
        // 历史：必须补写"未执行"。否则模型下一轮仍以为在等确认，而前端待确认列表已经查不到它 ——
        // 两边看到的事实不一致，用户会以为命令还在排队
        org.mockito.ArgumentCaptor<String> text = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(memory).updateToolResult(eq(SID), eq("call_15"), text.capture());
        assertTrue(text.getValue().contains("命令未执行"), text.getValue());
    }

    @Test
    @DisplayName("双击: 第二次 CAS 拿不到行 → 409, 命令不会再执行一次")
    void secondDecisionIsRejected() {
        ExecApprovalRequestEntity row = pendingRow(12L, "npm run build", ExecApprovalGate.hash("npm run build", ROOT));
        when(repository.findByIdAndSessionId(12L, SID)).thenReturn(Optional.of(row));
        when(repository.compareAndSetStatus(eq(12L), eq("pending"), anyString(), any(), anyString())).thenReturn(0);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.decide(SID, 12L, "allow", UID, false));

        assertEquals(409, e.getCode());
        verify(execService, never()).execute(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("哈希对不上: 拒绝恢复, 不执行也不改状态")
    void hashMismatchBlocksResume() {
        ExecApprovalRequestEntity row = pendingRow(13L, "npm run build", "deadbeefdeadbeef");
        when(repository.findByIdAndSessionId(13L, SID)).thenReturn(Optional.of(row));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.decide(SID, 13L, "allow", UID, false));

        assertEquals(409, e.getCode());
        verify(repository, never()).compareAndSetStatus(any(), anyString(), anyString(), any(), anyString());
        verify(execService, never()).execute(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("拒绝: 不执行, 结果写明用户拒绝且禁止换写法重试")
    void denyDoesNotExecute() {
        ExecApprovalRequestEntity row = pendingRow(14L, "rm -rf build", ExecApprovalGate.hash("rm -rf build", ROOT));
        when(repository.findByIdAndSessionId(14L, SID)).thenReturn(Optional.of(row));
        when(repository.compareAndSetStatus(eq(14L), eq("pending"), eq("denied"), any(), eq(UID))).thenReturn(1);
        when(memory.load(SID)).thenReturn(new ArrayList<>(List.of(toolMessage("call_14"))));

        ExecApprovalRequestService.Resumed resumed = service.decide(SID, 14L, "deny", UID, false);

        assertFalse(resumed.allowed());
        assertTrue(resumed.resultText().contains("用户拒绝执行"));
        assertTrue(resumed.resultText().contains("不要换一种写法重试"));
        verify(execService, never()).execute(any(), anyString(), anyInt());
        verify(repository).finish(14L, "denied", "consumed", null);
    }

    @Test
    @DisplayName("待确认列表: inline 恒为空; resume 返回挂起项")
    void pendingListFollowsMode() {
        approvalProperties.setApprovalMode("inline");
        assertTrue(service.pending(SID).items().isEmpty());

        approvalProperties.setApprovalMode("resume");
        when(repository.findBySessionIdAndStatusOrderByCreatedAtDesc(SID, "pending"))
                .thenReturn(List.of(pendingRow(15L, "npm test", "hash")));
        ExecApprovalRequestService.PendingList list = service.pending(SID);
        assertEquals("resume", list.mode());
        assertEquals(1, list.items().size());
        assertEquals(15L, list.items().get(0).id());
    }

    @Test
    @DisplayName("形态解析: 非法值回落 inline(宁可退回已验证行为)")
    void modeParsingFallsBackToInline() {
        assertEquals(ExecApprovalMode.INLINE, ExecApprovalMode.parse(null));
        assertEquals(ExecApprovalMode.INLINE, ExecApprovalMode.parse("resumex"));
        assertEquals(ExecApprovalMode.RESUME, ExecApprovalMode.parse("RESUME"));
    }

    private static ExecApprovalRequestEntity pendingRow(Long id, String command, String hash) {
        ExecApprovalRequestEntity e = new ExecApprovalRequestEntity();
        e.setId(id);
        e.setSessionId(SID);
        e.setWorkspaceId("ws_1");
        e.setToolCallId("call_" + id);
        e.setCommand(command);
        e.setCwd(ROOT);
        e.setCommandHash(hash);
        e.setTimeoutSeconds(120);
        e.setStatus("pending");
        return e;
    }

    private static Message toolMessage(String toolCallId) {
        Message m = new Message();
        m.setRole("tool");
        m.setToolCallId(toolCallId);
        m.setName(WorkspaceAccess.EXEC_TOOL_NAME);
        m.setContent("[[EXEC-APPROVAL-NEEDED]]{}");
        return m;
    }
}
