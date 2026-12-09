package com.dcdr.agent.agent.loop;

/**
 * 单会话 token 预算(V4.0 批 2)。
 *
 * <h2>为什么是 token 而不是金额</h2>
 * `docs/02-版本规划/V4.0-规划` 表 2 原写作 `max-cost-per-session`。落地为 **token** 口径，原因是金额依赖
 * {@code agent.v3.cost.pricing} 里的模型单价：未配置单价的模型 {@code costAmount} 为空，
 * 按金额求和恒为 0 —— 预算看起来开着，实际上永远不会触发。token 是每次调用都有的数字，
 * 是这里唯一可靠的计价基础。金额口径留给报表（V3.1 F-44.2），两者不冲突。
 *
 * <h2>为什么不硬断</h2>
 * 超预算时**停止发起新的工具调用**并让模型用现有结果收尾，而不是直接掐断流：
 * 已花的钱已经花了，把已完成的部分丢掉才是真的浪费。收尾必须明说"因预算停止"与还差什么，
 * 否则用户拿到的是一份看起来完成、实际没做完的回答。
 */
public final class SessionTokenBudget {

    /**
     * 是否已达本会话预算。
     *
     * @param limit       预算上限；0 / 负数表示不约束
     * @param spentBefore 本会话历史累计(不含本次请求)
     * @param thisRequest 本次请求已消耗
     */
    public static boolean exceeded(long limit, long spentBefore, long thisRequest) {
        if (limit <= 0) return false;
        return spentBefore + Math.max(0, thisRequest) >= limit;
    }

    /** 收尾轮的系统指令：必须点名预算与未完成项 */
    public static String wrapUpNotice(long limit, long spent) {
        return "【系统】本会话的 token 预算已用尽（已用约 " + spent + " / 上限 " + limit
                + "），系统已停止继续调用工具。请立刻基于已经拿到的结果给出最终回答，并且必须做到：\n"
                + "1. 明确说明本次因会话预算而停止，不要把没做完的事说成做完了；\n"
                + "2. 逐条列出已完成的部分与仍未完成的部份；\n"
                + "3. 说明继续下去还需要什么（新开一个会话 / 调整预算），让用户能接着做；\n"
                + "4. 不要再尝试调用工具。";
    }

    /** done 之后给用户看的提示（与 token 上限、轮次上限同一条 contextWarning 通道） */
    public static String warning(long limit, long spent) {
        return "本会话已达 token 预算（已用约 " + spent + " / 上限 " + limit
                + "），已停止新的工具调用，已完成部分如上。如需继续，请新开一个会话或调高预算。";
    }

    private SessionTokenBudget() {
    }
}
