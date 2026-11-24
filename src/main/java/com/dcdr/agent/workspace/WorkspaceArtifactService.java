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

    /**
     * @param sessionTitle 会话标题(给用户认"这是哪次任务")
     * @param createdAt    最后一次写入的时间(ISO-8601)
     */
    public record Artifact(String sessionId, String sessionTitle, String path,
                           String createdAt, long bytes) {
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
