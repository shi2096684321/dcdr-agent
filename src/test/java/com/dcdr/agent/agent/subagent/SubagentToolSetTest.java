package com.dcdr.agent.agent.subagent;

import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.tool.TaskTool;
import com.dcdr.agent.workspace.WorkspaceAccess;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 子智能体工具集收敛的契约测试（V4.0 批 4）。
 *
 * <p>守的是三条不变量：
 * <ol>
 *   <li><b>白名单 ⊆ 父集</b>：父会话没有的工具，子智能体一个都不能有（子智能体永不扩大权限）；</li>
 *   <li><b>禁止嵌套</b>：{@code task} 不在子工具集里，配置写上去也没用；</li>
 *   <li><b>命令不给</b>：{@code workspace_exec} 同理（审批门在父轮次内部挂不上）。</li>
 * </ol>
 */
class SubagentToolSetTest {

    private static ToolSpecification spec(String name) {
        return ToolSpecification.builder().name(name).description(name + " 的描述").build();
    }

    /** 父会话可能拿到的全集（含子智能体绝不该有的那几个） */
    private static List<ToolSpecification> parentSpecs() {
        return List.of(spec("workspace_list"), spec("workspace_read"), spec("workspace_search"),
                spec("workspace_pdf_read"), spec("workspace_write"), spec("workspace_edit"), spec("workspace_delete"),
                spec("web_search"), spec(TaskTool.NAME), spec(WorkspaceAccess.EXEC_TOOL_NAME));
    }

    @Test
    @DisplayName("默认白名单 = 可写档文件工具, 且不含删/命令/嵌套")
    void defaultAllowedIsWriteLevel() {
        assertEquals(WorkspaceAccess.WRITE.toolNames(), SubagentToolSet.DEFAULT_ALLOWED,
                "默认白名单必须与可写档同源 —— 两处各写一份必然漂移");
        assertFalse(SubagentToolSet.DEFAULT_ALLOWED.contains("workspace_delete"));
        assertFalse(SubagentToolSet.DEFAULT_ALLOWED.contains(WorkspaceAccess.EXEC_TOOL_NAME));
        assertFalse(SubagentToolSet.DEFAULT_ALLOWED.contains(TaskTool.NAME));
    }

    @Test
    @DisplayName("收敛 = 父集 ∩ 白名单: 父集里没有的绝不出现, 白名单外的也不给")
    void resolveIsIntersection() {
        Set<String> names = SubagentToolSet.names(SubagentToolSet.resolve(parentSpecs(), null));

        assertEquals(Set.of("workspace_list", "workspace_read", "workspace_search",
                "workspace_pdf_read", "workspace_write", "workspace_edit"), names,
                "delete / web_search / task / workspace_exec 都不该留下");

        // 父会话是只读档时, 子智能体也只剩读类 —— 这是「不扩大权限」的一半
        List<ToolSpecification> readOnly = List.of(spec("workspace_list"), spec("workspace_read"));
        assertEquals(Set.of("workspace_list", "workspace_read"),
                SubagentToolSet.names(SubagentToolSet.resolve(readOnly, null)));
    }

    @Test
    @DisplayName("禁止嵌套与命令: 配置把 task / workspace_exec 写进白名单也不生效")
    void alwaysDeniedWinsOverConfig() {
        List<String> permissive = List.of(TaskTool.NAME, WorkspaceAccess.EXEC_TOOL_NAME,
                "workspace_read", "workspace_delete");

        List<String> names = List.copyOf(SubagentToolSet.names(
                SubagentToolSet.resolve(parentSpecs(), permissive)));

        assertEquals(List.of("workspace_read", "workspace_delete"), names,
                "白名单放宽到 delete 是可以的(父集允许时), 但 task 与 workspace_exec 永远不给");
        assertTrue(SubagentToolSet.ALWAYS_DENIED.contains(TaskTool.NAME));
    }

    @Test
    @DisplayName("父集为空 → 子工具集为空(没有别的东西可以被凭空造出来)")
    void emptyParentYieldsEmpty() {
        assertTrue(SubagentToolSet.resolve(null, null).isEmpty());
        assertTrue(SubagentToolSet.resolve(List.of(), null).isEmpty());
    }

    @Test
    @DisplayName("执行期越权判定: 名字必须在白名单内, 且 task/命令恒拒")
    void allowsIsDefenseInDepth() {
        Set<String> allowed = SubagentToolSet.names(SubagentToolSet.resolve(parentSpecs(), null));

        assertTrue(SubagentToolSet.allows("workspace_read", allowed));
        assertFalse(SubagentToolSet.allows("workspace_delete", allowed), "没注入的工具名也不能调用");
        assertFalse(SubagentToolSet.allows(TaskTool.NAME, Set.of(TaskTool.NAME)), "即使白名单里有 task");
        assertFalse(SubagentToolSet.allows(null, allowed));
        assertFalse(SubagentToolSet.allows("workspace_read", null));
    }

    @Test
    @DisplayName("越权拒绝的文案要说明原因(否则模型会换个名字继续试)")
    void denyNoticeExplainsReason() {
        assertTrue(SubagentToolSet.denyNotice(TaskTool.NAME).contains("禁止嵌套"));
        assertTrue(SubagentToolSet.denyNotice(WorkspaceAccess.EXEC_TOOL_NAME).contains("没有命令执行能力"));
        assertTrue(SubagentToolSet.denyNotice("workspace_delete").contains("白名单"));
    }

    @Test
    @DisplayName("本轮只认第一个 task 调用, 其余调用照旧交给 executeTools")
    void firstTaskCallAndSplit() {
        ChatChunk read = ChatChunk.toolCall("c1", "workspace_read", "{}");
        ChatChunk task1 = ChatChunk.toolCall("c2", TaskTool.NAME, "{}");
        ChatChunk task2 = ChatChunk.toolCall("c3", TaskTool.NAME, "{}");
        List<ChatChunk> round = List.of(read, task1, task2);

        assertSame(task1, SubagentToolSet.firstTaskCall(round));
        assertEquals(List.of(read), SubagentToolSet.withoutTaskCalls(round));
        assertNull(SubagentToolSet.firstTaskCall(List.of(read)));
        assertNull(SubagentToolSet.firstTaskCall(null));
    }
}
