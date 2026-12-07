package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.longterm.LongTermMemoryService;
import com.dcdr.agent.agent.todo.TodoService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.MessageRepository;
import com.dcdr.agent.repository.SessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 撤回服务的边界行为测试(V3.3 F-49)。
 * <p>
 * 这里锁的是两类最容易出错、又不会自己报错的逻辑:
 * <ul>
 *   <li><b>L1 重复撤销</b>: 已撤销的操作被再点一次, 若不识别, 会把文件退回到更早的状态;</li>
 *   <li><b>冲突跳过</b>: 用户手改过文件后点撤销, 若照盖不误, 等于替他删掉了自己的改动。</li>
 * </ul>
 */
class SessionRewindServiceTest {

    @TempDir
    Path tempDir;

    private final SessionRepository sessionRepository = mock(SessionRepository.class);
    private final MessageRepository messageRepository = mock(MessageRepository.class);
    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final WorkspacePathResolver pathResolver = mock(WorkspacePathResolver.class);
    private final WorkspaceJournal journal = mock(WorkspaceJournal.class);
    private final WorkspaceFileService fileService = mock(WorkspaceFileService.class);
    private final LongTermMemoryService memoryService = mock(LongTermMemoryService.class);
    private final TodoService todoService = mock(TodoService.class);

    private final WorkspaceRollbackApplier rollbackApplier =
            new WorkspaceRollbackApplier(journal, pathResolver, fileService);

    private final SessionRewindService service = new SessionRewindService(
            sessionRepository, messageRepository, workspaceService,
            journal, rollbackApplier, memoryService, todoService);

    private WorkspaceEntity workspace;
    private Path target;

    @BeforeEach
    void setUp() throws Exception {
        workspace = new WorkspaceEntity();
        workspace.setId("ws_1");
        workspace.setRootPath(tempDir.toString());

        target = tempDir.resolve("a.txt");
        Files.writeString(target, "hello", StandardCharsets.UTF_8);

        SessionEntity session = new SessionEntity();
        session.setId("s1");
        session.setUserId("u1");
        session.setWorkspaceId("ws_1");
        when(sessionRepository.findById("s1")).thenReturn(Optional.of(session));
        when(workspaceService.requireOwned(eq("ws_1"), any(), anyBoolean())).thenReturn(workspace);
        when(pathResolver.resolve(any(), eq("a.txt"), any())).thenReturn(target);
    }

    @Test
    @DisplayName("找不到 opId 时报 404, 而不是静默成功")
    void undoUnknownOpFails() {
        when(journal.read(any(), anyString())).thenReturn(List.of());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.undoOperation("s1", "op_missing", "u1", false));
        assertEquals(404, e.getCode());
    }

    @Test
    @DisplayName("已撤销过的操作不再重复执行")
    void undoTwiceIsNoop() {
        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_1", "a.txt", true, "sha_before", sha(target), "reverted")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_1", "u1", false);

        assertTrue(rep.reverted().isEmpty());
        assertEquals(1, rep.skipped().size());
        assertTrue(rep.skipped().get(0).reason().contains("已撤销"));
        verify(fileService, never()).restore(any(), anyString(), anyBoolean(), any());
    }

    @Test
    @DisplayName("当初就失败的操作: 明说没改动过, 不去碰文件")
    void undoFailedOpSkips() {
        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_2", "a.txt", true, "sha_before", null, "failed")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_2", "u1", false);

        assertTrue(rep.reverted().isEmpty());
        assertTrue(rep.skipped().get(0).reason().contains("失败"));
        verify(fileService, never()).restore(any(), anyString(), anyBoolean(), any());
    }

    @Test
    @DisplayName("正常撤销: 按 before 快照恢复, 并把该 op 标记为已撤回")
    void undoRestoresSnapshot() {
        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_3", "a.txt", true, "sha_before", sha(target), "done")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_3", "u1", false);

        assertEquals(List.of("a.txt"), rep.reverted());
        verify(fileService).restore(workspace, "a.txt", true, "sha_before");
        verify(journal).markReverted(workspace, "s1", List.of("op_3"));
    }

    @Test
    @DisplayName("文件在撤销前被外部改过: 跳过并说明, 不覆盖用户的手改")
    void undoSkipsWhenFileChangedExternally() {
        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_4", "a.txt", true, "sha_before", "sha_of_agent_version", "done")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_4", "u1", false);

        assertTrue(rep.reverted().isEmpty());
        assertTrue(rep.skipped().get(0).reason().contains("外部修改"));
        verify(fileService, never()).restore(any(), anyString(), anyBoolean(), any());
        // 跳过的不能标 reverted, 否则用户处理掉手改之后也无法再撤一次
        verify(journal, never()).markReverted(any(), anyString(), anyList());
    }

    @Test
    @DisplayName("删除后的位置又出现同名新文件: 跳过, 不拿旧快照盖掉新内容")
    void undoDeleteSkipsWhenSameNameReappeared() {
        when(journal.read(any(), anyString())).thenReturn(List.of(
                // DELETE 记录的 afterSha 为空, 只能靠"目标位置是否存在"判断冲突
                entry("op_5", "a.txt", true, "sha_before", null, "done")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_5", "u1", false);

        assertTrue(rep.reverted().isEmpty());
        assertTrue(rep.skipped().get(0).reason().contains("同名文件"));
        verify(fileService, never()).restore(any(), anyString(), anyBoolean(), any());
    }

    @Test
    @DisplayName("撤回对话时连带归档该轮之后的记忆, 纯文件回滚不清记忆")
    void rewindAllArchivesMemories() {
        MessageEntity anchor = new MessageEntity();
        anchor.setId(10L);
        anchor.setSessionId("s1");
        anchor.setRole("user");
        anchor.setSeq(5);
        anchor.setCreatedAt(LocalDateTime.now());
        when(messageRepository.findById(10L)).thenReturn(Optional.of(anchor));
        when(messageRepository.countBySessionIdAndSeqGreaterThanEqual("s1", 5)).thenReturn(2L);
        when(messageRepository.findBySessionIdOrderBySeqAsc("s1")).thenReturn(List.of(
                visible(5, "user"), visible(6, "assistant")));
        when(journal.read(any(), anyString())).thenReturn(List.of());
        when(memoryService.archiveBySession("u1", "s1", 5)).thenReturn(3);

        SessionRewindService.Report rep = service.rewind("s1", "10", SessionRewindService.Scope.ALL);

        assertEquals(2, rep.messagesDeleted());
        assertEquals(3, rep.memoriesArchived());
        verify(memoryService).archiveBySession("u1", "s1", 5);

        // scope=FILES 只回滚文件, 对话与记忆都不该被动
        clearInvocations(memoryService);
        when(memoryService.archiveBySession(any(), anyString(), anyInt())).thenReturn(0);
        service.rewind("s1", "10", SessionRewindService.Scope.FILES);
        verify(memoryService, never()).archiveBySession(any(), anyString(), anyInt());
    }

    @Test
    @DisplayName("按 seq 定位锚点: 消息列表的 id 是 sessionId_seq 合成值, 不能当数据库主键解析")
    void rewindBySeqIgnoresCompositeId() {
        MessageEntity anchor = new MessageEntity();
        anchor.setId(10L);
        anchor.setSessionId("s1");
        anchor.setRole("user");
        anchor.setSeq(5);
        anchor.setCreatedAt(LocalDateTime.now());
        // id 故意传前端消息列表的合成值: 一旦走 Long.parseLong 就会抛 400
        when(messageRepository.findBySessionIdAndSeq("s1", 5)).thenReturn(Optional.of(anchor));
        when(messageRepository.countBySessionIdAndSeqGreaterThanEqual("s1", 5)).thenReturn(4L);
        // 4 行里 2 行是用户看不到的工具往返, 报告必须只数 2 条气泡
        when(messageRepository.findBySessionIdOrderBySeqAsc("s1")).thenReturn(List.of(
                visible(5, "user"), hiddenToolCallAssistant(6), hiddenToolResult(7), visible(8, "assistant")));
        when(journal.read(any(), anyString())).thenReturn(List.of());

        SessionRewindService.Report rep = service.rewind("s1", "s1_5", SessionRewindService.Scope.ALL, 5);

        assertEquals(2, rep.messagesDeleted());
        verify(messageRepository, never()).findById(anyLong());
        verify(memoryService).archiveBySession("u1", "s1", 5);
    }

    @Test
    @DisplayName("递归删除共用一个 opId: 部分路径回滚成功时不能整片标记已撤回")
    void groupOpPartiallyRevertedStaysRewindable() throws Exception {
        Path other = tempDir.resolve("b.txt");
        Files.writeString(other, "用户后来改过", StandardCharsets.UTF_8);
        when(pathResolver.resolve(any(), eq("b.txt"), any())).thenReturn(other);

        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_g", "a.txt", true, "sha_before_a", sha(target), "done"),
                // afterSha 与磁盘现状不符 → 冲突跳过; 但同一个 opId 的另一条已经回滚成功
                entry("op_g", "b.txt", true, "sha_before_b", "sha_of_agent_version", "done")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_g", "u1", false);

        assertEquals(List.of("a.txt"), rep.reverted());
        assertEquals(1, rep.skipped().size());
        // 整片标记 reverted 会让 b.txt 永久失去撤销入口
        verify(journal, never()).markReverted(any(), anyString(), anyList());
    }

    @Test
    @DisplayName("空目录记录(DELETE_DIR): 撤回时把目录建回来, 不走文件恢复")
    void undoRecreatesEmptyDirectory() throws Exception {
        Path dir = tempDir.resolve("logs/empty");
        when(pathResolver.resolve(any(), eq("logs/empty"), any())).thenReturn(dir);

        when(journal.read(any(), anyString())).thenReturn(List.of(
                new WorkspaceJournal.Entry(1L, "2026-10-27T09:00:00Z", "op_dir", "s1",
                        "DELETE_DIR", "logs/empty", true, null, null, 0, "done", null)));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_dir", "u1", false);

        assertEquals(List.of("logs/empty"), rep.reverted());
        assertTrue(Files.isDirectory(dir));
        // 目录没有内容可回滚, 不该去碰回收区
        verify(fileService, never()).restore(any(), anyString(), anyBoolean(), any());
    }

    @Test
    @DisplayName("符号链接记录(DELETE_LINK): 撤回时按记录的目标重建")
    void undoRecreatesSymbolicLink() throws Exception {
        Path link = tempDir.resolve("ln");
        when(pathResolver.resolve(any(), eq("ln"), any())).thenReturn(link);
        // 平台不支持建链接时跳过(Windows 需要开发者模式或管理员权限)
        Path probe = tempDir.resolve("probe");
        try {
            Files.createSymbolicLink(probe, tempDir.resolve("nothing"));
            Files.deleteIfExists(probe);
        } catch (UnsupportedOperationException | java.io.IOException e) {
            return;
        }

        when(journal.read(any(), anyString())).thenReturn(List.of(
                new WorkspaceJournal.Entry(1L, "2026-10-27T09:00:00Z", "op_ln", "s1",
                        "DELETE_LINK", "ln", true, null, null, 0, "done", "a.txt")));

        SessionRewindService.Report rep = service.undoOperation("s1", "op_ln", "u1", false);

        assertEquals(List.of("ln"), rep.reverted());
        assertTrue(Files.isSymbolicLink(link));
        assertEquals(Path.of("a.txt"), Files.readSymbolicLink(link));
    }

    @Test
    @DisplayName("L3 清空本会话改动: 没有用户消息也能回滚, 不把对话当必要条件")
    void rewindAllWorksWithoutUserMessages() {
        // 会话刚建、消息还没落库时, 文件已经可能被改过了 —— 这时不该报错说"没有可撤回的内容"
        when(messageRepository.findBySessionIdOrderBySeqAsc("s1")).thenReturn(List.of());
        when(journal.read(any(), anyString())).thenReturn(List.of(
                entry("op_a", "a.txt", true, "sha_before", sha(target), "done")));

        SessionRewindService.Report rep = service.rewindAll("s1", "u1", false,
                SessionRewindService.Scope.FILES);

        assertEquals(List.of("a.txt"), rep.reverted());
        assertEquals(0, rep.messagesDeleted());
        verify(fileService).restore(workspace, "a.txt", true, "sha_before");
        // scope=FILES: 一条消息都不许删
        verify(messageRepository, never()).deleteBySessionIdAndSeqGreaterThanEqual(anyString(), anyInt());
        // 对话还在, 清单就还有效 —— 纯文件回滚不许把它清掉
        verify(todoService, never()).clear(anyString());
    }

    @Test
    @DisplayName("L3 scope=ALL: 删光全部消息, 报告只数可见气泡, 并归档全部记忆")
    void rewindAllWithAllDeletesEveryMessage() {
        when(journal.read(any(), anyString())).thenReturn(List.of());
        when(messageRepository.countBySessionIdAndSeqGreaterThanEqual("s1", 0)).thenReturn(4L);
        when(messageRepository.findBySessionIdOrderBySeqAsc("s1")).thenReturn(List.of(
                visible(0, "user"), hiddenToolCallAssistant(1), hiddenToolResult(2), visible(3, "assistant")));
        when(memoryService.archiveBySession("u1", "s1", 0)).thenReturn(2);

        SessionRewindService.Report rep = service.rewindAll("s1", "u1", false,
                SessionRewindService.Scope.ALL);

        // 4 行删光, 但用户只看到 2 条对话
        assertEquals(2, rep.messagesDeleted());
        assertEquals(2, rep.memoriesArchived());
        verify(messageRepository).deleteBySessionIdAndSeqGreaterThanEqual("s1", 0);
        // 对话清空了, 清单不能继续挂着: 否则撤回后进度条仍显示上一轮的 x/y
        verify(todoService).clear("s1");
    }

    @Test
    @DisplayName("L3 未绑定工作区: 明确拒绝, 不去猜一个目录回滚")
    void rewindAllRequiresWorkspace() {
        SessionEntity bare = new SessionEntity();
        bare.setId("s2");
        bare.setUserId("u1");
        when(sessionRepository.findById("s2")).thenReturn(Optional.of(bare));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.rewindAll("s2", "u1", false, SessionRewindService.Scope.FILES));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("撤较早轮次: 冲突检测比对范围内最后一条 afterSha, 不能拿最早那条去判外部修改")
    void rewindEarlierTurnComparesLatestAfterSha() throws Exception {
        // 三轮都改过 a.txt: H0 → H1 → H2 → 现状 H2
        Files.writeString(target, "第三轮改完的内容", StandardCharsets.UTF_8);
        String current = sha(target);

        when(messageRepository.findBySessionIdAndSeq("s1", 1)).thenReturn(Optional.of(userMessage(1)));
        when(messageRepository.countBySessionIdAndSeqGreaterThanEqual("s1", 1)).thenReturn(2L);
        when(messageRepository.findBySessionIdOrderBySeqAsc("s1")).thenReturn(List.of(
                visible(1, "user"), visible(2, "assistant")));
        when(journal.read(any(), anyString())).thenReturn(List.of(
                edit(1, "op_1", "H0", "H1"),
                edit(2, "op_2", "H1", "H2"),
                edit(3, "op_3", "H2", current)));

        SessionRewindService.Report rep = service.rewind("s1", "s1_1", SessionRewindService.Scope.ALL, 1);

        // 目标仍是第 1 轮之前那份(H0, 范围内最早那条的 beforeSha), 不该被后两轮的改动判成冲突
        assertEquals(List.of("a.txt"), rep.reverted());
        assertTrue(rep.skipped().isEmpty());
        verify(fileService).restore(workspace, "a.txt", true, "H0");
        assertEquals(2, rep.messagesDeleted());
        // 窗口内作用于该 path 的 op 全部标记已撤回: 只标最早那条会让后几轮留在"进行中",
        // 改动面板继续显示这个文件, 下一次撤回又拿对不上的 afterSha 误判成外部修改
        verify(journal).markReverted(workspace, "s1", List.of("op_1", "op_2", "op_3"));
    }

    @Test
    @DisplayName("同一轮内同一文件被写两次: 目标取最早 before, 期望现状取最新 after")
    void rewindTurnWithRepeatedWritesToSamePath() throws Exception {
        Files.writeString(target, "同一轮第二次写的内容", StandardCharsets.UTF_8);
        String current = sha(target);

        when(messageRepository.findBySessionIdAndSeq("s1", 1)).thenReturn(Optional.of(userMessage(1)));
        when(journal.read(any(), anyString())).thenReturn(List.of(
                edit(1, "op_write", "H0", "H1"),
                edit(2, "op_edit", "H1", current)));

        SessionRewindService.Report rep = service.rewind("s1", "s1_1", SessionRewindService.Scope.FILES, 1);

        assertEquals(List.of("a.txt"), rep.reverted());
        assertTrue(rep.skipped().isEmpty());
        verify(fileService).restore(workspace, "a.txt", true, "H0");
    }

    private static WorkspaceJournal.Entry entry(String opId, String path, boolean existed,
                                                String beforeSha, String afterSha, String status) {
        return new WorkspaceJournal.Entry(1L, "2026-10-27T09:00:00Z", opId, "s1",
                existed ? "MODIFY" : "CREATE", path, existed, beforeSha, afterSha, 5, status, null);
    }

    /** 撤回锚点: 时间放到日志之前, 保证这些记录都落在撤回范围内 */
    private static MessageEntity userMessage(int seq) {
        MessageEntity m = new MessageEntity();
        m.setId(10L);
        m.setSessionId("s1");
        m.setRole("user");
        m.setSeq(seq);
        m.setCreatedAt(LocalDateTime.now().minusHours(2));
        return m;
    }

    private static WorkspaceJournal.Entry edit(long seq, String opId, String beforeSha, String afterSha) {
        return new WorkspaceJournal.Entry(seq, java.time.Instant.now().toString(), opId, "s1",
                "EDIT", "a.txt", true, beforeSha, afterSha, 5, "done", null);
    }

    /** 会渲染成气泡的消息 */
    private static MessageEntity visible(int seq, String role) {
        MessageEntity m = new MessageEntity();
        m.setSessionId("s1");
        m.setSeq(seq);
        m.setRole(role);
        m.setContent("第 " + seq + " 条");
        m.setCreatedAt(LocalDateTime.now());
        return m;
    }

    /** 只带 tool_calls 的 assistant: 落库但对用户隐藏(模型的工具决策) */
    private static MessageEntity hiddenToolCallAssistant(int seq) {
        MessageEntity m = new MessageEntity();
        m.setSessionId("s1");
        m.setSeq(seq);
        m.setRole("assistant");
        m.setToolCallsJson("[{\"id\":\"call_1\",\"name\":\"time\"}]");
        return m;
    }

    /** 工具结果: 落库但对用户隐藏 */
    private static MessageEntity hiddenToolResult(int seq) {
        MessageEntity m = new MessageEntity();
        m.setSessionId("s1");
        m.setSeq(seq);
        m.setRole("tool");
        m.setContent("ok");
        return m;
    }

    private static String sha(Path file) {
        try {
            return WorkspaceTrashService.sha256(file);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
