package com.dcdr.agent.agent.session;

import com.dcdr.agent.common.exception.BusinessException;

import java.util.Arrays;
import java.util.List;

/**
 * 会话用途: 区隔「问问题」与「在目录里干活」(V4.0)。
 * <p>
 * 为什么需要它: 在此之前工作能力靠"绑没绑工作区"推断 —— 推断不出
 * 「我要干活但还没挑目录」这个中间态, 也给不了"这个会话零文件工具"的确定性。
 * 落一个显式字段后, 工具过滤与提示词分区都以它为准, 不再靠猜。
 * <p>
 * 与 {@link SessionSource} 正交: 来源回答"谁开的"(人 / 定时任务 / 工作流),
 * 用途回答"能干什么"(对话 / 工作)。合并成一个枚举会在加来源时取值翻倍,
 * 所以 {@code SessionSource} 不动。
 * <p>
 * 取值用 {@code agent} 而不是 {@code work}: 对齐 WorkBuddy 的 {@code <working_modes>} 术语
 * (以后加 {@code plan} 是同一词族), 也避免与代码里成片的 {@code workspace*} 撞词
 * ({@code workspaceAccess} 是授权、{@code work} 是模式, 读起来像同一件事)。界面中文仍叫「工作」。
 */
public enum SessionMode {

    /** 对话: 零文件工具、零命令执行, 不接触用户磁盘 */
    CHAT("chat"),
    /** 工作(Agent): 在已授权空间内读写文件、运行命令、迭代交付 */
    AGENT("agent");

    private final String code;

    SessionMode(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /**
     * 创建会话时解析用途。
     * <p>
     * 缺省取 {@link #CHAT}: 收紧要安全的那一侧 —— 漏传用途的后果是"少给能力",
     * 而不是"悄悄放出一批文件工具"。非法值一律 400, 不做静默降级:
     * 静默当成 chat 会表现为"用户选了工作模式、建出来却是对话会话", 出问题无从查。
     */
    public static SessionMode of(String raw) {
        if (raw == null || raw.isBlank()) return CHAT;
        for (SessionMode m : values()) {
            if (m.code.equalsIgnoreCase(raw.trim())) return m;
        }
        throw new BusinessException(400, "无法识别的会话用途: " + raw);
    }

    /**
     * 读库用: 把 {@code sessions.mode} 还原成枚举, <b>空值与未知取值一律按对话处理且不抛异常</b>。
     * <p>
     * 与 {@link #of} 的差别不是笔误: 库里的值可能是"回填脚本还没跑"的空值, 也可能被外部工具写脏。
     * 读路径上抛异常会让整个对话开不起来, 而按 chat 解释只是少给一批文件工具 —— 收紧的一侧,
     * 且与聚合层"读不到就按对话"的口径一致。
     */
    public static SessionMode ofStored(String code) {
        if (code == null || code.isBlank()) return CHAT;
        for (SessionMode m : values()) {
            if (m.code.equalsIgnoreCase(code.trim())) return m;
        }
        return CHAT;
    }

    /**
     * 列表查询用: 把接口入参解析成待查询的用途清单。
     * <p>
     * <b>默认(不传)返回全部, 与 {@link SessionSource#parseFilter} 的默认值相反。</b>
     * 理由是升级瞬间: 存量工作会话会被回填成 {@code agent}, 若这里默认只出 {@code chat},
     * 不传 mode 的旧前端(以及既有调用方)会看到这些会话凭空消失, 用户第一反应是数据丢了。
     * 默认不过滤 → 列表内容与升级前一致; 新前端两个入口各自显式传值, 行为可解释。
     *
     * @param raw 接口入参: 空(不过滤) / chat / agent
     * @return 至少含一个取值的清单
     */
    public static List<String> parseFilter(String raw) {
        if (raw == null || raw.isBlank()) return allCodes();
        return List.of(of(raw).code);
    }

    /** 全部取值, 供"不按用途过滤"的查询使用({@code mode in (...)} 传全部即不过滤) */
    public static List<String> allCodes() {
        return Arrays.stream(values()).map(m -> m.code).toList();
    }
}
