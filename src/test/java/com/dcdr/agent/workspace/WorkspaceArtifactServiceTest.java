package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 空间级产物聚合(V4.0 批 3)。
 *
 * <p>它是第 8 节产物判据({@code added && active})跨会话的同一套口径:
 * "原先不存在 + 至少一条记录未被撤回"。口径写两遍就会有两份结论 —— 界面说它是产物、
 * 改动面板说它被撤回过, 用户没法判断哪个是真的。
 */
class WorkspaceArtifactServiceTest {

    @TempDir
    Path dataDir;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final SessionRepository sessions = mock(SessionRepository.class);

    private WorkspaceJournal journal() {
        properties.setTrashLocation("app-data");
        properties.setDataDir(dataDir.toAbsolutePath().toString());
        return new WorkspaceJournal(properties);
    }

    private WorkspaceArtifactService service(WorkspaceJournal journal) {
        // 空间级聚合用例不碰会话级清单 —— registry/changeService 用 mock 即可
        return service(journal, mock(WorkspaceChangeService.class), mock(ArtifactRegistryService.class));
    }

    private WorkspaceArtifactService service(WorkspaceJournal journal,
                                             WorkspaceChangeService changeService,
                                             ArtifactRegistryService registry) {
        return new WorkspaceArtifactService(journal, sessions, changeService, registry, properties,
                new WorkspacePathResolver(properties));
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setRootPath(dataDir.resolve("root").toAbsolutePath().toString());
        return w;
    }

    private void givenSession(String id, String title) {
        SessionEntity s = new SessionEntity();
        s.setId(id);
        s.setTitle(title);
        when(sessions.findAllById(any())).thenReturn(List.of(s));
    }

    @Test
    @DisplayName("新建且未撤回 = 产物; 改过的文件不是产物")
    void collectsAddedActiveFiles() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSession("s1", "重构首页");

        String op1 = journal.begin(ws, "s1", "WRITE", "src/new.ts", false, null, "after1", 10);
        journal.commit(ws, "s1", op1, "done");
        String op2 = journal.begin(ws, "s1", "WRITE", "src/old.ts", true, "before2", "after2", 20);
        journal.commit(ws, "s1", op2, "done");

        List<WorkspaceArtifactService.Artifact> list = service(journal).list(ws, 30);

        assertEquals(1, list.size());
        assertEquals("src/new.ts", list.get(0).path());
        assertEquals("s1", list.get(0).sessionId());
        assertEquals("重构首页", list.get(0).sessionTitle(), "条目要带会话标题, 否则用户认不出是哪次任务");
    }

    @Test
    @DisplayName("新建后又撤回: 不再是产物(文件已经不在了)")
    void revertedFilesAreNotArtifacts() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSession("s2", "试用一下");

        String op = journal.begin(ws, "s2", "WRITE", "tmp/x.ts", false, null, "after", 5);
        journal.commit(ws, "s2", op, "done");
        journal.markReverted(ws, "s2", List.of(op));

        assertTrue(service(journal).list(ws, 30).isEmpty());
    }

    @Test
    @DisplayName("会话已删除: 条目跳过 —— 点了也没地方跳")
    void skipsDeletedSessions() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        when(sessions.findAllById(any())).thenReturn(List.of());

        String op = journal.begin(ws, "s3", "WRITE", "a.ts", false, null, "after", 5);
        journal.commit(ws, "s3", op, "done");

        assertTrue(service(journal).list(ws, 30).isEmpty());
    }

    @Test
    @DisplayName("没有日志目录: 返回空而不是报错(新空间就是这个状态)")
    void emptyWhenNoJournal() {
        WorkspaceJournal journal = journal();
        assertTrue(service(journal).list(workspace(), 30).isEmpty());
    }

    // ===== 显式声明路径(开关开启) =====

    @Test
    @DisplayName("只返回已声明条目: 撤回的保留, 未声明的不出现")
    void listReturnsDeclarationsOnly() throws Exception {
        properties.getArtifactRegistry().setEnabled(true);
        WorkspaceEntity ws = workspaceWithRoot();
        Files.writeString(root().resolve("kept.md"), "x");
        Files.writeString(root().resolve("undeclared.md"), "y");

        WorkspaceChangeService changes = mock(WorkspaceChangeService.class);
        when(changes.list(any(), anyString(), any(), anyInt(), anyInt())).thenReturn(
                new WorkspaceChangeService.Changes(java.util.List.of(change("kept.md", "added", 3)), false, 1));
        ArtifactRegistryService registry = registry(java.util.List.of(
                row("kept.md", false), row("gone.md", true)));

        WorkspaceArtifactService.ArtifactList list =
                service(journal(), changes, registry).listForSession(ws, "s1", null);

        assertEquals(2, list.items().size());
        assertEquals("kept.md", list.items().get(0).path(), "按声明时间倒序: 后声明的在前");
        assertEquals("added", list.items().get(0).changeType());
        assertEquals(3, list.items().get(0).added());
        assertTrue(list.items().get(0).exists());
        assertEquals("present_files", list.items().get(0).source());
        assertTrue(list.items().get(1).reverted(), "撤回的条目必须保留并标记");
        assertFalse(list.items().get(1).exists(), "磁盘没有该文件");
        assertTrue(list.items().stream().noneMatch(i -> i.path().equals("undeclared.md")));
    }

    @Test
    @DisplayName("超过 200 条: 只回 200 并置 truncated")
    void truncatesAt200() {
        properties.getArtifactRegistry().setEnabled(true);
        java.util.List<WorkspaceArtifactEntity> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 201; i++) rows.add(row("f" + i + ".md", false));

        WorkspaceArtifactService.ArtifactList list = service(journal(),
                mock(WorkspaceChangeService.class), registry(rows))
                .listForSession(workspaceWithRoot(), "s1", null);

        assertEquals(200, list.items().size());
        assertTrue(list.truncated());
    }

    @Test
    @DisplayName("时间窗口外的声明不返回")
    void filtersByWindow() {
        properties.getArtifactRegistry().setEnabled(true);
        WorkspaceArtifactEntity old = row("old.md", false);
        old.setUpdatedAt(LocalDateTime.now().minusDays(40));

        WorkspaceArtifactService.ArtifactList list = service(journal(),
                mock(WorkspaceChangeService.class), registry(java.util.List.of(old)))
                .listForSession(workspaceWithRoot(), "s1", 30);

        assertTrue(list.items().isEmpty());
        assertFalse(list.truncated());
    }

    @Test
    @DisplayName("会话查询只读本会话: 不调用空间级查询")
    void sessionQueryIndependentOfOtherSessions() {
        properties.getArtifactRegistry().setEnabled(true);
        ArtifactRegistryService registry = registry(java.util.List.of(row("a.md", false)));

        service(journal(), mock(WorkspaceChangeService.class), registry)
                .listForSession(workspaceWithRoot(), "s1", null);

        verify(registry, never()).listWorkspaceSince(anyString(), any());
    }

    @Test
    @DisplayName("开关关闭: 回退 journal 推导")
    void fallsBackToJournalWhenDisabled() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspaceWithRoot();
        String op = journal.begin(ws, "s1", "WRITE", "made.md", false, null, "after", 4);
        journal.commit(ws, "s1", op, "done");

        WorkspaceChangeService changes = mock(WorkspaceChangeService.class);
        when(changes.list(any(), anyString(), any(), anyInt(), anyInt())).thenReturn(
                new WorkspaceChangeService.Changes(java.util.List.of(change("made.md", "added", 4)), false, 1));

        WorkspaceArtifactService.ArtifactList list = service(journal, changes,
                mock(ArtifactRegistryService.class)).listForSession(ws, "s1", null);

        assertEquals(1, list.items().size());
        assertEquals("journal", list.items().get(0).source());
    }

    // ===== 辅助 =====

    private Path root() {
        return dataDir.resolve("root");
    }

    private WorkspaceEntity workspaceWithRoot() {
        try {
            Files.createDirectories(root());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        WorkspaceEntity w = workspace();
        w.setAccessLevel(WorkspaceAccess.READ);
        return w;
    }

    private WorkspaceChangeService.FileChange change(String path, String type, int added) {
        return new WorkspaceChangeService.FileChange(path, type, true, false, false, false,
                added, 0, false, java.util.List.of(), null, 1L);
    }

    private WorkspaceArtifactEntity row(String path, boolean reverted) {
        WorkspaceArtifactEntity e = new WorkspaceArtifactEntity();
        e.setId("art_" + path);
        e.setWorkspaceId("ws_1");
        e.setSessionId("s1");
        e.setPath(path);
        e.setPathKey(path);
        e.setName(path);
        e.setBytes(1);
        e.setSource("present_files");
        e.setReverted(reverted);
        e.setFirstDeclaredAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now().plusSeconds(reverted ? 0 : 1));
        return e;
    }

    private ArtifactRegistryService registry(java.util.List<WorkspaceArtifactEntity> rows) {
        ArtifactRegistryService r = mock(ArtifactRegistryService.class);
        when(r.listSession(anyString())).thenReturn(rows);
        when(r.countSession(anyString())).thenReturn((long) rows.size());
        return r;
    }

    @Test
    @DisplayName("空间聚合: 跨会话同路径去重, 取最近一次声明")
    void workspaceListDedupesByPathKey() {
        properties.getArtifactRegistry().setEnabled(true);
        WorkspaceEntity ws = workspaceWithRoot();
        when(sessions.findAllById(any())).thenReturn(java.util.List.of(session("s1", "旧任务"), session("s2", "新任务")));

        WorkspaceArtifactEntity old = row("same.md", false);
        old.setSessionId("s1");
        old.setUpdatedAt(LocalDateTime.now().minusMinutes(10));
        WorkspaceArtifactEntity fresh = row("same.md", true);
        fresh.setSessionId("s2");
        fresh.setUpdatedAt(LocalDateTime.now());

        ArtifactRegistryService registry = mock(ArtifactRegistryService.class);
        when(registry.listWorkspaceSince(anyString(), any())).thenReturn(java.util.List.of(fresh, old));

        java.util.List<WorkspaceArtifactService.Artifact> list =
                service(journal(), mock(WorkspaceChangeService.class), registry).list(ws, 30);

        assertEquals(1, list.size(), "同一路径只保留一条");
        assertEquals("s2", list.get(0).sessionId());
        assertEquals("新任务", list.get(0).sessionTitle());
        assertTrue(list.get(0).reverted(), "状态取最近一次声明");
    }

    @Test
    @DisplayName("关闭后再开启: 声明数据仍在, 立即可读")
    void declarationsSurviveDisableEnable() {
        properties.getArtifactRegistry().setEnabled(true);
        WorkspaceEntity ws = workspaceWithRoot();
        when(sessions.findAllById(any())).thenReturn(java.util.List.of(session("s1", "任务")));
        ArtifactRegistryService registry = mock(ArtifactRegistryService.class);
        when(registry.listWorkspaceSince(anyString(), any())).thenReturn(java.util.List.of(row("keep.md", false)));

        java.util.List<WorkspaceArtifactService.Artifact> enabled =
                service(journal(), mock(WorkspaceChangeService.class), registry).list(ws, 30);
        assertEquals(1, enabled.size());

        properties.getArtifactRegistry().setEnabled(false);
        java.util.List<WorkspaceArtifactService.Artifact> disabled =
                service(journal(), mock(WorkspaceChangeService.class), registry).list(ws, 30);
        assertTrue(disabled.isEmpty(), "关闭时走旧判据; 声明数据本身没有被删除");

        properties.getArtifactRegistry().setEnabled(true);
        assertEquals(1, service(journal(), mock(WorkspaceChangeService.class), registry)
                .list(ws, 30).size(), "重新开启后仍可读");
    }

    private SessionEntity session(String id, String title) {
        SessionEntity s = new SessionEntity();
        s.setId(id);
        s.setTitle(title);
        return s;
    }
}
