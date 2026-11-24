package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 工作区文件读写删的实际执行层(V3.3 F-49 §6.2 / §6.3)。
 * <p>
 * 职责划分:
 * <ul>
 *   <li>{@link WorkspacePathResolver} —— 能不能碰(安全边界)</li>
 *   <li><b>本类</b> —— 怎么碰(编码、换行、原子写、快照、日志)</li>
 *   <li>工具类 —— 参数解析与结果文案</li>
 * </ul>
 * <p>
 * <b>写入铁律(顺序不可换)</b>: 新鲜度校验 → 编码/换行探测 → 内容转字节 → 原文件入 blob →
 * 写日志 begin → 原子写 → 写日志 done。顺序反了, 崩溃时就可能既没快照也没日志。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceFileService {

    /** 读取时用于识别二进制的探测窗口 */
    private static final int BINARY_PROBE_BYTES = 8192;

    /** 截断点回退到自然边界时最多往回找多少行: 再多就等于用"不截断"换了"截断点好看" */
    private static final int MAX_BACKTRACK_LINES = 30;

    private final WorkspaceProperties properties;
    private final WorkspacePathResolver resolver;
    private final WorkspaceTrashService trash;
    private final WorkspaceJournal journal;
    private final WorkspaceAuditor auditor;

    /**
     * 读取登记: 绝对路径 → (大小, 修改时间, 登记时间)。
     * <p>
     * 有界 + 带 TTL: 这是进程级缓存, 长跑之后不淘汰会一直涨; 而超过 TTL 的登记已经没有判定价值
     * (文件早就在这期间被改过好几轮了), 与其留着一个必然会误报的旧值, 不如当作"没读过"。
     */
    private static final int MAX_STAMPS = 2048;
    private static final long STAMP_TTL_MILLIS = 30 * 60 * 1000L;
    /** accessOrder=true + removeEldestEntry 实现 LRU; 外面套 synchronizedMap 保证并发安全 */
    private final Map<String, FileStamp> readStamps = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, FileStamp> eldest) {
                    return size() > MAX_STAMPS;
                }
            });

    private record FileStamp(long size, long modified, long recordedAt) {
    }

    // ===== 读 =====

    /** 列目录。只返回结构, 不返回内容 */
    public String list(WorkspaceEntity workspace, String relPath, Integer depth) {
        Path dir = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.isDirectory(dir)) {
            throw new BusinessException(400, "不是目录: " + relPath);
        }
        int maxDepth = depth == null ? 1 : Math.max(1, Math.min(depth, 3));
        int maxEntries = properties.getMaxEntries();
        Set<String> ignored = new HashSet<>(properties.getDefaultIgnore());

        List<String> lines = new ArrayList<>();
        int[] counter = {0};
        boolean[] truncated = {false};
        try {
            Files.walkFileTree(dir, EnumSet.noneOf(FileVisitOption.class), maxDepth + 1,
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                            if (!d.equals(dir) && ignored.contains(d.getFileName().toString())) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            // 目录行在这里输出而不是 postVisit: 后置会让子内容排在父目录之前,
                            // 打印出来不像一棵树, 模型也难判断层级
                            if (!d.equals(dir)) {
                                if (counter[0] >= maxEntries) {
                                    truncated[0] = true;
                                    return FileVisitResult.TERMINATE;
                                }
                                lines.add("d  " + dir.relativize(d).toString().replace('\\', '/') + "/");
                                counter[0]++;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                            if (counter[0] >= maxEntries) {
                                truncated[0] = true;
                                return FileVisitResult.TERMINATE;
                            }
                            String rel = dir.relativize(f).toString().replace('\\', '/');
                            lines.add("f  " + rel + "  (" + humanSize(attrs.size()) + ")");
                            counter[0]++;
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            throw new BusinessException(500, "列目录失败: " + e.getMessage());
        }

        String head = "[workspace_list] " + (relPath == null || relPath.isBlank() ? "." : relPath)
                + "  (" + counter[0] + " 项" + (truncated[0] ? ", 已达上限 " + maxEntries + ", 请指定子目录" : "") + ")";
        return head + "\n" + String.join("\n", lines);
    }

    /** 按行读文本 */
    public String read(WorkspaceEntity workspace, String relPath, Integer offset, Integer limit) {
        Path file = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        return readPath(file, relPath, offset, limit);
    }

    /** 读取已解析路径(撤回后的回显也复用它) */
    public String readPath(Path file, String displayName, Integer offset, Integer limit) {
        return readInternal(file, "[workspace_read] " + displayName, offset, limit,
                properties.getMaxReadChars()).text();
    }

    /** 读取结果: 文本 + 分页位置。批量读靠后两个字段拼"哪些文件没读完"的清单。 */
    public record ReadResult(String text, int lastLine, int total) {}

    /** 批量读的单文件保底额度: 再低就只剩标题行, 等于没读 */
    private static final int MIN_PER_FILE_BUDGET = 1200;

    /**
     * 一次读多个文件(批量读)。
     * <p>
     * <b>为什么需要它</b>: 每次工具调用都是一整轮模型请求, 读 5 个文件就是 5 次往返。
     * 一次调用读完再一起回灌, 往返从 5 次降到 1 次。
     * 它省的是<b>往返次数</b>, 不是上下文体积 —— 总量仍受 {@code max-read-chars} 约束,
     * 所以适用面是"很多个中小文件", 不是"一个大文件"(后者仍要翻页)。
     * <p>
     * <b>预算按剩余额度均分</b>: 若按文件顺序贪心, 第一个大文件就能吃光全部预算,
     * 后面几个文件一个字节都拿不到, 模型还得再来一轮 —— 省下的往返又还回去了。
     *
     * @param relPaths 相对路径列表
     * @return 每个文件一段(带 {@code [i/N]} 序号与行号区间) + 末尾"未读完"清单
     */
    public String readMany(WorkspaceEntity workspace, List<String> relPaths, Integer offset, Integer limit) {
        if (relPaths == null || relPaths.isEmpty()) {
            throw new BusinessException(400, "paths 不能为空");
        }
        int maxBatch = properties.getMaxBatchReadFiles();
        if (relPaths.size() > maxBatch) {
            throw new BusinessException(400, "单次最多读 " + maxBatch + " 个文件(本次传了 "
                    + relPaths.size() + " 个), 请分批读");
        }
        int total = relPaths.size();
        int bodyBudget = Math.max(2000, properties.getMaxReadChars() - HEADER_RESERVE);
        StringBuilder sb = new StringBuilder("[workspace_read] 批量读取 ").append(total).append(" 个文件");

        List<String> unfinished = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            String raw = relPaths.get(i);
            if (raw == null || raw.isBlank()) continue;
            String rel = raw.strip();
            if (sb.length() >= bodyBudget) {
                // 预算已经用尽: 明确说"没开始", 而不是给一个只有标题的空块
                unfinished.add(rel + " 未开始(本次字符预算已用尽)");
                continue;
            }
            // 每个文件保底 MIN_PER_FILE_BUDGET, 剩下的按"还没处理的文件数"均分
            int share = Math.max(MIN_PER_FILE_BUDGET, (bodyBudget - sb.length()) / (total - i));
            try {
                Path file = resolver.resolve(workspace, rel, WorkspaceIntent.READ);
                ReadResult r = readInternal(file, "[" + (i + 1) + "/" + total + "] " + rel,
                        offset, limit, share);
                sb.append('\n').append(r.text());
                if (r.lastLine() < r.total()) {
                    unfinished.add(rel + " 从第 " + (r.lastLine() + 1) + " 行起(共 " + r.total() + " 行)");
                }
            } catch (BusinessException e) {
                // 单个文件失败不能拖垮整批: 其它文件的内容照样有用
                sb.append("\n[").append(i + 1).append('/').append(total).append("] ").append(rel)
                        .append("  读取失败: ").append(e.getMessage());
            }
        }
        if (!unfinished.isEmpty()) {
            sb.append("\n\n未读完 ").append(unfinished.size())
                    .append(" 个, 需要时用 workspace_read(单文件 + offset) 继续:");
            for (String u : unfinished) {
                sb.append("\n  ").append(u);
            }
        }
        return sb.toString();
    }

    /**
     * 读取的实际实现。
     *
     * @param label      头部前缀: 单文件是 {@code [workspace_read] path}, 批量是 {@code [i/N] path}
     * @param charBudget 本次允许回灌的字符数
     */
    private ReadResult readInternal(Path file, String label, Integer offset, Integer limit, int charBudget) {
        if (!Files.exists(file)) {
            throw new BusinessException(404, "文件不存在: " + label);
        }
        if (!Files.isRegularFile(file)) {
            throw new BusinessException(400, "不是普通文件: " + label);
        }
        long size = sizeOf(file);
        if (size > properties.getMaxFileSize()) {
            throw new BusinessException(400, "文件过大(" + humanSize(size) + "), 上限 "
                    + humanSize(properties.getMaxFileSize())
                    + "; 请改用 workspace_search 定位需要的片段，或读取同目录下拆分的子文件");
        }
        if (looksBinary(file)) {
            throw new BusinessException(400, "这是二进制文件, 不提供文本读取: " + label);
        }

        Decoded d = decode(readAll(file));
        String[] all = d.text().split("\n", -1);
        int total = all.length;
        int start = offset == null ? 1 : Math.max(1, offset);
        int count = limit == null ? properties.getReadDefaultLimit()
                : Math.max(1, Math.min(limit, properties.getReadMaxLimit()));
        // offset 越界要明确拒绝: 静默返回空内容会让模型以为文件读完了, 也可能让它一路翻下去
        if (start > total) {
            throw new BusinessException(400, "offset=" + start + " 超过文件总行数(" + total
                    + "), 请从 1 到 " + Math.max(1, total) + " 之间取值");
        }
        int end = Math.min(total, start - 1 + count);

        StringBuilder sb = new StringBuilder();
        sb.append(label)
                .append("  (第 ").append(start).append("-").append(Math.max(start, end))
                .append(" 行 / 共 ").append(total).append(" 行)")
                .append(d.charsetNote()).append('\n');

        int used = sb.length();
        int lastLine = start - 1;
        for (int i = start - 1; i < end; i++) {
            String line = String.format("%6d→ %s", i + 1, all[i]);
            if (used + line.length() > charBudget) {
                // 单行本身就超预算(压缩产物 / minified 文件): 必须强制给出一段,
                // 否则返回的提示是"用 offset=<start> 继续", 模型会对着同一行反复重试, 永远读不到内容
                if (lastLine == start - 1) {
                    int room = Math.max(1, charBudget - used - 16);
                    sb.append(line, 0, Math.min(line.length(), room)).append(" …(单行过长, 已截断)\n");
                    used += room;
                    lastLine = i + 1;
                }
                break;
            }
            sb.append(line).append('\n');
            used += line.length() + 1;
            lastLine = i + 1;
        }
        // 字符预算切断的位置通常落在方法中间, 把半个方法交给模型比少给几行更糟:
        // 它要么照着残缺的代码瞎改, 要么再翻一页把这几行重读一遍
        int boundary = backtrackToBoundary(all, lastLine, Math.max(start, lastLine - MAX_BACKTRACK_LINES));
        if (boundary < lastLine) {
            sb.setLength(0);
            sb.append(label)
                    .append("  (第 ").append(start).append("-").append(boundary)
                    .append(" 行 / 共 ").append(total).append(" 行)")
                    .append(d.charsetNote()).append('\n');
            for (int n = start; n <= boundary; n++) {
                sb.append(String.format("%6d→ %s", n, all[n - 1])).append('\n');
            }
            lastLine = boundary;
        }
        if (lastLine < total) {
            sb.append("[还有 ").append(total - lastLine).append(" 行未显示, 用 offset=")
                    .append(lastLine + 1).append(" 继续]");
        }
        stamp(file);
        return new ReadResult(sb.toString(), lastLine, total);
    }

    /**
     * 把截断点回退到最近的「自然边界」——空行, 或无缩进的代码块收尾行。
     * <p>
     * 只看无缩进的行: 带缩进的 {@code }} 只是内层块结束, 停在那里依然是半个方法。
     * 找不到合适边界时原样返回, 保证不会因为追求好看而把内容砍掉一大截。
     *
     * @param lastLine  已经写入的最后一行的行号(1-based)
     * @param floorLine 回退下限, 回退到这里就放弃
     */
    private static int backtrackToBoundary(String[] all, int lastLine, int floorLine) {
        for (int n = lastLine; n > floorLine; n--) {
            String line = all[n - 1];
            if (line == null) continue;
            if (line.isBlank()) return n;
            if (!Character.isWhitespace(line.charAt(0)) && isBlockTail(line.trim())) return n;
        }
        return lastLine;
    }

    /** 行首无缩进且以收尾符起头 —— 顶层块结束 */
    private static boolean isBlockTail(String trimmed) {
        return trimmed.startsWith("}") || trimmed.startsWith("]")
                || trimmed.startsWith("```") || trimmed.startsWith("---")
                || trimmed.startsWith(");") || trimmed.startsWith("});");
    }

    /** 按正则搜索文件内容(带默认上下文行数) */
    public String search(WorkspaceEntity workspace, String pattern, String relPath, String glob) {
        return search(workspace, pattern, relPath, glob, null);
    }

    /**
     * 按正则搜索文件内容, 命中行前后带上下文。
     * <p>
     * <b>为什么带上下文</b>: 只回 {@code 文件:行号: 该行} 时模型没法判断这一行属于哪个方法,
     * 结果必然是"搜到了还得把整个文件读一遍"—— 一次搜索又变成一次全文件读取。
     * 给几行上下文后, "哪里用了 X""这个接口谁调的"往往直接就能答。
     *
     * @param contextLines 命中行前后各带几行; null = 用配置默认值, 超过上限按上限执行
     */
    public String search(WorkspaceEntity workspace, String pattern, String relPath, String glob,
                         Integer contextLines) {
        if (pattern == null || pattern.isBlank()) {
            throw new BusinessException(400, "请提供要搜索的 pattern(正则表达式)");
        }
        Pattern regex;
        try {
            regex = Pattern.compile(pattern);
        } catch (PatternSyntaxException e) {
            throw new BusinessException(400, "正则表达式非法: " + e.getMessage());
        }
        Path base = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        if (!Files.isDirectory(base)) {
            throw new BusinessException(400, "搜索起点必须是目录: " + relPath);
        }

        int ctx = contextLines == null
                ? properties.getSearchContextLines()
                : Math.max(0, Math.min(contextLines, properties.getSearchMaxContextLines()));
        int maxEntries = properties.getMaxEntries();
        Set<String> ignored = new HashSet<>(properties.getDefaultIgnore());
        // 正文预算扣掉头部(命中总数/截断提示那几行), 避免拼起来刚好越过压缩阈值
        int bodyBudget = Math.max(2000, properties.getMaxReadChars() - HEADER_RESERVE);
        StringBuilder body = new StringBuilder();

        int[] scanned = {0};
        int[] hits = {0};
        boolean[] hitLimit = {false};
        boolean[] budgetLimit = {false};
        long maxFile = properties.getMaxFileSize();

        try {
            Files.walkFileTree(base, EnumSet.noneOf(FileVisitOption.class), properties.getMaxDepth(),
                    new SimpleFileVisitor<>() {
                        @Override
                        public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                            if (!d.equals(base) && ignored.contains(d.getFileName().toString())) {
                                return FileVisitResult.SKIP_SUBTREE;
                            }
                            return FileVisitResult.CONTINUE;
                        }

                        @Override
                        public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                            if (hits[0] >= MAX_SEARCH_HITS || scanned[0] >= maxEntries) {
                                hitLimit[0] = true;
                                return FileVisitResult.TERMINATE;
                            }
                            String name = f.getFileName().toString();
                            if (glob != null && !glob.isBlank() && !matchGlob(name, glob)) {
                                return FileVisitResult.CONTINUE;
                            }
                            if (attrs.size() > maxFile || looksBinary(f)) {
                                return FileVisitResult.CONTINUE;
                            }
                            scanned[0]++;
                            try {
                                Decoded d = decode(readAll(f));
                                String[] lines = d.text().split("\n", -1);
                                String rel = base.relativize(f).toString().replace('\\', '/');
                                List<Integer> hitLines = new ArrayList<>();
                                for (int i = 0; i < lines.length; i++) {
                                    if (!regex.matcher(lines[i]).find()) continue;
                                    hitLines.add(i + 1);
                                    if (hits[0] + hitLines.size() >= MAX_SEARCH_HITS) {
                                        hitLimit[0] = true;
                                        break;
                                    }
                                }
                                if (hitLines.isEmpty()) return FileVisitResult.CONTINUE;
                                boolean firstFile = hits[0] == 0;
                                hits[0] += hitLines.size();
                                if (appendHitBlock(body, rel, lines, hitLines, ctx, bodyBudget, firstFile)) {
                                    budgetLimit[0] = true;
                                    return FileVisitResult.TERMINATE;
                                }
                            } catch (Exception e) {
                                // 单个文件读失败不影响整体搜索
                                log.debug("搜索跳过文件 {}: {}", f, e.getMessage());
                            }
                            return FileVisitResult.CONTINUE;
                        }
                    });
        } catch (IOException e) {
            throw new BusinessException(500, "搜索失败: " + e.getMessage());
        }

        if (hits[0] == 0) {
            return "[workspace_search] 未找到匹配: " + pattern + "  (扫描 " + scanned[0] + " 个文件)";
        }
        StringBuilder head = new StringBuilder("[workspace_search] ").append(pattern)
                .append("  命中 ").append(hits[0]).append(" 处");
        if (hitLimit[0]) {
            head.append(" (已达上限 ").append(MAX_SEARCH_HITS).append(" 处, 请缩小范围或指定 path/glob)");
        }
        if (budgetLimit[0]) {
            head.append(" (结果已达字符上限, 后续命中未显示; 请缩小范围, 或用 workspace_read 精读具体位置)");
        }
        if (ctx == 0) {
            head.append("  [仅命中行, 传 contextLines 可带上下文]");
        }
        return head.append('\n').append(body).toString();
    }

    /** 单次搜索最多回多少处命中: 带上下文后真正的上限通常先被字符预算撞到 */
    private static final int MAX_SEARCH_HITS = 30;
    /** 结果头部的字符预留(命中数 + 两条截断提示) */
    private static final int HEADER_RESERVE = 400;
    /** 单行展示上限: 压缩产物或超长 SQL 一行就能把预算吃光 */
    private static final int MAX_HIT_LINE_CHARS = 300;

    /**
     * 把一个文件的命中渲染成「命中行 ± ctx 行」的块并追加到 out。
     * <p>
     * <b>重叠区间必须合并</b>: 十个相邻命中各带 3 行上下文, 不合并就是同一段代码输出十遍,
     * 体积翻十倍而信息量不变。
     *
     * @param firstFile 是否是本次搜索第一个产出内容的文件。是的话即使预算已尽也要保底写一行 ——
     *                  否则结果会是"某文件 5 处命中"却没有任何代码, 模型既答不了也改不了
     * @return true 表示字符预算到顶, 还有内容没放进来
     */
    private static boolean appendHitBlock(StringBuilder out, String rel, String[] lines,
                                          List<Integer> hitLines, int ctx, int budget,
                                          boolean firstFile) {
        Set<Integer> marks = new HashSet<>(hitLines);
        List<int[]> ranges = new ArrayList<>();
        for (int ln : hitLines) {
            int from = Math.max(1, ln - ctx);
            int to = Math.min(lines.length, ln + ctx);
            int[] last = ranges.isEmpty() ? null : ranges.get(ranges.size() - 1);
            // 与上一段相接或重叠就并进去, 否则另起一段
            if (last != null && from <= last[1] + 1) {
                last[1] = Math.max(last[1], to);
            } else {
                ranges.add(new int[]{from, to});
            }
        }

        out.append('\n').append(rel).append("  (").append(hitLines.size()).append(" 处命中)\n");
        int shown = 0;
        int emitted = 0;
        for (int[] range : ranges) {
            // 两段之间被跳过时明确标出来, 否则看起来像连续代码
            if (shown > 0 && range[0] > shown + 1) {
                out.append("      …\n");
            }
            for (int n = range[0]; n <= range[1]; n++) {
                String text = lines[n - 1];
                if (text.length() > MAX_HIT_LINE_CHARS) {
                    text = text.substring(0, MAX_HIT_LINE_CHARS) + "…";
                }
                String line = (marks.contains(n) ? "  > " : "    ")
                        + String.format("%5d| ", n) + text;
                if (out.length() + line.length() > budget) {
                    if (emitted > 0 || !firstFile) return true;
                    int room = Math.max(1, budget - out.length() - 16);
                    out.append(line, 0, Math.min(line.length(), room)).append(" …\n");
                    return true;
                }
                out.append(line).append('\n');
                emitted++;
            }
            shown = range[1];
        }
        return false;
    }

    // ===== 写 =====

    /** 新建或整体覆盖 */
    public String write(WorkspaceEntity workspace, String sessionId, String relPath,
                        String content, boolean overwrite) {
        // V4.0 批 3 计划模式: 注入期已经把写工具裁掉了, 这里再拒一次 —— 重放历史 / 自定义 Agent
        // 白名单 / 将来的批量接口都可能绕过注入期, "没注入"不等于"不可能被调用"。
        PlanMode.requireNotPlanning();
        if (content == null) {
            throw new BusinessException(400, "请提供 content");
        }
        Path target = resolver.resolve(workspace, relPath, WorkspaceIntent.WRITE);
        boolean existed = Files.exists(target);
        if (existed && !overwrite) {
            throw new BusinessException(409,
                    "文件已存在: " + relPath + "。如需整体覆盖请显式传 overwrite=true; 只改几行请用 workspace_edit");
        }
        if (existed && !Files.isRegularFile(target)) {
            throw new BusinessException(400, "目标不是普通文件: " + relPath);
        }
        if (existed) {
            assertNotExternallyModified(target, relPath);
        }

        Decoded old = existed ? decode(readAll(target)) : Decoded.freshUtf8();
        byte[] bytes = encodeWith(content, old);
        if (bytes.length > properties.getMaxWriteBytes()) {
            throw new BusinessException(400, "内容过大(" + humanSize(bytes.length) + "), 上限 "
                    + humanSize(properties.getMaxWriteBytes()));
        }

        String afterSha = WorkspaceTrashService.sha256(bytes);
        String opId = commitWrite(workspace, sessionId, target, relPath, existed, bytes, afterSha);
        stamp(target);
        auditor.write(workspace, relPath, opId, bytes.length, afterSha);
        return WorkspaceJournal.markOp("[workspace_write] " + relPath + (existed ? " 已覆盖" : " 已创建")
                + "  (" + countLines(content) + " 行, " + humanSize(bytes.length) + ")"
                + "\n提示: 修改前的内容已进回收区, 可在界面上点「撤销」回滚。", opId);
    }

    /**
     * 精确替换片段。
     * <p>
     * {@code oldString} 必须在文件内<b>唯一</b>, 出现多次时拒绝并提示扩大上下文 ——
     * 让模型自己挑一处替换是丢代码的主要来源之一。
     */
    public String edit(WorkspaceEntity workspace, String sessionId, String relPath,
                       String oldString, String newString, boolean replaceAll) {
        PlanMode.requireNotPlanning();
        if (oldString == null || oldString.isEmpty()) {
            throw new BusinessException(400, "old_string 不能为空; 新建文件请用 workspace_write");
        }
        if (newString == null) {
            throw new BusinessException(400, "请提供 new_string(删除片段可传空串)");
        }
        Path target = resolver.resolve(workspace, relPath, WorkspaceIntent.WRITE);
        if (!Files.exists(target) || !Files.isRegularFile(target)) {
            throw new BusinessException(404, "文件不存在: " + relPath);
        }
        if (sizeOf(target) > properties.getMaxFileSize()) {
            throw new BusinessException(400, "文件过大, 不支持整文件替换");
        }
        if (looksBinary(target)) {
            throw new BusinessException(400, "这是二进制文件, 不支持文本编辑: " + relPath);
        }
        assertNotExternallyModified(target, relPath);

        Decoded old = decode(readAll(target));
        // 换行统一: 文件是 CRLF 时, 模型给的换行也要按 CRLF 去匹配, 否则"看起来一样却匹配不上"
        String haystack = normalizeLineEndings(old.text(), "\n");
        String needle = normalizeLineEndings(oldString, "\n");
        String replacement = normalizeLineEndings(newString, "\n");

        int occurrences = countOccurrences(haystack, needle);
        if (occurrences == 0) {
            throw new BusinessException(400,
                    "未找到要替换的内容。请先 workspace_read 确认实际文本(注意缩进与空白)。");
        }
        if (occurrences > 1 && !replaceAll) {
            throw new BusinessException(409,
                    "old_string 在文件中出现 " + occurrences + " 次, 无法确定替换哪一处。"
                            + "请提供更多上下文让它唯一, 或显式传 replace_all=true 全部替换。");
        }

        String updated = replaceAll
                ? haystack.replace(needle, replacement)
                : replaceFirst(haystack, needle, replacement);
        byte[] bytes = encodeWith(updated, old);
        if (bytes.length > properties.getMaxWriteBytes()) {
            throw new BusinessException(400, "修改后内容过大, 超过单次写入上限");
        }

        // 与 commitWrite 同一套顺序: 先算哈希 → 先落 begin → 再移走原文件(理由见 commitWrite 注释)
        String beforeSha = WorkspaceTrashService.sha256(target);
        String afterSha = WorkspaceTrashService.sha256(bytes);
        String opId = journal.begin(workspace, sessionId, "EDIT", relPath, true, beforeSha,
                afterSha, bytes.length);
        try {
            trash.stashWithKnownSha(workspace, target, beforeSha);
            atomicWrite(target, bytes);
            journal.commit(workspace, sessionId, opId, "done");
        } catch (IOException e) {
            restoreOrWarn(workspace, target, beforeSha, relPath);
            journal.commit(workspace, sessionId, opId, "failed");
            throw new BusinessException(500, "写入失败, 已尝试回滚: " + e.getMessage());
        } catch (RuntimeException e) {
            journal.commit(workspace, sessionId, opId, "failed");
            throw e;
        }
        // 主链路已成功, 再留一份"改完之后"的版本供回看。失败不影响这次写入(putBlob 内部吞异常)
        trash.putBlob(workspace, bytes, afterSha);
        stamp(target);

        int replaced = replaceAll ? occurrences : 1;
        auditor.edit(workspace, relPath, opId, replaced, bytes.length, afterSha);
        return WorkspaceJournal.markOp("[workspace_edit] " + relPath + " 已修改 (替换 " + replaced + " 处)\n"
                + diffSnippet(needle, replacement)
                + "\n提示: 修改前的内容已进回收区, 可在界面上点「撤销」回滚。", opId);
    }

    // ===== 删 =====

    /**
     * 删除(移入回收区, <b>永不真删</b>)。
     * <p>
     * 五条硬限制: 禁删根目录 / 目录必须 recursive / 单次文件数上限 / deny 路径 / 回收区自身。
     */
    public String delete(WorkspaceEntity workspace, String sessionId, String relPath, boolean recursive) {
        PlanMode.requireNotPlanning();
        // 用删除专用解析: 目标是符号链接时要删链接本身, 而不是它指向的真实文件
        Path target = resolver.resolveForDelete(workspace, relPath);
        // NOFOLLOW: 断链的符号链接 Files.exists 返回 false, 会被误判成"路径不存在"
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new BusinessException(404, "路径不存在: " + relPath);
        }
        // 符号链接必须在判类型之前拦下: 它指向文件时 isDirectory 为 false, 会落到单文件分支,
        // 而回收区只接受普通文件(NOFOLLOW), 结果整个删除报错
        if (Files.isSymbolicLink(target)) {
            String linkTarget;
            try {
                linkTarget = Files.readSymbolicLink(target).toString();
            } catch (IOException e) {
                throw new BusinessException(500, "读取符号链接失败: " + e.getMessage());
            }
            String opId = journal.beginLinkDelete(workspace, sessionId, relPath, linkTarget, null);
            try {
                Files.deleteIfExists(target);   // 只删链接本身, 不动目标
                journal.commit(workspace, sessionId, opId, "done");
            } catch (IOException e) {
                journal.commit(workspace, sessionId, opId, "failed");
                throw new BusinessException(500, "删除符号链接失败: " + e.getMessage());
            }
            auditor.delete(workspace, relPath, opId, 0, 0, 1);
            return WorkspaceJournal.markOp("[workspace_delete] " + relPath + " 符号链接已删除(可撤销)\n"
                    + "指向: " + linkTarget, opId);
        }
        boolean isDir = Files.isDirectory(target);
        int maxFiles = properties.getMaxDeleteFiles();

        if (!isDir) {
            // 顺序同写入: 算哈希 → begin → 移入回收区。DELETE 的 afterSha 为空(删完没有内容)
            String beforeSha = WorkspaceTrashService.sha256(target);
            String opId = journal.begin(workspace, sessionId, "DELETE", relPath, true, beforeSha, null, 0);
            try {
                trash.stashWithKnownSha(workspace, target, beforeSha);
                journal.commit(workspace, sessionId, opId, "done");
            } catch (RuntimeException e) {
                journal.commit(workspace, sessionId, opId, "failed");
                throw e;
            }
            auditor.delete(workspace, relPath, opId, 1, 0, 0);
            return WorkspaceJournal.markOp("[workspace_delete] " + relPath + " 已移入回收区(未真删)\n"
                    + "提示: 可在界面上点「撤销」恢复。", opId);
        }

        if (!recursive) {
            throw new BusinessException(400,
                    "目标是目录, 需要显式传 recursive=true 才会递归删除: " + relPath);
        }
        List<Path> files = new ArrayList<>();
        List<Path> dirs = new ArrayList<>();
        try {
            Files.walkFileTree(target, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    dirs.add(d);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path f, BasicFileAttributes attrs) {
                    files.add(f);
                    return files.size() > properties.getMaxDeleteFiles()
                            ? FileVisitResult.TERMINATE : FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new BusinessException(500, "统计目录文件失败: " + e.getMessage());
        }
        if (files.size() > maxFiles) {
            // 遍历在上限处早停, 这里拿到的只是下界, 不要写成精确值误导用户
            throw new BusinessException(400,
                    "该目录文件数已超过单次删除上限 " + maxFiles
                            + "。请分批删除, 或让用户手动处理。");
        }

        // 逐个子项过 deny 规则: 只在父目录上判定是漏的 —— 删 project/ 会把 project/.git 一起搬走,
        // 而 .git 单独是禁止删除的。宁可整体拒绝, 也不要"表面成功、仓库已坏"。
        Path rootPath = Path.of(workspace.getRootPath());
        List<String> rels = new ArrayList<>(files.size());
        for (Path f : files) {
            String rel = resolver.relative(f, rootPath);
            resolver.assertNotDeniedFor(rel, WorkspaceIntent.DELETE);
            rels.add(rel);
        }

        int deleted = 0;
        int links = 0;
        // 整目录删除共用同一个 opId: 否则界面上会出现 N 个「撤销」按钮, 得一个一个点回来
        String groupOpId = null;
        for (int i = 0; i < files.size(); i++) {
            Path f = files.get(i);
            String rel = rels.get(i);
            if (Files.isSymbolicLink(f)) {
                // 符号链接没有内容可进回收区, 但"删掉之后连指向哪都不记得"就撤不回来了,
                // 所以单独记一条带 linkTarget 的记录。顺带解决: 以前整个删除会因为它而失败。
                String linkTarget;
                try {
                    linkTarget = Files.readSymbolicLink(f).toString();
                } catch (IOException e) {
                    log.warn("读取符号链接失败, 保留不动: {} ({})", rel, e.getMessage());
                    continue;
                }
                String linkOpId = journal.beginLinkDelete(workspace, sessionId, rel, linkTarget, groupOpId);
                if (groupOpId == null) groupOpId = linkOpId;
                try {
                    Files.deleteIfExists(f);
                    journal.commit(workspace, sessionId, linkOpId, "done");
                    links++;
                } catch (IOException e) {
                    journal.commit(workspace, sessionId, linkOpId, "failed");
                    log.warn("删除符号链接失败: {} ({})", rel, e.getMessage());
                }
                continue;
            }
            String sha = WorkspaceTrashService.sha256(f);
            String opId = journal.begin(workspace, sessionId, "DELETE", rel, true, sha, null, 0, groupOpId);
            if (groupOpId == null) groupOpId = opId;
            trash.stashWithKnownSha(workspace, f, sha);
            journal.commit(workspace, sessionId, opId, "done");
            deleted++;
        }

        // 哪些目录下面原本有文件: 这些目录撤回时会被文件的父链自动重建, 不需要单独记录
        Set<Path> dirsWithFiles = new HashSet<>();
        for (Path f : files) {
            for (Path p = f.getParent(); p != null && p.startsWith(target); p = p.getParent()) {
                dirsWithFiles.add(p);
            }
        }

        // 由深到浅处理目录: 先删子再删父, 否则父目录永远非空
        List<Path> sortedDirs = new ArrayList<>(dirs);
        sortedDirs.sort(Comparator.comparingInt((Path p) -> p.getNameCount()).reversed());

        int dirsRecorded = 0;
        for (Path d : sortedDirs) {
            String rel = resolver.relative(d, rootPath);
            if (!dirsWithFiles.contains(d)) {
                // 纯空目录必须单独留痕: 撤回时没有文件可依托, 不记录就等于永久丢失目录结构
                resolver.assertNotDeniedFor(rel, WorkspaceIntent.DELETE);
                String opId = journal.begin(workspace, sessionId, "DELETE_DIR", rel, true, null, null, 0, groupOpId);
                if (groupOpId == null) groupOpId = opId;
                journal.commit(workspace, sessionId, opId, "done");
                dirsRecorded++;
            }
            try {
                Files.deleteIfExists(d);
            } catch (IOException e) {
                // 并发新建了文件或目录被占用。日志已记, 撤回时 createDirectories 是幂等的, 不影响可恢复性
                log.warn("删除目录失败: {} ({})", rel, e.getMessage());
            }
        }

        auditor.delete(workspace, relPath, groupOpId, deleted, dirsRecorded, links);
        return WorkspaceJournal.markOp("[workspace_delete] " + relPath + " 已递归删除 " + deleted
                + " 个文件" + (dirsRecorded > 0 ? "、" + dirsRecorded + " 个空目录" : "")
                + (links > 0 ? "、" + links + " 个符号链接" : "")
                + "(全部进回收区, 未真删)\n"
                + "提示: 可在界面上点「撤销」整体恢复。", groupOpId);
    }

    // ===== 恢复(供撤回使用) =====

    /** 把某个路径恢复成指定快照; existed=false 表示原本不存在, 恢复即"删掉它" */
    public void restore(WorkspaceEntity workspace, String relPath, boolean existed, String sha) {
        Path target = resolver.resolve(workspace, relPath, WorkspaceIntent.WRITE);
        if (!existed) {
            // 这一轮里新建的文件: 撤回等于把它移走(仍进回收区, 保证"撤回本身也可撤回")
            if (Files.exists(target) && Files.isRegularFile(target)) {
                trash.stash(workspace, target);
            }
            return;
        }
        trash.restore(workspace, sha, target);
    }

    // ===== 内部: 写入 =====

    /**
     * 写入提交。顺序不可换, 每一步都有代价:
     * <ol>
     *   <li>算 beforeSha —— 只读, 不动文件</li>
     *   <li>写 begin 日志 —— 失败就中止, 此时磁盘还没动过</li>
     *   <li>把原文件移进回收区</li>
     *   <li>原子写新内容</li>
     *   <li>写 done 日志</li>
     * </ol>
     * 原实现把 1+3 合成一步(先 stash 再写日志), 于是"文件已移走、日志还没落"之间存在一个
     * 无据可查的崩溃窗口 —— 文件不在工作区, 也没有任何记录指向回收区里那份内容。
     */
    private String commitWrite(WorkspaceEntity workspace, String sessionId, Path target, String relPath,
                               boolean existed, byte[] bytes, String afterSha) {
        String beforeSha = existed ? WorkspaceTrashService.sha256(target) : null;
        String opId = journal.begin(workspace, sessionId, existed ? "MODIFY" : "CREATE", relPath,
                existed, beforeSha, afterSha, bytes.length);
        try {
            if (existed) trash.stashWithKnownSha(workspace, target, beforeSha);
            atomicWrite(target, bytes);
            journal.commit(workspace, sessionId, opId, "done");
        } catch (IOException e) {
            if (existed) restoreOrWarn(workspace, target, beforeSha, relPath);
            journal.commit(workspace, sessionId, opId, "failed");
            throw new BusinessException(500, "写入失败, 已尝试回滚: " + e.getMessage());
        } catch (RuntimeException e) {
            journal.commit(workspace, sessionId, opId, "failed");
            throw e;
        }
        // 同 edit: 存一份改后快照, 撤销之后仍能回看"当初改成了什么样"
        trash.putBlob(workspace, bytes, afterSha);
        return opId;
    }

    private void restoreOrWarn(WorkspaceEntity workspace, Path target, String sha, String relPath) {
        if (sha == null) return;
        try {
            trash.restore(workspace, sha, target);
            log.warn("写入失败, 已按快照回滚: {}", relPath);
        } catch (Exception e) {
            log.error("写入失败且回滚失败, 内容仍可从回收区手工恢复: path={}, sha={}", relPath, sha, e);
        }
    }

    /** 原子写: 同目录 tmp → 替换; Windows 上目标被占用时退化。注释见 WorkspaceTrashService#atomicReplace */
    private void atomicWrite(Path target, byte[] bytes) throws IOException {
        Path parent = target.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path tmp = target.resolveSibling(target.getFileName() + "." + System.nanoTime() + ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (FileSystemException e) {
                Files.deleteIfExists(target);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    /**
     * 新鲜度校验: 模型读到的是旧版本、用户在 IDE 里改过之后再写, 会静默覆盖用户手改。
     * 这里比对读取时登记的 (size, mtime), 不一致直接拒绝并让模型重读。
     */
    private void assertNotExternallyModified(Path target, String relPath) {
        FileStamp known = readStamps.get(key(target));
        if (known == null) return; // 没读过就不判定(例如模型直接写新文件)
        if (System.currentTimeMillis() - known.recordedAt() > STAMP_TTL_MILLIS) {
            // 登记过期: 这期间文件几乎必然变过, 拿旧值比对只会误报
            return;
        }
        FileStamp now = currentStamp(target);
        if (now == null) return;
        if (known.size() != now.size || known.modified() != now.modified) {
            throw new BusinessException(409,
                    "文件在读取后被外部修改过(可能你在编辑器里改了它)。请重新 workspace_read "
                            + relPath + " 再决定怎么改。");
        }
    }

    private void stamp(Path target) {
        FileStamp s = currentStamp(target);
        if (s != null) readStamps.put(key(target), s);
    }

    private FileStamp currentStamp(Path target) {
        try {
            return new FileStamp(Files.size(target), Files.getLastModifiedTime(target).toMillis(),
                    System.currentTimeMillis());
        } catch (IOException e) {
            return null;
        }
    }

    private static String key(Path p) {
        return p.toAbsolutePath().normalize().toString().toLowerCase(Locale.ROOT);
    }

    // ===== 内部: 文本编解码 =====

    /**
     * 解码结果: 文本 + 原编码 + 是否带 BOM + 原换行风格。
     * <p>包级可见是为了让变更面板(WorkspaceChangeService)复用同一套编码探测 ——
     * 两边若用不同策略, 会出现"读出来是乱的、diff 里却是对的"这种自相矛盾。
     */
    record Decoded(String text, Charset charset, boolean bom, String lineEnding) {

        static Decoded freshUtf8() {
            return new Decoded("", StandardCharsets.UTF_8, false, "\n");
        }

        String charsetNote() {
            if (StandardCharsets.UTF_8.equals(charset) && !bom) return "";
            return "  [" + charset.name() + (bom ? " +BOM" : "") + "]";
        }
    }

    /**
     * 解码策略: 严格 UTF-8 → 非法字节降级 GBK → 再失败 GB18030。
     * <p>
     * 中文 Windows 上 GBK 文件极常见, 硬用 UTF-8 会得到乱码或抛异常; 而写回时必须沿用原编码,
     * 否则整个文件的中文会变成乱码 —— 这是最容易踩且最难察觉的一处。
     */
    Decoded decode(byte[] bytes) {
        if (bytes.length == 0) return Decoded.freshUtf8();

        boolean bom = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF;
        int offset = bom ? 3 : 0;

        Charset charset = StandardCharsets.UTF_8;
        String text;
        try {
            text = strictDecode(bytes, offset, StandardCharsets.UTF_8);
        } catch (CharacterCodingException utf8Failed) {
            try {
                Charset gbk = Charset.forName("GBK");
                text = strictDecode(bytes, 0, gbk);
                charset = gbk;
                bom = false;
            } catch (CharacterCodingException | java.nio.charset.UnsupportedCharsetException gbkFailed) {
                Charset gb18030 = Charset.forName("GB18030");
                text = new String(bytes, gb18030);
                charset = gb18030;
                bom = false;
            }
        }
        return new Decoded(text, charset, bom, detectLineEnding(text));
    }

    private static String strictDecode(byte[] bytes, int offset, Charset charset)
            throws CharacterCodingException {
        return charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, offset, bytes.length - offset))
                .toString();
    }

    private static String detectLineEnding(String text) {
        int crlf = 0;
        int lf = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                if (i > 0 && text.charAt(i - 1) == '\r') crlf++;
                else lf++;
            }
        }
        if (crlf == 0) return "\n";
        if (lf == 0) return "\r\n";
        return crlf >= lf ? "\r\n" : "\n"; // 混合时按多数, 避免整文件被改写
    }

    private static String normalizeLineEndings(String text, String target) {
        String normalized = text.replace("\r\n", "\n").replace("\r", "\n");
        return "\r\n".equals(target) ? normalized.replace("\n", "\r\n") : normalized;
    }

    /**
     * 按原编码写回。
     * <p>
     * <b>必须用 REPORT 模式的 encoder</b>: {@code String#getBytes(charset)} 遇到编码表里没有的字符
     * (emoji、生僻字, 而原文件是 GBK)会<b>静默替换成 {@code ?}</b> —— 文件写成功、内容永久损坏,
     * 这是最难排查的一类故障。宁可报错让模型换一种写法。
     */
    private static byte[] encodeWith(String content, Decoded template) {
        String text = normalizeLineEndings(content, template.lineEnding());
        ByteBuffer encoded;
        try {
            encoded = template.charset().newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(text));
        } catch (CharacterCodingException e) {
            throw new BusinessException(400, "文件原编码为 " + template.charset().name()
                    + ", 无法表示要写入的字符(常见于 emoji 或生僻字, 也可能是复制进来的特殊符号)。"
                    + "请去掉这些字符, 或先让用户把该文件另存为 UTF-8 再改");
        }
        byte[] body = new byte[encoded.remaining()];
        encoded.get(body);
        if (!template.bom()) return body;
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        return withBom;
    }

    // ===== 内部: 杂项 =====

    private boolean looksBinary(Path file) {
        byte[] probe = new byte[BINARY_PROBE_BYTES];
        try (InputStream in = Files.newInputStream(file)) {
            int read = in.read(probe);
            return looksBinary(read <= 0 ? new byte[0] : Arrays.copyOf(probe, read));
        } catch (IOException e) {
            return true; // 读不了就当二进制处理, 不冒险
        }
    }

    /** 字节级二进制探测: 出现 NUL 即判定; 变更面板与读取走同一判据, 避免两处结论不一致 */
    static boolean looksBinary(byte[] probe) {
        for (byte b : probe) {
            if (b == 0) return true;
        }
        return false;
    }

    private byte[] readAll(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件失败: " + e.getMessage());
        }
    }

    private long sizeOf(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件大小失败: " + e.getMessage());
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String replaceFirst(String haystack, String needle, String replacement) {
        int idx = haystack.indexOf(needle);
        return idx < 0 ? haystack : haystack.substring(0, idx) + replacement + haystack.substring(idx + needle.length());
    }

    private static int countLines(String text) {
        return text.isEmpty() ? 0 : text.split("\n", -1).length;
    }

    private static boolean matchGlob(String name, String glob) {
        String regex = glob.replace(".", "\\.").replace("*", ".*").replace("?", ".");
        return name.matches("(?i)" + regex);
    }

    /** 变更摘要: 只回前若干行, 不回全文(全文在磁盘上, 需要可再 read) */
    private static String diffSnippet(String oldText, String newText) {
        List<String> oldLines = Arrays.asList(oldText.split("\n", -1));
        List<String> newLines = Arrays.asList(newText.split("\n", -1));
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String l : oldLines) {
            if (shown >= 10) break;
            sb.append("  - ").append(l).append('\n');
            shown++;
        }
        shown = 0;
        for (String l : newLines) {
            if (shown >= 10) break;
            sb.append("  + ").append(l).append('\n');
            shown++;
        }
        return sb.toString();
    }

    static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1024.0 / 1024.0);
    }
}
