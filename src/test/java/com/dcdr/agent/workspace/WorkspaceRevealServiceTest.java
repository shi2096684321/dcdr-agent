package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * 「在文件夹中打开」的边界: 三道闸 + 只把 {@code 目录} 交给文件管理器。
 * <p>
 * 真正的进程启动被 spy 掉 —— 测试进程里不能真弹出一个资源管理器。
 */
class WorkspaceRevealServiceTest {

    @TempDir
    Path tempDir;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = mock(WorkspacePathResolver.class);

    private WorkspaceRevealService service;
    private WorkspaceEntity workspace;

    @BeforeEach
    void setUp() {
        properties.setLocalMode(true);
        properties.setRevealEnabled(true);
        service = spy(new WorkspaceRevealService(properties, resolver));

        workspace = new WorkspaceEntity();
        workspace.setId("ws_1");
        workspace.setRootPath(tempDir.toString());
    }

    @Test
    @DisplayName("服务器/容器部署: 没有本机文件管理器, 明确拒绝")
    void rejectsWhenNotLocalMode() {
        properties.setLocalMode(false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.revealFolder(workspace, "a.md"));
        assertEquals(503, e.getCode());
    }

    @Test
    @DisplayName("能力开关关闭: 403, 且不启动任何进程")
    void rejectsWhenRevealDisabled() throws Exception {
        properties.setRevealEnabled(false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.revealFolder(workspace, "a.md"));
        assertEquals(403, e.getCode());
        verify(service, never()).launch(any());
    }

    @Test
    @DisplayName("空路径: 400, 不去猜要打开哪个目录")
    void rejectsBlankPath() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.revealFolder(workspace, "  "));
        assertEquals(400, e.getCode());
    }

    @Test
    @DisplayName("产物已删除且所在目录也没了: 404, 不拿工作区根目录糊弄用户")
    void rejectsWhenParentMissing() throws Exception {
        when(resolver.resolve(any(), eq("gone/a.md"), any()))
                .thenReturn(tempDir.resolve("gone").resolve("a.md"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.revealFolder(workspace, "gone/a.md"));
        assertEquals(404, e.getCode());
        verify(service, never()).launch(any());
    }

    @Test
    @DisplayName("历史产物: 文件已被删、所在目录还在 —— 照样打开该目录")
    void opensFolderOfDeletedArtifact() throws Exception {
        // 老记录里的产物早就删了, 但用户仍想知道它当初放在哪
        Path sub = Files.createDirectories(tempDir.resolve("out"));
        when(resolver.resolve(any(), eq("out/gone.md"), any())).thenReturn(sub.resolve("gone.md"));
        doNothing().when(service).launch(any());

        String dir = service.revealFolder(workspace, "out/gone.md");

        assertEquals(sub.toString(), dir);
        verify(service).launch(sub);
    }

    @Test
    @DisplayName("真实解析器: 已删除的文件仍能定位到所在目录(历史产物的场景)")
    void resolvesDeletedArtifactWithRealResolver() throws Exception {
        Path sub = Files.createDirectories(tempDir.resolve("out"));
        WorkspaceRevealService real = spy(
                new WorkspaceRevealService(properties, new WorkspacePathResolver(new WorkspaceProperties())));
        doNothing().when(real).launch(any());

        // gone.md 不存在, 但 out 目录还在 —— 解析器会走到最近的已存在祖先再拼回尾部
        String dir = real.revealFolder(workspace, "out/gone.md");

        assertEquals(sub.toString(), dir);
        verify(real).launch(sub);
    }

    @Test
    @DisplayName("正常打开: 交给文件管理器的是目录, 不是文件本身")
    void opensParentDirectory() throws Exception {
        Path sub = Files.createDirectories(tempDir.resolve("out"));
        Path file = Files.writeString(sub.resolve("a.md"), "hi", StandardCharsets.UTF_8);
        when(resolver.resolve(any(), eq("out/a.md"), any())).thenReturn(file);
        doNothing().when(service).launch(any());

        String dir = service.revealFolder(workspace, "out/a.md");

        assertEquals(sub.toString(), dir);
        // 只传目录: 产物可能是 .exe/.bat, 打开文件等于代用户执行程序
        verify(service).launch(sub);
    }
}
