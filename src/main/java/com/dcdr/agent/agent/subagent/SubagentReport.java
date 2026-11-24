package com.dcdr.agent.agent.subagent;

import java.util.List;

/**
 * 子任务的结案报告（V4.0 批 4）。
 *
 * <h2>为什么是结构化<b>文本</b>而不是 JSON</h2>
 * 这份报告的唯一读者是父模型 —— 它要接着往下推理，不是要解析字段。
 * 回 JSON 的代价是父模型得先生成解析的心智负担（"这个字段是什么意思"），
 * 而前端展示靠工具结果文本已经足够（{@code tool_result} 块原样渲染）。
 *
 * <h2>为什么机器补齐「改动 / 统计」</h2>
 * 模型自己写"我改了哪几个文件"经常漏（它记不住 12 轮里改过几次）。
 * 这三段由编排层从真实的工具调用记录里生成，模型只负责「结论」那一段正文 ——
 * 机器统计与模型叙述分开，报告才可信。
 *
 * <h2>失败必须显式</h2>
 * {@code 结论：失败（原因）} 写在第一行。这是最容易做错的一处：工具返回一段空话，
 * 父模型会当成"它做完了但没什么可说"，然后基于一个不存在的成果继续推理。
 */
public record SubagentReport(
        String description,
        String conclusion,
        List<String> changes,
        String execution,
        int toolCalls,
        List<String> unresolved,
        int rounds,
        long tokens,
        boolean failed) {

    /** 渲染成给父模型读的文本，总长按 {@code maxChars} 截断（优先截结论，保住改动/统计） */
    public String toText(int maxChars) {
        String head = "## 子任务结案报告：" + (description == null || description.isBlank() ? "未命名子任务" : description);
        String conclusionLine = "结论：" + (conclusion == null || conclusion.isBlank() ? "（子智能体没有产出结论文本）" : conclusion);

        StringBuilder tail = new StringBuilder(512);
        tail.append("\n改动：");
        if (changes == null || changes.isEmpty()) {
            tail.append("（无文件改动）");
        } else {
            for (String c : changes) {
                tail.append("\n  - ").append(c);
            }
        }
        tail.append("\n执行：共 ").append(toolCalls).append(" 次工具调用");
        if (execution != null && !execution.isBlank()) {
            tail.append("（").append(execution).append("）");
        }
        tail.append("\n未完成 / 不确定：");
        if (unresolved == null || unresolved.isEmpty()) {
            tail.append("（无）");
        } else {
            for (String u : unresolved) {
                tail.append("\n  - ").append(u);
            }
        }
        tail.append("\n统计：轮次 ").append(rounds)
                .append("，工具调用 ").append(toolCalls)
                .append("，token ").append(tokens);

        int limit = maxChars > 0 ? maxChars : Integer.MAX_VALUE;
        int fixed = head.length() + 1 + tail.length();
        if (conclusionLine.length() + fixed <= limit) {
            return head + "\n" + conclusionLine + tail;
        }
        // 只截结论：改动清单、未完成项、统计是"父模型必须看到"的部分，宁可少读两句叙述
        int room = limit - fixed - 12;
        if (room < 40) {
            // 上限小到连结构都放不下: 硬截断，保证第一行仍是结论/失败
            String all = head + "\n" + conclusionLine + tail;
            return all.length() <= limit ? all : all.substring(0, Math.max(0, limit)) + "…（已截断）";
        }
        String cut = conclusionLine.substring(0, Math.min(conclusionLine.length(), room)) + "…（已截断）";
        return head + "\n" + cut + tail;
    }
}
