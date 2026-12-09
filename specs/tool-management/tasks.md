# Tasks: 去掉 supportsStreaming（D1）

> 对应 `SPEC-remove-supports-streaming.md`（Approved）+ `plan.md`（Approved）。按依赖顺序排列，每任务一次聚焦 session 完成。
> 任务粒度：≤5 文件、带验收条件、带验证命令。不变量 AC-D1-03/04 在每个涉及注入的任务末尾都要过一遍。

---

- [ ] **T0 — 基线留底**
  - Acceptance: 改动前定点测试全绿，记录退出码与日志中预期 ERROR 行的口径，作为后续回归的对照基线。
  - Verify: `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest,ToolInventoryTest,WorkspaceAccessTest,ToolOutputBoundaryTest`
  - Files: 无（只跑命令）

- [ ] **T1 — 删接口契约 SPI**
  - Acceptance: `Tool.java` 删除 `supportsStreaming()` 默认方法；`ToolPlugin.java` 删除 SPI 默认方法与 `of(...)` 工厂对应参数；`ToolPluginAdapter.java` 删除透传覆写。编译错误清单恰好是待删的 24 个实现类，无意外调用方。
  - Verify: `mvn -q -o compile -DskipTests`；记录编译错误文件清单并与 24 个实现类比对
  - Files: `tool/Tool.java`、`tool/plugin/ToolPlugin.java`、`tool/plugin/PluginToolAdapter.java`

- [ ] **T2 — 删工作区族覆写（8）**
  - Acceptance: `ArtifactPresentTool`、`WorkspaceList/Read/Search/Write/Edit/DeleteTool`、`WorkspaceExecTool` 的 `supportsStreaming()` 覆写全部删除；无其他改动。
  - Verify: `mvn -q -o compile -DskipTests`（仍有基础工具类的预期错误）
  - Files: `tool/workspace/` 下 8 个工具类

- [ ] **T3 — 删基础工具与平台机制覆写（14）**
  - Acceptance: `CalculatorTool`、`TimeTool`、`WeatherTool`、`ImageGenerationTool`、`CodeInterpreterTool`、`TodoWriteTool`、`TaskTool`、`SkillLoadTool`、`ToolResultReadTool`、`AskUserTool`、`ShowWidgetTool`、`WebExtractTool` 的覆写删除；**补 plan 遗漏的两个包外实现**：`agent/memory/longterm/MemoryTool.java:62-67`、`rag/tool/KnowledgeSearchTool.java:157-161`（T1 编译清单暴露）；无其他改动。
  - Verify: `mvn -q -o compile -DskipTests`（仍有动态工具的预期错误）
  - Files: 上述 14 个工具类（分三批，仍属同一聚焦 session）

- [ ] **T4 — 删动态语义工具 + MCP 配置（4）**
  - Acceptance: `WebSearchTool` 删覆写；`McpTool` 删 `streaming` 字段、两个构造器参数与覆写；`McpServerProperties` 删 `streamingTools` 字段及注释示例；`McpAutoConfiguration` 删 streaming 计算并把构造器调用改为新签名；`application.yml` 删 `streaming-tools` 注释示例。
  - Verify: `mvn -q -o compile -DskipTests` 通过；`grep -rn supportsStreaming src/main/java` 零命中
  - Files: `tool/websearch/WebSearchTool.java`、`tool/mcp/McpTool.java`、`config/McpServerProperties.java`、`config/McpAutoConfiguration.java`、`resources/application.yml`（5 个，达上限）

- [ ] **T5 — ToolRegistry 收敛过滤与合并出口**
  - Acceptance: 删除私有过滤方法的 `streamingOnly` 参数与两处过滤（304/410）；四个平台清单出口合并为 `getToolSpecifications()` / `getToolDefinitions()`，都走 `deploymentAllowed` + `allowedToolNames` + `ToolScope` + `WorkspaceAccess` 同一过滤链（`getToolSpecifications` 的"不受部署白名单"语义保持不变）；带 `ToolScope` 的过滤方法按 P3 去掉 `Streaming` 前缀；类注释 23-27 行同步。
  - Verify: `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest`（旧断言失败属预期，下一步修）
  - Files: `tool/ToolRegistry.java`

- [ ] **T6 — 改清单调用方**
  - Acceptance: `ToolInventory.java:53,55` 与 `AgentDraftGenerator.java:191` 改用合并后的 `getToolSpecifications()`；`ToolInventory` 的"不受部署白名单影响"注释保持有效；`AgentDraftGenerator:186` 注释同步。
  - Verify: `mvn -q -o compile -DskipTests` 通过
  - Files: `tool/ToolInventory.java`、`agent/definition/AgentDraftGenerator.java`

- [ ] **T7 — 测试断言收敛 + 守卫用例**（影响面已补全：5 个测试文件）
  - Acceptance: `ToolRegistryWorkspaceAccessTest` 改流式相关断言（`:55` 匿名工具的覆写删除）并新增"已注册工具全部可见"守卫（AC-D1-02）；`ToolRegistryTest` 删两处匿名工具覆写（`:59`、`:274`）与 `:125` 注释、新增动态工具由白名单决定的用例（AC-D1-05）；`ToolInventoryTest` 改方法名与集合断言（AC-D1-06）；**`ApplicationContextTest.java:106` 的 `Tool::supportsStreaming` 守卫改为"所有已注册工具"口径**（这是 P5 守卫的现成落点，复用而非新建）；**`MemoryToolTest.java:234-239` 删除流式专项用例**；**`ToolResultGovernanceTest.java:201` 删流式断言**；`WorkspaceAccessTest` 不改代码只重跑。
  - Verify: `mvn -q -o test -Dtest=ApplicationContextTest,ToolRegistryTest,ToolRegistryWorkspaceAccessTest,ToolInventoryTest,WorkspaceAccessTest,MemoryToolTest,ToolResultGovernanceTest,ArtifactPresentToolTest,ShowWidgetToolTest,ToolOutputBoundaryTest`
  - Files: 上述 7 个测试文件改、3 个只跑不改

- [ ] **T8 — D2 注释补充**
  - Acceptance: `application.yml:983-996` 的 `agent-tools.enabled` 注释补一句"留空 = 不收窄；能力是否启用看 widget/exec/subagent 开关，写删权限看 WorkspaceAccess"，消除与宪法第 14 条的误读；不改任何默认值。
  - Verify: 人工核对注释文本；`mvn -q -o compile -DskipTests`
  - Files: `resources/application.yml`

- [ ] **T9 — 文档收尾**
  - Acceptance: delta spec 状态标 `implemented`；master spec 的验证记录更新为改动后重跑结果；`docs/03-设计与实现/02-代码地图.md` 的 tool/ 段落去掉 `ToolScope` 描述中的流式过滤含义（若有）；V4.0 发布说明记录 `ToolPlugin` SPI 破坏性变更与 MCP `streaming-tools` 删除。
  - Verify: 人工核对文档引用；全量定点测试最后一次通过
  - Files: `specs/tool-management/SPEC-remove-supports-streaming.md`、`specs/tool-management/spec.md`、`docs/03-设计与实现/02-代码地图.md`、`docs/release/RELEASE-v4.0.0.md`（若不存在则记入 `docs/02-版本规划/V4.0-规划.md`）

---

## 依赖顺序

T0 → T1 → T2 → T3 → T4 → T5 → T6 → T7 → T8 → T9

- T1 先删契约，编译错误清单驱动 T2～T4 的删除范围，避免漏删。
- T5 依赖 T4（动态工具签名已改）；T6 依赖 T5（合并出口已存在）。
- T7 依赖 T6（所有断言目标已就位）；T8/T9 最后。

## 可并行

T2 与 T3 之间没有依赖，可在同一 session 内连续处理；T8 与 T7 也可并行，但为保持回归归因清晰，仍按序执行。

## 总文件数

新建 0 / 修改 34（含 5 个测试相关、2 个规格文档），单任务最多 5 文件，符合粒度约束。

---

**请批准任务清单；批准后进入 Phase 4 Implement，按 T0→T9 逐任务实现，每完成一个停下来核对。**
