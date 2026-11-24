package com.dcdr.agent.tool;

import com.dcdr.agent.config.ToolsProperties;
import com.dcdr.agent.workspace.WorkspaceAccess;
import dev.langchain4j.agent.tool.ToolSpecification;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 工具注入期的「会话用途 + 授权档位」过滤测试(V3.3 F-49 / V4.0)。
 * <p>
 * 守的是"模型看不到就不该有的选择":
 * <ul>
 *   <li>对话会话一个工作区工具都不该有 —— 即使调用方误传了全权档位;</li>
 *   <li>工作会话没绑定空间时同样一个都没有(准备态);</li>
 *   <li>绑定后按档位裁: READ 不给写/删, FULL 六个都在。</li>
 * </ul>
 * 两个出口(框架原生 spec / OpenAI 兼容 Map)必须给出一致的集合 —— 换个 Provider 就换权限
 * 是这类实现最隐蔽的 bug, 所以两边都断言。
 */
class ToolRegistryWorkspaceAccessTest {

    private static final Set<String> READ_TOOLS =
            Set.of("workspace_list", "workspace_read", "workspace_search");
    private static final Set<String> WRITE_TOOLS = Set.of("workspace_list", "workspace_read", "workspace_search",
            "workspace_write", "workspace_edit");
    private static final Set<String> FULL_TOOLS = Set.of("workspace_list", "workspace_read", "workspace_search",
            "workspace_write", "workspace_edit", "workspace_delete");

    private static Tool stub(String name) {
        return new Tool() {
            @Override
            public String getName() {
                return name;
            }

            @Override
            public String getDescription() {
                return name;
            }

            @Override
            public String execute(Map<String, Object> params) {
                return "ok";
            }

            @Override
            public boolean supportsStreaming() {
                return true;
            }
        };
    }

    /** 六个工作区工具 + 一个普通工具: 覆盖 READ ⊂ WRITE ⊂ FULL 三档 */
    private static ToolRegistry registry() {
        ToolRegistry registry = new ToolRegistry(new ToolsProperties());
        for (String name : FULL_TOOLS) {
            registry.register(stub(name));
        }
        registry.register(stub("web_search"));
        // 命令工具不在文件族清单里(独立一维), 注册在这里是为了验证它不会被误放行
        registry.register(stub(WorkspaceAccess.EXEC_TOOL_NAME));
        return registry;
    }

    private static Set<String> specNames(List<ToolSpecification> specs) {
        return specs.stream().map(ToolSpecification::name).collect(Collectors.toSet());
    }

    private static Set<String> defNames(List<Map<String, Object>> defs) {
        return defs.stream()
                .map(d -> (Map<?, ?>) d.get("function"))
                .map(f -> f.get("name").toString())
                .collect(Collectors.toSet());
    }

    @Test
    @DisplayName("对话会话: 一个工作区工具都不注入, 即使档位是全权")
    void chatScopeHidesAllWorkspaceTools() {
        ToolRegistry registry = registry();

        Set<String> specs = specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.CHAT));
        assertEquals(Set.of("web_search"), specs,
                "对话会话不碰用户磁盘 —— 误传全权档位也不能把文件工具放出来");

        Set<String> defs = defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.CHAT));
        assertEquals(specs, defs, "两个出口必须给出一致的工具集合");
    }

    @Test
    @DisplayName("工作会话未绑空间: 档位为空时同样没有工作区工具(准备态)")
    void agentScopeWithoutAccessHidesAllWorkspaceTools() {
        ToolRegistry registry = registry();

        assertEquals(Set.of("web_search"), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, null, ToolScope.AGENT)));
        assertEquals(Set.of("web_search"), defNames(registry.getStreamingToolDefinitionsFiltered(
                null, null, ToolScope.AGENT)));
    }

    @Test
    @DisplayName("只读档: 写/删工具不注入, 读工具与非工作区工具照常")
    void readLevelHidesWriteAndDelete() {
        ToolRegistry registry = registry();

        Set<String> specs = specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.READ, ToolScope.AGENT));
        assertEquals(withWeb(READ_TOOLS), specs);

        Set<String> defs = defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.READ, ToolScope.AGENT));
        assertEquals(specs, defs, "两个出口必须给出一致的工具集合");
    }

    @Test
    @DisplayName("可写档: 有 write/edit, 仍无 delete")
    void writeLevelHidesDelete() {
        ToolRegistry registry = registry();

        assertEquals(withWeb(WRITE_TOOLS), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.WRITE, ToolScope.AGENT)));
        assertEquals(withWeb(WRITE_TOOLS), defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.WRITE, ToolScope.AGENT)));
    }

    @Test
    @DisplayName("全权档: 六个工作区工具都在")
    void fullLevelKeepsAll() {
        ToolRegistry registry = registry();

        assertEquals(withWeb(FULL_TOOLS), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.AGENT)));
        assertEquals(withWeb(FULL_TOOLS), defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.AGENT)));
    }

    @Test
    @DisplayName("命令工具: AGENT + 开关开 + 档位>=WRITE 才注入, 其余组合一律不给")
    void execInjectedOnlyWhenAuthorized() {
        ToolRegistry registry = registry();

        // 对话会话: 即使开关开着也不给(命令不碰用户磁盘这条约束更硬)
        assertEquals(Set.of("web_search"), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.CHAT, true)));
        // 工作会话未绑空间(准备态)
        assertEquals(Set.of("web_search"), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, null, ToolScope.AGENT, true)));
        // 只读档 + 开关开: 命令能在目录里写任意文件, READ + 可执行等于假的只读
        assertEquals(withWeb(READ_TOOLS), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.READ, ToolScope.AGENT, true)));
        // 可写档但空间没开开关
        assertEquals(withWeb(WRITE_TOOLS), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.WRITE, ToolScope.AGENT, false)));

        Set<String> expected = new java.util.HashSet<>(withWeb(WRITE_TOOLS));
        expected.add(WorkspaceAccess.EXEC_TOOL_NAME);
        assertEquals(expected, specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.WRITE, ToolScope.AGENT, true)));
        assertEquals(expected, defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.WRITE, ToolScope.AGENT, true)), "两个出口必须给出一致的工具集合");
    }

    @Test
    @DisplayName("平台级清单不按会话裁: Agent 草稿生成要能选到工作区工具")
    void platformScopeKeepsWorkspaceTools() {
        ToolRegistry registry = registry();
        Set<String> all = withExec(withWeb(FULL_TOOLS));

        assertEquals(all, specNames(registry.getStreamingToolSpecificationsFiltered(
                null, null, ToolScope.PLATFORM)));
        // 无参出口(工具盘点 / 启动期自检)与平台级同口径
        assertEquals(all, specNames(registry.getStreamingToolSpecifications()));
        assertEquals(all, defNames(registry.getStreamingToolDefinitions()));
    }

    @Test
    @DisplayName("作用域过滤叠加在 Agent 白名单之上, 不会把白名单外的工具放回来")
    void accessFilterDoesNotBypassWhitelist() {
        ToolRegistry registry = registry();

        Set<String> specs = specNames(registry.getStreamingToolSpecificationsFiltered(
                List.of("workspace_delete", "web_search"), WorkspaceAccess.READ, ToolScope.AGENT));
        assertEquals(Set.of("web_search"), specs,
                "白名单里有 workspace_delete, 但 READ 档不允许 —— 两个条件是与的关系");

        // 白名单里有工作区工具、档位也够, 但会话是对话 → 仍然不给
        assertEquals(Set.of("web_search"), specNames(registry.getStreamingToolSpecificationsFiltered(
                List.of("workspace_delete", "web_search"), WorkspaceAccess.FULL, ToolScope.CHAT)));
    }

    @Test
    @DisplayName("计划模式(V4.0 批 3): 只给读类, 写/删/命令一律不注入 —— 即使档位是全权、命令开关是开的")
    void planScopeKeepsReadOnly() {
        ToolRegistry registry = registry();

        Set<String> expected = withWeb(READ_TOOLS);
        assertEquals(expected, specNames(registry.getStreamingToolSpecificationsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.PLAN, true)),
                "计划没确认就不能动手: 可写档在计划阶段也只给读");
        assertEquals(expected, defNames(registry.getStreamingToolDefinitionsFiltered(
                null, WorkspaceAccess.FULL, ToolScope.PLAN, true)), "两个出口必须给出一致的工具集合");

        // 未绑空间(准备态): 连读工具都没有, 但普通工具照常
        assertEquals(Set.of("web_search"), specNames(registry.getStreamingToolSpecificationsFiltered(
                null, null, ToolScope.PLAN)));
    }

    private static Set<String> withWeb(Set<String> workspaceTools) {
        Set<String> all = new java.util.HashSet<>(workspaceTools);
        all.add("web_search");
        return all;
    }

    private static Set<String> withExec(Set<String> tools) {
        Set<String> all = new java.util.HashSet<>(tools);
        all.add(WorkspaceAccess.EXEC_TOOL_NAME);
        return all;
    }
}
