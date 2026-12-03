package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 会话级产物清单（产物卡数据源）。
 *
 * <p>这里刻意走真实的 journal / 回收区链路，而不是 mock 掉 changeService ——
 * 产物卡与变更面板必须给出同一组「+N −M」，那正是"复用 WorkspaceChangeService"的意义所在，
 * mock 掉就等于把这条不变量测没了。
 */
class WorkspaceArtifactSessionTest {

    @TempDir
    Path tempDir;

    private static final String SESSION = "sess_artifact";

    private WorkspaceFileService files;
    private WorkspaceArtifactService artifacts;
    private WorkspaceEntity workspace;

    @BeforeEach
    void setUp() throws IOException {
        WorkspaceProperties props = new WorkspaceProperties();
        props.setDataDir(tempDir.resolve("data").toString());
        WorkspacePathResolver resolver = new WorkspacePathResolver(props);
        WorkspaceTrashService trash = new WorkspaceTrashService(props);
        WorkspaceJournal journal = new WorkspaceJournal(props);
        files = new WorkspaceFileService(props, resolver, trash, journal,
                new WorkspaceAuditor(mock(AuditService.class)));
        WorkspaceChangeService changes = new WorkspaceChangeService(journal, trash, files, resolver);
        artifacts = new WorkspaceArtifactService(journal, null, changes,
                mock(ArtifactRegistryService.class), props, resolver);

        Path root = tempDir.resolve("ws");
        Files.createDirectories(root);
        workspace = new WorkspaceEntity();
        workspace.setId("ws_test");
        workspace.setRootPath(root.toRealPath().toString());
        workspace.setAccessLevel(WorkspaceAccess.FULL);
    }

    @Test
    @DisplayName("新建的文件: added + 通篇加号 + id 带空间前缀")
    void newFileIsAdded() {
        files.write(workspace, SESSION, "report/a.txt", "line1\nline2\n", false);

        List<WorkspaceArtifactService.ArtifactItem> list = artifacts.listForSession(workspace, SESSION, null).items();

        assertEquals(1, list.size());
        WorkspaceArtifactService.ArtifactItem a = list.get(0);
        assertEquals("ws_test::report/a.txt", a.id());
        assertEquals("report/a.txt", a.path());
        assertEquals("a.txt", a.name());
        assertEquals("added", a.changeType());
        assertEquals(2, a.added());
        assertEquals(0, a.removed());
        assertTrue(a.active());
        assertTrue(a.bytes() > 0);
        // opId 是「本轮产出」的锚点, 空了这个功能就只剩会话级全量
        assertNotNull(a.opId());
        assertNotNull(a.updatedAt());
    }

    @Test
    @DisplayName("改过的文件: modified + 增删行数, 与变更面板同值")
    void editedFileIsModified() throws IOException {
        // 必须先把文件落到磁盘再让 service 改: 同会话内"新建 + 修改"的净变化仍是 added
        // (第一条日志 existed=false), 那不是 modified 的语义
        Files.writeString(Path.of(workspace.getRootPath(), "a.txt"), "v0\n");
        files.edit(workspace, SESSION, "a.txt", "v0", "v1", false);

        WorkspaceArtifactService.ArtifactItem a = artifacts.listForSession(workspace, SESSION, null).items().get(0);

        assertEquals("modified", a.changeType());
        // 这是"整轮净变化"(最初 vs 当前), 不是逐次叠加
        assertEquals(1, a.added());
        assertEquals(1, a.removed());
    }

    @Test
    @DisplayName("删掉的文件仍然出现在清单里, 标 deleted 并保留删除前的行数")
    void deletedFileStaysVisible() throws IOException {
        files.write(workspace, SESSION, "a.txt", "x\ny\n", false);
        files.delete(workspace, SESSION, "a.txt", false);

        WorkspaceArtifactService.ArtifactItem a = artifacts.listForSession(workspace, SESSION, null).items().get(0);

        assertEquals("deleted", a.changeType());
        assertEquals(2, a.removed());
        assertTrue(a.active());
        assertFalse(Files.exists(Path.of(workspace.getRootPath(), "a.txt")));
    }

    @Test
    @DisplayName("未绑工作区/空会话: 空清单, 不报错")
    void emptySession() {
        assertTrue(artifacts.listForSession(workspace, "sess_unknown", null).items().isEmpty());
    }
}
