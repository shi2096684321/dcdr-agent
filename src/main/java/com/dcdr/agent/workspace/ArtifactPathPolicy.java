package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 产物路径的纯字符串策略(V4.0)。
 * <p>
 * <b>为什么单独成类</b>: 这些规则(分隔符、`.`、`..`、长度、上限)全是无副作用的字符串运算,
 * 与数据库、磁盘、Spring 都无关。抽出来才能用穷举用例把边界钉死 —— 塞进 Service 里,
 * 每个用例都要先造一个工作区和一个会话。
 * <p>
 * <b>与 {@link WorkspacePathResolver} 的分工</b>: 本类只管"这个字符串像个不像合法的相对路径",
 * 真正的越界、软链逃逸、敏感目录、授权档位仍由 Resolver 判定。**不要**在这里重复那些校验 ——
 * 两份真值必然漂移, 而 Resolver 是 constitution 第 12 条指定的唯一入口。
 * <p>
 * <b>为什么 path 与 pathKey 是两个值</b>: `path` 保留模型首次声明时的写法(只统一分隔符),
 * 让产物卡显示用户认得出的形式; `pathKey` 消解 `.`、折叠 `//`, 用作唯一键。两者相同再去重即可。
 */
public final class ArtifactPathPolicy {

    /** 相对路径上限; 与 DDL 的 VARCHAR(512) 对齐, 超了插入必然失败, 提前给出可读文案 */
    public static final int MAX_PATH_CHARS = 512;

    private ArtifactPathPolicy() {
    }

    /** 去重后的结果: paths 与 keys 一一对应, 顺序按首次出现 */
    public record Cleaned(List<String> paths, List<String> keys) {
    }

    /**
     * 清洗 + 归一化去重 + 上限校验。
     *
     * @param rawPaths   模型给的原样路径
     * @param maxFiles   单次上限
     * @throws BusinessException 空列表、超限、任一路径不合法
     */
    public static Cleaned dedupe(List<String> rawPaths, int maxFiles) {
        if (rawPaths == null || rawPaths.isEmpty()) {
            throw new BusinessException(400, "files 不能为空");
        }
        Map<String, String> byKey = new LinkedHashMap<>();
        for (String raw : rawPaths) {
            String path = sanitize(raw);
            byKey.putIfAbsent(keyOf(path), path);
        }
        if (byKey.size() > maxFiles) {
            assertWithinLimit(byKey.size(), maxFiles);
        }
        return new Cleaned(List.copyOf(byKey.values()), List.copyOf(byKey.keySet()));
    }

    /**
     * 上限校验。单独暴露是因为"逐条校验并收集判定"的调用方(登记服务)自己维护去重表,
     * 不能再用 {@link #dedupe} 整批处理 —— 否则第一条非法路径就中断, 拿不到逐条判定。
     *
     * @param uniqueCount 归一化去重后的唯一路径数
     * @param maxFiles    单次上限
     */
    public static void assertWithinLimit(int uniqueCount, int maxFiles) {
        if (uniqueCount > maxFiles) {
            throw new BusinessException(400,
                    "一次最多交付 " + maxFiles + " 个文件, 当前 " + uniqueCount + " 个");
        }
    }

    /**
     * 校验并返回可存储的相对路径: 反斜杠转 `/`, 其余书写形式保留。
     * <p>拒绝: 空、绝对路径、盘符、UNC、含 `..`、超长。
     */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(400, "路径不能为空");
        }
        String path = raw.trim().replace('\\', '/');
        if (path.startsWith("//")) {
            throw new BusinessException(400, "不支持 UNC 路径: " + raw);
        }
        if (path.startsWith("/")) {
            throw new BusinessException(400, "路径必须是工作区内的相对路径: " + raw);
        }
        if (path.length() >= 2 && path.charAt(1) == ':') {
            throw new BusinessException(400, "路径不能带盘符: " + raw);
        }
        if (hasParentSegment(path)) {
            throw new BusinessException(400, "路径不能包含 ..: " + raw);
        }
        if (path.length() > MAX_PATH_CHARS) {
            throw new BusinessException(400, "路径过长(上限 " + MAX_PATH_CHARS + " 字符): " + raw);
        }
        // 归一化后不能为空: "./" 这类写法能过上面的检查, 但存下来指向的是根目录
        keyOf(path);
        return path;
    }

    /** 归一化键: 消解 `.`、折叠重复 `/`、去掉前导 `./`; 大小写保留(AC-07 的已知限制) */
    public static String keyOf(String sanitized) {
        StringBuilder sb = new StringBuilder(sanitized.length());
        for (String segment : sanitized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(segment);
        }
        if (sb.length() == 0) {
            throw new BusinessException(400, "路径不能指向工作区根: " + sanitized);
        }
        return sb.toString();
    }

    private static boolean hasParentSegment(String path) {
        for (String segment : path.split("/")) {
            if ("..".equals(segment)) return true;
        }
        return false;
    }
}
