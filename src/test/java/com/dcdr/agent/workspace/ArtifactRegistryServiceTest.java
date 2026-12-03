package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.WorkspaceArtifactRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessResourceFailureException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 产物登记服务(V4.0)。
 * <p>
 * 仓储用内存假实现(mock + Map), 路径校验用真实的 {@link WorkspacePathResolver} —— 要验的正是
 * "服务真的经过了 Resolver", 把它也 mock 掉就只是在测 mock。
 * <p>
 * 事务回滚(@Transactional)在单测里没有代理, 不在本类验证; 这里验的是"校验失败零写入"与
 * "持久化异常转可读文案"。真实回滚由 TASK-15 的集成验证覆盖。
 */
class ArtifactRegistryServiceTest {

    @TempDir
    Path root;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final Map<String, WorkspaceArtifactEntity> store = new LinkedHashMap<>();
    private WorkspaceArtifactRepository repository;
    private ArtifactRegistryService service;

    @BeforeEach
    void setUp() {
        repository = mock(WorkspaceArtifactRepository.class);
        when(repository.findBySessionIdAndPathKey(anyString(), anyString()))
                .thenAnswer(inv -> Optional.ofNullable(
                        store.get(key(inv.getArgument(0), inv.getArgument(1)))));
        when(repository.save(any())).thenAnswer(inv -> {
            WorkspaceArtifactEntity entity = inv.getArgument(0);
            store.put(key(entity.getSessionId(), entity.getPathKey()), entity);
            return entity;
        });
        when(repository.findBySessionIdOrderByUpdatedAtDesc(anyString()))
                .thenAnswer(inv -> store.values().stream()
                        .filter(e -> e.getSessionId().equals(inv.getArgument(0)))
                        .sorted(Comparator.comparing(WorkspaceArtifactEntity::getUpdatedAt).reversed())
                        .toList());
        service = new ArtifactRegistryService(repository, new WorkspacePathResolver(properties), properties);
    }

    @Test
    @DisplayName("登记成功: 返回前已提交, 列表立即可读")
    void presentCommitsBeforeReturn() throws IOException {
        write("report.md", "hello");

        List<WorkspaceArtifactEntity> saved = service.present(ws(), "s1", List.of("report.md"), null);

        assertEquals(1, saved.size());
        assertEquals("report.md", saved.get(0).getPath());
        assertEquals("report.md", saved.get(0).getPathKey());
        assertEquals(5, saved.get(0).getBytes());
        assertEquals("present_files", saved.get(0).getSource());
        assertFalse(saved.get(0).isReverted());
        assertTrue(saved.get(0).getId().startsWith("art_"));
        assertEquals(1, service.listSession("s1").size());
    }

    @Test
    @DisplayName("批量中任一不合法: 整批不登记, 且逐条给出判定")
    void batchRejectedWhenAnyInvalid() throws IOException {
        write("a.md", "a");
        write("b.md", "b");

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("a.md", "../etc/passwd", "b.md"), null));

        assertTrue(e.getMessage().contains("a.md: 合法"));
        assertTrue(e.getMessage().contains("b.md: 合法"));
        assertTrue(e.getMessage().contains("../etc/passwd"));
        assertTrue(store.isEmpty(), "有任何一条不合法就不能写");
    }

    @Test
    @DisplayName("文件不存在: 拒绝, 文案说清原因")
    void rejectsMissingFile() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("nope.md"), null));
        assertTrue(e.getMessage().contains("文件不存在"));
        assertTrue(store.isEmpty());
    }

    @Test
    @DisplayName("目录不是交付物")
    void rejectsDirectory() throws IOException {
        Files.createDirectories(root.resolve("out"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("out"), null));
        assertTrue(e.getMessage().contains("不是普通文件"));
    }

    @Test
    @DisplayName("软链指向工作区外: 拒绝")
    void rejectsSymlinkEscape() throws IOException {
        Path outside = Files.createTempFile("artifact-outside", ".md");
        Path link = root.resolve("escape.md");
        try {
            Files.createSymbolicLink(link, outside);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "当前平台不允许创建符号链接, 跳过");
        }
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("escape.md"), null));
        assertTrue(e.getMessage().contains("越界") || e.getMessage().contains("符号链接"));
    }

    @Test
    @DisplayName("软链指向工作区内: 放行")
    void allowsSymlinkInside() throws IOException {
        Path target = write("inner.md", "x");
        Path link = root.resolve("link.md");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "当前平台不允许创建符号链接, 跳过");
        }
        List<WorkspaceArtifactEntity> saved = service.present(ws(), "s1", List.of("link.md"), null);
        assertEquals("link.md", saved.get(0).getPath(), "存的是模型给的相对路径, 不是解析后的绝对路径");
    }

    @Test
    @DisplayName("已存在但未改动过的文件也允许交付")
    void allowsUnchangedExistingFile() throws IOException {
        write("keep.md", "old");
        assertEquals(1, service.present(ws(), "s1", List.of("keep.md"), null).size());
    }

    @Test
    @DisplayName("重声明幂等: 不换 id、不新增行、时间刷新")
    void republishKeepsId() throws IOException, InterruptedException {
        write("r.md", "1");
        String id = service.present(ws(), "s1", List.of("r.md"), null).get(0).getId();
        Thread.sleep(5);
        List<WorkspaceArtifactEntity> again = service.present(ws(), "s1", List.of("./r.md"), null);

        assertEquals(id, again.get(0).getId());
        assertEquals(1, store.size());
        assertEquals("r.md", again.get(0).getPath(), "路径沿用首次书写形式");
    }

    @Test
    @DisplayName("重启后仍可读: 换一个实例, 同一份数据")
    void persistsAcrossInstances() throws IOException {
        write("p.md", "x");
        service.present(ws(), "s1", List.of("p.md"), null);

        ArtifactRegistryService another =
                new ArtifactRegistryService(repository, new WorkspacePathResolver(properties), properties);
        assertEquals(1, another.listSession("s1").size());
    }

    @Test
    @DisplayName("持久化异常: 转成可读文案, 不返回成功")
    void dbFailureReturnsFailureText() throws IOException {
        write("d.md", "x");
        // 用 doThrow 而不是 when(...).thenThrow: 后者会先调用一次 mock 方法, 触发上一段 save 的 Answer
        org.mockito.Mockito.doThrow(new DataAccessResourceFailureException("db down"))
                .when(repository).save(any());

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("d.md"), null));
        assertTrue(e.getMessage().contains("产物登记失败"));
        assertFalse(e.getMessage().contains("db down"), "原始数据库信息不能外泄");
    }

    @Test
    @DisplayName("超限: 21 个拒绝, 文案带上限")
    void rejectsOverLimit() throws IOException {
        List<String> paths = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) {
            write("f" + i + ".md", "x");
            paths.add("f" + i + ".md");
        }
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", paths, null));
        assertTrue(e.getMessage().contains("20"));
        assertTrue(store.isEmpty());
    }

    @Test
    @DisplayName("撤回: 幂等、不改时间、未匹配进 notFound、>200 拒绝")
    void withdrawIsIdempotentAndCapped() throws IOException {
        write("w1.md", "1");
        write("w2.md", "2");
        service.present(ws(), "s1", List.of("w1.md", "w2.md"), null);
        java.time.LocalDateTime before = service.listSession("s1").get(0).getUpdatedAt();

        ArtifactRegistryService.WithdrawResult first =
                service.withdraw(ws(), "s1", List.of("w1.md", "ghost.md"));
        assertEquals(1, first.withdrawn().size());
        assertEquals(List.of("ghost.md"), first.notFound());
        assertTrue(first.withdrawn().get(0).reverted());
        assertEquals("ws_1::w1.md", first.withdrawn().get(0).id());

        ArtifactRegistryService.WithdrawResult second = service.withdraw(ws(), "s1", List.of("w1.md"));
        assertEquals(1, second.withdrawn().size(), "重复撤回仍返回成功");
        assertTrue(second.withdrawn().get(0).reverted());
        assertEquals(before, second.withdrawn().get(0).declaredAt(), "撤回不能刷新排序时间");

        List<String> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 201; i++) tooMany.add("x" + i + ".md");
        assertThrows(BusinessException.class, () -> service.withdraw(ws(), "s1", tooMany));
    }

    @Test
    @DisplayName("撤回后重新声明: 恢复为未撤回, id 不变")
    void redeclareResetsReverted() throws IOException {
        write("back.md", "x");
        String id = service.present(ws(), "s1", List.of("back.md"), null).get(0).getId();
        service.withdraw(ws(), "s1", List.of("back.md"));

        List<WorkspaceArtifactEntity> again = service.present(ws(), "s1", List.of("back.md"), null);
        assertFalse(again.get(0).isReverted());
        assertEquals(id, again.get(0).getId());
    }

    // ===== 辅助 =====

    private WorkspaceEntity ws() throws IOException {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setRootPath(root.toRealPath().toString());
        w.setAccessLevel(WorkspaceAccess.READ);
        return w;
    }

    private Path write(String relative, String content) throws IOException {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    private static String key(String sessionId, String pathKey) {
        return sessionId + "|" + pathKey;
    }

    @Test
    @DisplayName("交付说明: 落库并原样返回; 超长拒绝")
    void storesExplanation() throws IOException {
        write("e.md", "x");
        List<WorkspaceArtifactEntity> saved =
                service.present(ws(), "s1", List.of("e.md"), "本次报告与图表");
        assertEquals("本次报告与图表", saved.get(0).getExplanation());

        String tooLong = "x".repeat(513);
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.present(ws(), "s1", List.of("e.md"), tooLong));
        assertTrue(e.getMessage().contains("512"));
    }
}
