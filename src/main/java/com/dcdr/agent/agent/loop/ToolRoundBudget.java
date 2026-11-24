package com.dcdr.agent.agent.loop;

import com.dcdr.agent.agent.session.SessionMode;

/**
 * 工具循环轮次预算(V4.0, 纯静态, 无状态)。
 *
 * <h2>为什么按会话用途分开</h2>
 * 对话里的工具调用是"查一下", 10 轮足够, 再往上加只会放大搜索类失控的成本;
 * 工作模式常见"改 8 个文件 + 跑构建 + 修 3 个错", 10 轮轻松到顶 —— 到顶收尾交付的是半成品,
 * 而半成品最危险的地方是它看起来像成品。
 *
 * <h2>为什么单独成类</h2>
 * 取值不只是"按模式选一个数", 还要处理配置写成 0 / 负数的情况 —— 直接比大小会让"上限=0"
 * 变成"一个工具都不准调", 而这种失效在界面上只表现为"模型不动手", 与提示词问题很难区分。
 * 判定规则收在这一处, 测试才锁得住; 放在编排层里就只能靠看代码。
 */
public final class ToolRoundBudget {

    /** 对话模式的默认轮次上限(与 V4.0 之前的全局常量一致) */
    public static final int DEFAULT_CHAT = 10;

    /** 工作模式的默认轮次上限: 覆盖"改多文件 + 跑构建 + 修错"这类多步任务 */
    public static final int DEFAULT_AGENT = 25;

    private ToolRoundBudget() {
    }

    /**
     * 解析本轮的工具回灌轮数上限。
     *
     * @param mode           会话用途; {@code null} 按对话处理(收紧要安全的那一侧)
     * @param chatConfigured 配置值(chat), {@code <=0} 视为未配置
     * @param agentConfigured 配置值(agent), {@code <=0} 视为未配置
     * @return 一定为正数
     */
    public static int resolve(SessionMode mode, int chatConfigured, int agentConfigured) {
        if (mode == SessionMode.AGENT) {
            return agentConfigured > 0 ? agentConfigured : DEFAULT_AGENT;
        }
        return chatConfigured > 0 ? chatConfigured : DEFAULT_CHAT;
    }
}
