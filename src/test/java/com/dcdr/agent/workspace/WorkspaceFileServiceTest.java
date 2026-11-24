package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * 文件读写的核心行为测试 —— 覆盖最容易做错的三件事: 编码保持、换行保持、外部改动保护。
 * <p>
 * 这三个一旦做错, 用户看到的不是"功能有点问题", 而是"我的文件被搞坏了"。
 */
class WorkspaceFileServiceTest {

    @TempDir
    Path tempDir;

    private final AuditService auditService = mock(AuditService.class);
    private WorkspaceFileService files;
    private WorkspaceJournal journal;
    private WorkspaceEntity workspace;
    private Path root;
    private static final String SESSION = "sess_test";

    @BeforeEach
    void setUp() throws IOException {
        WorkspaceProperties props = new WorkspaceProperties();
        props.setDataDir(tempDir.resolve("data").toString());
        WorkspacePathResolver resolver = new WorkspacePathResolver(props);
        WorkspaceTrashService trash = new WorkspaceTrashService(props);
        journal = new WorkspaceJournal(props);
        files = new WorkspaceFileService(props, resolver, trash, journal,
                new WorkspaceAuditor(auditService));

        root = tempDir.resolve("ws");
        Files.createDirectories(root);

        workspace = new WorkspaceEntity();
        workspace.setId("ws_test");
        workspace.setRootPath(root.toRealPath().toString());
        workspace.setAccessLevel(WorkspaceAccess.FULL);
    }

    @Test
    void 新建文件后可读回() {
        files.write(workspace, SESSION, "a.txt", "line1\nline2\n", false);

        String out = files.read(workspace, "a.txt", null, null);
        assertTrue(out.contains("line1"));
        assertTrue(out.contains("line2"));
        assertTrue(out.contains("[workspace_read]"));
    }

    @Test
    void 已存在文件必须显式overwrite() {
        files.write(workspace, SESSION, "a.txt", "v1", false);
        BusinessException e = assertThrows(BusinessException.class,
                () -> files.write(workspace, SESSION, "a.txt", "v2", false));
        assertTrue(e.getMessage().contains("overwrite"));
    }

    @Test
    void edit精确替换单处() {
        files.write(workspace, SESSION, "a.txt", "int a = 1;\nint b = 2;\n", false);

        files.edit(workspace, SESSION, "a.txt", "int b = 2;", "int b = 3;", false);

        assertTrue(files.read(workspace, "a.txt", null, null).contains("int b = 3;"));
    }

    @Test
    void edit多处匹配时拒绝而不是任选一处() throws IOException {
        files.write(workspace, SESSION, "a.txt", "foo\nfoo\n", false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.edit(workspace, SESSION, "a.txt", "foo", "bar", false));
        assertTrue(e.getMessage().contains("出现 2 次"));
        // 文件必须原封不动
        assertEquals("foo\nfoo\n", Files.readString(root.resolve("a.txt")));
    }

    @Test
    void edit找不到原文时明确报错() {
        files.write(workspace, SESSION, "a.txt", "hello", false);
        BusinessException e = assertThrows(BusinessException.class,
                () -> files.edit(workspace, SESSION, "a.txt", "not-exist", "x", false));
        assertTrue(e.getMessage().contains("未找到"));
    }

    @Test
    void edit保持CRLF换行() throws IOException {
        Path file = root.resolve("crlf.txt");
        Files.writeString(file, "a\r\nb\r\n");
        files.read(workspace, "crlf.txt", null, null);

        files.edit(workspace, SESSION, "crlf.txt", "b", "c", false);

        String raw = Files.readString(file);
        assertTrue(raw.contains("\r\n"), "必须保留 CRLF");
        assertFalse(raw.matches("(?s).*[^\r]\\n.*"), "不能出现裸 LF");
        assertTrue(raw.contains("c"));
    }

    @Test
    void edit保持GBK编码() throws IOException {
        Charset gbk = Charset.forName("GBK");
        Path file = root.resolve("gbk.txt");
        Files.write(file, "第一行\n第二行\n".getBytes(gbk));
        files.read(workspace, "gbk.txt", null, null);

        files.edit(workspace, SESSION, "gbk.txt", "第二行", "第二行(改)", false);

        byte[] raw = Files.readAllBytes(file);
        String decoded = new String(raw, gbk);
        assertTrue(decoded.contains("第二行(改)"), "GBK 文件写回后必须仍是 GBK, 不能变乱码");
    }

    @Test
    void 外部修改后写入被拒绝() throws IOException {
        files.write(workspace, SESSION, "a.txt", "original", false);
        files.read(workspace, "a.txt", null, null); // 登记读取状态

        // 模拟用户在 IDE 里改了它
        Path file = root.resolve("a.txt");
        Files.writeString(file, "user edited");
        Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() + 5000));

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.write(workspace, SESSION, "a.txt", "model version", true));
        assertTrue(e.getMessage().contains("外部修改"));
    }

    @Test
    void 删除后文件消失但内容在回收区() throws IOException {
        files.write(workspace, SESSION, "a.txt", "keep me", false);

        files.delete(workspace, SESSION, "a.txt", false);

        assertFalse(Files.exists(root.resolve("a.txt")));
        // 回收区里能找到这份内容
        Path blobDir = tempDir.resolve("data").resolve("workspace-trash").resolve("ws_test").resolve("blobs");
        assertTrue(Files.exists(blobDir));
        assertTrue(Files.walk(blobDir).anyMatch(p -> p.toFile().isFile()));
    }

    @Test
    void 删除目录必须显式recursive() throws IOException {
        Files.createDirectories(root.resolve("dir"));
        Files.writeString(root.resolve("dir/a.txt"), "x");

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.delete(workspace, SESSION, "dir", false));
        assertTrue(e.getMessage().contains("recursive"));
    }

    @Test
    void 递归删除目录会逐个进回收区() throws IOException {
        Files.createDirectories(root.resolve("dir/sub"));
        Files.writeString(root.resolve("dir/a.txt"), "a");
        Files.writeString(root.resolve("dir/sub/b.txt"), "b");

        String out = files.delete(workspace, SESSION, "dir", true);

        assertTrue(out.contains("2 个文件"));
        assertFalse(Files.exists(root.resolve("dir")));
    }

    @Test
    void 超限写入被拒绝() {
        WorkspaceProperties props = new WorkspaceProperties();
        props.setMaxWriteBytes(10);
        WorkspacePathResolver resolver = new WorkspacePathResolver(props);
        WorkspaceFileService small = new WorkspaceFileService(props, resolver,
                new WorkspaceTrashService(props), new WorkspaceJournal(props),
                new WorkspaceAuditor(mock(AuditService.class)));

        assertThrows(BusinessException.class,
                () -> small.write(workspace, SESSION, "big.txt", "x".repeat(100), false));
    }

    @Test
    void 二进制文件不按文本读() throws IOException {
        Files.write(root.resolve("bin.dat"), new byte[]{1, 2, 0, 4, 5});

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.read(workspace, "bin.dat", null, null));
        assertTrue(e.getMessage().contains("二进制"));
    }

    @Test
    void 分页读取提示剩余行数() {
        files.write(workspace, SESSION, "many.txt", "1\n2\n3\n4\n5\n6\n7\n8\n9\n10\n", false);

        String out = files.read(workspace, "many.txt", 1, 3);
        assertTrue(out.contains("第 1-3 行"));
        assertTrue(out.contains("还有"));
        assertTrue(out.contains("offset=4"));
    }

    @Test
    void offset超出总行数时明确报错而不是返回空() {
        files.write(workspace, SESSION, "three.txt", "1\n2\n3\n", false);

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.read(workspace, "three.txt", 99, 10));
        assertTrue(e.getMessage().contains("超过文件总行数"));
    }

    @Test
    void GBK文件写入无法表示的字符时报错而不是静默写成问号() throws IOException {
        Path gbk = root.resolve("cn.txt");
        Files.write(gbk, "中文".getBytes(Charset.forName("GBK")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> files.write(workspace, SESSION, "cn.txt", "中文😀", true));
        assertTrue(e.getMessage().contains("GBK"));
        // 关键: 报错发生在动文件之前, 原内容必须完好
        assertEquals("中文", new String(Files.readAllBytes(gbk), Charset.forName("GBK")));
    }

    @Test
    void 递归删除会为空目录留下可恢复记录() throws IOException {
        Path tree = root.resolve("tree");
        Files.createDirectories(tree.resolve("logs/empty"));
        Files.writeString(tree.resolve("a.txt"), "x");

        files.delete(workspace, SESSION, "tree", true);

        java.util.List<WorkspaceJournal.Entry> entries = journal.read(workspace, SESSION);
        // 没有文件可依托的目录必须单独留痕, 否则撤回只还原文件, 目录结构永久缺失
        assertTrue(entries.stream().anyMatch(e ->
                "DELETE_DIR".equals(e.type()) && "tree/logs/empty".equals(e.path())));
        // 有文件的目录不重复记录: 文件的父链会自动重建它
        assertFalse(entries.stream().anyMatch(e ->
                "DELETE_DIR".equals(e.type()) && "tree".equals(e.path())));
        assertFalse(Files.exists(tree));
    }

    @Test
    void 删除符号链接时不碰目标文件并留下可恢复记录() throws IOException {
        Path real = root.resolve("real.txt");
        Files.writeString(real, "keep");
        Path link = root.resolve("link.txt");
        try {
            Files.createSymbolicLink(link, real);
        } catch (UnsupportedOperationException | IOException e) {
            return; // Windows 上创链接需开发者模式/管理员权限, 无权限时跳过
        }

        files.delete(workspace, SESSION, "link.txt", false);

        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(real), "删链接不能动它指向的文件");
        assertTrue(journal.read(workspace, SESSION).stream()
                .anyMatch(e -> "DELETE_LINK".equals(e.type())
                        && real.toString().equals(e.linkTarget())));
    }

    @Test
    void 目录含符号链接时也能整体删除() throws IOException {
        Path dir = root.resolve("proj");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("a.txt"), "x");
        try {
            Files.createSymbolicLink(dir.resolve("ln"), root.resolve("a.txt"));
        } catch (UnsupportedOperationException | IOException e) {
            return;
        }

        // 回归: 以前 stash 只收普通文件, 遇到链接会让整个目录删除抛错
        files.delete(workspace, SESSION, "proj", true);

        assertFalse(Files.exists(dir));
    }

    @Test
    void 写入成功会留审计记录() {
        files.write(workspace, SESSION, "audited.txt", "x\n", false);

        org.mockito.Mockito.verify(auditService).record(
                org.mockito.ArgumentMatchers.eq("workspace.write"),
                org.mockito.ArgumentMatchers.eq("workspace"),
                org.mockito.ArgumentMatchers.eq("ws_test"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any());
    }

    // ===== 搜索上下文(2026-11) =====

    @Test
    void 搜索命中带上下文行且重叠区间只输出一次() throws IOException {
        // 命中第 3、4 行, 各带 3 行上下文 → 区间 [1,6] 与 [2,7] 必然重叠
        Files.writeString(root.resolve("s.txt"), "l1\nl2\nl3 hit\nl4 hit\nl5\nl6\nl7\n");

        String out = files.search(workspace, "hit", null, null);

        assertTrue(out.contains("2 处命中"), "应报命中数与文件分组: " + out);
        assertTrue(out.contains("> "), "命中行要有标记");
        assertTrue(out.contains("| l3 hit"), "命中行要带行号: " + out);
        // 合并的关键判据: 重叠区间不能把同一段代码输出两遍
        assertEquals(1, occurrences(out, "| l1"), "重叠区间必须合并: " + out);
        assertEquals(1, occurrences(out, "| l7"), "上下文应延伸到命中行之后: " + out);
    }

    @Test
    void 搜索上下文设为0时只回命中行() throws IOException {
        Files.writeString(root.resolve("s.txt"), "l1\nl2 hit\nl3\n");

        String out = files.search(workspace, "hit", null, null, 0);

        assertTrue(out.contains("| l2 hit"));
        assertFalse(out.contains("| l1"), "ctx=0 不该带上下文行: " + out);
        assertTrue(out.contains("contextLines"), "应提示可以用 contextLines 打开上下文: " + out);
    }

    @Test
    void 搜索上下文行数超过上限时按上限执行() throws IOException {
        WorkspaceProperties props = new WorkspaceProperties();
        props.setDataDir(tempDir.resolve("data2").toString());
        props.setSearchMaxContextLines(2);
        WorkspaceFileService limited = new WorkspaceFileService(props,
                new WorkspacePathResolver(props), new WorkspaceTrashService(props),
                new WorkspaceJournal(props), new WorkspaceAuditor(mock(AuditService.class)));
        Files.writeString(root.resolve("s.txt"), "l1\nl2\nl3\nl4 hit\nl5\nl6\nl7\nl8\n");

        String out = limited.search(workspace, "hit", null, null, 99);

        assertTrue(out.contains("| l2"), "上限 2 行时仍应带前 2 行: " + out);
        assertFalse(out.contains("| l1"), "超过上限的部分不该出现: " + out);
    }

    // ===== 批量读(2026-11) =====

    @Test
    void 批量读多个文件带序号() throws IOException {
        Files.writeString(root.resolve("a.txt"), "a1\n");
        Files.writeString(root.resolve("b.txt"), "b1\n");

        String out = files.readMany(workspace, java.util.List.of("a.txt", "b.txt"), null, null);

        assertTrue(out.contains("批量读取 2 个文件"), "应报总数: " + out);
        assertTrue(out.contains("[1/2] a.txt"), "每个文件要有序号: " + out);
        assertTrue(out.contains("[2/2] b.txt"), "每个文件要有序号: " + out);
        assertTrue(out.contains("a1") && out.contains("b1"));
    }

    @Test
    void 批量读中单个文件失败不影响其它文件() throws IOException {
        Files.writeString(root.resolve("a.txt"), "a1\n");

        String out = files.readMany(workspace, java.util.List.of("a.txt", "missing.txt"), null, null);

        assertTrue(out.contains("[1/2] a.txt"));
        assertTrue(out.contains("读取失败"), "失败要就地标注: " + out);
        assertFalse(out.contains("未读完"), "读失败不是「未读完」, 不该混进继续清单: " + out);
    }

    @Test
    void 批量读预算不足时列出未读完的文件() throws IOException {
        // 单文件约 37 万字符, 两个远超 20000 的预算
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 10000; i++) {
            big.append("line").append(i).append(" 0123456789012345678901234567890123\n");
        }
        Files.writeString(root.resolve("big1.txt"), big);
        Files.writeString(root.resolve("big2.txt"), big);

        String out = files.readMany(workspace, java.util.List.of("big1.txt", "big2.txt"), null, null);

        assertTrue(out.contains("未读完"), "预算不足必须明确说明, 不能静默截断: " + out);
        assertTrue(out.contains("行起"), "要给出从第几行继续: " + out);
    }

    @Test
    void 批量读超过文件数上限时被拒绝() {
        java.util.List<String> many = new java.util.ArrayList<>();
        for (int i = 0; i < 11; i++) {
            many.add("f" + i + ".txt");
        }
        BusinessException e = assertThrows(BusinessException.class,
                () -> files.readMany(workspace, many, null, null));
        assertTrue(e.getMessage().contains("10"), "应给出上限值: " + e.getMessage());
    }

    private static int occurrences(String text, String needle) {
        int count = 0, from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    @Test
    void 递归删除不越过子项的deny规则() throws IOException {
        Path project = root.resolve("project");
        Files.createDirectories(project.resolve(".git/objects"));
        Files.writeString(project.resolve(".git/config"), "[core]");
        Files.writeString(project.resolve("a.txt"), "keep me");

        // 只在父目录上判 deny 是漏的: project 本身合法, 但里面有禁止删除的 .git
        BusinessException e = assertThrows(BusinessException.class,
                () -> files.delete(workspace, SESSION, "project", true));
        assertTrue(e.getMessage().contains(".git"));
        // 整体拒绝, 一个文件都不该被搬走
        assertTrue(Files.exists(project.resolve("a.txt")));
        assertTrue(Files.exists(project.resolve(".git/config")));
    }
}
