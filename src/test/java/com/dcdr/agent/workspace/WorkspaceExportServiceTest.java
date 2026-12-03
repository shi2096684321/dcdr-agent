package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 产物导出(V4.0 批 5)。
 *
 * <p>锁四件事:
 * <ul>
 *   <li><b>下载与预览同源</b>: 同一条路径解析、同一份字节; 二进制只是预览拒绝, 下载必须放行;</li>
 *   <li><b>路径穿越一律拒</b>: {@code ../}、绝对路径与预览走同一个 READ 意图;</li>
 *   <li><b>超限给出明确文案</b>: 单文件 / 单次打包 / 条目数三道;</li>
 *   <li><b>zip 内路径是相对空间根的路径</b>, 不含 {@code ..}、不含绝对路径、同名去重。</li>
 * </ul>
 */
class WorkspaceExportServiceTest {

    @TempDir
    Path root;

    @TempDir
    Path dataDir;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = new WorkspacePathResolver(new WorkspaceProperties());
    private final SessionRepository sessions = mock(SessionRepository.class);

    private WorkspaceJournal journal() {
        properties.setTrashLocation("app-data");
        properties.setDataDir(dataDir.toAbsolutePath().toString());
        return new WorkspaceJournal(properties);
    }

    private WorkspaceExportService service() {
        WorkspaceJournal journal = journal();
        WorkspaceArtifactService artifacts = new WorkspaceArtifactService(journal, sessions,
                mock(WorkspaceChangeService.class), mock(ArtifactRegistryService.class),
                properties, resolver);
        return new WorkspaceExportService(resolver, properties, artifacts);
    }

    private WorkspaceBrowserService browser() {
        WorkspaceFileService fileService = new WorkspaceFileService(properties, resolver,
                mock(WorkspaceTrashService.class), mock(WorkspaceJournal.class), mock(WorkspaceAuditor.class));
        return new WorkspaceBrowserService(resolver, properties, fileService);
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setName("演示空间");
        w.setRootPath(root.toAbsolutePath().toString());
        w.setAccessLevel(WorkspaceAccess.WRITE);
        return w;
    }

    // ===== 单文件 =====

    @Test
    @DisplayName("下载与预览同源: 同一条路径、同一份字节")
    void downloadMatchesPreviewBytes() throws Exception {
        String content = "第一行\nsecond line\n";
        Files.writeString(root.resolve("a.txt"), content);

        WorkspaceBrowserService.FileView preview = browser().read(workspace(), "a.txt");
        WorkspaceExportService.Download download = service().forDownload(workspace(), "a.txt");

        assertEquals(content, preview.text());
        assertArrayEquals(content.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(download.file()),
                "下载路径一旦另走一套读取, 两边就可能出现不一致的字节");
        assertEquals("a.txt", download.name());
        assertEquals(content.getBytes(StandardCharsets.UTF_8).length, download.size());
    }

    @Test
    @DisplayName("二进制: 预览拒绝, 下载放行 —— 用户要的就是原文件")
    void downloadAllowsBinaryThatPreviewRejects() throws Exception {
        byte[] bytes = new byte[]{1, 2, 0, 4, 5};
        Files.write(root.resolve("b.bin"), bytes);

        assertTrue(browser().read(workspace(), "b.bin").binary());
        WorkspaceExportService.Download download = service().forDownload(workspace(), "b.bin");
        assertArrayEquals(bytes, Files.readAllBytes(download.file()));
    }

    @Test
    @DisplayName("路径穿越: ../ 与绝对路径都拒(与预览同一套 READ 意图)")
    void rejectsTraversal() {
        assertThrows(BusinessException.class, () -> service().forDownload(workspace(), "../etc/passwd"));
        assertThrows(BusinessException.class, () -> service().forDownload(workspace(), "C:\\Windows\\win.ini"));
        assertThrows(BusinessException.class, () -> service().forDownload(workspace(), "/etc/passwd"));
        assertThrows(BusinessException.class, () -> service().forDownload(workspace(), " "));
    }

    @Test
    @DisplayName("单文件超限: 400 且文案里有上限与体积")
    void rejectsOversizedSingleFile() throws Exception {
        properties.setMaxDownloadFileSize(10);
        Files.writeString(root.resolve("big.txt"), "x".repeat(100));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().forDownload(workspace(), "big.txt"));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("上限"), "超限必须说清上限, 否则用户不知道该删到多小");
    }

    @Test
    @DisplayName("目录不打包成单文件: 那是不可预期的递归遍历")
    void rejectsDirectoryDownload() throws Exception {
        Files.createDirectories(root.resolve("src"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().forDownload(workspace(), "src"));
        assertEquals(400, e.getCode());
    }

    // ===== 打包 =====

    @Test
    @DisplayName("zip 内路径 = 相对空间根的路径, 内容逐字节一致")
    void packsWithRelativeEntryNames() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/a.txt"), "hello");
        Files.write(root.resolve("b.bin"), new byte[]{9, 8, 7});

        WorkspaceExportService.Archive archive = service().pack(workspace(), List.of("src/a.txt", "b.bin"), 30);
        try {
            Map<String, byte[]> entries = readZip(archive.file());
            assertEquals(List.of("src/a.txt", "b.bin"), new ArrayList<>(entries.keySet()));
            assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), entries.get("src/a.txt"));
            assertArrayEquals(new byte[]{9, 8, 7}, entries.get("b.bin"));
            assertEquals(2, archive.entries());
            for (String name : entries.keySet()) {
                assertFalse(name.startsWith("/"), "zip 里不能有绝对路径: " + name);
                assertFalse(name.contains(".."), "zip 里不能有 ..: " + name);
            }
            assertTrue(archive.name().endsWith(".zip"));
        } finally {
            WorkspaceExportService.deleteQuietly(archive.file());
        }
    }

    @Test
    @DisplayName("同名去重: a.txt 与 ./a.txt 只写一条(否则解压后只剩一个)")
    void dedupesSameEntryName() throws Exception {
        Files.writeString(root.resolve("a.txt"), "x");
        WorkspaceExportService.Archive archive = service().pack(workspace(), List.of("a.txt", "./a.txt"), 30);
        try {
            assertEquals(1, archive.entries());
            assertEquals(List.of("a.txt"), new ArrayList<>(readZip(archive.file()).keySet()));
        } finally {
            WorkspaceExportService.deleteQuietly(archive.file());
        }
    }

    @Test
    @DisplayName("条目数超限: 400")
    void rejectsTooManyEntries() throws Exception {
        properties.setMaxExportEntries(2);
        for (int i = 0; i < 3; i++) {
            Files.writeString(root.resolve("f" + i + ".txt"), "x");
        }
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().pack(workspace(), List.of("f0.txt", "f1.txt", "f2.txt"), 30));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("最多"));
    }

    @Test
    @DisplayName("总体积超限: 400(事前统计就拦住, 不必先写一半)")
    void rejectsTooLargeTotal() throws Exception {
        properties.setMaxExportBytes(10);
        Files.writeString(root.resolve("a.txt"), "12345678");
        Files.writeString(root.resolve("b.txt"), "12345678");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().pack(workspace(), List.of("a.txt", "b.txt"), 30));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("上限"));
    }

    @Test
    @DisplayName("paths 为空: 按产物口径导全部(added && 未撤回), 不在导出里重算判据")
    void packsAllArtifactsWhenPathsEmpty() throws Exception {
        Files.writeString(root.resolve("out.txt"), "artifact");
        WorkspaceEntity ws = workspace();
        SessionEntity s = new SessionEntity();
        s.setId("s1");
        s.setTitle("做点东西");
        when(sessions.findAllById(any())).thenReturn(List.of(s));

        WorkspaceJournal journal = journal();
        String op = journal.begin(ws, "s1", "WRITE", "out.txt", false, null, "after", 8);
        journal.commit(ws, "s1", op, "done");

        WorkspaceExportService svc = new WorkspaceExportService(resolver, properties,
                new WorkspaceArtifactService(journal, sessions, mock(WorkspaceChangeService.class),
                        mock(ArtifactRegistryService.class), properties, resolver));
        WorkspaceExportService.Archive archive = svc.pack(ws, List.of(), 30);
        try {
            assertEquals(List.of("out.txt"), new ArrayList<>(readZip(archive.file()).keySet()));
        } finally {
            WorkspaceExportService.deleteQuietly(archive.file());
        }
    }

    @Test
    @DisplayName("没有可导出的内容: 400 而不是一个空 zip")
    void rejectsEmptySelection() {
        when(sessions.findAllById(any())).thenReturn(List.of());
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().pack(workspace(), List.of(), 30));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("选中的文件已不存在: 明确拒绝, 不静默漏掉")
    void failsOnMissingFile() throws Exception {
        Files.writeString(root.resolve("a.txt"), "x");
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().pack(workspace(), List.of("a.txt", "gone.txt"), 30));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("gone.txt"));
    }

    @Test
    @DisplayName("zip 条目名: .. / 绝对路径 / 空段一律拒")
    void rejectsIllegalEntryNames() {
        assertThrows(BusinessException.class, () -> WorkspaceExportService.zipEntryName("../a.txt"));
        assertThrows(BusinessException.class, () -> WorkspaceExportService.zipEntryName("a/../b.txt"));
        assertThrows(BusinessException.class, () -> WorkspaceExportService.zipEntryName("C:/a.txt"));
        assertThrows(BusinessException.class, () -> WorkspaceExportService.zipEntryName(""));
        assertEquals("a/b.txt", WorkspaceExportService.zipEntryName("/a/b.txt"));
    }

    // ===== 流 =====

    @Test
    @DisplayName("流式读出的字节与磁盘一致(含尾块不足 64KB 的情况)")
    void streamReturnsExactBytes() throws Exception {
        byte[] bytes = new byte[70_001];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (i % 251);
        Files.write(root.resolve("big.bin"), bytes);

        DataBuffer joined = DataBufferUtils.join(WorkspaceExportService.stream(root.resolve("big.bin"))).block();
        try {
            byte[] read = new byte[joined.readableByteCount()];
            joined.read(read);
            assertArrayEquals(bytes, read);
        } finally {
            DataBufferUtils.release(joined);
        }
    }

    // ===== Content-Disposition =====

    @Test
    @DisplayName("文件名含 Windows 非法字符与中文: 走 RFC 5987, 不破坏响应头")
    void encodesContentDisposition() {
        String header = WorkspaceExportService.contentDisposition("报告:v1/最终?.txt");

        assertTrue(header.startsWith("attachment;"));
        assertTrue(header.contains("filename*=UTF-8''"));
        // filename= 那份必须能放进引号里: 非法字符被替换, 不能出现裸引号
        String plain = header.substring(header.indexOf("filename=\"") + 10, header.indexOf("\";"));
        assertFalse(plain.matches(".*[<>:\"/\\\\|?*].*"), "头部兜底名里不能有 Windows 非法字符: " + plain);
        assertTrue(header.contains("%E6%8A%A5%E5%91%8A"), "中文按 UTF-8 百分号编码");
    }

    // ===== 工具 =====

    /** 按写入顺序读出 zip 条目名 → 字节 */
    private static Map<String, byte[]> readZip(Path zipFile) throws Exception {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zin = new ZipInputStream(Files.newInputStream(zipFile), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                zin.transferTo(bos);
                out.put(entry.getName(), bos.toByteArray());
                zin.closeEntry();
            }
        }
        return out;
    }
}
