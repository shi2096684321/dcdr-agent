package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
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
        // 这些用例只测"空间级聚合", 不碰会话级清单 —— changeService 用 mock 即可
        return new WorkspaceArtifactService(journal, sessions, mock(WorkspaceChangeService.class));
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
}
