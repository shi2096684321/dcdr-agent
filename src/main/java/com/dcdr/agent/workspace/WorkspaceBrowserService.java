package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 空间主页的只读浏览(V4.0 批 3)。
 *
 * <h2>为什么不复用 {@code workspace_list}</h2>
 * 那个工具的输出是**给模型看的文本**(一行一个相对路径 + 截断提示), 结构信息全在字符串里。
 * 界面要的是目录/文件、大小、修改时间这些字段, 解析文本等于把格式当成协议 —— 改一次提示文案
 * 界面就崩。所以这里给结构化的树, 判定口径(路径解析、deny 规则、忽略目录)复用同一套组件。
 *
 * <h2>为什么按需展开</h2>
 * 递归全量遍历在真实仓库里是几万次 syscall(还可能是网络盘)。用户真正看的只有当前这一层,
 * 展开一层查一层: 首屏快, 且不会因为某个巨大的目录把请求拖死。
 *
 * <h2>只读</h2>
 * 本服务<b>不做任何写操作</b>: 空间主页先只解决"能看见", 跨会话撤回会遇到"谁撤谁"的归属问题
 * (见 docs/03-设计与实现/03-工作区与本地文件操作设计 第 6.4 节), 不在这一批。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceBrowserService {

    /** 单层最多返回多少条目: 超过就截断并如实告知, 不静默少给 */
    private static final int MAX_ENTRIES = 500;

    /** 文件预览的字符上限(防止把 2MB 的一行 minified js 塞进前端) */
    private static final int MAX_PREVIEW_CHARS = 200_000;

    private final WorkspacePathResolver resolver;
    private final WorkspaceProperties properties;
    private final WorkspaceFileService fileService;

    /** 树节点: 只给"是什么", 不给内容 */
    public record Node(String name, String path, boolean dir, long size, long modifiedMs) {
    }

    /**
     * @param truncated 本层条目超过上限被截断
     */
    public record Tree(String path, List<Node> entries, boolean truncated) {
    }

    /** 文件预览: 二进制与超大都显式标注, 不返回半截乱码 */
    public record FileView(String path, long size, boolean binary, boolean truncated, String text) {
    }

    /**
     * 列一层目录。
     *
     * @param relPath 相对空间根的路径; 空串表示根
     */
    public Tree list(WorkspaceEntity workspace, String relPath) {
        String rel = relPath == null ? "" : relPath.trim();
        Path dir = resolver.resolve(workspace, rel.isEmpty() ? "." : rel, WorkspaceIntent.READ);
        if (!Files.isDirectory(dir)) {
            throw new BusinessException(400, "不是目录: " + rel);
        }
        Set<String> ignored = new HashSet<>(properties.getDefaultIgnore());
        List<Node> entries = new ArrayList<>();
        boolean truncated = false;
        try (var stream = Files.list(dir)) {
            // 必须拷成可变列表: Stream#toList 返回的是不可变实现, 直接 sort 会抛 UnsupportedOperation
            List<Path> children = new ArrayList<>(stream.toList());
            children.sort(Comparator
                    .comparing((Path p) -> !Files.isDirectory(p))
                    .thenComparing(p -> p.getFileName().toString().toLowerCase()));
            for (Path child : children) {
                String name = child.getFileName().toString();
                if (ignored.contains(name)) continue;
                if (entries.size() >= MAX_ENTRIES) {
                    truncated = true;
                    break;
                }
                boolean isDir = Files.isDirectory(child);
                long size = 0;
                long modified = 0;
                try {
                    BasicFileAttributes attrs = Files.readAttributes(child, BasicFileAttributes.class);
                    modified = attrs.lastModifiedTime().toMillis();
                    // 目录的 size 没有意义, 一律 0 —— 显示一个数字只会让人以为它是"目录大小"
                    size = isDir ? 0 : attrs.size();
                } catch (IOException e) {
                    // 单个条目读不到属性(权限/竞争删除)不该让整层失败: 名称仍然要能看到
                    log.debug("读取条目属性失败: {}", child, e);
                }
                String childRel = rel.isEmpty() ? name : rel + "/" + name;
                entries.add(new Node(name, childRel.replace('\\', '/'), isDir, size, modified));
            }
        } catch (IOException e) {
            throw new BusinessException(500, "读取目录失败: " + e.getMessage());
        }
        return new Tree(rel.replace('\\', '/'), entries, truncated);
    }

    /**
     * 读一个文件的预览。
     * <p>
     * 三道限制: 大小上限(属性里的 max-file-size)、二进制拒绝、字符上限。
     * 二进制不返回内容而是返回 {@code binary=true}: 前端据此显示"这是二进制文件, 不预览",
     * 比返回一堆替换字符诚实。
     */
    public FileView read(WorkspaceEntity workspace, String relPath) {
        if (relPath == null || relPath.isBlank()) {
            throw new BusinessException(400, "请提供要查看的文件路径");
        }
        Path file = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.exists(file)) {
            throw new BusinessException(404, "文件不存在: " + relPath);
        }
        if (!Files.isRegularFile(file)) {
            throw new BusinessException(400, "不是普通文件: " + relPath);
        }
        long size;
        byte[] bytes;
        try {
            size = Files.size(file);
            if (size > properties.getMaxFileSize()) {
                throw new BusinessException(413, "文件过大(" + size + " 字节 > 上限 "
                        + properties.getMaxFileSize() + "), 不支持预览");
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件失败: " + e.getMessage());
        }
        if (WorkspaceFileService.looksBinary(bytes)) {
            return new FileView(relPath, size, true, false, null);
        }
        String text = fileService.decode(bytes).text();
        boolean truncated = text.length() > MAX_PREVIEW_CHARS;
        if (truncated) {
            text = text.substring(0, MAX_PREVIEW_CHARS);
        }
        return new FileView(relPath, size, false, truncated, text);
    }
}
