package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;

/**
 * 计划模式的提示词与硬拦截(V4.0 批 3)。
 *
 * <h2>为什么"不给工具"还不够, 还要服务端硬拒</h2>
 * 注入期裁掉写/删/命令工具, 模型就没有那条路可走; 但只要还有第二条调用路径(重放旧历史、
 * 自定义 Agent 白名单、将来新增的批量接口), "没注入"就不构成保证。两道一起上:
 * <ul>
 *   <li>注入期: {@code ToolScope.PLAN} 只给读类工作区工具;</li>
 *   <li>执行期: 本类在写/删/命令的入口直接 403 —— 判定来自编排层注入的线程上下文,
 *       与 workspaceId / 档位同一套机制, 不接受模型参数。</li>
 * </ul>
 * 只靠提示词不算数: 提示是给模型的建议, 不是边界。
 */
public final class PlanMode {

    private PlanMode() {
    }

    /**
     * 计划待确认时注入的约束。
     * <p>用词要求"可执行的步骤"而不是"方案": 计划要能直接当任务清单用, 否则用户确认完
     * 模型还得再想一遍"从哪开始", 这一轮确认就没有意义了。
     */
    public static String planningNotice() {
        return "当前会话处于【计划模式】: 本轮只产出可执行的计划, **不要修改任何文件、不要执行任何命令**。\n"
                + "请先用 todo_write 列出 3–8 个具体步骤(每步一句话、可验证), 再用文字说明每步要动哪些文件。\n"
                + "计划确认后才会开始执行; 现在不需要征求更多信息, 除非缺少的信息会让计划无法成立。";
    }

    /** 计划已确认后, 作为约束注入每一轮 */
    public static String approvedNotice(String plan) {
        String body = plan == null || plan.isBlank() ? "(计划正文缺失, 请按上文的清单执行)" : plan;
        return "用户已确认以下计划, 现在开始执行, 并且**按这个计划推进**:\n"
                + "<approved_plan>\n" + body + "\n</approved_plan>\n"
                + "如果执行中发现计划不可行, 先说明原因再调整, 不要悄悄换一个方案。";
    }

    /** 硬件拦截: 计划待确认时禁止一切会改动磁盘或执行命令的操作 */
    public static void requireNotPlanning() {
        if (!WorkspaceContextHolder.planning()) return;
        throw new BusinessException(403,
                "当前会话处于计划模式(计划还没确认), 不能修改文件或执行命令; "
                        + "请先把计划交给用户确认, 确认后再执行");
    }
}
