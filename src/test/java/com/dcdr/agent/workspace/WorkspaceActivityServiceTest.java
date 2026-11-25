package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 跨会话改动汇总(V4.0 批 5)。
 *
 * <p>锁四件事:
 * <ul>
 *   <li>按<b>会话</b>聚合, 分组按时间倒序;</li>
 *   <li>包含 {@code modified} / {@code deleted}(这正是它不复用产物接口的理由);</li>
 *   <li>时间窗生效, 且 {@code days} 超过 365 被夹到 365;</li>
 *   <li>已撤回 / 已失败的记录不计入(文件已经不在了), 已删会话不出现(点了没地方跳)。</li>
 * </ul>
 */
class WorkspaceActivityServiceTest {

    @TempDir
    Path dataDir;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final SessionRepository sessions = mock(SessionRepository.class);

    private WorkspaceJournal journal() {
        properties.setTrashLocation("app-data");
        properties.setDataDir(dataDir.toAbsolutePath().toString());
        return new WorkspaceJournal(properties);
    }

    private WorkspaceActivityService service(WorkspaceJournal journal) {
        return new WorkspaceActivityService(journal, sessions);
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setRootPath(dataDir.resolve("root").toAbsolutePath().toString());
        return w;
    }

    private void givenSessions(SessionEntity... items) {
        when(sessions.findAllById(any())).thenReturn(List.of(items));
    }

    private static SessionEntity session(String id, String title) {
        SessionEntity s = new SessionEntity();
        s.setId(id);
        s.setTitle(title);
        return s;
    }

    @Test
    @DisplayName("按会话聚合: 新建 / 改过 / 删掉都算改动, 分组与条目都按时间倒序")
    void groupsBySessionIncludingModifiedAndDeleted() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSessions(session("s1", "做首页"), session("s2", "清理"));

        String add = journal.begin(ws, "s1", "WRITE", "src/new.ts", false, null, "a1", 10);
        journal.commit(ws, "s1", add, "done");
        String edit = journal.begin(ws, "s1", "EDIT", "src/old.ts", true, "b1", "a2", 20);
        journal.commit(ws, "s1", edit, "done");
        String del = journal.begin(ws, "s2", "DELETE", "tmp/x.log", true, "b2", null, 0);
        journal.commit(ws, "s2", del, "done");

        List<WorkspaceActivityService.SessionActivity> list = service(journal).list(ws, 7);

        assertEquals(2, list.size(), "两个会话各一组");
        // s2 的删除是最后发生的 → 排在前面
        assertEquals("s2", list.get(0).sessionId());
        assertEquals("清理", list.get(0).sessionTitle());
        assertEquals("deleted", list.get(0).items().get(0).changeType());

        WorkspaceActivityService.SessionActivity s1 = list.get(1);
        assertEquals("做首页", s1.sessionTitle());
        assertEquals(2, s1.items().size());
        assertEquals("src/old.ts", s1.items().get(0).path(), "同一组内也是时间倒序");
        assertEquals("modified", s1.items().get(0).changeType(), "改过的文件也要出现 —— 产物接口只认 added");
        assertEquals("added", s1.items().get(1).changeType());
        assertEquals(add, s1.items().get(1).opId(), "跳不到会话时靠 opId 排查");
    }

    @Test
    @DisplayName("已撤回与失败的记录不计入: 文件已经不在了, 列出来是假现状")
    void skipsRevertedAndFailed() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSessions(session("s1", "试用"));

        String reverted = journal.begin(ws, "s1", "WRITE", "tmp/a.ts", false, null, "x", 1);
        journal.commit(ws, "s1", reverted, "done");
        journal.markReverted(ws, "s1", List.of(reverted));
        String failed = journal.begin(ws, "s1", "WRITE", "tmp/b.ts", false, null, "x", 1);
        journal.commit(ws, "s1", failed, "failed");

        assertTrue(service(journal).list(ws, 7).isEmpty());
    }

    @Test
    @DisplayName("时间窗: 窗口外的记录不出现(直接造老日志, 不依赖时钟)")
    void appliesTimeWindow() throws Exception {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSessions(session("s1", "很久以前"));

        Path file = journal.journalFile(ws, "s1");
        Files.createDirectories(file.getParent());
        Files.writeString(file, entryJson(1, Instant.now().minus(10, ChronoUnit.DAYS), "old.txt", false) + "\n",
                StandardCharsets.UTF_8);

        assertTrue(service(journal).list(ws, 7).isEmpty(), "10 天前的改动不该出现在最近 7 天里");
        assertEquals(1, service(journal).list(ws, 30).size());
    }

    @Test
    @DisplayName("days 超过 365 夹到 365: 400 天前的记录仍然不出现")
    void clampsDaysTo365() throws Exception {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        givenSessions(session("s1", "去年"));

        Path file = journal.journalFile(ws, "s1");
        Files.createDirectories(file.getParent());
        Files.writeString(file, entryJson(1, Instant.now().minus(400, ChronoUnit.DAYS), "old.txt", false) + "\n",
                StandardCharsets.UTF_8);

        assertTrue(service(journal).list(ws, 100000).isEmpty(),
                "传一个巨大天数不能变成'扫全部历史'");
        assertEquals(365, WorkspaceActivityService.clampDays(100000));
        assertEquals(7, WorkspaceActivityService.clampDays(null));
        assertEquals(1, WorkspaceActivityService.clampDays(0));
    }

    @Test
    @DisplayName("已删除的会话: 条目跳过 —— 点了也没地方跳")
    void skipsDeletedSessions() {
        WorkspaceJournal journal = journal();
        WorkspaceEntity ws = workspace();
        when(sessions.findAllById(any())).thenReturn(List.of());

        String op = journal.begin(ws, "s9", "WRITE", "a.ts", false, null, "x", 1);
        journal.commit(ws, "s9", op, "done");

        assertTrue(service(journal).list(ws, 7).isEmpty());
    }

    @Test
    @DisplayName("没有日志目录: 返回空而不是报错")
    void emptyWhenNoJournal() {
        assertTrue(service(journal()).list(workspace(), 7).isEmpty());
    }

    /** 手写一行 journal 记录: 只有这样才能造出"10 天前"的时间戳 */
    private static String entryJson(long seq, Instant ts, String path, boolean existed) {
        return "{" + "\"seq\":" + seq
                + ",\"ts\":\"" + ts + "\""
                + ",\"op\":\"op_" + seq + "\""
                + ",\"session\":\"s1\""
                + ",\"type\":\"WRITE\""
                + ",\"path\":\"" + path + "\""
                + ",\"existed\":" + existed
                + ",\"beforeSha\":null"
                + ",\"afterSha\":\"sha\""
                + ",\"bytes\":1"
                + ",\"status\":\"begin\"}";
    }
}
