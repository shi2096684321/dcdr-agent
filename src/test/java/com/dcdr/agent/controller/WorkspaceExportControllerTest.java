package com.dcdr.agent.controller;

import com.dcdr.agent.auth.ownership.AuthContext;
import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import com.dcdr.agent.workspace.WorkspaceAccess;
import com.dcdr.agent.workspace.WorkspaceActivityService;
import com.dcdr.agent.workspace.WorkspaceArtifactService;
import com.dcdr.agent.workspace.WorkspaceExportService;
import com.dcdr.agent.workspace.WorkspaceFileService;
import com.dcdr.agent.workspace.WorkspaceAuditor;
import com.dcdr.agent.workspace.WorkspaceBrowserService;
import com.dcdr.agent.workspace.WorkspaceJournal;
import com.dcdr.agent.workspace.WorkspacePathResolver;
import com.dcdr.agent.workspace.WorkspaceProperties;
import com.dcdr.agent.workspace.WorkspaceService;
import com.dcdr.agent.workspace.WorkspaceTrashService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 导出端点的装配层(V4.0 批 5)。
 *
 * <p>服务层已经覆盖了穿越/超限/zip 内路径({@code WorkspaceExportServiceTest}), 这里只锁
 * <b>响应本身</b>: 下载是不是 {@code attachment}、Content-Length 对不对、正文是不是原字节、
 * 打包出来的是不是能解开的 zip —— 这些错了, 服务层再正确用户也拿不到文件。
 */
class WorkspaceExportControllerTest {

    @TempDir
    Path root;

    @TempDir
    Path dataDir;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = new WorkspacePathResolver(new WorkspaceProperties());

    private WorkspaceController controller() {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setName("演示空间");
        ws.setRootPath(root.toAbsolutePath().toString());
        ws.setAccessLevel(WorkspaceAccess.WRITE);

        WorkspaceService workspaceService = mock(WorkspaceService.class);
        when(workspaceService.requireOwned(anyString(), any(), anyBoolean())).thenReturn(ws);
        OwnershipGuard guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext("u1", false, true)));

        WorkspaceFileService fileService = new WorkspaceFileService(properties, resolver,
                mock(WorkspaceTrashService.class), mock(WorkspaceJournal.class), mock(WorkspaceAuditor.class));
        WorkspaceBrowserService browser = new WorkspaceBrowserService(resolver, properties, fileService);

        properties.setTrashLocation("app-data");
        properties.setDataDir(dataDir.toAbsolutePath().toString());
        WorkspaceJournal journal = new WorkspaceJournal(properties);
        WorkspaceArtifactService artifacts = new WorkspaceArtifactService(journal,
                mock(SessionRepository.class), mock(com.dcdr.agent.workspace.WorkspaceChangeService.class),
                mock(com.dcdr.agent.workspace.ArtifactRegistryService.class), properties, resolver);
        WorkspaceExportService export = new WorkspaceExportService(resolver, properties, artifacts);
        WorkspaceActivityService activity = new WorkspaceActivityService(journal, mock(SessionRepository.class));

        return new WorkspaceController(workspaceService, guard, browser, artifacts, export, activity,
                mock(com.dcdr.agent.workspace.WorkspaceRevealService.class));
    }

    private static byte[] join(Flux<DataBuffer> body) {
        DataBuffer joined = DataBufferUtils.join(body).block();
        assertNotNull(joined);
        try {
            byte[] bytes = new byte[joined.readableByteCount()];
            joined.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(joined);
        }
    }

    @Test
    @DisplayName("单文件下载: attachment + 准确长度 + 原字节(文件名含空格也编码)")
    void downloadStreamsExactBytes() throws Exception {
        byte[] content = "第一行\nsecond\n".getBytes(StandardCharsets.UTF_8);
        Files.write(root.resolve("a b.txt"), content);

        ResponseEntity<Flux<DataBuffer>> res = controller().download("ws_1", "a b.txt").block();

        assertNotNull(res);
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, res.getHeaders().getContentType());
        assertEquals(String.valueOf(content.length), res.getHeaders().getFirst(HttpHeaders.CONTENT_LENGTH));
        String disposition = res.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
        assertNotNull(disposition);
        assertTrue(disposition.startsWith("attachment;"));
        assertTrue(disposition.contains("filename*=UTF-8''"), "中文/空格文件名只有 RFC 5987 才不丢");
        assertArrayEquals(content, join(res.getBody()));
    }

    @Test
    @DisplayName("路径穿越: 抛业务异常(code=400), 不会变成读任意文件")
    void downloadRejectsTraversal() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> controller().download("ws_1", "../etc/passwd").block());
        assertTrue(e.getCode() >= 400);
    }

    @Test
    @DisplayName("打包下载: application/zip, 解压后条目名是相对路径")
    void exportReturnsZip() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("src/a.txt"), "hello");

        ResponseEntity<Flux<DataBuffer>> res = controller()
                .exportArtifacts("ws_1", new WorkspaceController.ExportRequest(List.of("src/a.txt"), 30))
                .block();

        assertNotNull(res);
        assertEquals("application/zip", res.getHeaders().getContentType().toString());
        assertTrue(res.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION).startsWith("attachment;"));

        byte[] zip = join(res.getBody());
        assertEquals(Long.parseLong(res.getHeaders().getFirst(HttpHeaders.CONTENT_LENGTH)), zip.length);

        try (ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry entry = zin.getNextEntry();
            assertNotNull(entry);
            assertEquals("src/a.txt", entry.getName());
            assertEquals("hello", new String(zin.readAllBytes(), StandardCharsets.UTF_8));
        }
    }
}
