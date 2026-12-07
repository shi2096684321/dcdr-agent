package com.dcdr.agent.workspace;

import com.dcdr.agent.dto.FileVersionDtos.VersionItem;
import com.dcdr.agent.dto.FileVersionDtos.VersionList;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件版本历史(version-inspect V1) —— 把 journal 里某个路径的多次改动整理成"人看得懂的版本链"。
 *
 * <p><b>为什么按 opId 合并</b>: 递归删除一个目录会写 N 条记录共用一个 opId(见 WorkspaceJournal#begin 的
 * presetOpId)。界面上"一次操作"就该是一行, 拆成 N 行只会让用户以为删了 N 次。
 *
 * <p><b>纯只读</b>: 本服务不调用 journal.begin/commit/markReverted、trash.stash/putBlob/restore、
 * fileService.write/edit/delete。调用前后 journal 行数、blob 数、磁盘内容一律不变。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileVersionService {

    private final WorkspaceJournal journal;
    private final WorkspaceTrashService trash;
    private final WorkspaceFileService fileService;
    private final MessageRepository messageRepository;

    /**
     * 版本链 + 可选的单版 diff。
     *
     * @param selectedOpId 要算 diff 的版本; null/空表示只要列表
     */
    public VersionList versions(WorkspaceEntity workspace, String sessionId, String relPath, String selectedOpId) {
        List<WorkspaceJournal.Entry> entries = journal.read(workspace, sessionId);

        // 按 path 过滤, 失败记录不入链(当时没改动文件, 列出来只会让人以为出过事)
        Map<String, WorkspaceJournal.Entry> byOp = new LinkedHashMap<>();
        List<WorkspaceJournal.Entry> successful = new ArrayList<>();
        for (WorkspaceJournal.Entry e : entries) {
            if (!relPath.equals(e.path()) || "failed".equals(e.status())) continue;
            // 同一 opId 取最早那条代表该操作; journal.read 已按 seq 升序, 直接 putIfAbsent
            byOp.putIfAbsent(e.opId(), e);
            successful.add(e);
        }

        // 用户消息按 seq 升序; 版本按 ts 落入哪条消息的区间就归哪一轮(与 rewind 共用判定口径)
        List<MessageEntity> userTurns = new ArrayList<>();
        for (MessageEntity m : messageRepository.findBySessionIdOrderBySeqAsc(sessionId)) {
            if ("user".equals(m.getRole())) userTurns.add(m);
        }

        String currentOpId = successful.isEmpty() ? null : successful.get(successful.size() - 1).opId();
        List<VersionItem> items = new ArrayList<>(byOp.size());
        for (WorkspaceJournal.Entry e : byOp.values()) {
            String afterSha = e.afterSha();
            boolean available = snapshotAvailable(workspace, afterSha);
            TurnRef turn = turnOf(e.ts(), userTurns);
            items.add(new VersionItem(e.opId(), e.ts(), e.type(), afterSha, available,
                    e.opId().equals(currentOpId), turn.messageId(), turn.seq(), turn.preview()));
        }

        TextDiff.Result diff = null;
        if (selectedOpId != null && !selectedOpId.isBlank()) {
            diff = selectedDiff(workspace, relPath, selectedOpId, byOp);
        }
        return new VersionList(relPath, items, diff, selectedOpId);
    }

    /** 版本所属的对话轮次; 三个字段都为「没找到」时前端不显示撤回按钮 */
    private record TurnRef(String messageId, int seq, String preview) {
        private static final TurnRef NONE = new TurnRef(null, 0, null);
    }

    /**
     * 按 ts 找所属轮次: [该消息 createdAt - 1s, 下一条用户消息 createdAt)。
     * 用 SessionRewindService.belongsToTurn 判定下界, 与撤回共用同一口径, 避免两处漂移。
     */
    private TurnRef turnOf(String ts, List<MessageEntity> userTurns) {
        Instant entryTs;
        try {
            entryTs = Instant.parse(ts);
        } catch (Exception ex) {
            return TurnRef.NONE;
        }
        for (int i = 0; i < userTurns.size(); i++) {
            MessageEntity m = userTurns.get(i);
            Instant start = toInstant(m.getCreatedAt());
            if (!SessionRewindService.belongsToTurn(entryTs, start)) continue;
            Instant end = i + 1 < userTurns.size()
                    ? toInstant(userTurns.get(i + 1).getCreatedAt())
                    : Instant.MAX;
            if (!entryTs.isBefore(end)) continue;
            return new TurnRef(String.valueOf(m.getId()), m.getSeq(),
                    SessionRewindService.previewOf(m.getContent()));
        }
        return TurnRef.NONE;
    }

    private static Instant toInstant(LocalDateTime time) {
        return time == null ? Instant.EPOCH : time.atZone(ZoneId.systemDefault()).toInstant();
    }

    /** 快照可用性: 非法 sha(脏日志)也按不可用处理, 不能让一条坏记录拖垮整个版本链 */
    private boolean snapshotAvailable(WorkspaceEntity workspace, String sha) {
        if (sha == null || sha.isBlank()) return false;
        try {
            return trash.has(workspace, sha);
        } catch (RuntimeException e) {
            log.debug("版本快照不可用: sha={} ({})", sha, e.getMessage());
            return false;
        }
    }

    /**
     * 所选版本相对上一版的 diff。上一版 = 按 seq 排在所选记录之前、且不同 opId 的最后一条。
     * 快照缺失时返回 null(不伪造空 diff), 由前端标注「内容不可用」。
     */
    private TextDiff.Result selectedDiff(WorkspaceEntity workspace, String relPath,
                                         String selectedOpId, Map<String, WorkspaceJournal.Entry> byOp) {
        WorkspaceJournal.Entry selected = byOp.get(selectedOpId);
        if (selected == null || selected.afterSha() == null || selected.afterSha().isBlank()) return null;

        byte[] afterBytes = trash.readBlobOrNull(workspace, selected.afterSha());
        if (afterBytes == null) return null;

        // 上一版: 在过滤后的链里找 seq 紧邻且 opId 不同的那条
        WorkspaceJournal.Entry previous = null;
        for (WorkspaceJournal.Entry e : byOp.values()) {
            if (e.seq() >= selected.seq()) break;
            previous = e;
        }
        byte[] beforeBytes = previous == null || previous.afterSha() == null
                ? new byte[0]
                : trash.readBlobOrNull(workspace, previous.afterSha());
        if (beforeBytes == null) return null;

        String before;
        String after;
        try {
            before = fileService.decode(beforeBytes).text();
            after = fileService.decode(afterBytes).text();
        } catch (RuntimeException e) {
            log.debug("版本 diff 解码失败, 已跳过: path={} op={} ({})", relPath, selectedOpId, e.getMessage());
            return null;
        }
        return TextDiff.unified(before, after, WorkspaceChangeService.DEFAULT_CONTEXT,
                WorkspaceChangeService.maxLinesForFull());
    }
}
