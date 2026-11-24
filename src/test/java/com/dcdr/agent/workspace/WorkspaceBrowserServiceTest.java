package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 空间主页的只读浏览(V4.0 批 3)。
 *
 * <p>锁三件事:
 * <ul>
 *   <li>只列一层 —— 递归全量遍历在真实仓库里是几万次 syscall;</li>
 *   <li>忽略目录与 deny 规则走同一套判定(与工具侧一致, 界面不能绕开);</li>
 *   <li>二进制与过大文件如实标注, 不返回半截乱码。</li>
 * </ul>
 */
class WorkspaceBrowserServiceTest {

    @TempDir
    Path root;

    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final WorkspacePathResolver resolver = new WorkspacePathResolver(new WorkspaceProperties());

    private WorkspaceBrowserService service() {
        WorkspaceFileService fileService = new WorkspaceFileService(properties, resolver,
                mock(WorkspaceTrashService.class), mock(WorkspaceJournal.class), mock(WorkspaceAuditor.class));
        return new WorkspaceBrowserService(resolver, properties, fileService);
    }

    private WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        w.setRootPath(root.toAbsolutePath().toString());
        w.setAccessLevel(WorkspaceAccess.WRITE);
        return w;
    }

    @Test
    @DisplayName("列目录: 目录在前, 只给一层, 忽略目录不出现")
    void listsOneLevelOnly() throws Exception {
        Files.createDirectories(root.resolve("src"));
        Files.writeString(root.resolve("README.md"), "hello");
        Files.createDirectories(root.resolve("node_modules"));
        Files.writeString(root.resolve("node_modules/ignored.js"), "x");
        Files.createDirectories(root.resolve("src/deep"));
        Files.writeString(root.resolve("src/deep/x.java"), "class X {}");

        WorkspaceBrowserService.Tree tree = service().list(workspace(), "");

        List<String> names = tree.entries().stream().map(WorkspaceBrowserService.Node::name).toList();
        assertEquals(List.of("src", "README.md"), names, "目录在前、只一层、node_modules 按默认忽略规则跳过");
        assertTrue(tree.entries().get(0).dir());
        assertEquals("src", tree.entries().get(0).path());
        assertFalse(tree.truncated());
    }

    @Test
    @DisplayName("展开子目录: 相对路径带上前缀, 便于前端继续请求")
    void listsSubDirectory() throws Exception {
        Files.createDirectories(root.resolve("src/deep"));
        Files.writeString(root.resolve("src/deep/x.java"), "class X {}");

        WorkspaceBrowserService.Tree tree = service().list(workspace(), "src/deep");

        assertEquals(1, tree.entries().size());
        assertEquals("src/deep/x.java", tree.entries().get(0).path());
    }

    @Test
    @DisplayName("文本文件预览: 返回正文, 二进制只标注不返回内容")
    void readsTextAndFlagsBinary() throws Exception {
        Files.writeString(root.resolve("a.txt"), "hello world");
        Files.write(root.resolve("b.bin"), new byte[]{1, 2, 0, 4, 5});

        WorkspaceBrowserService.FileView text = service().read(workspace(), "a.txt");
        assertEquals("hello world", text.text());
        assertFalse(text.binary());

        WorkspaceBrowserService.FileView bin = service().read(workspace(), "b.bin");
        assertTrue(bin.binary());
        assertNull(bin.text(), "二进制不返回内容 —— 返回替换字符只会让人以为文件坏了");
    }

    @Test
    @DisplayName("过大文件拒绝预览: 413 而不是把 2MB 塞进前端")
    void rejectsOversizedFile() throws Exception {
        properties.setMaxFileSize(10);
        Files.writeString(root.resolve("big.txt"), "x".repeat(100));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().read(workspace(), "big.txt"));
        assertEquals(413, e.getCode());
    }

    @Test
    @DisplayName("路径穿越: 与工具侧同一套解析, 越界直接拒")
    void rejectsTraversal() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> service().read(workspace(), "../secret.txt"));
        assertTrue(e.getCode() >= 400, "越界必须是拒绝, 不能静默解析到根之外");
    }

    @Test
    @DisplayName("敏感文件: deny 规则对只读浏览同样生效")
    void appliesDenyRules() throws Exception {
        Files.createDirectories(root.resolve(".ssh"));
        Files.writeString(root.resolve(".ssh/id_rsa"), "PRIVATE");

        BusinessException e = assertThrows(BusinessException.class,
                () -> service().read(workspace(), ".ssh/id_rsa"));
        assertTrue(e.getMessage().contains("禁") || e.getCode() == 403,
                "界面不能成为绕过 deny 规则的入口");
    }
}
