# plan.md —— 去掉 supportsStreaming（D1）

> Phase 2 产出。输入：`SPEC-remove-supports-streaming.md`（Approved）、`spec.md`（Approved，D1/D2/D3/D4）。
> 只覆盖 D1 的代码变更；D2 的 yml 注释补充并入本轮（零风险），D3/D4 不在本轮实现。
> 契约（平台清单方法签名）在 Gate 2 通过后冻结。

---

## 1. 架构决策

| # | 决定 | 备选 | 理由 |
|---|---|---|---|
| P1 | 一次提交删除全部 24 个实现类的覆写 + 接口方法 | 分两步：先改默认值再删方法 | 两步中间态会让所有"漏改"的工具静默变成不可见，比一次改完更难排查 |
| P2 | 四个平台清单出口合并为 `getToolSpecifications()` / `getToolDefinitions()` | 保留四个同义方法做兼容 | O1 已裁决合并；调用方只有 `ToolInventory:53,55` 与 `AgentDraftGenerator:191`，改动面可控 |
| P3 | 带 `ToolScope` 的过滤方法**去掉 `Streaming` 前缀**：`getToolSpecificationsFiltered` / `getToolDefinitionsFiltered` | 保留原名 | 用户 2026-12-07 裁决：`Streaming` 已不表达任何语义，留着只会误导；调用方全在本次改动范围内，改名不扩大影响面 |
| P4 | MCP 的 `streaming-tools` 字段直接删，不做兼容别名 | Spring `@JsonAlias` 兼容 | O2 已裁决；配置从未真实使用，加兼容等于给死代码续命 |
| P5 | 新增"已注册工具在注入清单可见"的守卫测试 | 只改旧断言 | 旧测试无法防止未来新增工具漏配；守卫测试才是 D1 的长期保险 |
| P6 | 不改 `untrustedOutput()`、执行链、权限层、D3/D4 | 顺手把分级表/延迟加载一起做 | 每轮只交付一个能力；混在一起会让回归失败无法归因 |

---

## 2. 组件清单

### 2.1 契约与注册中心（核心，3 个文件）

| 文件 | 改动 | 风险 |
|---|---|---|
| `tool/Tool.java` | 删除 `supportsStreaming()` 默认方法（49-55 行）及注释 | 高：公共接口签名，需 grep 全部调用方 |
| `tool/ToolRegistry.java` | 删 `streamingOnly` 参数；删两处过滤（304/410）；四个平台出口合并为两个；更新类注释 23-27 行 | 高：注入过滤总入口，集合变化影响所有会话 |
| `tool/ToolInventory.java` | `:53,55` 改用合并后的 `getToolSpecifications()`；更新"不受部署白名单影响"的注释 | 低 |

### 2.2 工具类覆写删除（26 个文件）

> T1 编译清单暴露计划遗漏：`MemoryTool` 与 `KnowledgeSearchTool` 在 `tool/` 包外实现 `Tool`，也覆写了该方法。影响面从 24 补到 26，架构决策不变。

| 分组 | 文件 | 改动 |
|---|---|---|
| 工作区族（8） | `tool/workspace/` 下 `ArtifactPresentTool`、`WorkspaceList/Read/Search/Write/Edit/DeleteTool`、`WorkspaceExecTool` | 删 `supportsStreaming()` 覆写 |
| 基础工具（7） | `CalculatorTool`、`TimeTool`、`WeatherTool`、`ImageGenerationTool`、`CodeInterpreterTool`、`TodoWriteTool`、`TaskTool` | 同上 |
| 平台机制（5） | `skill/SkillLoadTool`、`result/ToolResultReadTool`、`ask/AskUserTool`、`widget/ShowWidgetTool`、`websearch/WebExtractTool` | 同上 |
| 动态语义（2） | `websearch/WebSearchTool.java:98-101`、`mcp/McpTool.java:76-79` | 删覆写 + 删字段/构造器参数 |
| 包外遗漏（2） | `agent/memory/longterm/MemoryTool.java:62-67`、`rag/tool/KnowledgeSearchTool.java:157-161` | 删覆写；`KnowledgeSearchTool` 的 `properties.isEnabled()` 语义由注册期开关接管 |

### 2.3 插件与 MCP 配置（4 个文件）

| 文件 | 改动 | 风险 |
|---|---|---|
| `tool/plugin/ToolPlugin.java` | 删 SPI 的 `supportsStreaming()` 默认方法与 `of(...)` 工厂的对应参数（56、69 行） | 中：第三方插件源码级不兼容，需写进发布说明 |
| `tool/plugin/PluginToolAdapter.java:41` | 删透传覆写 | 低 |
| `config/McpServerProperties.java:57-61` | 删 `streamingTools` 字段与注释示例 | 低：默认 ignoreUnknownFields |
| `config/McpAutoConfiguration.java:64-68` | 删 streaming 计算，构造器调用去掉该参数；`application.yml:1140-1142` 删注释示例 | 低 |

### 2.4 调用方（1 个文件）

| 文件 | 改动 |
|---|---|
| `agent/definition/AgentDraftGenerator.java:191` | 改用合并后的 `getToolSpecifications()`；更新 186 行注释 |

### 2.5 测试（4 个文件）

| 文件 | 改动 | 对应 AC |
|---|---|---|
| `test/.../tool/ToolRegistryWorkspaceAccessTest.java` | 改流式相关断言；新增"已注册工具全部可见"守卫用例（P5） | AC-D1-02/03/04 |
| `test/.../tool/ToolRegistryTest.java` | 改部署白名单断言；新增动态工具（MCP）由白名单决定的用例 | AC-D1-05 |
| `test/.../tool/ToolInventoryTest.java` | 改方法名与集合断言 | AC-D1-06 |
| `test/.../ApplicationContextTest.java` | `:106` 的 `Tool::supportsStreaming` 守卫改为"所有已注册工具"口径（P5 现成落点，复用而非新建） | AC-D1-02 |
| `test/.../agent/memory/longterm/MemoryToolTest.java` | `:234-239` 删流式专项用例 | AC-D1-01 |
| `test/.../tool/result/ToolResultGovernanceTest.java` | `:201` 删流式断言 | AC-D1-01 |
| `test/.../workspace/WorkspaceAccessTest.java` | 不改代码，仅重跑确认档位清单不回归 | AC-D1-03 |

### 2.6 不改（明确边界）

`Tool.untrustedOutput()`、`FrameworkToolExecutorBridge`、`AgentOrchestrator` 的工具循环主体、
所有 `WorkspaceAccess` 档位清单、`application.yml` 的 `agent-tools.enabled` 默认值、
`docs/` 下的 V4.0 规划与发布说明（本轮只改 `specs/`）。

---

## 3. 数据流（改动前后对照）

```
改动前：
  ToolRegistry 注入出口
    → streamingOnly 过滤（supportsStreaming）      ← D1 删除这一层
    → deploymentAllowed（agent-tools.enabled）
    → allowedToolNames + PLATFORM_TOOLS 豁免
    → accessAllows（ToolScope × WorkspaceAccess × execEnabled）

改动后：
  ToolRegistry 注入出口（合并为 getToolSpecifications / getToolDefinitions）
    → deploymentAllowed
    → allowedToolNames + PLATFORM_TOOLS 豁免
    → accessAllows（ToolScope × WorkspaceAccess × execEnabled）
```

**不变量**：合并后的两个出口必须走同一套三层的 `accessAllows`，框架原生 spec 与 legacy Map 集合一致（AC-D1-04）。过滤方法名按 P3 去掉 `Streaming` 前缀。

---

## 4. 实现顺序与验证检查点

按依赖分层，**严格串行**，每层结束即跑检查点：

| 阶段 | 内容 | 检查点（通过才进下一层） |
|---|---|---|
| S0 基线 | 重跑 `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest,ToolInventoryTest,ToolOutputBoundaryTest` 留底 | 退出码 0（已有记录） |
| S1 接口 | 删 `Tool.supportsStreaming()` + `ToolPlugin` SPI | `mvn -q -o compile -DskipTests` 编译失败清单 = 预期 24 处，无意外 |
| S2 工具类 | 批量删 24 个覆写 + MCP 字段/构造器 | 编译通过；grep `supportsStreaming` 在 `src/` 零命中 |
| S3 注册中心 | 删 `streamingOnly`、两处过滤；合并四个出口 | `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest,ToolInventoryTest` |
| S4 调用方 | 改 `ToolInventory`、`AgentDraftGenerator` | `mvn -q -o compile -DskipTests` 通过 |
| S5 测试收敛 | 改断言 + 新增守卫用例（P5） | 全量定点测试（AC-D1-07 命令）通过 |
| S6 文档 | `spec.md` / delta spec 的 Proof 记录更新为改动后 | 文档状态标 `implemented` |

**可并行**：S2 的 24 个工具类删除之间没有依赖，可一次批量处理；S3 与 S4 有依赖，必须 S3 先过。

---

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 漏删某个覆写导致编译失败 | S1 的编译错误清单作为完整清单；S2 结束 grep 归零 |
| 合并出口后集合变化，误放宽可见性 | P2 强制两个出口共用同一过滤链；AC-D1-03/04 守住不变量 |
| `ToolInventory` 原本用"不受部署白名单影响"的口径 | 合并后 `getToolSpecifications()` 仍保留该语义（不过 `deploymentAllowed`）；AC-D1-06 断言 |
| MCP 存量配置含 `streaming-tools` | Spring 默认忽略未知字段，不启动失败（O2 已核实）；发布说明写清语义变化 |
| 第三方插件源码级不兼容 | `ToolPlugin` SPI 删除属破坏性变更，写进 V4.0 发布说明；本地单机无外部消费者 |
| D3/D4 被顺手合入 | P6 明确边界；diff 审查时若出现 `CodeGuard` / `tool_search` 相关改动即回滚 |

---

## 6. 验收映射

| AC | 落在哪个阶段 |
|---|---|
| AC-D1-01 接口与实现无残留 | S2（grep）+ S1（compile） |
| AC-D1-02 已注册工具不再被隐藏 | S5（新增守卫用例） |
| AC-D1-03 四条既有边界不回归 | S3 + S5 |
| AC-D1-04 两条注入出口集合一致 | S3 + S5 |
| AC-D1-05 动态工具由白名单表达 | S5 |
| AC-D1-06 清单盘点与草稿同源 | S4 + S5 |
| AC-D1-07 回归测试全绿 | S5 |

---

## 7. Open Questions（PLAN 层无新增）

无。P3 的命名问题已按用户裁决处理：带 `ToolScope` 的过滤方法去掉 `Streaming` 前缀。
