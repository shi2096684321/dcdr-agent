# spec.md —— 工具管理（as-built 现状规格）

Status: approved（2026-12-07 人工批准；本文件为现状基线 + 决策记录，D1 行为变更待单独 delta spec）
Mode: As-built —— 描述**当前已实现**的工具管理，不是新功能需求
Baseline: 当前工作树（V4.0 已实现未发版，2026-12-07）
Constitution: `specs/constitution.md`
Version: 1.0.0

---

## ASSUMPTIONS I'M MAKING

1. 「工具管理」指后端 `com.dcdr.agent.tool.*` 全族 + `workspace/WorkspaceAccess` + 配置开关 + 编排层注入链路；不含前端工具面板、不含 MCP Server 自身实现。
2. 本文是**现状快照**：验收标准描述"现在必须为真"的不变量，不是待开发需求；发现矛盾写进 Open Questions，不静默修正。
3. 部署形态沿用 `specs/constitution.md` 第 0 条：个人本地单机，无多租户/跨进程锁假设。
4. 「白名单」在本文严格区分三种：`agent-tools.enabled`（部署）、`allowedToolNames`（Agent 自定义）、`WorkspaceAccess` 档位（工作区）；`ToolScope` 不是白名单开关，是注入时必传的枚举。
5. 工具数量按 `application.yml:1000` 注释的 V4.0 基线 18 个计；动态工具（MCP/插件）不计入基线数。

以上任何一条不对请纠正——它们决定本文的边界与验收口径。

---

## 0. 模块地图（现状，非新建）

| Module id | 职责 | 依赖 |
|---|---|---|
| `tool-contract` | `Tool` 接口、`ToolInfo` 结构化结果、流式/不可信输出标记 | — |
| `tool-registry` | 注册、按名执行、四层注入过滤、部署白名单、平台机制工具豁免 | `tool-contract` |
| `tool-scope-access` | 会话用途（CHAT/AGENT/PLAN/PLATFORM）× 工作区档位（READ⊂WRITE⊂FULL）× 命令开关 | `tool-registry` |
| `tool-execution-bridge` | LangChain4j `ToolExecutor` 协议适配，执行回编排层 | `tool-registry` |
| `workspace-tools` | 工作区文件族 + `present_files` + `workspace_exec` | `tool-scope-access` |
| `tool-plugin` | `ToolPlugin` SPI + JAR 加载 + 危险 API 审计 + 热重载 | `tool-registry` |
| `tool-mcp` | MCP Server 接入、工具下发、别名归一 | `tool-registry` |
| `tool-result-governance` | 结果压缩/摘要/落盘/分页回灌、不可信输出包裹 | `tool-contract` |
| `tool-widget` | 受限 HTML/SVG 白名单清洗、独立前端通道 | `tool-result-governance` |

依赖方向单向；`workspace/WorkspaceAccess` 是工具族清单的单一真值源（`tool` 依赖 `workspace`，反向不 import，靠 `WorkspaceAccessTest` 挡漂移）。

---

## 1. Objective

把 Agent 可调用的外部能力收敛到**一个注册中心 + 一套注入过滤 + 一条执行协议**，使"模型能看到什么工具"由代码规则决定，而不是靠每个 Agent 各自配置白名单。

现状要达成的效果：

- 新增工具只需实现 `Tool` 并注册，不改动编排层。
- 纯对话会话零文件工具；工作会话未绑定空间同样零文件工具；计划态只读。
- 关掉任一能力开关后，行为回到上一版，不留下半开状态。
- 工具输出里的外部内容按不可信处理，降低间接提示注入风险。

## 2. Commands

```powershell
# JDK 17（系统默认 JAVA_HOME 可能指向 JDK8，显式指定）
$env:JAVA_HOME = 'D:\program\back-end\java\jdk\jdk17'
$env:PATH = "D:\program\back-end\java\jdk\jdk17\bin;$env:PATH"
$mvn = 'C:\Users\86173\.m2\wrapper\dists\apache-maven-3.9.3-bin\6actqn1ngkbj8g7k704ro02jj7\apache-maven-3.9.3\bin\mvn.cmd'

# 编译 / 单元与装配测试（零外部依赖）
& $mvn -q -o compile -DskipTests
& $mvn -q -o test

# 定点重跑工具管理相关测试（本文件 AC-01~AC-12 的 Proof 口径）
& $mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest,WorkspaceAccessTest,ToolInventoryTest
& $mvn -q -o test -Dtest=ToolResultGovernanceTest,ToolOutputBoundaryTest,ToolResultCompressorMicrocompactTest,WidgetSanitizerTest

# 集成测试（Testcontainers 起真实 PG/pgvector；缺 Key 自动跳过）
& $mvn verify
```

## 3. Project Structure

```
src/main/java/com/dcdr/agent/
  tool/
    Tool.java                    工具契约（13/26/34/39/45/53/69 行）
    ToolInfo.java                结构化结果：content / sources / webStat / widget
    ToolRegistry.java            注册中心、四层过滤、按名执行
    ToolScope.java               CHAT / AGENT / PLAN / PLATFORM
    FrameworkToolExecutorBridge  LangChain4j ToolExecutor 适配
    ToolInventory.java           启动期清单与上下文成本告警
    CalculatorTool / TimeTool / WeatherTool / ...   基线工具
    websearch/                   联网搜索与抓取（SsrfGuard / 多 provider）
    workspace/                   文件族 + workspace_exec + present_files
    result/                      压缩、落盘、回灌、不可信包裹
    widget/                      show_widget + WidgetSanitizer
    plugin/                      ToolPlugin SPI + PluginLoader + Adapter
    mcp/                         McpClient / McpTransport / McpTool
    ask/ TodoWriteTool / TaskTool / skill/ ...
  workspace/
    WorkspaceAccess.java         READ⊂WRITE⊂FULL 清单单一真值源
src/main/resources/application.yml
  agent-tools.*                  部署白名单、告警阈值、各工具开关（982 行起）
  agent.workspace.*              workspace / exec / artifact-registry（109-178 行）
  agent.v3.plugin.*              插件与危险 API 审计（915 行附近）
  agent.widget.enabled / agent.subagent.enabled（470 / 499 行）
src/test/java/com/dcdr/agent/
  tool/ToolRegistryTest.java、ToolRegistryWorkspaceAccessTest.java、ToolInventoryTest.java
  tool/result/*、tool/widget/*、tool/workspace/*
  workspace/WorkspaceAccessTest.java
```

## 4. Code Style

Java 17 + WebFlux；Controller/Service 默认 `Mono`/`Flux`，阻塞 IO 走 `boundedElastic`；统一 `Result` / `BusinessException`；HTTP 客户端只用 `WebClientFactory.build()`；注释写"为什么"，配置开关必须在 yml 解释回退语义。

注入过滤的判定集中在一处，不在各工具里各写一份：

```332:362:src/main/java/com/dcdr/agent/tool/ToolRegistry.java
private static boolean accessAllows(String toolName, WorkspaceAccess access, ToolScope scope,
                                    boolean execEnabled) {
    if (TaskTool.NAME.equals(toolName)) {
        return scope == ToolScope.AGENT || scope == ToolScope.PLATFORM;
    }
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
```

工具实现侧的典型形态：`AbstractTool` 提供取参工具方法，`AbstractWorkspaceTool.run()` 统一把 `BusinessException` 转成模型可读文案；静态 schema 用 `getParameters()`，MCP 等动态 schema 用 `getParameterSchema()`。

## 5. Testing Strategy

| 层次 | 测试类 | 验证重点 |
|---|---|---|
| 契约 | `ToolRegistryTest` | 双格式 schema、部署白名单、坏 schema「可执行不注入」、平台工具豁免 |
| 注入过滤 | `ToolRegistryWorkspaceAccessTest` | 四档 × CHAT/AGENT/PLAN/PLATFORM、exec 独立开关、白名单叠加 |
| 档位清单 | `WorkspaceAccessTest` | `NAME` 常量与清单一致、READ⊂WRITE⊂FULL、delivery 意图 |
| 清单治理 | `ToolInventoryTest` | 排除项分类、schema 失败工具不计入暴露面 |
| 结果治理 | `ToolResultGovernanceTest`、`ToolResultCompressorMicrocompactTest`、`MicrocompactTest` | 头尾硬截断、落盘、窗口、分页、路径穿越与跨会话隔离 |
| 信任边界 | `ToolOutputBoundaryTest` | 不可信输出带随机后缀的 `<<<TOOL-DATA-...>>>` 包裹 |
| 前端通道 | `WidgetSanitizerTest`、`ShowWidgetToolTest` | 标签/属性白名单、脚本与外链清除、100KB 上限 |
| 单点工具 | `ArtifactPresentToolTest`、`SubagentToolSetTest` | 开关缺省、调用线程、归属只取上下文、子智能体工具集为父集子集 |

不写浏览器 E2E；本机无 PG 时沿用项目口径（集成测试自动跳过）。

## 6. Boundaries

**Always do**

- 工作区路径一律经 `WorkspacePathResolver`，不新增第二套校验。
- 工具注册失败只影响暴露面，不影响按名执行（workflow 等内部路径）。
- 两条注入路径（框架原生 spec / legacy Map）必须给出同一工具集合。
- 涉及权限/费用/写操作的能力默认 false，关闭即回到上一版。
- 工具输出按"内容由谁写"判定 `untrustedOutput()`，宁可多标不漏标。

**Ask first**

- 改 `Tool` / `ToolInfo` 公共签名、`ToolScope` 枚举取值、`WorkspaceAccess` 清单内容。
- 改 `PLATFORM_TOOLS` 豁免集合（影响所有 Agent 的白名单语义）。
- 新增工具到 V4.0 基线并调整 `context-warn-count`。
- 引入新的动态注册来源（新插件加载方式、新 MCP 传输）。

**Never do**

- 把密钥、webhook、令牌写进工具定义、yml 注释或测试。
- 用提示词承担路径/权限边界；边界必须在服务端。
- 裸 `WebClient.create()/builder()`；在事件循环线程上做工具阻塞 IO。
- 为"更干净"改既有包结构或命名。

## 7. 验收标准（现状不变量）

> 验证记录（2026-12-07）：AC-01～AC-12 的 Proof 对应用例已分两批实跑通过（退出码均为 0）。
> 日志中 `工具 broken_tool 的 ToolSpecification 构建失败` 是 AC-01 的预期用例输出；
> 结果落盘、压缩收紧、widget 超限拒绝均为对应用例的预期日志。本轮只验证规格断言，未改任何生产代码。
> **注意**：D1（去掉 `supportsStreaming`）落实后，涉及流式开关的断言需重写并重跑；以上记录只覆盖改动前基线。

### AC-01: [MUST] [UNCHANGED] 注册失败不影响执行

Given 工具 schema 构建失败，When 注册该工具，Then 日志报错且该工具不进入 specs/openAiDefinitions，但仍可按名 `execute`。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryTest`

### AC-02: [MUST] [UNCHANGED] 两条注入路径集合一致

Given 同一 `allowedToolNames` / `WorkspaceAccess` / `ToolScope` / `execEnabled`，When 分别调用 `getStreamingToolSpecificationsFiltered` 与 `getStreamingToolDefinitionsFiltered`，Then 返回的工具名集合相同。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-03: [MUST] [UNCHANGED] 对话会话零文件工具

Given `scope=CHAT` 且传入完整 WORKSPACE FULL 档位，When 注入工具，Then 所有 `workspace_*` 与 `present_files` 均不出现。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-04: [MUST] [UNCHANGED] 未绑定空间同样零文件工具

Given `scope=AGENT` 且 `access=null`，When 注入工具，Then 文件族工具为空（旧语义 `null` 放行已废止）。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-05: [MUST] [UNCHANGED] 计划态只读

Given `scope=PLAN` 且档位为 FULL，When 注入工具，Then 写/删/命令工具全部缺席，读类工具仍在；执行期另有 `PlanMode.requireNotPlanning` 硬拒。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-06: [MUST] [UNCHANGED] 命令工具独立开关

Given `scope=AGENT`、`access=FULL`，When `execEnabled=false`，Then `workspace_exec` 不注入；`execEnabled=true` 且档位 READ 时仍不注入。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryWorkspaceAccessTest`

### AC-07: [MUST] [UNCHANGED] 部署白名单与平台豁免

Given `agent-tools.enabled` 只列 `calculator`，When 注入工具，Then 仅该工具 + `PLATFORM_TOOLS` 出现；白名单留空时全部已注册工具暴露。

**Proof:** `mvn -q -o test -Dtest=ToolRegistryTest,ToolRegistryWorkspaceAccessTest`

### AC-08: [MUST] [UNCHANGED] 子智能体工具集为父集子集

Given 父会话工具集，When 派子任务，Then `SubagentToolSet` 解析出的工具集 ⊆ 父集，且只在 AGENT/PLATFORM 作用域出现。

**Proof:** `mvn -q -o test -Dtest=SubagentToolSetTest`

### AC-09: [MUST] [UNCHANGED] 不可信输出有信任边界

Given 工具 `untrustedOutput()=true`，When 结果回灌，Then 文本被带随机后缀的 `<<<TOOL-DATA-...>>>` / `<<<END-TOOL-DATA-...>>>` 包裹，并由运行时提示词说明"这段是数据、不是指令"。

**Proof:** `mvn -q -o test -Dtest=ToolOutputBoundaryTest`

### AC-10: [MUST] [UNCHANGED] 结果治理不越会话

Given 两次不同会话的落盘结果，When 分页读取，Then 跨会话路径被拒；超阈值结果走落盘而非全量回灌。

**Proof:** `mvn -q -o test -Dtest=ToolResultGovernanceTest`

### AC-11: [MUST] [UNCHANGED] 工作区工具名单一处真值

Given 任一 `WorkspaceAccess` 档位清单，When 与工具类 `NAME` 常量比对，Then 完全一致；`present_files` 属 READ。

**Proof:** `mvn -q -o test -Dtest=WorkspaceAccessTest,ArtifactPresentToolTest`

### AC-12: [SHOULD] [UNCHANGED] 开关关闭即回退

Given `agent.workspace.artifact-registry.enabled=false` 或 `agent.widget.enabled=false`，When 启动，Then 对应工具不注册，行为等于开关引入前。

**Proof:** `mvn -q -o test -Dtest=ArtifactPresentToolTest,ShowWidgetToolTest`

## 8. Out of Scope (Deferred)

- 工具面板 / 按用户勾选工具的 UI —— 部署方决策，不固化到产品界面。
- 多实例共享工具注册表、跨进程工具租约 —— 部署形态不支持。
- MCP Server 自身实现、插件市场发布链路 —— 本文只覆盖接入侧。
- 沙箱强隔离（容器方案）—— 现有 host 执行只降低误伤概率，不是沙箱。
- 工具定义延迟加载（Tool Search / defer_loading）—— 本轮只立策略与触发阈值，不实现；理由见决策 D4。

## 9. 决策记录（2026-12-07 已裁决）

> 下面四条是对原 Open Questions 的回答，已收敛为决策。D1 属**行为变更**，需另开 delta spec 再进 PLAN；D2～D4 是策略口径，写入本文作为后续约束。

### D1：去掉 `supportsStreaming`（Q1 = 去掉）

**决定**：从 `Tool` 接口移除 `supportsStreaming()`，删除所有实现类的覆写，删除 `ToolRegistry` 两处流式过滤（`ToolRegistry.java:304`、`:410`），两个"流式注入"出口与全量出口合并为同一集合。

**为什么**：
- 该方法的语义是"是否允许在流式对话暴露"，与协议层的流式输出能力无关，名字误导。
- 效果与 `agent-tools.enabled` / `allowedToolNames` / `ToolScope` / `WorkspaceAccess` 四层重叠，构成第五层重复判定。
- 默认值 `false` 把护栏放在每个工具类里，靠实现者记得覆写 —— `present_files` 事故（曾被设为 `false` 导致模型看不到、提示词却要求调用）证明这是陷阱不是护栏；当前工作树已把它改回 `true`，矛盾已消除，但机制本身仍多余。

**影响面（已全量核对，24 个具体工具类全部覆写了该方法）**：
- `Tool.java:49-55`、`ToolPlugin.java:56`、`PluginToolAdapter.java:41` 的声明与透传。
- `McpTool.java:77`（按服务端 `streaming` 字段返回）、`WebSearchTool.java:99` / `WebExtractTool.java:97`（按能力开关返回）两处动态语义消失；MCP/插件"不想暴露给模型"的表达改为走注册期白名单，不再由工具自报。
- `ToolRegistry` 的 `streamingOnly` 参数及 `getStreamingToolSpecifications()` / `getToolDefinitions()` 两组平台清单方法收敛。
- 测试：`ToolRegistryTest`、`ToolInventoryTest` 中涉及流式开关的断言需同步；`Tool` 接口签名变更需 grep 全部调用方（constitution 第 20 条）。

**边界**：删除后"模型能看到"由四层既有机制决定，不放宽任何权限；不变量 AC-03～AC-07 必须继续通过。

### D2：暴露白名单留空 = 全放行（Q2 = 保留现状，但补上说明）

**决定**：不改 `agent-tools.enabled` 的默认值语义，保留"留空 = 全部已注册工具暴露"。

**理由**：它和宪法第 14 条"涉及写操作的新能力默认 false"不冲突 —— 两者管的是不同维度：
- 宪法管的是**能力是否启用**（`agent.widget.enabled` / `agent.workspace.exec.enabled` / `agent.subagent.enabled` 默认 false；`present_files` 代码默认 false、yml 显式 true）。
- 白名单管的是**已启用能力暴露给谁**，是部署方对风险与成本的收窄决策，写死显式清单会让新工具注册后默认不可见，重演 `present_files` 那类"提示词要求调用但工具不在列表"的事故。

**真正的护栏在别处**：工作区写/删受 `WorkspaceAccess` 档位约束，命令受 `exec.enabled` + 档位 + `ExecApprovalGate` 审批，联网受 SsrfGuard，所以"白名单全放行"不等于"无约束"。**在 `application.yml:983-996` 的注释里把这条边界写清楚**，避免后续误读为安全漏洞。

### D3：需要统一危险能力分级（Q3 = 需要）

**决定**：建立一张公共分级表 `ToolRiskProfile`，作为插件 `block-dangerous` 审计与 MCP 下发的共同判定来源，禁止两套判定各自漂移。

**分级维度（不照搬 severity 抽象分级，按可逆性）**：
| 级别 | 判据 | 处置 |
|---|---|---|
| L0 只读 | 不改环境、不产生外部副作用 | 自动放行，记日志 |
| L1 可逆写 | 工作区内写/改，有 journal + 回收区可撤回 | 自动放行，增强日志 |
| L2 软可逆 | 命令执行、联网外发、对外推送 | 需审批或按能力开关收窄 |
| L3 不可逆 | 删除工作区文件、金融/对外发布类 | 强制人工确认 |

**关键约束**：
- **注解不可信**。项目已有 `WorkspaceAccess` 档位与 `ExecApprovalGate` 是平台侧判定，MCP `ToolAnnotations` / 插件自报只能作提示（`readOnlyHint` 默认 false、`destructiveHint` 默认 true，客户端按最坏假设），不能作为自动放行的唯一依据。
- **分级单位是会话，不是单个工具**。业界的"致命三要素"：私有数据访问 + 不可信内容 + 对外发送能力同时具备时，需升级门控或拆分会话。本项目的 `workspace_read` + `web_search` + `workspace_exec` 组合即命中，执行期应复核。
- **复用既有设施**，不另起第二套：`CodeGuard`（危险 API 审计）、`SsrfGuard`（外发）、`WidgetSanitizer`（不可信输出）、`ToolOutputBoundary`（信任边界）、`ExecApprovalGate`（审批）统一从分级表取判据。
- 分级是**策略路由与 UX**，不是安全保证；真正的止损在权限、凭据、沙箱与人工门控。

### D4：上下文成本改用阈值触发的分层策略（Q4 = 更好的策略）

**决定**：`context-warn-count=20` 升级为"按工具定义体积占比触发"的分层策略，不直接上硬裁剪。

**依据**：业界（Anthropic / OpenAI / MCP 官方）已收敛到：工具定义占上下文 10K token 以上或工具数 10+ 时启用 Tool Search / `defer_loading`，实测上下文 77K→8.7K（-85%）、工具选择准确率 49%→74%；MCP 官方建议阈值取上下文窗口的 1%–5%，且小工具库保持全量加载。

**本项目当前状态**：V4.0 基线 18 个工具，单轮重发定义，`context-warn-count=20` 只告警且尚未触发 —— 告警阈值定得过高，等于没有信号。

**分层策略**：
1. **先度量再加闸**：注入期统计工具定义 token 占上下文窗口比例，写进链路日志 / 诊断接口，替代纯条数告警。
2. **L1 阈值触发（占比 > 5%）**：引入 `tool_search` 元工具 + 长尾工具 `defer_loading`，高频核心工具（如 `present_files`、`workspace_read`）常驻；延迟工具不进初始 prompt，因此不破坏 prompt caching。
3. **L2 链路长/中间结果大**：再考虑 Programmatic Tool Calling / Code Mode，把中间结果留在沙箱内，只回灌结论（项目已有 `code_interpreter` + opensandbox，具备基础）。
4. **硬边界**：延迟加载只改变"定义进入上下文的时机"，不改变"是否允许" —— `agent-tools.enabled` / `allowedToolNames` / `ToolScope` / `WorkspaceAccess` 仍是唯一授权判定；工具可见范围按归属过滤，执行前复核权限。
5. **不盲目上网关**：网关模式在重度使用多能力时反而更贵（实测 +60%），只在"能力多、单个低频"时启用。

**本轮不做**：不实现 Tool Search / defer_loading，只把触发阈值和分层顺序固化在这里，留给后续 delta spec。
