package com.dcdr.agent.workspace;

/**
 * 命令审批的两种形态(V4.0 批 3)。
 *
 * <h2>为什么保留 inline 作为默认</h2>
 * A 形态(<b>inline</b>)是批 2 已经跑过一轮的路径: 拦截 → 本轮结束 → 用户答复 → 模型下一轮
 * 凭凭证原样重发。B 形态(<b>resume</b>)把"重发"这一步去掉: 挂起落库、SSE 主动结束,
 * 用户点允许时服务端直接执行并续跑。
 * <p>
 * 新能力默认关是本仓库的规矩(V4.0 一次发版, 回退粒度不能合并): 关掉/选 inline 时必须
 * <b>与批 2 完全一致</b>。所以配置读不到、写错值都落到 inline —— 宁可退回已验证的旧行为,
 * 也不要因为一个拼写错误把所有人的命令执行路径换成新代码。
 */
public enum ExecApprovalMode {

    /** 批 2 行为: 本轮结束, 模型下一轮重发同一条命令 */
    INLINE,

    /** 批 3: 挂起落库, 用户允许后服务端直接执行并继续生成 */
    RESUME;

    /** 配置解析: 无法识别一律按 INLINE(见类注释) */
    public static ExecApprovalMode parse(String raw) {
        if (raw == null || raw.isBlank()) return INLINE;
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return INLINE;
        }
    }

    public boolean isResume() {
        return this == RESUME;
    }
}
