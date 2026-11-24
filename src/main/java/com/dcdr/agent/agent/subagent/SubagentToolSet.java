package com.dcdr.agent.agent.subagent;

import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.tool.TaskTool;
import com.dcdr.agent.workspace.WorkspaceAccess;
import dev.langchain4j.agent.tool.ToolSpecification;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 子智能体的工具集收敛（V4.0 批 4）。
 *
 * <h2>唯一不变量</h2>
 * <pre>子智能体可用 = 父会话可用工具 ∩ 子智能体白名单</pre>
 * 前半句是硬约束：父会话是只读档，子智能体就拿不到 {@code workspace_write}；父会话没绑空间，
 * 子智能体一个文件工具都没有。<b>子智能体永远不扩大权限</b>。
 *
 * <h2>为什么不给 workspace_exec / task</h2>
 * <ul>
 *   <li>{@code workspace_exec}：命令要过审批门（批 2/批 3）。子任务的"轮"发生在父轮次<b>内部</b>，
 *       而审批门的前提是"本轮结束、用户答复、下一轮继续"——父轮次没有结束的机会，审批卡片挂不上去。
 *       在子链路里弹一张审批卡片还需要恢复通道知道"这是子任务的"，那层复杂度不属于 MVP。</li>
 *   <li>{@code task}：禁止嵌套。递归深度一旦不可控，成本、取消、审批三层都算不清，
 *       而收益（再隔离一层上下文）几乎没有。</li>
 * </ul>
 * 这两条是<b>常量拒绝</b>，不受配置影响 —— 允许配置把它们打开，等于把 MVP 的边界交给一份 yml。
 */
public final class SubagentToolSet {

    /**
     * 默认白名单 = {@link WorkspaceAccess#WRITE} 档的文件工具（list / read / search / write / edit）。
     * <p>为什么不给 {@code delete}：删除不可撤回的代价最大，应该留在主会话里、在用户眼前做。
     * <p>为什么不给 {@code web_search}：联网会引入引用校验与外部数据边界，父会话的引用校验看不到
     * 子任务的来源，报告里会冒出没有出处的断言。需要联网结论的活留给父自己干。
     */
    public static final List<String> DEFAULT_ALLOWED = List.copyOf(WorkspaceAccess.WRITE.toolNames());

    /** 无论配置怎么写都永远不给的工具（理由见类注释） */
    public static final Set<String> ALWAYS_DENIED = Set.of(TaskTool.NAME, WorkspaceAccess.EXEC_TOOL_NAME);

    /** 白名单收敛：父集 ∩ 白名单，再扣掉 {@link #ALWAYS_DENIED} */
    public static List<ToolSpecification> resolve(List<ToolSpecification> parentSpecs, List<String> allowedTools) {
        List<String> allowed = allowedTools == null || allowedTools.isEmpty() ? DEFAULT_ALLOWED : allowedTools;
        if (parentSpecs == null || parentSpecs.isEmpty()) return List.of();
        List<ToolSpecification> out = new ArrayList<>(parentSpecs.size());
        for (ToolSpecification spec : parentSpecs) {
            String name = spec.name();
            if (ALWAYS_DENIED.contains(name)) continue;
            if (!allowed.contains(name)) continue;
            out.add(spec);
        }
        return out;
    }

    /** 收敛后的工具名集合（执行期越权判定用它，不用再遍历 spec） */
    public static Set<String> names(List<ToolSpecification> specs) {
        Set<String> out = new LinkedHashSet<>();
        if (specs == null) return out;
        for (ToolSpecification spec : specs) {
            if (spec != null && spec.name() != null) out.add(spec.name());
        }
        return out;
    }

    /**
     * 执行期的第二道闸：{@code 名字 ∈ 白名单}。
     * <p>注入期已经裁过，为什么还要判一次：模型可以编造一个没注入的工具名（它见过别的会话的工具），
     * 而 {@code ToolRegistry.execute} 是按名分发的 —— 不判就等于"没注入"变成了唯一防线。
     * 这类越权必须<b>拒绝并如实回灌</b>，不能静默当成成功。
     */
    public static boolean allows(String toolName, Set<String> allowedNames) {
        return toolName != null && allowedNames != null
                && allowedNames.contains(toolName) && !ALWAYS_DENIED.contains(toolName);
    }

    /** 越权拒绝的文案：要写清"为什么不行"，否则模型会换个名字继续试 */
    public static String denyNotice(String toolName) {
        if (TaskTool.NAME.equals(toolName)) {
            return "【已拒绝】子智能体不能再派子任务（禁止嵌套）。请自己完成这件子任务，"
                    + "或在报告里写明需要主智能体再派一次。";
        }
        if (WorkspaceAccess.EXEC_TOOL_NAME.equals(toolName)) {
            return "【已拒绝】子智能体没有命令执行能力（命令审批需要用户在场，而用户看不到你的中间过程）。"
                    + "请在报告里写明需要运行哪条命令，由主智能体交给用户确认。";
        }
        return "【已拒绝】子智能体无权调用工具 " + toolName + "：它不在子智能体白名单内。"
                + "请只用清单里列出的工具，或在报告里写明这项能力是主智能体才有的。";
    }

    /** 本轮第一个 task 调用；没有则 null（同一回合只跑一个子任务，见 §15.7.4） */
    public static ChatChunk firstTaskCall(List<ChatChunk> calls) {
        if (calls == null) return null;
        for (ChatChunk c : calls) {
            if (TaskTool.NAME.equals(c.getTool())) return c;
        }
        return null;
    }

    /** 去掉 task 调用后的其余调用（它们照旧走 executeTools 的同步执行） */
    public static List<ChatChunk> withoutTaskCalls(List<ChatChunk> calls) {
        if (calls == null) return List.of();
        List<ChatChunk> out = new ArrayList<>(calls.size());
        for (ChatChunk c : calls) {
            if (!TaskTool.NAME.equals(c.getTool())) out.add(c);
        }
        return out;
    }

    private SubagentToolSet() {
    }
}
