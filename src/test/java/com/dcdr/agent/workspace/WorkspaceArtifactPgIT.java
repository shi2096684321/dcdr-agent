package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.WorkspaceArtifactRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 产物表在**真实 PostgreSQL** 上的行为(V4.0)。
 *
 * <p>单测里 repository 是内存假实现, 验不了三件事: 唯一约束真的生效、DDL 列类型能插、
 * {@code @Transactional} 真的回滚。这里连本机 5432 的 dcdr_agent, 用一次性 sessionId 隔离数据,
 * 结束时删掉自己写的行, 不影响既有数据。
 *
 * <p>不依赖任何模型 Key: 只走 service → repository → PG。
 */
@SpringBootTest
class WorkspaceArtifactPgIT {

    @TempDir
    Path root;

    @Autowired
    private ArtifactRegistryService service;

    @Autowired
    private WorkspaceArtifactRepository repository;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private javax.sql.DataSource dataSource;

    private String sessionId;

    @BeforeEach
    void setUp() throws IOException {
        sessionId = "it_art_" + System.nanoTime();
        Files.createDirectories(root);
        Files.writeString(root.resolve("a.md"), "a");
        Files.writeString(root.resolve("b.md"), "bb");
    }

    @AfterEach
    void cleanUp() {
        repository.deleteAll(repository.findBySessionIdOrderByUpdatedAtDesc(sessionId));
    }

    @Test
    @DisplayName("确实连的是本机 PostgreSQL, 不是 H2 替身")
    void usesRealPostgres() throws Exception {
        try (var connection = dataSource.getConnection()) {
            String url = connection.getMetaData().getURL();
            assertTrue(url.startsWith("jdbc:postgresql"), "集成测试必须连真实 PG, 实际: " + url);
            // 表由 ddl-auto=update 建; 若这里为 0, 说明实体没被扫描或建表失败
            try (var rs = connection.createStatement().executeQuery(
                    "select count(*) from information_schema.tables where table_name = 'workspace_artifacts'")) {
                rs.next();
                assertEquals(1, rs.getInt(1), "真实库里必须有 workspace_artifacts 表: " + url);
            }
        }
    }

    @Test
    @DisplayName("真实 PG: 写入、读到、唯一键去重")
    void persistsOnRealPostgres() {
        List<WorkspaceArtifactEntity> saved =
                service.present(workspace(), sessionId, List.of("a.md", "b.md"), "两份文件");
        assertEquals(2, saved.size());

        List<WorkspaceArtifactEntity> rows = repository.findBySessionIdOrderByUpdatedAtDesc(sessionId);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(r -> r.getId().startsWith("art_")));
        assertEquals("两份文件", rows.get(0).getExplanation());
        assertEquals(1, rows.stream().filter(r -> r.getBytes() == 2).count(), "b.md 是 2 字节");

        // 重复声明: 唯一键 (session_id, path_key) 生效, 不新增行
        service.present(workspace(), sessionId, List.of("./a.md"), null);
        assertEquals(2, repository.findBySessionIdOrderByUpdatedAtDesc(sessionId).size());
    }

    @Test
    @DisplayName("真实 PG: 撤回只改状态, 不刷新排序时间")
    void withdrawKeepsTimestamp() {
        service.present(workspace(), sessionId, List.of("a.md"), null);
        LocalDateTime before = repository.findBySessionIdOrderByUpdatedAtDesc(sessionId).get(0).getUpdatedAt();

        ArtifactRegistryService.WithdrawResult result =
                service.withdraw(workspace(), sessionId, List.of("a.md"));

        assertTrue(result.withdrawn().get(0).reverted());
        WorkspaceArtifactEntity row = repository.findBySessionIdOrderByUpdatedAtDesc(sessionId).get(0);
        assertTrue(row.isReverted());
        assertEquals(before, row.getUpdatedAt());
    }

    @Test
    @DisplayName("真实 PG: 外层事务抛异常 → present 整体回滚")
    void rollsBackWithOuterTransaction() {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        assertThrows(IllegalStateException.class, () -> template.execute(status -> {
            service.present(workspace(), sessionId, List.of("a.md"), null);
            throw new IllegalStateException("boom");
        }));

        assertTrue(repository.findBySessionIdOrderByUpdatedAtDesc(sessionId).isEmpty(),
                "present 必须加入外层事务, 否则半条记录会留下");
    }

    @Test
    @DisplayName("真实 PG: 校验失败零写入")
    void rejectsBeforeWriting() throws IOException {
        Files.createDirectories(root.resolve("dir"));

        assertThrows(com.dcdr.agent.common.exception.BusinessException.class,
                () -> service.present(workspace(), sessionId, List.of("a.md", "dir"), null));

        assertTrue(repository.findBySessionIdOrderByUpdatedAtDesc(sessionId).isEmpty());
        assertFalse(Files.exists(root.resolve("dir").resolve(".keep")));
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_it");
        w.setUserId("u_it");
        w.setName("it");
        w.setRootPath(root.toAbsolutePath().toString());
        w.setAccessLevel(WorkspaceAccess.READ);
        return w;
    }
}
