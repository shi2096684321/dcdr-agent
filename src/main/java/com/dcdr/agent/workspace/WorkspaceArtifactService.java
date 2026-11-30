package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 空间级产物聚合(只读, V4.0 批 3)。
 *
 * <h2>产物怎么判定</h2>
 * 与第 8 节同一口径: 某个会话里这个文件<b>最早一条记录 existed=false</b>(原先不存在),
 * 且至少有一条记录未被撤回 —— 即 {@code changeType == added && active}。
 * 判定不复制一份到前端: 跨会话聚合时更不能"每个会话按会话内规则算一遍再拼",
 * 那样两个地方对同一个文件可能给出不同结论。
 *
 * <h2>数据从哪来</h2>
 * 变更日志是按会话一个 JSONL 文件({@code journal/<sessionId>.jsonl}), 这里枚举目录再逐个读。
 * 为什么不建一张"产物表": 日志已经是 append-only 的事实源, 再维护一份派生表就要处理
 * "写入失败/撤回后如何同步", 而产物的条数(单空间几百行级)根本不值得这份复杂度。
 *
 * <h2>为什么跳过已删除的会话</h2>
 * 会话删了之后日志仍在(它是可撤回性的证据), 但界面上的条目点了没有地方跳 ——
 * 留着只会变成一堆点不动的行。真要看历史文件, 目录里还在。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceArtifactService {

    /** 单次返回上限: 空间主页是"最近产出过什么", 不是导出报表 */
    private static final int MAX_ITEMS = 200;

    /** 默认回看天数 / 上限 */
    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 365;

    private final WorkspaceJournal journal;
    private final SessionRepository sessionRepository;
    private final WorkspaceChangeService changeService;

    /**
     * @param sessionTitle 会话标题(给用户认"这是哪次任务")
     * @param createdAt    最后一次写入的时间(ISO-8601)
     */
    public record Artifact(String sessionId, String sessionTitle, String path,
                           String createdAt, long bytes) {
    }

    /**
     * 会话内的一条产出物(给对话框里的产物卡用)。
     *
     * <h2>为什么没有 kind / 预览类型</h2>
     * 扩展名到预览类型的映射只在前端维护一份({@code utils/artifact.js})。后端给"事实"
     * (路径、大小、增删行数), 前端给"怎么展示" —— 两张扩展名表迟早会对不上。
     *
     * @param id          稳定标识: {@code workspaceId::相对路径}。相对路径挪目录仍有效,
     *                    绝对路径换个机器就废了
     * @param changeType  added / modified / deleted(与变更面板同一口径)
     * @param added       新增行数(二进制/无法对比时为 0)
     * @param removed     删除行数
     * @param snapshotMissing 改前快照已被回收区清理, 只能看全文
     * @param opId        最后一次写入的操作 id —— 前端拿它圈「本轮」产物,
     *                    刷新后仍能从 toolInvocations 复原, 不依赖内存状态
     * @param updatedAt   最后一次写入时间(ISO-8601)
     */
    public record ArtifactItem(
            String id, String path, String name, long bytes,
            String changeType, boolean active, int added, int removed,
            boolean binary, boolean snapshotMissing,
            String opId, String updatedAt, long lastSeq) {
    }

    public List<Artifact> list(WorkspaceEntity workspace, Integer days) {
        int window = days == null ? DEFAULT_DAYS : Math.max(1, Math.min(days, MAX_DAYS));
        Instant cutoff = Instant.now().minus(Duration.ofDays(window));
        Path dir = journal.journalDir(workspace);
        if (!Files.isDirectory(dir)) return List.of();

        List<String> sessionIds = new ArrayList<>();
        try (var stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".jsonl"))
                    .map(n -> n.substring(0, n.length() - ".jsonl".length()))
                    .forEach(sessionIds::add);
        } catch (IOException e) {
            log.warn("列空间产物失败: {}", e.getMessage());
            return List.of();
        }
        if (sessionIds.isEmpty()) return List.of();

        Map<String, String> titles = new HashMap<>();
        for (SessionEntity s : sessionRepository.findAllById(sessionIds)) {
            titles.put(s.getId(), s.getTitle());
        }

        List<Artifact> out = new ArrayList<>();
        for (String sessionId : sessionIds) {
            String title = titles.get(sessionId);
            // 会话已删除(或日志来自另一套部署): 条目跳不过去, 不展示
            if (title == null) continue;
            out.addAll(artifactsOf(workspace, sessionId, title, cutoff));
        }
        out.sort(Comparator.comparing(Artifact::createdAt).reversed());
        return out.size() > MAX_ITEMS ? new ArrayList<>(out.subList(0, MAX_ITEMS)) : out;
    }

    /**
     * 单个会话内的产出物清单(不含 diff 正文), 按最后一次动作倒序。
     *
     * <h2>为什么直接委托 {@link WorkspaceChangeService}</h2>
     * 产物卡要显示的「+12 −4」必须和变更面板对同一个文件给出的数字一致。如果这里自己
     * 再算一遍 diff, 两个面板迟早会出现"卡片写 +12、面板写 +13"这种事 —— 而用户没法解释。
     * 传 {@code contextLines=0 / maxLines=0} 只为了丢掉 diff 正文:
     * {@code TextDiff} 的增删行数是先统计再截断的, 因此统计值不受影响。
     *
     * <h2>为什么要再读一次 journal</h2>
     * {@code FileChange} 里没有 opId / bytes / 时间戳 —— 那些是"产物卡"的需求, 不是"变更"的语义,
     * 不该为了展示去撑大那个 record。日志本来就一次读进内存, 一个会话几十 KB, 代价可以忽略。
     */
    public List<ArtifactItem> listForSession(WorkspaceEntity workspace, String sessionId) {
        WorkspaceChangeService.Changes changes = changeService.list(workspace, sessionId, null, 0, 0);
        if (changes.files().isEmpty()) return List.of();

        Map<String, WorkspaceJournal.Entry> tailByPath = new HashMap<>();
        try {
            for (WorkspaceJournal.Entry e : journal.read(workspace, sessionId)) {
                if (e.path() == null) continue;
                tailByPath.put(e.path(), e);   // read 按 seq 升序, 最后一笔覆盖前面
            }
        } catch (Exception e) {
            log.warn("读取变更日志失败, 产物清单可能缺少时间与 opId: {}", e.getMessage());
        }

        String prefix = workspace.getId() + "::";
        List<ArtifactItem> out = new ArrayList<>(changes.files().size());
        for (WorkspaceChangeService.FileChange f : changes.files()) {
            WorkspaceJournal.Entry tail = tailByPath.get(f.path());
            out.add(new ArtifactItem(
                    prefix + f.path(),
                    f.path(),
                    nameOf(f.path()),
                    tail == null ? 0L : tail.bytes(),
                    f.changeType(),
                    f.active(),
                    f.added(),
                    f.removed(),
                    f.binary(),
                    f.snapshotMissing(),
                    tail == null ? null : tail.opId(),
                    tail == null ? null : tail.ts(),
                    f.lastSeq()));
        }
        out.sort(Comparator.comparingLong(ArtifactItem::lastSeq).reversed());
        return out;
    }

    private static String nameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /** 单个会话内的产物(与 docs/24 第 8 节同一判据) */
    private List<Artifact> artifactsOf(WorkspaceEntity workspace, String sessionId,
                                       String title, Instant cutoff) {
        List<WorkspaceJournal.Entry> entries;
        try {
            entries = journal.read(workspace, sessionId);
        } catch (Exception e) {
            log.warn("读取变更日志失败, 跳过该会话产物: {} ({})", sessionId, e.getMessage());
            return List.of();
        }
        if (entries.isEmpty()) return List.of();

        // 按路径归并: 第一条决定"原先存在吗", 最后一条给出时间与体积, 中间任意一条决定"还活着吗"
        Map<String, WorkspaceJournal.Entry> first = new LinkedHashMap<>();
        Map<String, WorkspaceJournal.Entry> last = new HashMap<>();
        Map<String, Boolean> active = new HashMap<>();
        for (WorkspaceJournal.Entry e : entries) {
            if (e.path() == null) continue;
            first.putIfAbsent(e.path(), e);
            last.put(e.path(), e);
            active.merge(e.path(), isActive(e.status()), (a, b) -> a || b);
        }

        List<Artifact> out = new ArrayList<>();
        for (Map.Entry<String, WorkspaceJournal.Entry> e : first.entrySet()) {
            String path = e.getKey();
            if (e.getValue().existed()) continue;          // 改过 / 删过: 不是产物
            if (!Boolean.TRUE.equals(active.get(path))) continue; // 建了又撤回: 已经不存在了
            WorkspaceJournal.Entry tail = last.get(path);
            Instant at = parse(tail.ts());
            if (at == null || at.isBefore(cutoff)) continue;
            out.add(new Artifact(sessionId, title, path, tail.ts(), tail.bytes()));
        }
        return out;
    }

    /** 与 {@code WorkspaceChangeService#isActive} 同口径: begin 也算未撤销(文件很可能已被动过) */
    private static boolean isActive(String status) {
        return !"reverted".equals(status) && !"failed".equals(status);
    }

    private static Instant parse(String ts) {
        if (ts == null || ts.isBlank()) return null;
        try {
            return Instant.parse(ts);
        } catch (Exception e) {
            return null;
        }
    }
}
