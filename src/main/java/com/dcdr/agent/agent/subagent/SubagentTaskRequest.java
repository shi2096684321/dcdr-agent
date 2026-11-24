package com.dcdr.agent.agent.subagent;

import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.model.provider.ChatModelProvider;
import dev.langchain4j.agent.tool.ToolSpecification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 一次子任务的执行环境（V4.0 批 4）。
 *
 * <p><b>它是"父回合的裁剪结果"，不是父回合本身</b>：请求副本只带生成参数（温度 / 思考开关 /
 * 结构化输出），历史、图片、知识库选择一概不继承 —— 继承了就白隔离了。
 *
 * <p><b>为什么要显式带 {@code taskTokens}</b>：父回合的单任务预算是一个 {@link AtomicLong}，
 * 只在 {@code chat()} 的局部作用域里。子任务的 usage 必须显式累加进去，不能只靠
 * {@code CostTracker} 落库 —— 落库是另一条异步链路，父的预算判定读的是内层计数器，
 * 两者不同步就意味着"子任务烧的钱不在任何账上"，上限永远不触发（§15.7.6 成本不变量）。
 *
 * @param parentSessionId     父会话 ID：工作区解析、成本归属、输出留存都按它走
 * @param userId              父会话的用户
 * @param description         短标题（界面展示）
 * @param prompt              完整任务说明（子智能体唯一的任务来源）
 * @param provider            复用父回合的模型 Provider（子任务不另选模型：换模型会换掉工具协议）
 * @param modelName           Provider 名，成本计价用
 * @param subRequest          已裁好工具集的请求副本
 * @param subTools            子智能体工具集（父集 ∩ 白名单，已扣掉 task / workspace_exec）
 * @param allowedNames        {@code subTools} 的名字集合（执行期越权判定用）
 * @param taskTokens          父任务的累计 token 计数器（子任务的消耗要累加进去）
 * @param taskTokenLimit      父任务的单任务 token 上限（0 = 不限）
 * @param sessionTokenLimit   单会话 token 预算（0 = 不限）
 * @param sessionTokensBefore 本请求开始前该会话已消耗的 token
 */
public record SubagentTaskRequest(
        String parentSessionId,
        String userId,
        String description,
        String prompt,
        ChatModelProvider provider,
        String modelName,
        ChatRequest subRequest,
        List<ToolSpecification> subTools,
        Set<String> allowedNames,
        AtomicLong taskTokens,
        long taskTokenLimit,
        long sessionTokenLimit,
        long sessionTokensBefore) {

    /**
     * 从父回合的环境裁出子任务环境。
     *
     * @param parentTools 父会话实际注入的工具定义（框架原生 spec，已按档位/作用域/白名单裁过）
     * @param parentDefs  父会话同一批工具的 OpenAI 兼容定义（legacy Provider 回退路径要用；
     *                    两条出口必须给出一致的集合，否则换个 Provider 就换了权限）
     */
    public static SubagentTaskRequest of(String parentSessionId, String userId,
                                         String description, String prompt,
                                         ChatModelProvider provider, ChatRequest parentRequest,
                                         List<ToolSpecification> parentTools,
                                         List<Map<String, Object>> parentDefs,
                                         List<String> allowedTools,
                                         AtomicLong taskTokens, long taskTokenLimit,
                                         long sessionTokenLimit, long sessionTokensBefore) {
        List<ToolSpecification> subTools = SubagentToolSet.resolve(parentTools, allowedTools);
        Set<String> names = SubagentToolSet.names(subTools);

        ChatRequest sub = parentRequest.copyWithoutTools();
        sub.setSessionId(parentSessionId);
        sub.setMessage(prompt);
        // 父会话的图片属于父上下文：子任务只拿到 prompt，带图等于把父的输入塞进子会话
        sub.setImages(new ArrayList<>());
        sub.setToolSpecifications(subTools);
        sub.setTools(filter(parentDefs, names));

        return new SubagentTaskRequest(parentSessionId, userId, description, prompt,
                provider, provider != null ? provider.getName() : null,
                sub, subTools, names,
                taskTokens, taskTokenLimit, sessionTokenLimit, sessionTokensBefore);
    }

    /** 按名字集合裁 OpenAI 兼容定义（形状 {@code {type:function, function:{name,...}}}） */
    private static List<Map<String, Object>> filter(List<Map<String, Object>> defs, Set<String> names) {
        if (defs == null || defs.isEmpty() || names.isEmpty()) return new ArrayList<>();
        List<Map<String, Object>> out = new ArrayList<>(defs.size());
        for (Map<String, Object> def : defs) {
            if (def == null) continue;
            Object fn = def.get("function");
            if (!(fn instanceof Map<?, ?> f) || f.get("name") == null) continue;
            if (names.contains(f.get("name").toString())) out.add(def);
        }
        return out;
    }
}
