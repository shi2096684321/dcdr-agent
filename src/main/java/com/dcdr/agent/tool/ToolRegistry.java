package com.dcdr.agent.tool;

import com.dcdr.agent.config.ToolsProperties;
import com.dcdr.agent.model.langchain4j.JsonSchemaConverter;
import com.dcdr.agent.tool.ask.AskUserTool;
import com.dcdr.agent.tool.result.ToolResultReadTool;
import com.dcdr.agent.tool.skill.SkillLoadTool;
import com.dcdr.agent.workspace.WorkspaceAccess;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 工具注册中心 - 管理所有可用工具
 * <p>
 * V3.0 框架化: 注册时即把工具定义转换为框架规范格式 {@link ToolSpecification} 并缓存
 * (schema 解析/转换只发生一次, 且坏 schema 在启动期暴露而非对话期),
 * LLM 工具定义有两个出口:
 * <ul>
 *   <li>{@link #getStreamingToolSpecificationsFiltered}: 框架原生格式(LangChain4j Provider 直连, 零转换)</li>
 *   <li>{@link #getToolDefinitions}/{@link #getStreamingToolDefinitionsFiltered}: OpenAI 兼容 Map
 *       (legacy 手写 Provider 回退路径, 由缓存 spec 反向派生或保留动态工具原始 JSON)</li>
 * </ul>
 */
@Slf4j
@Component
public class ToolRegistry {

    private final Map<String, Tool> tools = new ConcurrentHashMap<>();
    /** 注册期构建的工具规范格式定义(框架原生) */
    private final Map<String, ToolSpecification> specifications = new ConcurrentHashMap<>();
    /** 注册期构建的 OpenAI 兼容 Map 定义(legacy Provider 回退路径) */
    private final Map<String, Map<String, Object>> openAiDefinitions = new ConcurrentHashMap<>();

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * 平台基础工具: <b>不受 Agent 工具白名单限制</b>。
     * <p>
     * 为什么需要这条例外: 这两个工具不是"某个 Agent 的业务能力", 而是<b>平台机制的一部分</b> ——
     * <ul>
     *   <li>{@code skill_load}: 技能目录由平台注入 system prompt(与 Agent 白名单无关)。
     *       若加载工具被白名单挡住, 就会出现"模型看得见技能清单、却没有任何办法读取"
     *       的自相矛盾状态。</li>
     *   <li>{@code tool_result_read}: 超长工具结果落盘后, 唯一的取回途径。它是 V3.0 就存在的
     *       潜在缺陷 —— Agent 白名单里只要没列它, "落盘 + 分页读取"这条链路对该 Agent 就是断的。</li>
     *   <li>{@code ask_user}: 它是「对话机制」而不是「某个 Agent 的业务能力」。被白名单挡掉的后果
     *       不是"少一个功能", 而是同一个模型在通用助手里有澄清入口、在 Agent 里只能靠猜 ——
     *       而且用户看不出差别在哪。它不执行任何操作(只下发一张卡片), 放行没有任何授权风险。</li>
     *   <li>{@code task}(V4.0 批 4): 与 {@code ask_user} 同类 —— 它是<b>工具循环的机制</b>
     *       ("要不要把这件事关进另一个上下文"是编排层的判断), 不是某个 Agent 的业务能力。
     *       若不豁免, 存量 Agent 的定义里都没有这个名字, 这个能力对它们等于不存在;
     *       而要求用户逐个去编辑 Agent 白名单, 就是把机制正确性寄托在配置纪律上。</li>
     *   <li>{@code show_widget}(V4.0 批 5): 同理, 它是<b>呈现机制</b>(把一张图交给前端画),
     *       不是一个 Agent 的业务能力。它不扩大任何权限 —— 内容受白名单与体积上限约束,
     *       渲染在无脚本的 sandbox iframe 里。不豁免的后果同上: 存量 Agent 永远画不出图。
     *       关闭开关时它压根不注册(见 {@code ShowWidgetTool} 上的 {@code @ConditionalOnProperty})。</li>
     * </ul>
     * 安全上可接受: 三者都不扩大权限 —— 前两个是<b>只读</b>且读取范围受会话/用户约束
     * (skill_load 按归属过滤, tool_result_read 按会话目录 + 路径穿越校验);
     * {@code task} 派出的子智能体工具集是<b>父集的子集</b>(见 {@code SubagentToolSet}),
     * 且只在工作会话注入(见 {@code accessAllows})。
     * <p>
     * 不用"把这几名字写进每个 Agent 的白名单"来解决: 那样任何新增 Agent、克隆、模板导入
     * 都要记得带上它们, 属于把机制正确性寄托在配置纪律上。
     */
    private static final Set<String> PLATFORM_TOOLS =
            Set.of(SkillLoadTool.NAME, ToolResultReadTool.NAME, AskUserTool.NAME, TaskTool.NAME,
                    com.dcdr.agent.tool.widget.ShowWidgetTool.NAME);

    /** 平台机制工具的只读视图(供启动期自检复用, 避免第二份真值源) */
    public static Set<String> platformToolNames() {
        return PLATFORM_TOOLS;
    }

    private final ToolsProperties toolsProperties;

    public ToolRegistry(ToolsProperties toolsProperties) {
        this.toolsProperties = toolsProperties;
    }

    /**
     * 部署期开关(V3.2): 该工具是否被允许暴露给模型。
     * <p>
     * 只影响"注入给 LLM"这条路径 —— {@link #getTool(String)} / {@link #execute} 不受影响,
     * 因此 workflow 节点、内部调用等按名执行的场景不会因为部署方裁剪而失效。
     * 平台机制工具永远放行(理由见 {@link #PLATFORM_TOOLS})。
     */
    private boolean deploymentAllowed(String name) {
        if (PLATFORM_TOOLS.contains(name)) {
            return true;
        }
        List<String> allowed = toolsProperties.getEnabled();
        return allowed == null || allowed.isEmpty() || allowed.contains(name);
    }

    public void register(Tool tool) {
        tools.put(tool.getName(), tool);
        try {
            ToolSpecification spec = buildSpecification(tool);
            if (spec != null) {
                specifications.put(tool.getName(), spec);
                openAiDefinitions.put(tool.getName(), buildOpenAiDefinition(tool, spec));
                log.info("注册工具: {}", tool.getName());
            } else {
                log.warn("工具 {} 的参数 schema 不可用, 已注册执行但不暴露给 LLM", tool.getName());
            }
        } catch (Exception e) {
            // schema 构建失败: 工具仍可按名执行(workflow 等路径), 仅不暴露给 LLM
            log.error("工具 {} 的 ToolSpecification 构建失败, 已注册执行但不暴露给 LLM", tool.getName(), e);
            specifications.remove(tool.getName());
            openAiDefinitions.remove(tool.getName());
        }
    }

    public Tool getTool(String name) {
        return tools.get(name);
    }

    /** V3.0-rc F-37: 反注册工具 (插件卸载/热重载用) */
    public void unregister(String name) {
        tools.remove(name);
        specifications.remove(name);
        openAiDefinitions.remove(name);
    }

    public Collection<Tool> getAllTools() {
        return tools.values();
    }

    /** 执行工具 */
    public String execute(String toolName, Map<String, Object> params) {
        Tool tool = tools.get(toolName);
        if (tool == null) {
            return "工具不存在: " + toolName;
        }
        try {
            log.debug("执行工具: {}, 参数: {}", toolName, params);
            return tool.execute(params);
        } catch (Exception e) {
            log.error("工具执行失败: {}", toolName, e);
            return "工具执行失败: " + e.getMessage();
        }
    }

    /**
     * 执行工具并返回结构化结果(含来源信息, 如联网搜索的 references)。
     * 相比 {@link #execute} 仅返回纯文本, 此方法保留 {@link ToolInfo#getSources()} 等扩展字段。
     */
    public ToolInfo executeInfo(String toolName, Map<String, Object> params) {
        Tool tool = tools.get(toolName);
        if (tool == null) {
            return ToolInfo.text("工具不存在: " + toolName);
        }
        try {
            log.debug("执行工具: {}, 参数: {}", toolName, params);
            return tool.executeWithInfo(params);
        } catch (Exception e) {
            log.error("工具执行失败: {}", toolName, e);
            return ToolInfo.text("工具执行失败: " + e.getMessage());
        }
    }

    /** 判断是否有已注册工具 */
    public boolean hasTools() {
        return !tools.isEmpty();
    }

    /**
     * 构建工具的框架规范格式定义。
     * <p>
     * schema 来源优先级: {@link Tool#getParameters()}(静态工具, 框架类型直供) →
     * {@link Tool#getParameterSchema()} JSON 解析(动态工具, 如 MCP inputSchema)。
     * 两者均缺省视为无参数工具。
     */
    private ToolSpecification buildSpecification(Tool tool) throws Exception {
        JsonObjectSchema parameters = tool.getParameters();
        if (parameters == null) {
            String json = tool.getParameterSchema();
            if (json != null && !json.isBlank()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> schemaMap = MAPPER.readValue(json, Map.class);
                parameters = JsonSchemaConverter.toObjectSchema(schemaMap);
            }
        }
        ToolSpecification.Builder builder = ToolSpecification.builder()
                .name(tool.getName())
                .description(tool.getDescription());
        if (parameters != null) {
            builder.parameters(parameters);
        }
        return builder.build();
    }

    /**
     * 构建 OpenAI 兼容 function 定义(legacy Provider 回退路径)。
     * <p>
     * 动态 schema 工具保留原始 JSON 解析结果(避免 spec 往返转换损失 $ref 等特性);
     * 静态工具(schema 仅存在于框架类型)由缓存 spec 反向派生。
     */
    private Map<String, Object> buildOpenAiDefinition(Tool tool, ToolSpecification spec) throws Exception {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", tool.getName());
        function.put("description", tool.getDescription());

        String json = tool.getParameterSchema();
        if (json != null && !json.isBlank()) {
            @SuppressWarnings("unchecked")
            Map<String, Object> parameters = MAPPER.readValue(json, Map.class);
            function.put("parameters", parameters);
        } else if (spec.parameters() != null) {
            function.put("parameters", JsonSchemaConverter.fromObjectSchema(spec.parameters()));
        }

        Map<String, Object> def = new LinkedHashMap<>();
        def.put("type", "function");
        def.put("function", function);
        return def;
    }

    /**
     * 返回部署允许暴露的、全部已注册工具的框架原生 ToolSpecification(V3.0 主路径,
     * LangChain4j Provider 直接消费, 无 Map 往返转换)。
     * <p>
     * V3.2 起含 {@code agent-tools.enabled} 的部署过滤 —— 与 {@link #getStreamingToolSpecifications()}
     * 的差别只剩"是否要求 supportsStreaming"。
     */
    public List<ToolSpecification> getToolSpecifications() {
        return getStreamingToolSpecificationsFiltered(null, false, null, ToolScope.PLATFORM, false);
    }

    /**
     * 构建成功的工具名(不受部署白名单影响)。
     * <p>
     * 启动期自检必须用这个而不是 {@link #getToolSpecifications()}: 后者已按部署白名单过滤,
     * 拿它去判断"schema 是否构建成功", 会把"故意不暴露"误报成"schema 坏了"。
     */
    public Set<String> getSpecifiedToolNames() {
        return Set.copyOf(specifications.keySet());
    }

    /**
     * 仅返回标记 supportsStreaming()=true 的工具规范, 供流式对话(chat)注入。
     * <p>
     * <b>本签名给平台级清单用, 不按会话裁工作区工具</b>(工具盘点、启动期自检)。真正注入某次对话
     * 必须走带 {@link ToolScope} 的重载 —— 会话有没有文件能力, 取决于它是什么用途的会话。
     */
    public List<ToolSpecification> getStreamingToolSpecifications() {
        return getStreamingToolSpecificationsFiltered(null, ToolScope.PLATFORM);
    }

    /**
     * V2.3 自定义 Agent 工具白名单过滤版本的流式工具规范(平台级清单, 不按会话裁)。
     * <p>
     * 当 {@code allowedToolNames} 为 null/空时, 返回全部 streaming 工具规范;
     * 否则仅返回名称在白名单中的工具。无论哪种情况, 都还要先过部署期白名单
     * ({@code agent-tools.enabled}, 见 {@link #deploymentAllowed}),
     * 且平台机制工具始终放行。
     */
    public List<ToolSpecification> getStreamingToolSpecificationsFiltered(
            List<String> allowedToolNames, ToolScope scope) {
        return getStreamingToolSpecificationsFiltered(allowedToolNames, true, null, scope, false);
    }

    /**
     * 追加"会话用途 + 工作区授权档位"过滤的流式工具规范(V3.3 F-49 / V4.0)。
     * <p>
     * 为什么要在注入期就裁掉, 而不是保留全部定义、等执行期由
     * {@code WorkspacePathResolver.requireAccess} 返回 403: 后者虽然同样安全, 但模型会先发起调用、
     * 拿到一段"权限不足"的文案、再换一种方式重试 —— 白白烧掉一到两轮, 用户看到的是"它卡住了"。
     * 不注入, 模型就压根没有这个选项。
     * <p>
     * {@code access} 为 {@code null} 且 {@code scope=AGENT} 表示"工作会话但没绑定空间",
     * 此时同样一个工作区工具都不给(那个会话此刻没有可操作的目录)。
     */
    public List<ToolSpecification> getStreamingToolSpecificationsFiltered(
            List<String> allowedToolNames, WorkspaceAccess access, ToolScope scope) {
        return getStreamingToolSpecificationsFiltered(allowedToolNames, access, scope, false);
    }

    /**
     * 追加命令开关的版本(V4.0): 与上一个重载的唯一差别是是否注入 {@code workspace_exec}。
     * <p>
     * 为什么不把命令开关塞进 {@link WorkspaceAccess}: 那三档是"文件族"的并集关系,
     * 命令是独立能力(见 {@link WorkspaceAccess#EXEC_TOOL_NAME} 的注释)。默认 {@code false}
     * 是"收紧要安全的那一侧" —— 忘传参数的后果是少给一个高危工具。
     */
    public List<ToolSpecification> getStreamingToolSpecificationsFiltered(
            List<String> allowedToolNames, WorkspaceAccess access, ToolScope scope, boolean execEnabled) {
        return getStreamingToolSpecificationsFiltered(allowedToolNames, true, access, scope, execEnabled);
    }

    private List<ToolSpecification> getStreamingToolSpecificationsFiltered(
            List<String> allowedToolNames, boolean streamingOnly, WorkspaceAccess access, ToolScope scope,
            boolean execEnabled) {
        boolean filter = allowedToolNames != null && !allowedToolNames.isEmpty();
        List<ToolSpecification> result = new ArrayList<>();
        for (Map.Entry<String, ToolSpecification> e : specifications.entrySet()) {
            if (streamingOnly && !tools.get(e.getKey()).supportsStreaming()) continue;
            if (!deploymentAllowed(e.getKey())) continue;
            if (filter && !allowedToolNames.contains(e.getKey()) && !PLATFORM_TOOLS.contains(e.getKey())) {
                continue;
            }
            if (!accessAllows(e.getKey(), access, scope, execEnabled)) continue;
            result.add(e.getValue());
        }
        return result;
    }

    /**
     * 会话作用域 + 授权档位过滤: 只作用于工作区工具族, 其它工具一律放行。
     * <p>
     * 两个条件是与的关系, 缺一不可:
     * <ul>
     *   <li><b>作用域必须是 AGENT</b> —— 对话会话不接触用户磁盘, 即使调用方误传了档位;
     *       工作会话未绑定空间时档位为 {@code null}, 同样一个都不给。这里刻意不再保留
     *       "null 档位 = 放行"的老语义: 那个写法在当时(只有工作会话)是对的, 现在会把
     *       6 个工作区工具灌进纯聊天会话, 模型试调一次拿到"未选择工作区", 白烧一轮。</li>
     *   <li><b>档位必须覆盖该工具</b> —— READ 不给写/删(FULL ⊃ WRITE ⊃ READ)。</li>
     * </ul>
     * {@link ToolScope#PLATFORM} 不是会话, 不做这层裁剪(理由见该枚举的注释)。
     * <p>
     * <b>命令工具单独一条</b>: 它不在文件族清单里(见 {@link WorkspaceAccess#EXEC_TOOL_NAME}),
     * 所以上面的 {@code isWorkspaceTool} 判不到它 —— 若不在下面显式拦住, 它会在对话会话里被放出去。
     * 成立条件是「AGENT + 空间开了开关 + 档位 >= WRITE」, 与执行期 {@code WorkspaceExecService} 同源。
     */
    private static boolean accessAllows(String toolName, WorkspaceAccess access, ToolScope scope,
                                        boolean execEnabled) {
        // V4.0 批 4 子智能体: 只在工作会话给, 对话/计划会话一律不给。
        // 对话会话没有文件工具, 派一个"什么都干不了"的子智能体只是白烧几轮 token;
        // 计划会话的本意是"只出计划不动手", 而子智能体会写文件 —— 让它出现在计划态等于开个后门。
        // PLATFORM 放行: Agent 草稿/工具盘点要能看见它(否则用户没法在 Agent 里选到)。
        if (TaskTool.NAME.equals(toolName)) {
            return scope == ToolScope.AGENT || scope == ToolScope.PLATFORM;
        }
        // V4.0 批 3 计划模式: 读类照旧, 写/删/命令一个都不给。
        // 先判它再判档位: 计划态的边界比档位更强, 可写档在这里也要收成只读能力。
        if (scope == ToolScope.PLAN) {
            if (WorkspaceAccess.EXEC_TOOL_NAME.equals(toolName)) return false;
            if (!WorkspaceAccess.isWorkspaceTool(toolName)) return true;
            return access != null && WorkspaceAccess.READ.allowsTool(toolName);
        }
        if (WorkspaceAccess.EXEC_TOOL_NAME.equals(toolName)) {
            return execAllows(access, scope, execEnabled);
        }
        if (!WorkspaceAccess.isWorkspaceTool(toolName)) return true;
        if (scope == ToolScope.PLATFORM) return true;
        return scope == ToolScope.AGENT && access != null && access.allowsTool(toolName);
    }

    /** 命令工具的注入条件: 平台级清单永远展示, 会话级必须三层全满足 */
    private static boolean execAllows(WorkspaceAccess access, ToolScope scope, boolean execEnabled) {
        if (scope == ToolScope.PLATFORM) return true;
        if (scope != ToolScope.AGENT || access == null) return false;
        // 命令能在目录里写任意文件: READ + 可执行等于假的只读, 所以档位这一条不能只看 execEnabled
        return execEnabled && access != WorkspaceAccess.READ;
    }

    /**
     * 返回全部已注册工具的 OpenAI tools 定义(legacy 手写 Provider 兼容路径)。
     */
    public List<Map<String, Object>> getToolDefinitions() {
        return getStreamingToolSpecificationsFiltered(null, false, null, ToolScope.PLATFORM, false).stream()
                .map(spec -> openAiDefinitions.get(spec.name()))
                .filter(Objects::nonNull)
                .collect(ArrayList::new, ArrayList::add, ArrayList::addAll);
    }

    /**
     * 仅返回标记 supportsStreaming()=true 的工具定义, 供流式对话(chat)注入。
     * <p>平台级清单, 不按会话裁 —— 理由同 {@link #getStreamingToolSpecifications()}。
     */
    public List<Map<String, Object>> getStreamingToolDefinitions() {
        return getStreamingToolDefinitionsFiltered(null, ToolScope.PLATFORM);
    }

    /**
     * V2.3 自定义 Agent 工具白名单过滤版本(OpenAI 兼容格式), 平台级清单(不按会话裁)。
     * <p>
     * 当 {@code allowedToolNames} 为 null/空时, 返回全部 streaming 工具定义 (与
     * {@link #getStreamingToolDefinitions()} 等价); 否则仅返回名称在白名单中的工具。
     */
    public List<Map<String, Object>> getStreamingToolDefinitionsFiltered(
            List<String> allowedToolNames, ToolScope scope) {
        return getStreamingToolDefinitionsFiltered(allowedToolNames, null, scope);
    }

    /**
     * 追加"会话用途 + 工作区授权档位"过滤的流式工具定义(OpenAI 兼容格式), 与
     * {@link #getStreamingToolSpecificationsFiltered(List, WorkspaceAccess, ToolScope)}
     * 保持同一套判定 —— 两条注入路径(框架原生 / legacy Map)必须给出同样的工具集合,
     * 否则换个 Provider 就换了权限。
     */
    public List<Map<String, Object>> getStreamingToolDefinitionsFiltered(
            List<String> allowedToolNames, WorkspaceAccess access, ToolScope scope) {
        return getStreamingToolDefinitionsFiltered(allowedToolNames, access, scope, false);
    }

    /** 追加命令开关的版本(V4.0), 判定与 {@link #getStreamingToolSpecificationsFiltered(List, WorkspaceAccess, ToolScope, boolean)} 同源 */
    public List<Map<String, Object>> getStreamingToolDefinitionsFiltered(
            List<String> allowedToolNames, WorkspaceAccess access, ToolScope scope, boolean execEnabled) {
        boolean filter = allowedToolNames != null && !allowedToolNames.isEmpty();
        List<Map<String, Object>> defs = new ArrayList<>();
        for (Map.Entry<String, Tool> e : tools.entrySet()) {
            if (!e.getValue().supportsStreaming()) continue;
            if (!deploymentAllowed(e.getKey())) continue;
            if (filter && !allowedToolNames.contains(e.getKey()) && !PLATFORM_TOOLS.contains(e.getKey())) {
                continue;
            }
            if (!accessAllows(e.getKey(), access, scope, execEnabled)) continue;
            Map<String, Object> def = openAiDefinitions.get(e.getKey());
            if (def != null) {
                defs.add(def);
            }
        }
        return defs;
    }
}
