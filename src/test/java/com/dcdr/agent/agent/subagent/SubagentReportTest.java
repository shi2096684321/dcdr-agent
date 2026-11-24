package com.dcdr.agent.agent.subagent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 结案报告的格式契约（V4.0 批 4）。
 *
 * <p>为什么值得单独测：这份报告是父模型判断"子任务到底做完了没有"的<b>唯一</b>依据。
 * 失败被写成一段含糊的话，父模型就会当成"它做完了但没什么可说"，然后基于一个不存在的成果继续推理。
 */
class SubagentReportTest {

    private static SubagentReport ok(String conclusion) {
        return new SubagentReport("统一日志格式", conclusion,
                List.of("src/A.java（修改）", "src/B.java（新增）"),
                "workspace_read×3、workspace_edit×2", 5,
                List.of("B.java 的单元测试没跑（子任务没有命令能力）"), 3, 8123L, false);
    }

    @Test
    @DisplayName("五段齐全: 结论 / 改动 / 执行 / 未完成 / 统计")
    void rendersAllSections() {
        String text = ok("把 5 个文件的日志格式统一成 log.info。").toText(2000);

        assertTrue(text.startsWith("## 子任务结案报告：统一日志格式"), "标题要带 description, 界面靠它归属");
        assertTrue(text.contains("结论：把 5 个文件的日志格式统一成 log.info。"));
        assertTrue(text.contains("改动：\n  - src/A.java（修改）"));
        assertTrue(text.contains("执行：共 5 次工具调用（workspace_read×3、workspace_edit×2）"));
        assertTrue(text.contains("未完成 / 不确定：\n  - B.java 的单元测试没跑"));
        assertTrue(text.contains("统计：轮次 3，工具调用 5，token 8123"));
    }

    @Test
    @DisplayName("没有改动 / 没有遗留也要显式写出来, 不留空段")
    void emptySectionsAreExplicit() {
        SubagentReport report = new SubagentReport("查调用链", "这个模块只有一条入口。",
                List.of(), "", 0, List.of(), 1, 320L, false);
        String text = report.toText(2000);

        assertTrue(text.contains("改动：（无文件改动）"));
        assertTrue(text.contains("未完成 / 不确定：（无）"));
    }

    @Test
    @DisplayName("失败必须写在结论第一句 —— 父模型不能从「报告很短」里猜")
    void failureIsExplicit() {
        SubagentReport report = new SubagentReport("改配置", "失败：第 4 轮模型调用失败：连接超时",
                List.of(), "", 1, List.of("任务未跑完"), 4, 900L, true);
        String text = report.toText(2000);

        assertTrue(text.contains("结论：失败：第 4 轮模型调用失败：连接超时"));
        assertTrue(report.failed());
    }

    @Test
    @DisplayName("超长时截断结论, 但改动清单与统计必须保住")
    void truncationKeepsStructure() {
        String longConclusion = "很长的结论。".repeat(400);
        String text = ok(longConclusion).toText(300);

        assertTrue(text.length() <= 300, "总长必须受控, 实际 " + text.length());
        assertTrue(text.contains("…（已截断）"));
        assertTrue(text.contains("改动："), "改动清单不能被截掉 —— 它是父模型判断影响面的依据");
        assertTrue(text.contains("统计：轮次 3"));
        assertFalse(text.contains(longConclusion), "超长结论不该原样进来");
    }
}
