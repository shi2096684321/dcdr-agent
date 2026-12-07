package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.dto.FileVersionDtos.VersionItem;
import com.dcdr.agent.dto.FileVersionDtos.VersionList;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** version-inspect T1: 版本链组装、opId 合并、blob 缺失标注、diff、只读保证。 */
class FileVersionServiceTest {

    @TempDir
    Path tempDir;

    private FileVersionService service;
    private WorkspaceJournal journal;
    private WorkspaceTrashService trash;
    private WorkspaceFileService files;
    private com.dcdr.agent.repository.MessageRepository messages;
    private WorkspaceEntity workspace;
    private Path root;
    private static final String SESSION = "sess_versions";
    private static final String PATH = "report.md";

    @BeforeEach
    void setUp() throws IOException {
        WorkspaceProperties props = new WorkspaceProperties();
        props.setDataDir(tempDir.resolve("data").toString());
        WorkspacePathResolver resolver = new WorkspacePathResolver(props);
        trash = new WorkspaceTrashService(props);
        journal = new WorkspaceJournal(props);
        files = new WorkspaceFileService(props, resolver, trash, journal,
                new WorkspaceAuditor(mock(AuditService.class)));
        messages = mock(com.dcdr.agent.repository.MessageRepository.class);
        when(messages.findBySessionIdOrderBySeqAsc(anyString())).thenReturn(java.util.List.of());
        service = new FileVersionService(journal, trash, files, messages);

        root = tempDir.resolve("ws");
        Files.createDirectories(root);
        workspace = new WorkspaceEntity();
        workspace.setId("ws_versions");
        workspace.setRootPath(root.toRealPath().toString());
        workspace.setAccessLevel(WorkspaceAccess.FULL);
    }

    /** 三次写入产生三个版本, 按 seq 升序, 最后一个是当前版本 */
    @Test
    void 三次修改产生三个版本且最后一个是当前() throws IOException {
        files.write(workspace, SESSION, PATH, "v1\n", false);
        files.write(workspace, SESSION, PATH, "v2\n", true);
        files.write(workspace, SESSION, PATH, "v3\n", true);

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        assertEquals(3, list.items().size());
        assertEquals("CREATE", list.items().get(0).type());
        assertTrue(list.items().get(2).isCurrent(), "最后一个版本应标为当前");
        assertFalse(list.items().get(0).isCurrent());
        assertEquals(1, list.items().stream().filter(VersionItem::isCurrent).count());
    }

    /** 合并口径: 同一路径同一 opId 写两条只出一个版本项 */
    @Test
    void 同路径同opId只出一个版本项() {
        String op = journal.begin(workspace, SESSION, "EDIT", PATH, true, "aaa", "bbb", 3);
        journal.begin(workspace, SESSION, "EDIT", PATH, true, "bbb", "ccc", 3, op);
        journal.commit(workspace, SESSION, op, "done");

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        assertEquals(1, list.items().size(), "同一个 opId 的两条记录应合并为一个版本项");
        assertEquals(op, list.items().get(0).opId());
    }

    /** blob 已清理 -> contentAvailable=false, 不伪造内容 */
    @Test
    void 快照缺失时标注内容不可用() {
        String missingSha = "f".repeat(64);
        String op = journal.begin(workspace, SESSION, "MODIFY", PATH, true, null, missingSha, 3);
        journal.commit(workspace, SESSION, op, "done");

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        assertFalse(list.items().get(0).contentAvailable());
        assertEquals(missingSha, list.items().get(0).afterSha());
    }

    /** 成功写入会存 afterSha blob, 对应版本应标内容可用 */
    @Test
    void 有快照的版本标注内容可用() throws IOException {
        Files.writeString(root.resolve(PATH), "v1\n");
        files.write(workspace, SESSION, PATH, "v2\n", true);

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        assertTrue(list.items().stream().anyMatch(VersionItem::contentAvailable),
                "write 会存改后快照, 至少一个版本应可用");
    }

    /** 带 version 参数时返回所选版本相对上一版的 diff */
    @Test
    void 带version参数返回相对上一版的diff() throws IOException {
        Files.writeString(root.resolve(PATH), "line1\n");
        files.write(workspace, SESSION, PATH, "line1\nline2\n", true);
        VersionList all = service.versions(workspace, SESSION, PATH, null);
        String lastOp = all.items().get(all.items().size() - 1).opId();

        VersionList one = service.versions(workspace, SESSION, PATH, lastOp);
        assertNotNull(one.selectedDiff(), "内容齐全时应返回 diff");
        assertTrue(one.selectedDiff().added() > 0, "新增一行应体现为 added");
        assertEquals(lastOp, one.selectedOpId());
    }

    /** V1.1: 版本按 ts 关联到所属对话轮次 */
    @Test
    void 版本正确关联到对话轮次() throws IOException {
        var m1 = new com.dcdr.agent.entity.MessageEntity();
        m1.setId(101L); m1.setSeq(1); m1.setRole("user"); m1.setContent("帮我写个报告");
        m1.setCreatedAt(java.time.LocalDateTime.now().minusMinutes(2));
        var m2 = new com.dcdr.agent.entity.MessageEntity();
        m2.setId(103L); m2.setSeq(3); m2.setRole("user"); m2.setContent("加个页脚");
        m2.setCreatedAt(java.time.LocalDateTime.now());
        when(messages.findBySessionIdOrderBySeqAsc(anyString())).thenReturn(List.of(m1, m2));

        files.write(workspace, SESSION, PATH, "v1\n", false);
        files.write(workspace, SESSION, PATH, "v2\n", true);

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        assertEquals("103", list.items().get(1).messageId(), "第二个版本应归到第二轮");
        assertEquals(3, list.items().get(1).messageSeq());
        assertEquals("加个页脚", list.items().get(1).messagePreview());
    }

    /** V1.1: 找不到轮次时三个字段为空/0 */
    @Test
    void 找不到轮次时不关联() throws IOException {
        files.write(workspace, SESSION, PATH, "v1\n", false);

        VersionList list = service.versions(workspace, SESSION, PATH, null);
        VersionItem item = list.items().get(0);
        assertNull(item.messageId());
        assertEquals(0, item.messageSeq());
        assertNull(item.messagePreview());
    }

    /** 纯只读: 调用前后 journal 行数、blob 数、磁盘内容均不变 */
    @Test
    void 调用版本链不改动任何状态() throws IOException {
        Files.writeString(root.resolve(PATH), "v1\n");
        files.write(workspace, SESSION, PATH, "v2\n", true);

        int journalLines = Files.readAllLines(journal.journalFile(workspace, SESSION)).size();
        long blobs = countBlobs();
        String diskBefore = Files.readString(root.resolve(PATH));

        service.versions(workspace, SESSION, PATH, null);

        assertEquals(journalLines, Files.readAllLines(journal.journalFile(workspace, SESSION)).size());
        assertEquals(blobs, countBlobs());
        assertEquals(diskBefore, Files.readString(root.resolve(PATH)));
    }

    private long countBlobs() throws IOException {
        Path dir = trash.baseDir(workspace).resolve("blobs");
        if (!Files.exists(dir)) return 0;
        try (var walk = Files.walk(dir)) {
            return walk.filter(Files::isRegularFile).count();
        }
    }
}
