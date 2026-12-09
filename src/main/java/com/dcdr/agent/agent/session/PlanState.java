package com.dcdr.agent.agent.session;

/**
 * 会话的计划态(V4.0 批 3, Plan 模式)。
 *
 * <h2>为什么不用 {@code mode=plan}</h2>
 * {@code docs/02-版本规划/V4.0-规划} 表 2 原本写的是 {@code mode=plan}, 但批 1 立下的不变量是「会话用途创建后不可改」——
 * 计划确认后必须<b>变成</b>能干活的会话, 两者直接冲突。这里选了「不改 mode, 另加一列」:
 * 会话从一开始就是 {@code agent}(它确实在空间里工作), 计划态是它的一个阶段, 不是另一种用途。
 * 好处是 {@code SessionMode} 的过滤/解析/测试一行都不用动; 代价是列表里计划会话与工作会话同组,
 * 这一条偏差已记进 {@code docs/02-版本规划/V4.0-规划} 表 2 下方。
 *
 * <h2>为什么是两态而不是一个布尔</h2>
 * {@code none}(没开过计划) 与 {@code approved}(计划已确认) 完全不同: 前者不应注入任何计划提示,
 * 后者要把计划正文当约束注入后续每一轮。用布尔会把这两件事压成一个值, 恢复时无从判断。
 */
public enum PlanState {

    /** 非计划会话(默认) */
    NONE,

    /** 计划待确认: 只出计划, 不产生任何改动 / 不执行任何命令 */
    PLANNED,

    /** 计划已确认: 转正常执行, 计划正文作为约束注入 */
    APPROVED;

    public String code() {
        return name().toLowerCase();
    }

    /** 读库解析: 未知 / 空一律按 NONE(收窄的一侧, 不会凭空放开写权限) */
    public static PlanState ofStored(String raw) {
        if (raw == null || raw.isBlank()) return NONE;
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return NONE;
        }
    }

    public boolean planning() {
        return this == PLANNED;
    }
}
