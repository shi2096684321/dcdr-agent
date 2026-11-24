package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.Message;
import lombok.extern.slf4j.Slf4j;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把上一轮「待确认」的命令结果落定(V4.0 批 2)。
 *
 * <h2>解决的问题</h2>
 * 审批卡片是从工具结果里的 {@link ExecApprovalGate#NEEDED_MARKER} 推导出来的。用户批准并执行之后，
 * 那条旧结果如果还留着标记，**刷新页面会再冒出一张"需要确认"的卡片** —— 用户会以为自己的批准没生效，
 * 于是再点一次（凭证早已被消费，命令不会跑，只会再出一次卡片）。
 *
 * <h2>为什么改写旧结果，而不是新增一个"已处理"字段</h2>
 * 工具结果本来就是事实记录：一条命令要么"等待确认"、要么"已批准 / 已拒绝"，三种状态互斥。
 * 新增旁路字段等于同一事实存两处，两处迟早不一致；而改写结果只需要一次 DB update，
 * 前端推导逻辑也不用改。
 *
 * <h2>为什么要现在落定，而不是执行时</h2>
 * 落定发生在**本轮准备阶段**（拿到凭证之后、调模型之前）。如果等命令真的执行完再改，
 * 模型中途失败或用户中断时，那条结果会永远停在"待确认"。
 */
@Slf4j
public final class ExecApprovalSettlement {

    /**
     * 扫描历史里的待确认结果，按本轮凭证改写成「已批准 / 已拒绝」，并同步落库。
     *
     * @param memory    会话记忆(负责持久化)
     * @param sessionId 会话 ID
     * @param history   本轮加载的全量历史(会被就地改写，后续策略视图能看到新内容)
     * @param approvals 用户批准的哈希
     * @param denials   用户拒绝的哈希
     * @return 处理条数
     */
    public static int settle(ChatMemory memory, String sessionId, List<Message> history,
                             List<String> approvals, List<String> denials) {
        if (memory == null || history == null || history.isEmpty()) return 0;
        Set<String> approved = approvals == null ? Set.of() : new HashSet<>(approvals);
        Set<String> denied = denials == null ? Set.of() : new HashSet<>(denials);
        if (approved.isEmpty() && denied.isEmpty()) return 0;

        int settled = 0;
        for (Message m : history) {
            if (!"tool".equals(m.getRole()) || m.getToolCallId() == null) continue;
            Map<String, Object> pending = ExecApprovalGate.parsePending(m.getContent());
            if (pending == null) continue;
            String hash = String.valueOf(pending.get("hash"));
            String command = String.valueOf(pending.getOrDefault("command", ""));

            String text = null;
            if (approved.contains(hash)) {
                text = ExecApprovalGate.approvedSettledResult(command);
            } else if (denied.contains(hash)) {
                text = ExecApprovalGate.deniedResult(command);
            }
            if (text == null) continue;

            // 先改内存里的这一份(本轮上下文立即一致), 再落库(刷新后不再出卡片)
            m.setContent(text);
            try {
                memory.updateToolResult(sessionId, m.getToolCallId(), text);
            } catch (Exception e) {
                // 落库失败不影响本轮: 内存里已改对, 只是刷新后可能再问一次。不要因此中断对话
                log.warn("落定待确认命令结果失败(session={}, toolCallId={}): {}",
                        sessionId, m.getToolCallId(), e.getMessage());
            }
            settled++;
        }
        return settled;
    }

    private ExecApprovalSettlement() {
    }
}
