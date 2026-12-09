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
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 跨会话改动汇总(只读, V4.0 批 5)。
 *
 * <h2>为什么不复用产物接口</h2>
 * 产物({@link WorkspaceArtifactService})只认 {@code added}: 它回答"这个目录里哪些文件是这些任务
 * 造出来的"。而"最近改了什么"要包含 {@code modified} / {@code deleted} —— 一个只改不新建的会话
 * 在产物视图里完全不可见。两个问题不同, 为了省一个接口把语义揉在一起, 结果是两边都答不准。
 *
 * <h2>为什么直接用 journal, 不建汇总表</h2>
 * journal 是 append-only 的事实源。建派生表就要回答"写日志成功、写汇总失败怎么办"
 * "撤回之后汇总行怎么同步"——而单空间的条目只有几百级, 每次请求扫一遍目录完全够快。
 * 派生表省下的那点 IO 换不来这份一致性负担。
 *
 * <h2>只读</h2>
 * 不提供任何"在这里撤回"的入口。撤回是<b>会话粒度</b>的操作(要知道撤的是哪一轮、连带哪些
 * 后续记录), 跨会话汇总天然不知道"谁撤谁"——见 docs/03-设计与实现/03-工作区与本地文件操作设计 第 6.4 节。硬做只会得到
 * "点了撤回, 回滚了别人会话里改过的文件"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceActivityService {

    /** 默认回看 7 天: "最近改了什么"是扫一眼的场景, 不是月报 */
    private static final int DEFAULT_DAYS = 7;
    /** 上限 365 天: 再长的窗口扫全量日志已经不比翻产物列表便宜 */
    static final int MAX_DAYS = 365;

    /** 最多返回多少个会话分组 / 每组多少条 */
    private static final int MAX_SESSIONS = 50;
    private static final int MAX_ITEMS_PER_SESSION = 100;

    private final WorkspaceJournal journal;
    private final SessionRepository sessionRepository;

    /**
     * @param changeType added / modified / deleted
     * @param opId       操作 ID: 条目跳不到会话时靠它排查(比如会话已删但日志还在)
     */
    public record Item(String path, String changeType, String opId) {
    }

    /**
     * @param at 该会话内最后一次改动的时间(ISO-8601), 分组按它倒序
     */
    public record SessionActivity(String sessionId, String sessionTitle, String at, List<Item> items) {
    }

    public List<SessionActivity> list(WorkspaceEntity workspace, Integer days) {
        int window = clampDays(days);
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
            log.warn("列空间改动汇总失败: {}", e.getMessage());
            return List.of();
        }
        if (sessionIds.isEmpty()) return List.of();

        // 标题从 sessions 表取: 它是标题的唯一事实源(用户可改名), 并且"会话还在不在"必须
        // 和标题一起判 —— 已删会话的条目前端点了没有地方跳, 留着只是点不动的行
        Map<String, String> titles = new HashMap<>();
        for (SessionEntity s : sessionRepository.findAllById(sessionIds)) {
            titles.put(s.getId(), s.getTitle());
        }

        List<SessionActivity> out = new ArrayList<>();
        for (String sessionId : sessionIds) {
            String title = titles.get(sessionId);
            if (title == null) continue;
            SessionActivity activity = activityOf(workspace, sessionId, title, cutoff);
            if (activity != null) out.add(activity);
        }
        out.sort(Comparator.comparing(SessionActivity::at).reversed());
        return out.size() > MAX_SESSIONS ? new ArrayList<>(out.subList(0, MAX_SESSIONS)) : out;
    }

    /**
     * 单个会话的改动条目, 时间倒序; 窗口内没有改动返回 {@code null}(不进汇总)。
     * <p>
     * 已撤回 / 已失败的记录不计入: 前者文件已经不在了, 后者当初就没改动成功 ——
     * 把它们列进"最近改了什么"等于告诉用户一个不存在的现状。
     */
    private SessionActivity activityOf(WorkspaceEntity workspace, String sessionId,
                                       String title, Instant cutoff) {
        List<WorkspaceJournal.Entry> entries;
        try {
            entries = journal.read(workspace, sessionId);
        } catch (Exception e) {
            log.warn("读取变更日志失败, 跳过该会话汇总: {} ({})", sessionId, e.getMessage());
            return null;
        }
        if (entries.isEmpty()) return null;

        List<Timed> items = new ArrayList<>();
        // 同一个 (路径, opId) 只留一条: 递归删除会为一个 opId 写多条不同 path 的记录(要保留),
        // 但同一路径重复出现就是日志重放/重复写入, 列表里刷两条没有意义
        Set<String> seen = new HashSet<>();
        for (WorkspaceJournal.Entry e : entries) {
            if (e.path() == null) continue;
            if (!isActive(e.status())) continue;
            Instant at = parse(e.ts());
            if (at == null || at.isBefore(cutoff)) continue;
            String opId = e.opId() == null ? "" : e.opId();
            if (!seen.add(e.path() + "|" + opId)) continue;
            items.add(new Timed(at, new Item(e.path(), changeType(e), opId)));
        }
        if (items.isEmpty()) return null;

        items.sort(Comparator.comparing(Timed::at).reversed());
        List<Timed> capped = items.size() > MAX_ITEMS_PER_SESSION
                ? items.subList(0, MAX_ITEMS_PER_SESSION) : items;
        return new SessionActivity(sessionId, title, capped.get(0).at().toString(),
                capped.stream().map(Timed::item).toList());
    }

    /** 与 {@code WorkspaceChangeService#isActive} 同口径: begin 也算未撤销(文件很可能已被动过) */
    private static boolean isActive(String status) {
        return !"reverted".equals(status) && !"failed".equals(status);
    }

    /** 一条记录本身的动作类型, 不是"这个文件的净变化"(净变化由改动面板按会话算) */
    private static String changeType(WorkspaceJournal.Entry e) {
        if ("DELETE".equals(e.type()) || "DELETE_LINK".equals(e.type())) return "deleted";
        return e.existed() ? "modified" : "added";
    }

    /** 夹取: 超过 365 按 365, 非法(<=0)按 1 —— 不用 400, 用户多传一个天数不该让整页报错 */
    static int clampDays(Integer days) {
        if (days == null) return DEFAULT_DAYS;
        return Math.max(1, Math.min(days, MAX_DAYS));
    }

    private static Instant parse(String ts) {
        if (ts == null || ts.isBlank()) return null;
        try {
            return Instant.parse(ts);
        } catch (Exception e) {
            return null;
        }
    }

    private record Timed(Instant at, Item item) {
    }
}
