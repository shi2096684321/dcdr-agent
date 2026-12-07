# Spec Delta: 去掉 supportsStreaming

Status: implemented（2026-12-07；T0～T9 完成，AC-D1-01～07 验证通过）
Baseline: `specs/tool-management/spec.md`（2026-12-07 批准，决策 D1）
Module id: `tool-registry`、`tool-contract`（见 baseline 第 0 节）
Version: 1.0.0

---

## 实现记录（2026-12-07）

- 影响面从计划中的 24 个实现类补到 **26 个**：T1 编译清单暴露 `agent/memory/longterm/MemoryTool`、`rag/tool/KnowledgeSearchTool` 两个包外实现也覆写了该方法；测试侧同步补 3 个文件（`ApplicationContextTest`、`MemoryToolTest`、`ToolResultGovernanceTest`）。`plan.md` 与 `tasks.md` 已同步。
- O1 合并完成：四个平台清单出口收敛为 `getToolSpecifications()` / `getToolDefinitions()`；带 `ToolScope` 的过滤方法按用户裁决去掉 `Streaming` 前缀（`getToolSpecificationsFiltered` / `getToolDefinitionsFiltered`），`plan.md` 的 P3 已同步改写；`AgentOrchestrator:620,627` 同步到新出口。
- O2 不兼容完成：`McpServerProperties.streamingTools` 字段、`McpAutoConfiguration` 的 streaming 计算、`McpTool` 的 streaming 字段与构造器参数、yml 注释示例全部删除。
- 验证：`mvn -q -o compile -DskipTests` 通过；`src/` 下 `supportsStreaming` / `getStreamingTool` 零命中；10 个测试类定点重跑退出码 0（见 `tasks.md` T7）。

---

## ASSUMPTIONS I'M MAKING

1. 删除范围只限 `supportsStreaming()` 及其过滤逻辑；**不删** `untrustedOutput()`、不动 `Tool.execute()` / `executeWithInfo()` 契约。
2. "模型能看到什么工具"继续由四层既有机制决定：`agent-tools.enabled`、`allowedToolNames`、`ToolScope`、`WorkspaceAccess`；本变更不放宽任何一层。
3. 平台清单方法（`getToolSpecifications()` / `getStreamingToolSpecifications()` / `getToolDefinitions()` / `getStreamingToolDefinitions()`）是 public API，已有调用方 `ToolInventory.java:53,55`、`AgentDraftGenerator.java:191`；本轮只改变集合语义，签名去留见 Open Question O1。
4. 当前工作树中 `ArtifactPresentTool.supportsStreaming()` 已被改回 `true`，原提示词契约矛盾已消除；本变更是架构简化，不是 bug 修复。

以上任何一条不对请纠正——它们决定改动边界与回归范围。

---

## Objective

移除工具契约里冗余的 `supportsStreaming()`，把"是否暴露给模型"的判定收敛到四层既有机制，消除第五层重复过滤和"工具注册了但模型看不到"的陷阱。

对应 baseline 决策 D1：该方法的语义是"是否允许在流式对话暴露"，与协议层流式输出无关，名字误导；效果与白名单 / scope / 档位重叠；默认值 `false` 把护栏放在每个实现类里，靠实现者记得覆写 —— `present_files` 曾因此被挡在注入清单外。

---

## Current Behavior

- `Tool.java:49-55` 定义 `default boolean supportsStreaming() { return false; }`。
- 24 个具体工具类**全部覆写**（已全量核对）：
  - 常量 `true`：全部 8 个 `workspace_*`（含 `ArtifactPresentTool.java:71`）、`calculator`、`time`、`weather`、`image_generation`、`code_interpreter`、`task`、`todo_write`、`ask_user`、`skill_load`、`tool_result_read`、`show_widget`。
  - 动态值：`McpTool.java:77` 按服务端 `streaming` 字段、`WebSearchTool.java:99` / `WebExtractTool.java:97` 按 `config.isEnabled()`、`ToolPlugin.java:56` / `PluginToolAdapter.java:41` 按插件声明透传。
- `ToolRegistry` 两处过滤：私有 `getStreamingToolSpecificationsFiltered(..., boolean streamingOnly, ...)` 的 `ToolRegistry.java:304`，以及 `getStreamingToolDefinitionsFiltered(...)` 的 `ToolRegistry.java:410`。
- 四个平台清单出口因 `streamingOnly` 取值不同产生两组集合：`getToolSpecifications()`（233）、`getToolDefinitions()`（368）传 `false`；`getStreamingToolSpecifications()`（254）、`getStreamingToolDefinitions()`（379）经重载传 `true`。
- 主链路 `AgentOrchestrator.java:621-629` 调用带 `ToolScope` / `WorkspaceAccess` 的重载，隐含 `streamingOnly=true`。

---

## New Behavior

1. `Tool` 接口不再声明 `supportsStreaming()`；`ToolPlugin` SPI 与 `PluginToolAdapter` 的透传一并删除。
2. 所有 24 个工具类删除对应覆写；`McpTool` 的 streaming 字段、`WebSearchTool` / `WebExtractTool` 依据能力开关返回该值的逻辑删除 —— 这两类工具"是否暴露给模型"改由注册期 `agent-tools.enabled` 白名单决定，不再由工具自报。
3. `ToolRegistry` 删除 `streamingOnly` 参数，两处过滤（`304`、`410`）删除；四个平台清单出口**合并为一个**（O1 已裁决），仍受 `deploymentAllowed` + `allowedToolNames` + `ToolScope` + `WorkspaceAccess` 约束。调用方同步修改：`ToolInventory.java:53,55`、`AgentDraftGenerator.java:191`。方法名与最终签名见下方 O1 决策。
4. `McpServerProperties.streamingTools` 配置字段及 `McpAutoConfiguration.java:64-68` 的 streaming 计算一并删除（O2 已裁决：不兼容），MCP 工具注册不再携带该字段。
5. 注入期的可见性判定只有一条路径：四层过滤 + 命令独立开关，框架原生 spec 与 legacy Map 两条格式出口保持同源。

---

## Success Criteria

> Proof 命令均为定点重跑；本变更落实后需全部通过，且 baseline 的 AC-01～AC-12 不回归。

### AC-D1-01: [MUST] 接口与实现无残留

Given 生产代码已完成删除，When 全仓搜索 `supportsStreaming`，Then 只在 `specs/` 与 git 历史中出现，`src/` 下零命中，且 `mvn -q -o compile -DskipTests` 通过。

**Proof:** `mvn -q -o compile -DskipTests` + 全仓 grep

### AC-D1-02: [MUST] 已注册工具不再被流式开关隐藏

Given 工作会话 `scope=AGENT`、`access=FULL`、白名单留空、`execEnabled=true`，When 注入工具，Then 所有已注册工具（包括原 `supportsStreaming()=false` 的）都出现在工具集中。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`（新增一条覆盖用例）

### AC-D1-03: [MUST] [UNCHANGED] 四条既有边界不回归

Given 原 baseline 的 AC-03（CHAT 零文件工具）、AC-04（未绑定空间零文件工具）、AC-05（PLAN 只读）、AC-07（部署白名单 + 平台豁免），When 重跑，Then 全部继续通过。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest,ToolRegistryTest`

### AC-D1-04: [MUST] [UNCHANGED] 两条注入出口集合一致

Given 同一 `allowedToolNames` / `WorkspaceAccess` / `ToolScope` / `execEnabled`，When 分别取框架原生 spec 与 legacy Map，Then 工具名集合相同。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-D1-05: [MUST] 动态工具改由白名单表达

Given `agent-tools.enabled` 只列 `calculator`，且存在一个不在名单中的 MCP 工具，When 注入，Then 该 MCP 工具不出现；白名单留空时出现。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryTest`（新增动态工具用例）

### AC-D1-06: [MUST] 清单盘点与草稿生成集合同源

Given 平台清单出口，When 调用 `ToolInventory` 与 `AgentDraftGenerator` 使用的两组方法，Then 返回同一工具集合（差异只来自 `deploymentAllowed`）。

**Proof:** `mvn -q -o test -Dtest=ToolInventoryTest`

### AC-D1-07: [SHOULD] 回归测试全绿

Given 工具管理相关测试集，When 全量重跑，Then 无失败、无跳过（Windows 符号链接用例除外）。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest,ToolInventoryTest,WorkspaceAccessTest,ArtifactPresentToolTest,ShowWidgetToolTest,ToolOutputBoundaryTest`

---

## Boundaries

**只在本 delta 内变更的边界（其余继承 baseline 第 6 节）**

- **Always do**：改公共签名前 grep 全部调用方（constitution 第 20 条）；两条注入出口保持同源；不变量 AC-03～AC-07 继续通过。
- **Ask first**：无（O1 / O2 已裁决）。
- **Never do**：借删除之机改包结构或重命名工具；把 `agent-tools.enabled` 默认值改成显式清单（D2 已裁决保留留空全放行）；动 `untrustedOutput()` 的信任边界语义；借机合入 D3/D4 的实现。

---

## 决策记录（2026-12-07）

### O1：平台清单方法合并修改（裁决：合并）

**决定**：把四个平台清单出口合并成一个，同时修改调用方 `ToolInventory.java:53,55`、`AgentDraftGenerator.java:191`，不为兼容性保留同名方法。

**理由**：既然 `streamingOnly` 消失，四个方法返回的集合完全相同，保留四个同义方法只会留下"看起来有区别"的误导；全仓调用方已核对，只有这两处，改动面可控。

**目标形态（供 PLAN 细化）**：

| 现有 | 合并后 |
|---|---|
| `getToolSpecifications()`、`getStreamingToolSpecifications()` | 一个返回 `List<ToolSpecification>` 的方法，建议名 `getToolSpecifications()` |
| `getToolDefinitions()`、`getStreamingToolDefinitions()` | 一个返回 `List<Map<String, Object>>` 的方法，建议名 `getToolDefinitions()` |

两者都走同一套 `deploymentAllowed` + `allowedToolNames` + `ToolScope` + `WorkspaceAccess` 过滤，不再有 `streamingOnly` 参数。带 `ToolScope` 的 `getStreamingToolSpecificationsFiltered` / `getStreamingToolDefinitionsFiltered` 因主链路必须使用，方法名是否去掉 `Streaming` 前缀留 PLAN 决定（纯命名，不改变集合）。

### O2：MCP streaming 配置不兼容（裁决：不要兼容，直接删）

**不兼容会怎样（已核实）**：
- `streaming-tools` 字段只出现在 `McpServerProperties.java:61`、`McpAutoConfiguration.java:64-65` 和 `application.yml:1140-1142` 的**注释示例**里；实际配置是 `mcp.servers: []`（1139 行），没有任何真实条目使用。
- 删除后，若用户的 `application-local.yml` 里写了该字段：Spring Boot 默认 `ignoreUnknownFields=true`，**不会启动失败**，只是该字段被静默忽略；MCP 工具全部按"可暴露"处理，改由 `agent-tools.enabled` 白名单决定可见性。
- 唯一语义变化：`streaming-tools` 原本能"只让白名单内的 MCP 工具进入对话"，删除后这层能力消失，收敛到部署白名单（D1 的既定目标）。

**决定**：删除 `McpServerProperties.streamingTools`、`McpAutoConfiguration` 的 streaming 计算、`McpTool` 的 streaming 字段与两个带该参数的构造器；不做兼容别名、不保留弃用字段。注释示例同步删除，避免文档指向不存在的配置。

**边界**：个人本地单机部署、无外部消费者，破坏性可接受；若未来出现需要"按 MCP 工具粒度收窄"的场景，走 `agent-tools.enabled` 白名单，不再恢复该字段。
