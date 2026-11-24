package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.Message;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * 「待确认」结果的落定(V4.0 批 2)。
 * <p>
 * 锁的是那个很容易漏、但用户一定会遇到的点：批准并执行之后刷新页面，卡片不能再次出现。
 * 根因是旧工具结果里还留着待确认标记 —— 所以这里验证"改写 + 落库"两件事都发生了。
 */
class ExecApprovalSettlementTest {

    private final ChatMemory memory = mock(ChatMemory.class);

    private static Message pendingToolMessage(String toolCallId, String command, String hash) {
        Message m = new Message();
        m.setRole("tool");
        m.setToolCallId(toolCallId);
        m.setContent(ExecApprovalGate.neededResult(command, hash, "D:/work/demo", 60));
        return m;
    }

    @Test
    @DisplayName("批准: 历史里的旧结果被改写成已批准, 并落库")
    void settlesApproved() {
        Message m = pendingToolMessage("call_1", "npm run build", "hash1");
        List<Message> history = new ArrayList<>(List.of(m));

        int settled = ExecApprovalSettlement.settle(memory, "s1", history,
                List.of("hash1"), List.of());

        assertEquals(1, settled);
        assertTrue(m.getContent().contains("已批准"));
        assertTrue(ExecApprovalGate.parsePending(m.getContent()) == null, "落定后不能再解析出待确认");
        verify(memory).updateToolResult(eq("s1"), eq("call_1"), anyString());
    }

    @Test
    @DisplayName("拒绝: 改写成用户拒绝执行")
    void settlesDenied() {
        Message m = pendingToolMessage("call_2", "rm -rf build", "hash2");

        int settled = ExecApprovalSettlement.settle(memory, "s1", new ArrayList<>(List.of(m)),
                List.of(), List.of("hash2"));

        assertEquals(1, settled);
        assertTrue(m.getContent().contains("用户拒绝执行"));
        verify(memory).updateToolResult(eq("s1"), eq("call_2"), anyString());
    }

    @Test
    @DisplayName("凭证不匹配: 一个字都不改, 也不落库")
    void ignoresUnrelatedHashes() {
        Message m = pendingToolMessage("call_3", "npm run build", "hash3");
        String before = m.getContent();

        int settled = ExecApprovalSettlement.settle(memory, "s1", new ArrayList<>(List.of(m)),
                List.of("other"), List.of());

        assertEquals(0, settled);
        assertEquals(before, m.getContent());
        verify(memory, never()).updateToolResult(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("没有凭证 / 非 tool 消息 / 普通结果都不受影响")
    void skipsNoise() {
        Message assistant = new Message();
        assistant.setRole("assistant");
        assistant.setContent("普通回答");
        Message normalTool = new Message();
        normalTool.setRole("tool");
        normalTool.setToolCallId("call_4");
        normalTool.setContent("退出码: 0 (成功)");
        List<Message> history = new ArrayList<>(List.of(assistant, normalTool));

        assertEquals(0, ExecApprovalSettlement.settle(memory, "s1", history, null, null));
        assertEquals(0, ExecApprovalSettlement.settle(memory, "s1", history, List.of("x"), List.of()));
        assertFalse(normalTool.getContent().contains("已批准"));
        verify(memory, never()).updateToolResult(any(), any(), any());
    }
}
