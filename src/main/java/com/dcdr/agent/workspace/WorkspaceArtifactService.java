package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 产物清单(只读)。
 *
 * <h2>两个数据源</h2>
 * <ul>
 *   <li><b>开关开启</b>: 读 {@code workspace_artifacts} 声明表 —— 产物 = 模型明确交付的文件;</li>
 *   <li><b>开关关闭</b>: 回退到旧的 journal 推导({@code added && active}), 行为与升级前一致。</li>
 * </ul>
 * 两条路径的 DTO 是同一个, 前端不需要按开关分支。
 *
 * <h2>为什么不建"产物视图"再推导一次</h2>
 * 改动面板与产物列表回答的是两个问题("我动了什么" / "我该拿走什么")。旧实现把两者
 * 压在一条判据上, 结果是把随手新建的源码也算成交付物。现在共用的是<b>统计</b>
 * (增删行数直接取 {@link WorkspaceChangeService.FileChange}), 不是<b>集合</b>。
 *
 * <h2>为什么空间聚合按路径去重</h2>
 * 同一文件被两个会话先后声明时, 用户要的是"这个文件现在算不算交付物", 不是两张互相矛盾的卡。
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
    private final ArtifactRegistryService registry;
    private final WorkspaceProperties properties;
    private final WorkspacePathResolver resolver;

    /**
     * @param sessionTitle 会话标题(给用户认"这是哪次任务")
     * @param createdAt    最后一次写入的时间(ISO-8601)
     */
    public record Artifact(String sessionId, String sessionTitle, String path,
                           String createdAt, long bytes, boolean reverted, boolean exists) {
    }

    /**
     * 会话内的一条产出物(给对话框里的产物卡用)。
     *
     * <h2>为什么没有 kind / 预览类型</h2>
     * 扩展名到预览类型的映射只在前端维护一份({@code utils/artifact.js})。后端只给事实。
     *
     * @param id          稳定标识: {@code workspaceId::相对路径}; 重声明不换 id
     * @param changeType  added / modified / deleted / unchanged(与变更面板同一口径; 无改动记录为 unchanged)
     * @param active      交付声明是否仍有效(旧判据下表示"改动未被撤回")
     * @param opId        最后一次写入的操作 id; 前端拿它圈「本轮」产物
     * @param declaredAt  最近一次声明时间(ISO-8601); 排序与窗口过滤用它
     * @param exists      磁盘上此刻是否仍存在(实时判断, 与声明状态独立)
     */
    public record ArtifactItem(
            String id, String path, String name, long bytes,
            String changeType, boolean active, int added, int removed,
            boolean binary, boolean snapshotMissing,
            String opId, String updatedAt, long lastSeq,
            boolean exists, String source, String explanation,
            String declaredAt, boolean reverted) {
    }

    /** 会话产物列表: items + 是否因 200 条上限被截断 */
    public record ArtifactList(List<ArtifactItem> items, boolean truncated) {
    }

    // ===== 空间级聚合 =====

    /**
     * 空间产物聚合。
     * <p>
     * 开关开启时按归一化路径去重、取最近一次声明; 关闭时回退旧的 journal 推导
     * (首条 existed=false 且未撤回)。
     */
    public List<Artifact> list(WorkspaceEntity workspace, Integer days) {
        int window = clampDays(days);
        if (properties.getArtifactRegistry().isEnabled()) {
            return listDeclaredWorkspace(workspace, window);
        }
        return listDerivedWorkspace(workspace, window);
    }

    private List<Artifact> listDeclaredWorkspace(WorkspaceEntity workspace, int window) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(window);
        List<WorkspaceArtifactEntity> rows = registry.listWorkspaceSince(workspace.getId(), cutoff);
        if (rows.isEmpty()) return List.of();

        // rows 已按 updated_at 倒序: 每个 path_key 的第一条就是最近一次声明
        Map<String, WorkspaceArtifactEntity> latest = new LinkedHashMap<>();
        for (WorkspaceArtifactEntity row : rows) {
            latest.putIfAbsent(row.getPathKey(), row);
        }
        Map<String, String> titles = sessionTitles(latest.values().stream()
                .map(WorkspaceArtifactEntity::getSessionId).distinct().toList());

        List<Artifact> out = new ArrayList<>();
        for (WorkspaceArtifactEntity row : latest.values()) {
            String title = titles.get(row.getSessionId());
            // 会话已删除: 条目点了跳不过去, 不展示(与旧口径一致)
            if (title == null) continue;
            out.add(new Artifact(row.getSessionId(), title, row.getPath(),
                    iso(row.getUpdatedAt()), row.getBytes(), row.isReverted(), exists(workspace, row.getPath())));
            if (out.size() >= MAX_ITEMS) break;
        }
        return out;
    }

    private List<Artifact> listDerivedWorkspace(WorkspaceEntity workspace, int window) {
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

    // ===== 会话级清单 =====

    /**
     * 会话产物清单。
     *
     * @param days 回看天数; null 时默认 30
     */
    public ArtifactList listForSession(WorkspaceEntity workspace, String sessionId, Integer days) {
        int window = clampDays(days);
        if (properties.getArtifactRegistry().isEnabled()) {
            return listDeclared(workspace, sessionId, window);
        }
        return new ArtifactList(listDerived(workspace, sessionId), false);
    }

    private ArtifactList listDeclared(WorkspaceEntity workspace, String sessionId, int window) {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(window);
        List<WorkspaceArtifactEntity> rows = registry.listSession(sessionId);
        if (rows.isEmpty()) return new ArtifactList(List.of(), false);

        Map<String, WorkspaceChangeService.FileChange> changes = changesByKey(workspace, sessionId);
        Map<String, WorkspaceJournal.Entry> tails = journalTails(workspace, sessionId);

        long inWindow = rows.stream().filter(r -> !r.getUpdatedAt().isBefore(cutoff)).count();
        List<ArtifactItem> items = new ArrayList<>();
        for (WorkspaceArtifactEntity row : rows) {
            if (row.getUpdatedAt().isBefore(cutoff)) continue;
            if (items.size() >= MAX_ITEMS) break;
            items.add(toItem(workspace, row, changes.get(row.getPathKey()), tails.get(row.getPathKey())));
        }
        return new ArtifactList(items, inWindow > MAX_ITEMS);
    }

    /** 旧判据: 直接委托改动服务, 只丢掉 diff 正文 */
    private List<ArtifactItem> listDerived(WorkspaceEntity workspace, String sessionId) {
        WorkspaceChangeService.Changes changes = changeService.list(workspace, sessionId, null, 0, 0);
        if (changes.files().isEmpty()) return List.of();

        Map<String, WorkspaceJournal.Entry> tails = journalTails(workspace, sessionId);
        String prefix = workspace.getId() + "::";
        List<ArtifactItem> out = new ArrayList<>(changes.files().size());
        for (WorkspaceChangeService.FileChange f : changes.files()) {
            WorkspaceJournal.Entry tail = tails.get(keyOrNull(f.path()));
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
                    f.lastSeq(),
                    exists(workspace, f.path()),
                    "journal",
                    null,
                    tail == null ? null : tail.ts(),
                    !f.active()));
        }
        out.sort(Comparator.comparingLong(ArtifactItem::lastSeq).reversed());
        return out;
    }

    // ===== 内部 =====

    private ArtifactItem toItem(WorkspaceEntity workspace, WorkspaceArtifactEntity row,
                                WorkspaceChangeService.FileChange change, WorkspaceJournal.Entry tail) {
        String path = row.getPath();
        String updatedAt = tail != null ? tail.ts() : iso(row.getUpdatedAt());
        return new ArtifactItem(
                workspace.getId() + "::" + path,
                path,
                row.getName(),
                row.getBytes(),
                change == null ? "unchanged" : change.changeType(),
                !row.isReverted(),
                change == null ? 0 : change.added(),
                change == null ? 0 : change.removed(),
                change != null && change.binary(),
                change != null && change.snapshotMissing(),
                tail == null ? null : tail.opId(),
                updatedAt,
                tail == null ? 0L : tail.seq(),
                exists(workspace, path),
                row.getSource(),
                row.getExplanation(),
                iso(row.getUpdatedAt()),
                row.isReverted());
    }

    /** 按归一化路径索引改动记录; 解析不了的路径跳过(不因为一个怪文件名拖垮整个面板) */
    private Map<String, WorkspaceChangeService.FileChange> changesByKey(WorkspaceEntity workspace, String sessionId) {
        Map<String, WorkspaceChangeService.FileChange> out = new HashMap<>();
        WorkspaceChangeService.Changes changes = changeService.list(workspace, sessionId, null, 0, 0);
        if (changes == null) return out;
        for (WorkspaceChangeService.FileChange f : changes.files()) {
            String key = keyOrNull(f.path());
            if (key != null) out.put(key, f);
        }
        return out;
    }

    /** 该会话 journal 里每个路径的最后一条记录(按归一化路径索引) */
    private Map<String, WorkspaceJournal.Entry> journalTails(WorkspaceEntity workspace, String sessionId) {
        Map<String, WorkspaceJournal.Entry> out = new HashMap<>();
        try {
            for (WorkspaceJournal.Entry e : journal.read(workspace, sessionId)) {
                if (e.path() == null) continue;
                String key = keyOrNull(e.path());
                if (key != null) out.put(key, e);   // read 按 seq 升序, 最后一笔覆盖前面
            }
        } catch (Exception e) {
            log.warn("读取变更日志失败, 产物清单可能缺少时间与 opId: {}", e.getMessage());
        }
        return out;
    }

    /** 会话标题表: 展示"是哪次任务"用; 已删会话不会出现在结果里 */
    private Map<String, String> sessionTitles(List<String> sessionIds) {
        Map<String, String> out = new HashMap<>();
        if (sessionIds == null || sessionIds.isEmpty()) return out;
        for (SessionEntity s : sessionRepository.findAllById(sessionIds)) {
            out.put(s.getId(), s.getTitle());
        }
        return out;
    }

    private boolean exists(WorkspaceEntity workspace, String path) {
        try {
            return Files.exists(resolver.resolve(workspace, path, WorkspaceIntent.READ));
        } catch (BusinessException e) {
            return false;
        }
    }

    private static String keyOrNull(String path) {
        try {
            return ArtifactPathPolicy.keyOf(ArtifactPathPolicy.sanitize(path));
        } catch (BusinessException e) {
            return null;
        }
    }

    private static int clampDays(Integer days) {
        if (days == null) return DEFAULT_DAYS;
        return Math.max(1, Math.min(days, MAX_DAYS));
    }

    private static String iso(LocalDateTime time) {
        return time == null ? null : time.toString();
    }

    private static String nameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    /** 单个会话内的产物(旧判据; 与 docs/02-版本规划/V4.0-规划 第 8 节的历史口径一致) */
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
            out.add(new Artifact(sessionId, title, path, tail.ts(), tail.bytes(),
                    false, exists(workspace, path)));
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
