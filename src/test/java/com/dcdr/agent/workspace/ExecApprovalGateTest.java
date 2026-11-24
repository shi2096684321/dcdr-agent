package com.dcdr.agent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 命令审批凭证(V4.0 批 2)的哈希与文案。
 * <p>
 * 这里守的是"审批不能退化成一次授权":
 * <ul>
 *   <li>哈希必须绑定命令原文 **和** cwd —— 同一命令在不同目录里后果不同;</li>
 *   <li>命令改一个字符就必须换哈希(否则"批准这一类"就成立了);</li>
 *   <li>待确认结果必须能被编排层解析出来, 否则卡片不会出现、命令永远执行不了。</li>
 * </ul>
 */
class ExecApprovalGateTest {

    private static final String ROOT = "D:/work/demo";

    @Test
    @DisplayName("哈希: 16 位、同输入稳定、命令或目录变了就变")
    void hashBindsCommandAndCwd() {
        String a = ExecApprovalGate.hash("npm run build", ROOT);
        assertEquals(16, a.length());
        assertEquals(a, ExecApprovalGate.hash("npm run build", ROOT), "同一命令同一目录必须稳定");
        assertEquals(a, ExecApprovalGate.hash("  npm run build  ", ROOT), "首尾空白不影响语义");

        assertFalse(a.equals(ExecApprovalGate.hash("npm run test", ROOT)), "命令变了必须换凭证");
        assertFalse(a.equals(ExecApprovalGate.hash("npm run build", "D:/other")), "目录变了必须换凭证");
        assertFalse(a.equals(ExecApprovalGate.hash("npm run buildx", ROOT)), "改一个字符也要换凭证");
    }

    @Test
    @DisplayName("待确认结果: 可被编排层解析出命令/哈希/目录/超时")
    void neededResultIsParseable() {
        String result = ExecApprovalGate.neededResult("npm run build", "abcdef0123456789", ROOT, 120);

        Map<String, Object> parsed = ExecApprovalGate.parsePending(result);
        assertNotNull(parsed, "解析不出来 → 卡片不会出现 → 命令永远执行不了");
        assertEquals("npm run build", parsed.get("command"));
        assertEquals("abcdef0123456789", parsed.get("hash"));
        assertEquals(ROOT, parsed.get("cwd"));
        assertEquals(120, parsed.get("timeoutSeconds"));

        // 给模型看的说明必须说清"没执行"和"别重试", 否则它会当成工具失败继续发
        assertTrue(result.contains("没有执行"));
        assertTrue(result.contains("不要重复发起"));
    }

    @Test
    @DisplayName("拒绝结果: 明确告知且禁止换写法重试")
    void deniedResultIsExplicit() {
        String text = ExecApprovalGate.deniedResult("rm -rf build");

        assertTrue(text.contains("用户拒绝执行"));
        assertTrue(text.contains("rm -rf build"));
        assertTrue(text.contains("不要换一种写法重试"), "换写法是绕过审批最常见的路径");
        assertNull(ExecApprovalGate.parsePending(text), "拒绝结果不能被误认成待审批");
    }

    @Test
    @DisplayName("批量提取: 只收待审批项, 保持原顺序, 不误伤普通结果")
    void pendingOfFiltersAndKeepsOrder() {
        Map<String, String> results = new LinkedHashMap<>();
        results.put("call_1", "文件内容: hello");
        results.put("call_2", ExecApprovalGate.neededResult("npm run build", "hash1", ROOT, 60));
        results.put("call_3", "退出码: 0 (成功)");
        results.put("call_4", ExecApprovalGate.neededResult("npm run test", "hash2", ROOT, 60));

        List<Map<String, Object>> pending = ExecApprovalGate.pendingOf(results);
        assertEquals(2, pending.size());
        assertEquals("hash1", pending.get(0).get("hash"));
        assertEquals("hash2", pending.get(1).get("hash"));
    }

    @Test
    @DisplayName("两级开关同时开才问人: 任一级关闭即直跑")
    void requiresBothSwitches() {
        assertTrue(ExecApprovalGate.requiresApproval(true, true));
        assertFalse(ExecApprovalGate.requiresApproval(true, false), "空间级关闭 = 用户接受直接执行");
        assertFalse(ExecApprovalGate.requiresApproval(false, true), "部署级关闭 = 本部署不提供审批门");
    }

    @Test
    @DisplayName("已批准的落定文案: 不再带待确认标记, 且要求原样重发")
    void approvedSettledResultIsNotPending() {
        String text = ExecApprovalGate.approvedSettledResult("npm run build");

        assertNull(ExecApprovalGate.parsePending(text), "落定后必须解析不出待审批, 否则刷新会再弹卡片");
        assertTrue(text.contains("已批准"));
        assertTrue(text.contains("原样重新发起"), "不写这句模型可能改命令, 改了就又要重新确认");
    }

    @Test
    @DisplayName("空结果与 null 安全")
    void handlesEmpty() {
        assertNull(ExecApprovalGate.parsePending(null));
        assertNull(ExecApprovalGate.parsePending(""));
        assertTrue(ExecApprovalGate.pendingOf(null).isEmpty());
        assertTrue(ExecApprovalGate.pendingOf(Map.of()).isEmpty());
    }
}
