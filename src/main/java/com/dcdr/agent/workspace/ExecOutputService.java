package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.ExecOutputEntity;
import com.dcdr.agent.repository.ExecOutputRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 命令输出留存(V4.0 批 2)。
 *
 * <h2>与回灌输出的区别</h2>
 * 回灌给模型的那份按 {@code max-output-chars}（默认 8000）截断 —— 模型读不完也不需要读完；
 * 这里存的是**给用户查的**那份，上限 {@code max-saved-chars}（默认 64K），保留头 20% + 尾 80%。
 * 两个口径分开，是因为"模型需要看多少"和"用户三天后要查哪一行报错"根本不是同一件事。
 *
 * <h2>搜索为什么在内存里做</h2>
 * 输出正文是 TEXT 列，按 {@code like '%q%'} 检索在 PostgreSQL 上会全表扫，而单会话的输出条数
 * 本来就是个位到十位级（每次命令一条）。取最近 N 条再过滤，代价更小也更可控 ——
 * 真要全库检索，应该上全文索引，那是另一件事。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExecOutputService {

    /** 列表默认返回条数 / 上限 */
    private static final int DEFAULT_LIMIT = 50;
    private static final int MAX_LIMIT = 200;

    /** 预览片段的字符数（列表里给一眼，不展开正文） */
    private static final int PREVIEW_CHARS = 200;

    private final ExecOutputRepository repository;
    private final WorkspaceProperties properties;

    /** 列表项：不带正文，只给一眼预览 */
    public record ExecOutputView(Long id, String command, int exitCode, boolean timedOut,
                                 long durationMs, LocalDateTime createdAt, String preview) {
    }

    /** 详情：带完整留存正文 */
    public record ExecOutputDetail(ExecOutputView summary, String outputText, boolean truncated) {
    }

    /**
     * 留存一条输出。
     * <p>失败必须静默：输出留存是"事后可查"的增强，它挂了不该让一条已经跑完的命令变成失败。
     *
     * @return 记录 ID；未开启留存或保存失败时返回 {@code null}
     */
    public Long save(String sessionId, String workspaceId, String command,
                     int exitCode, boolean timedOut, long durationMs, String fullText) {
        WorkspaceProperties.ExecConfig config = properties.getExec();
        if (!config.isPersistOutput()) return null;
        if (sessionId == null || sessionId.isBlank()) {
            // 自动链路（定时任务）也会走到这里, 它们有会话 ID; 真没有就只是不存, 不影响执行
            return null;
        }
        try {
            ExecOutputEntity e = new ExecOutputEntity();
            e.setSessionId(sessionId);
            e.setWorkspaceId(workspaceId);
            e.setCommand(clip(command, 2000));
            e.setExitCode(exitCode);
            e.setTimedOut(timedOut);
            e.setDurationMs(durationMs);
            String saved = capForStorage(fullText, config.getMaxSavedChars());
            e.setOutputText(saved);
            e.setTruncated(saved.length() < (fullText == null ? 0 : fullText.length()));
            e.setCreatedAt(LocalDateTime.now());
            return repository.save(e).getId();
        } catch (Exception ex) {
            log.warn("命令输出留存失败(不影响执行): session={}, err={}", sessionId, ex.getMessage());
            return null;
        }
    }

    /** 会话内最近 N 条；q 非空时按命令/正文做包含匹配（大小写不敏感） */
    @Transactional(readOnly = true)
    public List<ExecOutputView> list(String sessionId, String q, int limit) {
        if (sessionId == null || sessionId.isBlank()) return List.of();
        int cap = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return repository.findBySessionIdOrderByCreatedAtDesc(sessionId).stream()
                .filter(e -> needle.isEmpty()
                        || contains(e.getCommand(), needle)
                        || contains(e.getOutputText(), needle))
                .limit(cap)
                .map(e -> new ExecOutputView(e.getId(), e.getCommand(), e.getExitCode(),
                        e.isTimedOut(), e.getDurationMs(), e.getCreatedAt(),
                        clip(e.getOutputText(), PREVIEW_CHARS)))
                .toList();
    }

    /** 详情；跨会话读不到（归属即不存在） */
    @Transactional(readOnly = true)
    public ExecOutputDetail get(String sessionId, Long id) {
        ExecOutputEntity e = repository.findByIdAndSessionId(id, sessionId)
                .orElseThrow(() -> new BusinessException(404, "命令输出不存在: " + id));
        ExecOutputView summary = new ExecOutputView(e.getId(), e.getCommand(), e.getExitCode(),
                e.isTimedOut(), e.getDurationMs(), e.getCreatedAt(),
                clip(e.getOutputText(), PREVIEW_CHARS));
        return new ExecOutputDetail(summary, e.getOutputText(), e.isTruncated());
    }

    /** 清理过期留存（由定时任务调用）；返回删除条数 */
    @Transactional
    public int purgeOlderThan(int retentionDays) {
        if (retentionDays <= 0) return 0;
        try {
            return repository.deleteOlderThan(LocalDateTime.now().minusDays(retentionDays));
        } catch (Exception e) {
            log.warn("清理过期命令输出失败: {}", e.getMessage());
            return 0;
        }
    }

    /**
     * 落库截断：头 20% + 尾 80%。
     * <p>尾部权重更高是刻意的：报错结论几乎总在最后几行，头尾各半会让"关键那行"被切掉。
     */
    static String capForStorage(String text, int maxChars) {
        if (text == null) return "";
        if (maxChars <= 0 || text.length() <= maxChars) return text;
        int tail = (int) (maxChars * 0.8);
        int head = maxChars - tail;
        return text.substring(0, head)
                + "\n…(输出过长, 已省略中间 " + (text.length() - maxChars) + " 字符; 以下为结尾部分)\n"
                + text.substring(text.length() - tail);
    }

    private static boolean contains(String text, String lowerNeedle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(lowerNeedle);
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
