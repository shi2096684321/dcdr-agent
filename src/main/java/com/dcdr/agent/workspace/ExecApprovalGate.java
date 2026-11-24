package com.dcdr.agent.workspace;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 命令审批门的**凭证与文案**(V4.0 批 2, A 形态)。
 *
 * <h2>为什么凭证必须绑定命令哈希</h2>
 * A 形态是"本轮拦截 → 用户答复 → 下一轮重跑"。若放行条件是"这个会话批准过一次命令",
 * 模型下一轮完全可以改命令（"既然批准了构建, 我顺便跑一下测试"）—— 审批就从"批准这一条"
 * 退化成"批准这一类", 安全边界直接消失。所以凭证是 {@code sha256(命令原文 + cwd)} 的前 16 位,
 * 命令改一个字符就必须重批。
 *
 * <h2>为什么用一次性凭证</h2>
 * {@link ExecApprovalHolder#consume(String)} 取走即失效: 同一份批准不能执行两条命令,
 * 也不能支撑模型下一轮再"复用"一次。
 *
 * <h2>为什么拒绝也记哈希</h2>
 * 用户拒绝后, 模型可能换个写法重试同一意图（把 {@code rm -rf x} 写成 {@code find x -delete}）。
 * 换写法后哈希自然不同、会重新进入审批 —— 这是想要的; 而**同一命令**再发一次则直接拒绝,
 * 避免用户被迫重复点"拒绝"。
 */
public final class ExecApprovalGate {

    /**
     * 「待确认」结果串的标记。
     * <p>工具只能返回文本, 而编排层需要在工具结果里认出"这是一条待审批的命令"才能生成审批卡片。
     * 用一行固定标记 + JSON 做结构化传递: 标记后的 JSON 只给程序读, 后面的说明给模型读。
     */
    static final String NEEDED_MARKER = "[[EXEC-APPROVAL-NEEDED]]";

    /** 凭证哈希的十六进制长度(与审计里的命令摘要同口径) */
    private static final int HASH_LEN = 16;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 计算凭证哈希。
     *
     * @param command       命令原文(先 strip, 首尾空白不影响语义)
     * @param workspaceRoot 执行目录的绝对路径 —— 同一条命令在不同目录里后果不同, 必须一起哈希
     */
    public static String hash(String command, String workspaceRoot) {
        String material = (command == null ? "" : command.strip()) + "\n"
                + (workspaceRoot == null ? "" : workspaceRoot);
        return sha256Hex(material).substring(0, HASH_LEN);
    }

    /**
     * 待确认项的结构化载荷: {@code {command, hash, cwd, timeoutSeconds}}。
     * <p>
     * 抽出来是给 B 形态(批 3)用的: 挂起发生在**执行之前**, 编排层需要在不运行工具的前提下
     * 拿到同样的四项去落库与下发卡片。文本协议与结构化载荷必须是同一份数据, 分成两处构造迟早漂移。
     */
    public static Map<String, Object> payload(String command, String hash,
                                              String workspaceRoot, int timeoutSeconds) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("command", command == null ? "" : command.strip());
        payload.put("hash", hash);
        payload.put("cwd", workspaceRoot == null ? "" : workspaceRoot);
        payload.put("timeoutSeconds", timeoutSeconds);
        return payload;
    }

    /** 工具结果: 待用户确认。前半行是给编排层解析的 JSON, 后面的文字是给模型看的 */
    public static String neededResult(String command, String hash, String workspaceRoot, int timeoutSeconds) {
        String json;
        try {
            json = MAPPER.writeValueAsString(payload(command, hash, workspaceRoot, timeoutSeconds));
        } catch (Exception e) {
            json = "{}";
        }
        return NEEDED_MARKER + json + "\n"
                + "这条命令**没有执行**, 正在等用户确认（命令造成的改动不可撤回，所以需要先问）。\n"
                + "请直接告诉用户「需要你确认这条命令」。**本轮不要重复发起同一个调用**；"
                + "如果用户随后批准，请**原样重新发起同一条命令**（命令一字不改，否则会被当成另一条命令，"
                + "需要重新确认）；如果用户拒绝，不要换一种写法重试。";
    }

    /**
     * 同一轮里"因为另一条命令在等确认而没执行"的工具结果(V4.0 批 3, B 形态)。
     * <p>
     * <b>为什么整轮都不执行</b>: 挂起之后本轮就结束了, 已执行那些调用的结果没有机会回灌给模型;
     * 若先执行一部分再挂起, 恢复时模型会看到"有的做了、有的没做", 而它没有任何依据判断哪些做过 ——
     * 于是很可能重新发起一遍 → 同一动作执行两次。整轮不执行是唯一能保证"不重复"的切法。
     * <p>
     * 文案必须说清"没执行"和"别急着重发": 模型看到空结果会当成失败重试, 而重试会再挂起一次。
     */
    public static String notExecutedWhilePending(String toolName, String command) {
        String name = toolName == null || toolName.isBlank() ? "这次调用" : toolName;
        return "【本轮未执行】" + name + " 没有执行: 同一轮里已有一条命令在等用户确认"
                + (command == null || command.isBlank() ? "" : "(`" + command + "`)") + "。\n"
                + "本轮到此结束。请在用户确认那条命令后重新发起这次调用 —— 现在不要重试, 也不要换写法。";
    }

    /**
     * 是否需要先问人: 部署级开关与空间级开关**同时**打开才生效。
     * <p>
     * 两级分开是刻意的: 部署方可能只在个别目录上允许关闭确认(比如一次性脚本目录),
     * 而空间级开关让用户自己决定"这个目录里的命令要不要逐条问"。
     */
    public static boolean requiresApproval(boolean deployRequire, boolean spaceRequire) {
        return deployRequire && spaceRequire;
    }

    /**
     * 上一轮"待确认"结果在下一轮的落定文案（已批准）。
     * <p>
     * 为什么必须改写旧结果而不是另加字段: 卡片是从工具结果里的标记推导出来的。不改写的话，
     * 用户批准并执行完，刷新页面仍会看到一张"需要确认"的卡片 —— 看起来像没生效。
     * 改写后旧结果变成"已批准、请重新发起"，既真实又不会再触发卡片。
     */
    public static String approvedSettledResult(String command) {
        return "【用户已批准】用户批准了这条命令：`" + command + "`\n"
                + "请**原样重新发起**同一条命令（命令一字不改；改一个字会被当成另一条命令，需要重新确认）。";
    }

    /** 工具结果: 用户已拒绝 */
    public static String deniedResult(String command) {
        return "【用户拒绝执行】用户拒绝了这条命令：`" + command + "`\n"
                + "不要换一种写法重试同一件事, 也不要假设它已经执行。请说明这一点, "
                + "并基于已有信息继续, 或询问用户接下来怎么办。";
    }

    /**
     * 从工具结果里解析"待确认"载荷。
     *
     * @return 不是待确认结果时返回 {@code null}
     */
    public static Map<String, Object> parsePending(String result) {
        if (result == null || !result.startsWith(NEEDED_MARKER)) return null;
        int start = NEEDED_MARKER.length();
        int end = result.indexOf('\n', start);
        String json = end < 0 ? result.substring(start) : result.substring(start, end);
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = MAPPER.readValue(json, Map.class);
            return parsed;
        } catch (Exception e) {
            return null;
        }
    }

    /** 一次性解析一批工具结果里的待确认项(保持原顺序) */
    public static List<Map<String, Object>> pendingOf(Map<String, String> resultsById) {
        if (resultsById == null || resultsById.isEmpty()) return List.of();
        return resultsById.values().stream()
                .map(ExecApprovalGate::parsePending)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    private static String sha256Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // 运行环境不支持 SHA-256 时不能退化成"全部放行": 抛出去, 让审批直接失败
            throw new IllegalStateException("运行环境不支持 SHA-256, 无法签发命令审批凭证", e);
        }
    }

    private ExecApprovalGate() {
    }
}
