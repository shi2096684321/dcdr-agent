package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.longterm.LongTermMemoryService;
import com.dcdr.agent.agent.session.MessageVisibility;
import com.dcdr.agent.agent.todo.TodoService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.MessageRepository;
import com.dcdr.agent.repository.SessionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.*;

/**
 * 会话撤回(V3.3 F-49 §6.4) —— L2 单轮 / L3 整会话。
 * <p>
 * 一次撤回要同时处理三样东西, 缺一样用户就会觉得"撤了个寂寞":
 * <ol>
 *   <li><b>文件</b>: 按变更日志把每个 path 恢复到该轮之前的状态(每 path 只取最早的 before)</li>
 *   <li><b>消息</b>: 删除该消息及其之后的全部消息(按 seq, 不按时间 —— 同毫秒会把边界消息带走)</li>
 *   <li><b>标记</b>: 日志里这些 op 记为 reverted, 重复撤回直接返回"已撤回"</li>
 * </ol>
 * <p>
 * <b>冲突检测是硬要求</b>: 用户可能在这一轮之后、点撤回之前自己在 IDE 里改了文件。
 * 无脑回滚 = 覆盖他的手改, 比不撤回更糟。执行时比对当前文件 sha 与范围内<b>该 path 最后一条</b>
 * 记录的 afterSha, 不一致就跳过并单独报告, 且<b>不提供"强制覆盖"选项</b>(实现在 {@link WorkspaceRollbackApplier})。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SessionRewindService {

    private final SessionRepository sessionRepository;
    private final MessageRepository messageRepository;
    private final WorkspaceService workspaceService;
    private final WorkspaceJournal journal;
    /** 日志记录 → 磁盘的回滚执行器: 四个入口(L1/L2/L3/按文件)共用, 本类只决定"撤什么" */
    private final WorkspaceRollbackApplier rollbackApplier;
    private final LongTermMemoryService memoryService;
    /** V4.0 批 2: 撤回对话 = 那段没发生过, 它维护的任务清单也必须一起退掉 */
    private final TodoService todoService;

    /** 撤回范围 */
    public enum Scope {
        /** 只回滚文件, 保留对话 */
        FILES,
        /** 文件 + 消息 */
        ALL
    }

    /**
     * 撤回结果。
     *
     * @param reverted          已回滚的路径
     * @param skipped           因冲突或校验失败而跳过的路径(附原因, 必须在前端展示 —— 静默跳过等于骗人)
     * @param messagesDeleted   删除的消息条数
     * @param memoriesArchived  归档的长期记忆条数(撤回对话时同步清理, 否则模型仍"记得"被撤回的内容)
     */
    public record Report(List<String> reverted, List<WorkspaceRollbackApplier.Skipped> skipped,
                         int messagesDeleted, int memoriesArchived) {
    }

    /** 可撤回点: 每条用户消息一个, 供前端在消息旁显示"撤回此轮" */
    public record Checkpoint(String messageId, int seq, String preview, boolean rewindable) {
    }

    /**
     * 用户消息摘要: 折叠空白 + 截到 40 字。
     * <p>版本列表与撤回点列表显示同一条消息时必须长得一样 —— 两处各写一份，改一处就会漂移。
     */
    public static String previewOf(String content) {
        String preview = content == null ? "" : content.replaceAll("\\s+", " ").trim();
        return preview.length() > 40 ? preview.substring(0, 40) + "…" : preview;
    }

    /**
     * journal 条目是否属于某轮: ts 不早于「消息创建时刻 - 1 秒」。
     * <p>1 秒误差是因为日志写入与消息落库的先后不保证严格有序(版本列表与 rewind 共用这一口径)。
     */
    public static boolean belongsToTurn(Instant entryTs, Instant messageCreatedAt) {
        return entryTs != null && messageCreatedAt != null && !entryTs.isBefore(messageCreatedAt.minusSeconds(1));
    }

    /** 列出可撤回点 */
    public List<Checkpoint> checkpoints(String sessionId, String userId, boolean isAdmin) {
        SessionEntity session = requireSession(sessionId, userId, isAdmin);
        List<MessageEntity> messages = messageRepository.findBySessionIdOrderBySeqAsc(sessionId);
        boolean hasWorkspace = session.getWorkspaceId() != null && !session.getWorkspaceId().isBlank();

        List<Checkpoint> result = new ArrayList<>();
        for (MessageEntity m : messages) {
            if (!"user".equals(m.getRole())) continue;
            result.add(new Checkpoint(String.valueOf(m.getId()), m.getSeq(), previewOf(m.getContent()), hasWorkspace));
        }
        return result;
    }

    /** 兼容按数据库 id 定位的既有调用方(文件版本列表 / 单测); 注解放在入口上, 自调用不走代理 */
    @Transactional
    public Report rewind(String sessionId, String messageId, Scope scope) {
        return rewind(sessionId, messageId, scope, null);
    }

    /**
     * 执行撤回。
     *
     * @param messageId 撤回起点: 该消息及其之后的一切都退回
     * @param scope     FILES 只回滚文件; ALL 文件 + 消息
     * @param seq       会话内序号, 非 null 时优先用它定位锚点 —— 消息列表的 id 是
     *                  {@code sessionId_seq} 合成值, 不能直接当数据库主键解析
     */
    @Transactional
    public Report rewind(String sessionId, String messageId, Scope scope, Integer seq) {
        SessionEntity session = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(404, "会话不存在: " + sessionId));

        MessageEntity anchor;
        if (seq != null) {
            anchor = messageRepository.findBySessionIdAndSeq(sessionId, seq)
                    .orElseThrow(() -> new BusinessException(404, "消息不存在: seq=" + seq));
        } else {
            // 文件版本列表等入口拿到的是真实数据库 id, 保持原路径
            try {
                anchor = messageRepository.findById(Long.parseLong(messageId))
                        .orElseThrow(() -> new BusinessException(404, "消息不存在: " + messageId));
            } catch (NumberFormatException e) {
                throw new BusinessException(400, "非法的消息 ID: " + messageId);
            }
            if (!sessionId.equals(anchor.getSessionId())) {
                throw new BusinessException(404, "消息不属于该会话: " + messageId);
            }
        }

        List<String> reverted = new ArrayList<>();
        List<WorkspaceRollbackApplier.Skipped> skipped = new ArrayList<>();
        int messagesDeleted = 0;
        int memoriesArchived = 0;

        if (session.getWorkspaceId() != null && !session.getWorkspaceId().isBlank()) {
            WorkspaceEntity workspace = workspaceService.requireOwned(session.getWorkspaceId(), session.getUserId(), true);
            rewindFiles(workspace, sessionId, anchor, reverted, skipped);
        }

        if (scope == Scope.ALL) {
            // 实际删的是该 seq 之后的全部行(含隐藏的工具往返), 但报告给用户的必须是"可见条数":
            // 一轮对话在库里有 4~8 行, 界面上只有 2 个气泡, 按行数报会让人以为删错了东西
            long rows = messageRepository.countBySessionIdAndSeqGreaterThanEqual(sessionId, anchor.getSeq());
            messagesDeleted = countVisibleFrom(sessionId, anchor.getSeq());
            if (rows > 0) {
                messageRepository.deleteBySessionIdAndSeqGreaterThanEqual(sessionId, anchor.getSeq());
                // 清单只按 sessionId 存, 不随消息消失: 撤回了对话却留着它, 进度条会继续描述
                // 一段"没发生过"的对话(与重新生成同一个症状)
                todoService.clear(sessionId);
            }
            // 撤回对话 = 宣告"这段对话没发生过", 那么它沉淀出来的记忆也必须一起退掉:
            // 文件回滚了、消息删了, 但模型下一轮还能从记忆池里捞到结论 —— 用户会直接感到"没撤干净"。
            // 放在删消息之后执行: 归档本身不依赖消息是否还在, 但失败时要保证消息这条主链路已经完成。
            memoriesArchived = memoryService.archiveBySession(session.getUserId(), sessionId, anchor.getSeq());
        }

        log.info("会话撤回完成: session={}, anchor={}, files={}, skipped={}, messages={}, memories={}",
                sessionId, messageId, reverted.size(), skipped.size(), messagesDeleted, memoriesArchived);
        return new Report(reverted, skipped, messagesDeleted, memoriesArchived);
    }

    /**
     * L1 单操作撤销: 把某一次工具调用造成的文件改动单独回滚, 不动对话与其它操作。
     * <p>
     * 与整轮撤回的区别只在与粒度和边界: 这里日志条目直接按 {@code opId} 定位, 不按消息时间切分,
     * 因此一轮里改了 5 个文件, 用户也能只退掉其中 1 个。
     * <p>
     * <b>回滚本身仍可回滚</b>: 撤销一次写入, 当前内容会先进回收区; 撤销一次删除, 文件从回收区回来。
     * 唯一不可逆的是"回滚到新建前" —— 那个文件进回收区, 需要时仍能手工捞回。
     *
     * @param opId 日志中的操作 ID(由工具结果携带, 前端从工具调用项上发起)
     */
    @Transactional
    public Report undoOperation(String sessionId, String opId, String userId, boolean isAdmin) {
        if (opId == null || opId.isBlank()) {
            throw new BusinessException(400, "请提供要撤销的 operationId");
        }
        SessionEntity session = requireSession(sessionId, userId, isAdmin);
        if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
            throw new BusinessException(400, "本会话未绑定工作区, 没有可撤销的文件操作");
        }
        WorkspaceEntity workspace = workspaceService.requireOwned(session.getWorkspaceId(), session.getUserId(), true);

        List<WorkspaceJournal.Entry> targets = new ArrayList<>();
        for (WorkspaceJournal.Entry e : journal.read(workspace, sessionId)) {
            if (opId.equals(e.opId())) targets.add(e);
        }
        if (targets.isEmpty()) {
            throw new BusinessException(404, "找不到该操作记录: " + opId + "(可能已过期清理)");
        }

        List<String> reverted = new ArrayList<>();
        List<WorkspaceRollbackApplier.Skipped> skipped = new ArrayList<>();
        int applicable = 0;
        for (WorkspaceJournal.Entry e : targets) {
            if ("reverted".equals(e.status())) {
                skipped.add(new WorkspaceRollbackApplier.Skipped(e.path(), "该操作已撤销过"));
                continue;
            }
            // 失败的操作没改动文件, 标成 reverted 只会让日志与事实不符
            if ("failed".equals(e.status())) {
                skipped.add(new WorkspaceRollbackApplier.Skipped(e.path(), "该操作当时就失败了, 文件未被改动"));
                continue;
            }
            applicable++;
            // L1 只退这一次操作, 期望现状就是它自己写完之后的样子
            rollbackApplier.applyEntry(workspace, e, e.afterSha(), reverted, skipped);
        }

        // 只有在"该 op 涉及的全部路径都回滚成功"时才标记 reverted。
        // 递归删除是 N 条记录共用一个 opId: 若只成功 1 条就整片标记, 剩下 N-1 个文件就永久失去撤销入口。
        if (applicable > 0 && reverted.size() == applicable) {
            journal.markReverted(workspace, sessionId, List.of(opId));
        }
        log.info("单操作撤销: session={}, op={}, reverted={}, skipped={}",
                sessionId, opId, reverted.size(), skipped.size());
        return new Report(reverted, skipped, 0, 0);
    }

    /**
     * L3 会话级撤回: 把本会话的全部改动退回起点(等价于对第一轮执行 L2)。
     * <p>
     * <b>不依赖"必须存在用户消息"</b>: 这个动作的语义是"把这个会话造成的所有文件改动退回去",
     * 与对话里有没有消息无关。早先的实现复用 {@link #rewind} 并拿最早一条用户消息当锚点,
     * 结果在"会话刚建、消息还没落库"或"消息被清过"时直接报错 —— 明明有文件改动却撤不了。
     * 现在按日志全量回滚, 消息只在 {@code scope=ALL} 时才动。
     */
    @Transactional
    public Report rewindAll(String sessionId, String userId, boolean isAdmin, Scope scope) {
        SessionEntity session = requireSession(sessionId, userId, isAdmin);
        if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
            throw new BusinessException(400, "本会话未绑定工作区, 没有可回滚的文件改动");
        }
        WorkspaceEntity workspace = workspaceService.requireOwned(session.getWorkspaceId(), session.getUserId(), true);

        List<String> reverted = new ArrayList<>();
        List<WorkspaceRollbackApplier.Skipped> skipped = new ArrayList<>();
        List<WorkspaceJournal.Entry> active = new ArrayList<>();
        for (WorkspaceJournal.Entry e : journal.read(workspace, sessionId)) {
            if (!"reverted".equals(e.status()) && !"failed".equals(e.status())) active.add(e);
        }
        rollbackApplier.applyEarliest(workspace, sessionId, active, reverted, skipped);

        int messagesDeleted = 0;
        int memoriesArchived = 0;
        if (scope == Scope.ALL) {
            // 与 L2 同一口径: 删的是全部行, 但报告只数用户看得见的气泡
            long rows = messageRepository.countBySessionIdAndSeqGreaterThanEqual(sessionId, 0);
            messagesDeleted = countVisibleFrom(sessionId, 0);
            if (rows > 0) {
                messageRepository.deleteBySessionIdAndSeqGreaterThanEqual(sessionId, 0);
                // 整会话撤回同理: 对话清空了, 清单不该还挂在界面上
                todoService.clear(sessionId);
            }
            memoriesArchived = memoryService.archiveBySession(session.getUserId(), sessionId, 0);
        }

        log.info("会话级撤回: session={}, files={}, skipped={}, messages={}, memories={}",
                sessionId, reverted.size(), skipped.size(), messagesDeleted, memoriesArchived);
        return new Report(reverted, skipped, messagesDeleted, memoriesArchived);
    }

    /**
     * 按文件撤销: 把某个路径上所有未撤销的改动一次性退回"这个文件最早被碰之前"。
     * <p>
     * <b>为什么要把整条链一起退, 而不是只退最后一次</b>: 一轮里同一个文件被改 3 次, 界面上只有
     * 一行"这个文件变了"。若只退最后一次, 用户点完发现文件仍是改过的样子 —— 他无法理解为什么。
     * 语义上"这一行代表这个文件的变化", 撤销就该把它退回到变化之前。
     * <p>
     * 回滚仍然复用 {@link WorkspaceRollbackApplier#applyEntry}: 取<b>最早</b>那条记录作为目标状态, 与 L2 的算法完全一致。
     */
    @Transactional
    public Report undoPath(String sessionId, String relPath, String userId, boolean isAdmin) {
        if (relPath == null || relPath.isBlank()) {
            throw new BusinessException(400, "请提供要撤销的文件路径");
        }
        SessionEntity session = requireSession(sessionId, userId, isAdmin);
        if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
            throw new BusinessException(400, "本会话未绑定工作区, 没有可撤销的文件操作");
        }
        WorkspaceEntity workspace = workspaceService.requireOwned(session.getWorkspaceId(), session.getUserId(), true);

        List<WorkspaceJournal.Entry> active = new ArrayList<>();
        for (WorkspaceJournal.Entry e : journal.read(workspace, sessionId)) {
            if (!relPath.equals(e.path())) continue;
            if ("reverted".equals(e.status()) || "failed".equals(e.status())) continue;
            active.add(e);
        }
        if (active.isEmpty()) {
            throw new BusinessException(409, "该文件没有待撤销的改动: " + relPath);
        }

        List<String> reverted = new ArrayList<>();
        List<WorkspaceRollbackApplier.Skipped> skipped = new ArrayList<>();
        // 与 L2/L3 同一套回滚逻辑: 取该路径最早的那条记录作为目标状态
        rollbackApplier.applyEarliest(workspace, sessionId, active, reverted, skipped);
        log.info("按文件撤销: session={}, path={}, reverted={}, skipped={}",
                sessionId, relPath, reverted.size(), skipped.size());
        return new Report(reverted, skipped, 0, 0);
    }

    // ===== 内部 =====

    private void rewindFiles(WorkspaceEntity workspace, String sessionId, MessageEntity anchor,
                             List<String> reverted, List<WorkspaceRollbackApplier.Skipped> skipped) {
        List<WorkspaceJournal.Entry> entries = journal.read(workspace, sessionId);
        if (entries.isEmpty()) return;

        Instant boundary = toInstant(anchor.getCreatedAt());

        List<WorkspaceJournal.Entry> scoped = new ArrayList<>();
        for (WorkspaceJournal.Entry e : entries) {
            // 已撤销 / 当时就失败的一律不入集合: 失败的操作没改动文件, 它的 afterSha 是没落盘的
            // 中间态, 一旦被当成"范围内最后一条"会把整个 path 误判成冲突(与 L1/L3 同一口径)
            if ("reverted".equals(e.status()) || "failed".equals(e.status())) continue;
            Instant ts;
            try {
                ts = Instant.parse(e.ts());
            } catch (Exception ex) {
                continue;
            }
            // 与版本列表共用同一判定口径(含 1 秒误差的理由见 belongsToTurn)
            if (!belongsToTurn(ts, boundary)) continue;
            scoped.add(e);
        }
        rollbackApplier.applyEarliest(workspace, sessionId, scoped, reverted, skipped);
    }

    /**
     * 本会话 seq >= fromSeq 的<b>用户可见</b>消息条数。
     * <p>
     * 撤回提示里的"删除 N 条消息"必须与界面上消失的气泡数一致: 每轮 agentic 工具往返都会落库
     * {@code assistant(tool_calls)} 与 tool 结果各一行, 而它们在消息列表里是隐藏的
     * (判定见 {@link MessageVisibility})。按行数报会让人以为删掉了别的对话。
     */
    private int countVisibleFrom(String sessionId, int fromSeq) {
        int visible = 0;
        for (MessageEntity m : messageRepository.findBySessionIdOrderBySeqAsc(sessionId)) {
            if (m.getSeq() >= fromSeq && MessageVisibility.isVisible(m)) visible++;
        }
        return visible;
    }

    private SessionEntity requireSession(String sessionId, String userId, boolean isAdmin) {
        SessionEntity s = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new BusinessException(404, "会话不存在: " + sessionId));
        if (!isAdmin && userId != null && !userId.equals(s.getUserId())) {
            throw new BusinessException(404, "会话不存在: " + sessionId);
        }
        return s;
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null
                ? Instant.EPOCH
                : time.atZone(ZoneId.systemDefault()).toInstant();
    }
}
