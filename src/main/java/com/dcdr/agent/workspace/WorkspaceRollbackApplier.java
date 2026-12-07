package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 journal 记录应用回磁盘(V3.3 F-49 §6.4 的回滚执行器) —— 从 {@link SessionRewindService} 拆出。
 * <p>
 * 分工: {@code SessionRewindService} 决定"撤什么"(锚点轮次、消息、长期记忆、任务清单),
 * 这里只决定"怎么撤"(每 path 取哪条记录、冲突检测、快照恢复、op 标记)。L1/L2/L3/按文件四个入口
 * 共用这一套执行逻辑, 差别只在"传进来哪些记录"。
 * <p>
 * <b>冲突检测是这里唯一真正危险的地方</b>: 用户在 agent 改完之后、点撤销之前自己在 IDE 里动了
 * 同一个文件。无脑覆盖 = 抹掉他的手改, 比不撤销更糟, 因此所有冲突一律跳过并报告, 不提供"强制覆盖"。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WorkspaceRollbackApplier {

    private final WorkspaceJournal journal;
    private final WorkspacePathResolver pathResolver;
    private final WorkspaceFileService fileService;

    /** 跳过项: 路径 + 原因(必须在前端展示 —— 静默跳过等于骗人) */
    public record Skipped(String path, String reason) {
    }

    /**
     * 每个 path 只回滚到<b>最早</b>那条记录的状态, 然后按 opId 决定哪些 op 可以标记 reverted。
     * <p>
     * L2(单轮) 与 L3(整会话) 共用这一段: 两者的差别只在"选哪些记录"(时间边界 vs 全部),
     * 不在"怎么回滚"。
     * <p>
     * <b>目标状态与期望现状必须来自两条不同的记录</b>: 回滚到哪由<b>最早</b>那条的 beforeSha 决定
     * (范围覆盖"该轮及其之后", 只有最早那条的 before 才是撤到"这一轮之前"的样子); 而"磁盘现在
     * 这份内容该是什么样"由<b>最后</b>那条的 afterSha 决定 —— agent 后几轮改过的文件, 现状自然是
     * 最后一条的 afterSha。两者混用会让"撤较早轮次"把 agent 自己的改动误判成用户手改而全片跳过
     * (现象: 撤第 1 轮没反应, 只能从最后一轮一轮轮往前撤)。
     */
    public void applyEarliest(WorkspaceEntity workspace, String sessionId, List<WorkspaceJournal.Entry> entries,
                              List<String> reverted, List<Skipped> skipped) {
        if (entries.isEmpty()) return;

        // 一轮里改 5 次, 要回到最初始那份
        Map<String, WorkspaceJournal.Entry> earliest = new LinkedHashMap<>();
        Map<String, WorkspaceJournal.Entry> latest = new LinkedHashMap<>();
        for (WorkspaceJournal.Entry e : entries) {
            earliest.merge(e.path(), e, (a, b) -> a.seq() <= b.seq() ? a : b);
            latest.merge(e.path(), e, (a, b) -> a.seq() >= b.seq() ? a : b);
        }

        // 先逐 path 回滚: 目标取最早那条(before 状态), 期望现状取最后那条(afterSha)
        for (Map.Entry<String, WorkspaceJournal.Entry> item : earliest.entrySet()) {
            WorkspaceJournal.Entry e = item.getValue();
            WorkspaceJournal.Entry last = latest.get(e.path());
            applyEntry(workspace, e, last == null ? e.afterSha() : last.afterSha(), reverted, skipped);
        }

        // 再按 opId 结算"能否标记 reverted": 一个 path 回到窗口之前的状态, 意味着窗口内所有作用于
        // 它的 op 都失效了 —— 只标记最早那条会把后几轮的 op 留在"进行中", 改动面板继续显示这个文件,
        // 下一次撤回还会拿对不上的 afterSha 把它判成"外部修改"。
        // 递归删除是 N 条记录共用一个 opId: 只要有一个 path 被冲突跳过, 整片就不能标记, 否则剩下
        // 那些再也撤不回来。
        Set<String> revertedPaths = new HashSet<>(reverted);
        Map<String, int[]> stat = new LinkedHashMap<>();
        for (WorkspaceJournal.Entry e : entries) {
            int[] counter = stat.computeIfAbsent(e.opId(), k -> new int[2]);
            counter[0]++;
            if (revertedPaths.contains(e.path())) counter[1]++;
        }

        List<String> doneOps = new ArrayList<>();
        stat.forEach((opId, counter) -> {
            if (counter[1] > 0 && counter[1] == counter[0]) doneOps.add(opId);
        });

        if (!doneOps.isEmpty()) {
            journal.markReverted(workspace, sessionId, doneOps);
        }
    }

    /**
     * 把一条日志记录回滚到它的 before 状态。整轮撤回(L2/L3)与单操作撤销(L1)共用这一段,
     * 因为两者的判定逻辑完全一致 —— 差别只在"选哪些记录", 不在"怎么回滚"。
     *
     * @param e                回滚目标记录: 提供 {@code existed} 与 {@code beforeSha}(退回到哪份内容)
     * @param expectedAfterSha 撤回前磁盘上应有的内容, 仅用于冲突检测。L1 传该条记录自己的 afterSha;
     *                         L2/L3 传该 path 在撤回范围内最后一条的 afterSha(见 {@link #applyEarliest})
     */
    public void applyEntry(WorkspaceEntity workspace, WorkspaceJournal.Entry e, String expectedAfterSha,
                           List<String> reverted, List<Skipped> skipped) {
        String relPath = e.path();
        Path target;
        try {
            target = pathResolver.resolve(workspace, relPath, WorkspaceIntent.WRITE);
        } catch (BusinessException ex) {
            skipped.add(new Skipped(relPath, "路径校验未通过: " + ex.getMessage()));
            return;
        }

        boolean exists = Files.exists(target);

        // 空目录记录(DELETE_DIR): 没有内容可回滚, 恢复就是把它建回来。
        // 必须先于文件分支判断 —— 这类记录 beforeSha 为空, 落到下面的 DELETE 分支会被当成
        // "位置已出现同名文件"而跳过, 目录就永远回不来了。
        if ("DELETE_DIR".equals(e.type())) {
            try {
                Files.createDirectories(target);   // 幂等: 目录还在(并发重建过)也算恢复成功
                reverted.add(relPath);
            } catch (IOException ex) {
                skipped.add(new Skipped(relPath, "重建目录失败: " + ex.getMessage()));
            }
            return;
        }

        // 符号链接记录(DELETE_LINK): 恢复 = 按记录的指向重建链接, 全程不碰目标文件
        if ("DELETE_LINK".equals(e.type())) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                skipped.add(new Skipped(relPath, "该位置已存在同名条目, 已跳过以免覆盖"));
                return;
            }
            if (e.linkTarget() == null || e.linkTarget().isBlank()) {
                skipped.add(new Skipped(relPath, "记录里没有链接目标, 无法恢复"));
                return;
            }
            try {
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                Files.createSymbolicLink(target, Path.of(e.linkTarget()));
                reverted.add(relPath);
            } catch (IOException | UnsupportedOperationException ex) {
                // Windows 上创建符号链接需要开发者模式或管理员权限, 失败要明说而不是静默少一个
                skipped.add(new Skipped(relPath,
                        "重建符号链接失败(Windows 需开发者模式或管理员权限): " + ex.getMessage()));
            }
            return;
        }

        if (e.existed()) {
            // 改动前文件是存在的(MODIFY / EDIT / DELETE): 从回收区取回原内容
            if (expectedAfterSha != null && exists && !shaMatches(target, expectedAfterSha)) {
                skipped.add(new Skipped(relPath, "文件在撤回前被外部修改过, 已跳过以免覆盖你的改动"));
                return;
            }
            // DELETE 的 afterSha 为空(记录的是"删完之后没有内容"), 此时目标位置若又出现同名文件,
            // 说明有人在删除之后新建了一个 —— 拿旧快照盖上去就是静默销毁一份新内容
            if (expectedAfterSha == null && exists) {
                skipped.add(new Skipped(relPath, "该位置已存在新的同名文件, 已跳过以免覆盖"));
                return;
            }
            try {
                fileService.restore(workspace, relPath, true, e.beforeSha());
                reverted.add(relPath);
            } catch (BusinessException ex) {
                skipped.add(new Skipped(relPath, ex.getMessage()));
            }
            return;
        }

        // 改动前文件不存在(CREATE): 撤回 = 移入回收区, 而不是真删 —— 撤回本身也要留退路
        if (!exists) {
            reverted.add(relPath);
            return;
        }
        if (expectedAfterSha != null && !shaMatches(target, expectedAfterSha)) {
            skipped.add(new Skipped(relPath, "新建的文件之后又被改过, 已跳过"));
            return;
        }
        try {
            fileService.restore(workspace, relPath, false, null);
            reverted.add(relPath);
        } catch (BusinessException ex) {
            skipped.add(new Skipped(relPath, ex.getMessage()));
        }
    }

    private boolean shaMatches(Path file, String expected) {
        try {
            return WorkspaceTrashService.sha256(file).equalsIgnoreCase(expected);
        } catch (Exception e) {
            return false;
        }
    }
}
