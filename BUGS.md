# BUG 与踩坑记录

> **本文件只记 bug 与踩坑**：现象 → 根因 → 修复 → 防复发。不记施工进度、不记待办。
> 新增条目请按下方模板写；待优化项进 `docs/24-V4.0规划文档.md` 第 17 节「V4.0 优化项」。
> 2026-11-25 之前的完整施工流水已归档至 [`docs/archive/TODO-施工流水-至2026-11-25.md`](docs/archive/TODO-施工流水-至2026-11-25.md)，
> 下文条目逐字摘自该归档，仅按模块重新分组。

## 新条目模板

```markdown
### [模块] 一句话现象（YYYY-MM-DD）
- **状态**：🔴 未修复 / ✅ 已修复（commit `xxxxxxx`）
- **现象**：用户或日志看到了什么
- **根因**：证据链，指到文件:行
- **修复**：改了什么，为什么这么改
- **防复发**：对应的测试 / 评测用例 / 启动校验
```

---

## 编排 / 工具循环 / 模型调用

### V3.1 长期记忆（P0 已实现，待渐进升级） · 踩坑记录

- **Reactor `doFinally` 晚于下游的终止处理，不能用于「必须先于下游完成」的记录**：
  `doFinally` 是"终止信号已传给下游之后"才执行。本项目「上游 `tracedRound`/`tracedTool` 用 `doFinally`
  记录步骤 + 下游 `ChatController` 用 `doFinally` 落库 summary」正好踩中 —— **最后一轮的步骤晚于落库，
  直接丢失**（实测：`llm_call_logs.chain` 只有 `routing`、`llm_calls=1`；单轮对话时 `round-1` 就是最后
  一轮，全部丢失；多轮场景下靠"前面几轮已记录"掩盖了问题）。
  `routing` 之所以一直还在，是因为它在 `IntentRouter` 里**同步记录**，不走 finalizer。
  修复：记录类副作用改用 `doOnComplete` / `doOnError` / `doOnCancel`（三者均在信号传播前执行）。
- **「日志 = 实际发给 LLM」不能靠编排层自己拼**：编排层持有的是**业务视角的 history**，而真正发出的
  messages 与参数由 Provider 组装 —— 它会过滤空消息、把"生图占位"改写成 `已生成图片。`、模型不支持
  视觉时丢弃图片，并追加工具定义 / `tool_choice` / `response_format` / 厂商参数（如 `enable_thinking`）。
  两处各拼一份必然漂移（实测：日志显示 5 条消息、实际只发 3 条，还有一条内容被改写）。
  解法：`ChatModelProvider.describeWireRequest(...)` 让 Provider 复用**同一次组装**产出请求体快照，
  编排层只负责记录 → 单一来源，后续 Provider 改动日志自动跟随。
- **`Map.of()` 不能用于「key 可能为 null」的查询**：`Map.of()` 返回的是 JDK ImmutableCollections，
  其 `get(null)` 会抛 **NPE**（`HashMap.get(null)` / `Collections.emptyMap().get(null)` 才返回 null）。
  长期记忆的 `loadAgentNames()` 因「纯用户级记忆（`agentId` 全为 null）」命中此坑 ——
  而用户级正是新增记忆的默认作用域，会导致 `GET /api/memories` 必然 500。
  已改为 `Collections.emptyMap()`，并在调用处对 null 显式短路。
- **方法引用不能绑定静态方法**：`stream().filter(this::staticMethod)` 编译报
  「在绑定查找中找到意外的静态方法」，静态方法必须写成 `ClassName::staticMethod`。
- **PowerShell 下验证 Maven 构建结果要认准 `$LASTEXITCODE`**：直接写 `mvn ... ; if ($LASTEXITCODE -eq 0)`
  存在假阳性 —— `mvn` 未被当作可执行文件执行时 `$LASTEXITCODE` 保留旧值，实际编译失败却报 OK，
  会让"编译通过"的结论失真。可靠写法：
  `& D:\Maven\apache-maven-3.9.0\bin\mvn.cmd -q -o test-compile; Write-Host "EXIT=$LASTEXITCODE"`。
- **前端日期不能直接传 `toISOString()`**：后端字段是 `LocalDateTime`，带时区偏移与毫秒的
  `...Z` 格式会反序列化失败。`MemoryView.vue` 内用 `toLocalDateTime()` 统一格式化为
  `yyyy-MM-ddTHH:mm:ss`（其他页面传 `from`/`to` 给 `Instant` 字段时可继续用 `toISOString()`，两者不可混用）。
- **"能跑但密钥是公开的"这类默认值必须拒绝启动，而不是打个 WARN**：`JWT_SECRET` 与
  `MODEL_API_KEY_SECRET` 原先都有随仓默认值，服务照常启动、功能照常可用 —— 于是**没有任何症状**。
  而后果完全不对称：JWT 签名密钥公开 = 任何人可伪造任意用户(含 admin)的 Token；
  加密主密钥公开 = 拿到库里的密文即可解出用户真实 API Key。WARN 恰好是最容易被启动日志淹没的一行。
  现改为 `SecretGuard` 启动期校验：为空或等于内置默认值即**拒绝启动**，报错里给出可直接复制的
  生成命令；确实只在断网本机跑的场景，用 `allow-default-*` 显式放行（默认 false）。
  两条配套经验：① `application.yml` 里改用 `${VAR:}` 而不是 `${VAR:默认值}`，
  让"没配"在配置层就是空；② 测试 profile 给**固定测试密钥**而不是打开 opt-out，
  这样测试跑的是与生产同一条校验路径，校验哪天失效测试会先红。
- **镜像里的产物名不能写死**：`Dockerfile` 原先 `COPY ... /dcdr-agent-1.0.0.jar`，而产物名是
  `artifactId-version.jar` —— 版本一旦离开 1.0.0 就**构建失败**，且报错只说"文件不存在"，
  不容易联想到"版本号变了"(实测: 从 v3.0.0 起该镜像就一直构建不过)。
  已改为 `COPY --from=builder /build/target/*.jar app.jar`（`repackage` 产生的 `.jar.original` 不被匹配）。
- **Maven 增量编译可能"什么都没编"却报 `BUILD SUCCESS`，让测试结论失真**：改完代码跑 `mvn test-compile`，
  输出 `Nothing to compile - all classes are up to date.` 并成功 —— 而测试代码里对**已删除常量**的引用
  其实还在，编译必然失败。因为跑的是**上一份 class**，此时直接 `mvn test` 会看到"全绿"的假象。
  可靠做法：改动涉及"新增/删除类型或常量"时，先 `rmdir /s /q target\classes target\test-classes` 再编译
  （或直接 `mvn clean test`），**不要相信 "Nothing to compile"**。
  判据：编译日志里必须有 `Compiling N source files` 且 N 与改动规模相称。
  另：`-q` 会吞掉这些信息，排查编译问题（及判断"到底编没编"）时不要加 `-q`。


### 待优化 BUG · [BUG] `web_extract` 的 schema 构建静默失败，导致该工具对 LLM 不可见

- **状态**：✅ 已修复（2026-10-11，按方案 a 修改 `schemaMap` 返回可变 Map）；
  2026-10-10 由新建的 `ApplicationContextTest` 发现
- **现象**：启动日志出现
  `ERROR ToolRegistry - 注册 web_extract 的 ToolSpecification 失败, 已注册执行但不暴露给 LLM`。
  工具注册数显示 9 个，但真正暴露给模型的 `ToolSpecification` 只有 8 个 ——
  模型永远不知道 `web_extract` 存在，**「搜索后串联抓取正文」这条链路实际是断的**，
  且不报错、不影响启动。
- **根因**：`JsonSchemaConverter.schemaMap`（`JsonSchemaConverter.java:232-237`）两个分支
  都返回**不可变 Map**：
  ```java
  if (description == null) return Map.of("type", type);
  return Map.of("type", type, "description", description);
  ```
  而 `fromSchemaElement` 的 `JsonArraySchema` 分支（`:187-192`）需要在该 Map 上补 `items`：
  ```java
  Map<String, Object> m = schemaMap("array", a.description());
  if (a.items() != null) m.put("items", fromSchemaElement(a.items()));  // ← 抛 UnsupportedOperationException
  ```
  其他基础类型（string / integer / boolean / enum）都是 `return schemaMap(...)` 直接返回、
  不再修改，故不受影响；`WebExtractTool` 是项目里**唯一**使用 `JsonArraySchema`（数组参数 `urls`）
  的工具，因此只有它中招。
- **修复方案**（二选一，推荐 a）：
  a. `schemaMap` 改为返回可变 Map（`new LinkedHashMap<>()` + 条件 `put`），语义上
     "供调用方继续扩展的 schema Map" 更合理，一处根治；
  b. 仅让 `JsonArraySchema` 分支自建可变 Map（改动更局部）。
  **验证方式**：修完后 `mvn test -Dtest=ApplicationContextTest` 应全绿
  （`allStreamingToolsExposedToLlm` 断言"所有 `supportsStreaming()` 的工具都必须出现在
  `getStreamingToolSpecifications()` 中"，正是为此类静默失败兜底）。
- **为什么长期没被发现**：异常被 `ToolRegistry.register` 的 `catch` 吞掉（只记 ERROR 日志、
  不阻断启动）；`mvn compile` 完全无感；只有"实际发起对话并观察模型是否调用该工具"才可能察觉。

### 待优化 BUG · [BUG] 多轮对话时 agent 重复回答历史内容

- **状态**：✅ 已修复（2026-08-07，commit `87be529`）
- **记录时间**：2026-08-06
- **现象**：同一会话内连续提问（多轮对话）时，agent 会重复回答历史中已经回答过的内容，而不是聚焦在当前这一轮的新问题上。
- **期望行为**：每次回答都应针对用户**当轮的最新提问**；历史消息仅作为背景/上下文参考，不应复述或重复先前已给出的答案。
- **排查方向**：
  - 检查 `src/main/java/com/dcdr/agent/agent/AgentOrchestrator.java` 中 history 的组装/截断逻辑，确认是否把过多历史原文带入了对话上下文。
  - 在 system prompt 或运行时约束（`injectRuntimeSystemPrompts`）中明确加入约束，例如："只回答用户当前的问题，历史记录仅作参考，不要重复已有回答"。
  - 必要时对超长 history 做摘要/裁剪，避免模型被历史答案带偏。
- **关联记忆**：agent memory `knowledge_id=69948070`


### V3.4 修复：工具循环被上限截断时补一轮「不带工具」的收尾生成

**背景**：工具循环（`tailFlux`）有两条停止路径 —— 累计 token 达上限、回灌轮数达 `MAX_TOOL_ROUNDS`，
原来都是直接 `finalizeAssistant`。但此刻模型刚发完 `tool_calls`，正文基本是空的：用户拿到的是一条
只有工具卡片、没有结论的消息，而 token 已经花掉了。这不是"少答一点"，是"花了钱没拿到答案"。

**做法**：
- `tailFlux` 把「模型自己想停」与「被上限拦住」分成两个信号（`blockedByLimit`）；被拦住时补一轮生成：
  `ChatRequest#copyWithoutTools()` 复制请求并摘掉 `tools` / `toolSpecifications`，用同一份 history 再发一次，
  调用链记为 `round-N-wrapup`。
- 收尾轮临时追加一条 `runtime:tool-loop-stop` 的 system 消息（不落库），说明"工具已停止"，
  否则模型容易输出"我再去查一下"然后半句话就停。
- 顺带记一条**为什么不能只在第一轮注入工具**：OpenAI 兼容接口是无状态的，`tools` 是本次请求的参数；
  回灌轮不带工具，模型就没有能力输出 `tool_calls`，工具循环只能走一步。省钱的正确姿势是
  "每轮都发、但集合小"，其中前缀稳定还能吃到上下文缓存 —— 所以工具集合必须会话级固定，
  不能每轮按技能重算。

**关键取舍**：
- **不把没执行的那批 `tool_calls` 回灌 history**：既没执行也不该执行；回灌会留下孤儿 `tool_call_id`，
  下一轮模型看到"有调用没结果"只会重试。
- **摘掉全部工具，而不是留一个只读子集**：留任何一个都给了它继续拖延的选项。
- **代价**：上限命中时多一次模型调用（含 prompt）。换来的是一条能用的回答。
  `usageHolder` 本来就只保留最后一轮，故"本轮消耗"会显示收尾轮的数字；累计量走 `taskTokens`，不受影响。
- **`copyWithoutTools` 逐字段手写**：用 `BeanUtils` 更省事，但漏拷温度/思考开关会让收尾轮的"说话方式"
  和前面几轮不一致；手写放在 DTO 内，新增字段时改动点就在声明旁边。

**验证**：本机无 `mvn`，**未做编译验证**（仅 IDE 诊断 0 错误）。建议人工回归：让模型连着调工具直到 token 上限，
确认最后一条助手消息有正文、`done` 前有"已达 token 上限"提示、调用链出现 `round-N-wrapup` 且该轮无工具定义。

### V4.0 修复：自部署 Qwen3 端点 400「System message must be at the beginning.」

**现象**：接 `https://developer.amd.com.cn/radeon/api/v1`（自部署 vLLM + Qwen3.8-27B）后，每轮对话都失败：
`System message must be at the beginning.`（`type: BadRequest`）。

**根因（不是 LangChain4j 的锅）**：
- Qwen3 系 chat_template 只认 `messages[0]` 一条 system，第二条起直接 `raise_exception` ——
  **连续两条 system 也算违规**；OpenAI 官方协议则允许多条、任意位置，两者的合法集合不同。
- 本项目编排层按「片段 + name 去重」注入 system（平台规则 / 长期记忆 / 当前时间 / 技能目录 /
  工作区摘要 / 外部数据边界 / 工具循环收尾），且多用 `history.add(...)` 追加在**尾部**，
  于是请求里必然出现多条 system 且不在首位。DashScope / DeepSeek 宽松，vLLM 直接 400。

**做法**：新增 `MessageNormalizer#mergeSystemMessages`，在两个 Provider 的协议出口
（`LangChain4jChatProvider#buildChatRequest`、`OpenAiCompatibleChatProvider#buildRequestBody`）
先把历史里的 system 按出现顺序合并成一条并置顶，其余消息保持相对顺序。

**关键取舍**：
- **不改编排层**：CodeBuddy / WorkBuddy 之所以天然没这问题，是它们从设计上只有一个 system 槽位
  （AI SDK 的 `system` 字段 / `instructions` 字符串，运行时约束一律 append 进同一字符串）。
  本平台已是多片段形态，回调编排层要动 6 处注入点 + 调用链分段展示 + `ContextUsageService`
  分段统计；在唯一出口合并覆盖面相同、改动最小，与它们「在协议转换层兜底」
  （`systemMessageMode: system | developer | remove`）属同一层。
- **顺序即优先级**：合并保留原顺序（越靠后越具体），片段间用 `---` 分隔；顺带消除了
  「system 夹在 tool 结果之后」这类同样会被严格端点拒绝的形状。
- **快照同源**：合并在 `buildChatRequest` 内部完成，`WireCapture` 记录的就是真实发出的形状，
  调用链日志不会与线上请求漂移（代价：日志里 system 只剩一段）。
- **`enable_thinking=false` 不再无条件下发**：`tool_call` 强制结构化分支原先硬编码该参数，
  而它是 DashScope / 智谱私有字段，vLLM 这类严格端点会因未知字段 400；改为仅对识别到的厂商下发。

**验证**：新增 `MessageNormalizerTest` 6 项（合并置顶、顺序保持、单条快路径不拷贝、无 system 透传、
空片段跳过、null 安全）；`mvn -o clean test` 全量 778 项通过（0 失败 / 2 跳过）。
**待验证**：用 AMD 端点实际对话一轮，确认不再 400 且回答正常（本机无该 Key）。


### V4.0 复发修复：自部署端点再次 400「System message must be at the beginning.」

**现象**：接自部署 Qwen3.8-27B（AMD radeon 端点）后，每轮流式都失败：
`流式调用失败: {"error":{...,"usedProvider":"self-dploy","requestedModel":"Qwen3.8-27B"}}`。

**根因（`0c02981` 的副作用，不是流式链路）**：那次 perf 改动为了让前缀缓存覆盖整段历史，把
`MessageNormalizer` 的默认口径改成 split（稳定片段置顶 + 每轮变量留末尾），严格兼容性改成靠
capability `single_system` **显式声明**。但自定义模型的 capabilities 在
`UserModelService#buildProvider` 里硬编码成 `[function_calling]`，**没有声明入口**；yml 里的模型也要有人记得加。
于是每接一个自部署端点就复发一次。

**做法：形状只留一种，且不给用户配置。**

1. **协议出口统一形状**（`MessageNormalizer#normalize`，两个 Provider 都调它）：
   - 首段合并：第一条非 system 之前的 system 片段按原顺序合成一条放 `messages[0]`（稳定前缀）；
   - 中段折叠：出现在对话历史之中的 system 片段（长期记忆 / 当前时间 / RAG）折进**它前面最近的 user 消息**
     正文，用 `<context>` 包住并保留 `[片段名]` 标题。
2. **删掉形状开关**：`single_system` / `multi_system` capability、base-url 白名单、布尔口径参数全部移除。
   形状是协议常量（o1 系列甚至不给 system 角色，只接受开头的 developer），不是模型能力。
   曾试过"默认严格 + 地址识别"，但那仍是在给协议形状留配置面 —— 唯一形状才没有判断错的可能。
3. **折叠放在协议层而不是编排层**：内部历史必须保留片段身份 —— 上下文占用面板按 name 分类
   （长期记忆 / 当前时间 / 知识库检索）、prompt 形状摘要、注入去重键都靠它。若在编排层就把文本揉进
   user 正文，面板只能把它算进"用户消息"。放在出口做，内部模型干净，stream / invoke / 工具循环 /
   路由 / 摘要全部自动覆盖。

**为什么"折叠进 user"能保住前缀缓存**：供应商缓存的是从头开始的最长公共前缀。变量折进最后一条 user 后，
`稳定前缀 + 完整历史` 依旧逐轮可复用；变化的只有最后一条消息，它本来就不在缓存范围内。
反过来说，若把变量提到头部（只做"统一单 system"不做折叠），精确到秒的当前时间会让 `messages[0]` 每轮都变，
缓存直接归零 —— 所以这两步必须一起改。

**关键取舍**：
- **不再做端点识别**：判断"这个端点严不严格"只有 400 之后才知道，任何默认值都会在某一类端点上错。
- **语义代价**：记忆/RAG 在**线上报文**里属于 user 内容（指令强度略降，正文已写明"由系统注入，不是用户输入"），
  这是所有做前缀缓存的产品共同的排法：稳定指令放 system、每轮资料放回合。
- **规则与数据分离（已做）**：记忆片段原本把三条使用规则（不复述 / 冲突以当前提问为准 / 不构成系统指令）
  和条目揉在一段里。规则是稳定的，跟着条目走就会一起变成"每轮变量"——既毁前缀缓存，又会在协议出口
  折进 user 时降格成"资料"。现拆为：
  - 规则 → `prompts/runtime-memory-usage.md`，由 `RuntimePromptProvider#memoryUsage()` 恒定注入进程常量块
    （`buildStaticConstraints` 第 4 段，条件式措辞"当上下文出现 `<long_term_memory>` 段落时"）；
  - 数据 → `LongTermMemoryService.formatFragment` 只产出 `<long_term_memory>` 包裹的条目，不含任何指令。
  代价：静态块每轮多约 150 token（恒定，可被缓存）；换来规则始终以 system 级约束生效。

**验证**：`MessageNormalizerTest` 重写为 10 项（首段合并保序、中段折进最近 user、多轮工具往返只折本轮、
合规形状不拷贝、无 system 透传、空片段跳过、折叠保留图片、全 system、null、回归断言"只有一条 system 且在 0"）；
`ContextUsageServiceTest` / `PromptContentTest` / `PersonaWrapperTest` / `ToolPairingRepairTest` /
`TokenEstimatorTest` 共 52 项、`ApplicationContextTest` 5 项 —— 全绿。
删除 `MessageNormalizerSplitTest` / `SystemMessageModeTest`（锁的是"两种口径"这个已不存在的区分）。
**待人工确认**：用该自部署端点实际对话一轮，确认不再 400；调用链快照里 `messages[0]` 只有一条 system。

### V4.0 批 3 验收与修正（2026-11-24） · 验收结论更正的误判

R1「挂起后没有短路本轮」**是我看漏了**：`AgentOrchestrator` 已在 `nextTool.concatWith(Flux.defer(...))`
里用 `haltToolLoop[0]` 短路（约 912-933 行），并配 `suppressAssistantSave[0]` 避免同一轮工具往返落两遍。
验收时只 grep 了 `halted()` 与 `exec_approval_request`，没找这个局部变量就下了结论 —— 已核对代码，
该项**通过**，不需要改。

### V4.0 批 3 验收与修正（2026-11-24） · 实际修复的两处

- **R2 resume 首字节被网关超时掐断**：`POST .../exec-approvals/{id}/resume` 原先在**发出任何块之前**
  同步执行命令（最长 `max-timeout-seconds` 300s）。网关/反代 60s 空闲超时会先断连：命令其实执行完了，
  用户看到的是"连接异常"。改为 `Flux.concat(status 块, 执行+续跑)` —— 首字节立刻出去，前端也有过渡态。
- **P2 失败路径不结算历史**：`decide` 里授权失败/系统异常会 `finish(FAILED)` 后抛出，但 `applyToHistory`
  没执行 → 状态已是 failed（前端待确认列表查不到、卡片消失），而模型历史仍停在「待确认」，两边事实不一致。
  新增 `safeApplyFailure`：补写「【命令未执行】…」再抛出；补写失败只记日志，不掩盖原始错误。
- 测试：`ExecApprovalRequestServiceTest` 增 `failureAlsoSettlesHistory`（10 个用例全过）。

### [对话/重新生成] 重试后同一问题越堆越多，并夹着没有正文的回答（2026-11-27）

- **状态**：✅ 已修复
- **现象**：同一句提问在会话里出现两三次，每次下面跟一条只有"时长 + token"、没有正文的 DCDR 回答；
  越点「重新生成」越多。
- **根因**（三条独立缺陷叠在一起，缺一条都不会成这样）：
  1. **空回答照样落库**：`AgentOrchestrator.finalizeAssistant` 只给"提问轮"补占位文案，
     普通轮模型没吐正文时直接存 `Message.assistant("")`，`durationMs` / `tokenUsage` 照记 ——
     界面上就是"0.5s / 33K token 的空白气泡"。上游 0.4~0.5 秒返回空正文本身也需要单独排查
     （上下文接近窗口上限 / 模型异常 / 思考把输出预算吃完）。
  2. **前后端条数错位 → seq 回填被整段跳过**：前端收尾只在"本轮有内容"时才 push 本地消息
     （空回答不 push），而回写后端 seq 的条件是"本地条数 == 后端条数"。条数不等 →
     `userMsg.seq` 一直是 `undefined`。
  3. **重试靠这个 seq 删除**：`retry()` 只在 `seq != null` 时才调 `DELETE ...?fromSeq=`，
     删除失败还被 `catch { console.error }` 吞掉。于是变成"只发不删"，每点一次追加一对
     "用户问题 + 空回答"。
- **修复**：
  - 后端 `finalizeAssistant` 增空回答兜底：正文 / 思考 / 图片全空且非待提问时，落一条
    `error=true` 的明确说明，并在 tail 里补一个 `EMPTY_ANSWER` error 块 —— 前端因此也会
    push 本地消息，两边条数恢复一致。
  - 前端 seq 回填改为**按顺序 zip 对齐**（role 对得上就写 seq，对不上就停），不再要求条数相等。
  - 重新生成改为**只替换回答**：前端按 assistant 的 seq 删除、带 `regenerate: true` 重发；
    后端 `ChatRequest#regenerate` 在 prepare 阶段跳过用户消息落库与自动起标题，历史仍从库里加载。
    提问从此在库里只有一份，重试多少次都只替换回答。
  - 删除接口返回 `{fromSeq, deleted}` 并写审计 `session_messages_delete`；前端"删 0 条 / 删除失败"
    一律中止，不再先删后发却忽略结果。`/chat/stream` 只允许对最后一条回答重新生成。
  - 数据库加 `uq_messages_session_seq`（`docs/sql/v4.0_schema.sql`），并发写同 seq 从"静默错位"
    变成显式报错。
- **排查口径**：`llm_call_logs` 不随消息删除（删会话只 `detachSession`），按 `session_id` 数它的条数
  就是"实际调用了几次模型"；与 `messages` 里 user 条数一比即可判断删除是否生效。
  `/api/llm-calls/logs?sessionId=...` 已支持按会话筛选。
- **存量清理（先备份再执行）**：

```sql
-- 查重
SELECT session_id, seq, count(*) FROM messages GROUP BY session_id, seq HAVING count(*) > 1;
-- 空正文 assistant
SELECT session_id, seq, created_at FROM messages
 WHERE role = 'assistant' AND coalesce(content, '') = '';
```

- **防复发**：`tests/api-smoke.mjs` 增 `REGEN-01/02`（截断必须返回实际删除条数、且条数确实减少）；
  `LlmCallLogRepositoryTest#sessionFilterIsolatesConversation` 钉住"按会话对账"的能力。

### [模型调用] 用户点停止后界面停了，模型仍在生成并计费（2026-11-29）
- **状态**：✅ 已修复
- **现象**：中断/关闭 SSE 后前端立刻停止，但服务端日志里该轮仍在持续收 chunk；
  账单与 `llm_calls` 时长明显长于用户实际等待时间。长回答与 reasoning 模型上最明显。
- **根因**：取消只走到 Reactor 层。`AgentOrchestrator` 的 `upstreamSub.dispose()`（`sink.onDispose` 与
  `ActiveChatRegistry.ChatHandle` 两个入口）只停止向下游发信号；`LangChain4jChatProvider.stream()` 用
  `Flux.create` 桥接框架回调时，只要了**单参** `onPartialResponse(String)`，拿不到 1.8+ 才下发的
  `StreamingHandle`，也没有 `sink.onCancel` —— 框架内部 SSE 读线程一路读到模型自然结束。
  仓库里那句"`ResponseHandle.cancel()` 空实现"是 1.0 beta 时期的结论，1.19.0 已换成 `StreamingHandle`，
  其 `cancel()` 会关闭响应 `InputStream`、真断流，误导了一直没接线。
- **修复**：Provider 改重写带 context 的回调（`onPartialResponse(PartialResponse, PartialResponseContext)`、
  `onPartialThinking(..., PartialThinkingContext)`、`onPartialToolCall(..., PartialToolCallContext)`），
  把 `StreamingHandle` 存进 `AtomicReference` 并在 `sink.onCancel` 里 `cancel()`；
  用 `cancelled` 记号覆盖"首个 chunk 之前就中断"（句柄还没到手）的窗口；
  `onError` 里判 `cancelled` 后只记 debug —— 关流引发的 `IOException` 不是模型故障，不能下发 error 块。
- **补充（2026-11-30）**：中断日志补上原因。用户停止 / SSE 断开 / 同会话新请求顶替分别打 INFO；
  各 Provider 的线程中断、调用超时、上游连接中断统一走 `ModelCallFailures` 判定，日志带 `原因=...`
  （只记异常类型，不记可能含 URI/凭据的 message）。调用链步骤同步落 `interruptReason` 字段，
  面板在「已中断」旁边直接显示原因；旧记录不回填，需复现一次才能看到。
- **防复发**：`docs/11-代码地图.md` 第 7 节那条改成当前口径；改动 `stream()` 的桥接方式时，
  必须保留"下游取消 → `handle.cancel()`"这条链，否则症状是静默的（只剩账单）。

### [对话] 没人操作却"被取消"：长思考期间一个字节都没有, 被三层超时里最外层掐掉（2026-12-01）
- **状态**：✅ 已修复
- **现象**：用户什么都没点, 生成到一半停住; 后端日志只有
  `会话 xxx 对话被中断: 原因=客户端断开 SSE(下游取消订阅)`, 该轮
  `[llm-trace] ... tokens=-/- 241.9s [中断: 客户端断开 SSE(下游取消订阅)]`,
  紧接着 `LangChain4jChatProvider ... 流式调用被中断: 原因=下游取消(用户停止/SSE 断开/新请求顶替)`。
  界面不报错、发送按钮复位, 内容像是"自己没了", 用户无法判断是不是自己误触。
- **根因**：一次长思考同时坐着三个"按无字节计时"的超时, 而且都是 120s:
  ① 前端看门狗 `frontend/src/api/stream.js` 的 `STREAM_IDLE_TIMEOUT_MS`;
  ② 后端 Provider 的 HTTP 读超时 `LangChain4jChatProvider.TIMEOUT`;
  ③ 反代空闲超时(nginx `proxy_read_timeout` 默认 60s / Cloudflare 100s)。
  本项目的 SSE **没有任何心跳**, 模型思考期间连接上真的一个字节都不流, 于是三方都判"连接已死"。
  ① 是本地 abort, 永远先赢 —— 后端因此只可能记成"客户端断开", 真正的原因(上游静默)被这层盖掉。
  而 ① 的 abort 又被当成"正常结束"(`onDone`)处理, 界面连一句提示都没有。
- **修复**：
  - 新增 `common/util/SseKeepAlive`：每 `agent.stream.sse-heartbeat-seconds`(默认 15s)下发一个
    SSE 注释帧 `: keep-alive`, 只走传输层、不进任何 chunk 回调。用 `publish + takeUntilOther`
    让心跳跟着业务流的终止信号一起停(直接 merge 会让流永不关闭, 按钮卡在"取消")。
  - 四个长跑流式入口统一包一层：`/api/chat/stream`、`/api/chat/image`、
    `/api/sessions/{id}/exec-approvals/{approvalId}/resume`、`/api/sessions/{id}/plan/approve`
    (`/api/images/stream/{id}` 本身 1s 轮询, 不需要)。
  - 前端看门狗 120s → 180s, **故意比后端读超时晚 60s**：让后端先以「模型调用失败 + 原因」
    收尾, 这条只兜"连接真断了 / 标签页被冻结"。
  - 空闲超时不再静默 `onDone`：新增可选回调 `onIdleTimeout`, 界面明确提示"连接长时间没有收到数据"
    并标记 interrupted; 已生成内容照常落成一条消息, 不丢。
- **防复发**：SSE 的"没有字节"不等价于"连接已死"。新增任何长跑流式接口都必须经过
  `SseKeepAlive.wrap(...)`; 调整这几个超时时保持偏序
  「心跳间隔 < 反代空闲阈值 < 后端读超时 < 前端看门狗」。

---

## 会话与任务清单

### [会话/任务清单] 重新生成后进度条仍显示上一轮的清单（2026-12-01）
- **状态**：✅ 已修复
- **现象**：对最后一条回答点「重新生成」，新回答已经开始输出，输入区上方的清单进度条仍是上一轮的 x/y；
  刷新页面、切走再切回来都一样。若新回答没有调用 `todo_write`，这条旧清单会永久留在界面上。
- **根因**：清单只按 `session_id` 存（`TodoItemRepository.findBySessionIdOrderByItemOrderAsc`），
  与消息/轮次没有绑定。重新生成与编辑重发走的是 `DELETE /api/sessions/{id}/messages?fromSeq=`，
  该方法只清消息与反馈（`SessionController.deleteMessages` → `memory.deleteFrom` + `feedbackService.deleteFromSeq`）；
  `SessionRewindService.rewind` / `rewindAll` 在 `scope=ALL` 时也只清消息与长期记忆。
  前端在每轮收尾与 `todo_write` 结果后都会 `loadTodos()`，读到的是后端仍然完整的旧清单 —— 不是前端漏刷新。
- **修复**：新增 `TodoService.clear(sessionId)`（整表删除），三条"历史被截断"的路径各调一次：
  `deleteMessages` 在 `deleted > 0` 时、`rewind` / `rewindAll` 在 `scope=ALL` 且删到消息时。
  前端 `ChatView` 的 `retry` / `saveEdit` 在删除成功后立刻 `resetTodos()`，不等下一轮 GET 才收起进度条。
  语义依据：清单描述的是"被删掉那段对话正在做的事"，消息作废后还留着它只会给用户假信息。
- **防复发**：`TodoWriteTest.clearRemovesAllRows`；`SessionRewindServiceTest` 的 `scope=ALL` 用例断言
  `todoService.clear` 被调用、`scope=FILES` 用例断言不被调用。以后新增"截断历史"的入口，必须同步清清单。

---

## RAG 与检索

### V3.2 RAG 重排（Rerank）接入百炼（2026-10-08） · 踩坑记录

- **同族模型的 rerank 端点并不统一，不能混用**：`qwen3.7-text-rerank` 走
  `/api/v1/services/rerank/text-rerank/text-rerank`（嵌套 `input`/`parameters`），
  而 `qwen3-rerank` 走 `/compatible-api/v1/reranks`（扁平结构）。SDK `TextReRank` 固定前者
  → 只有 `qwen3.7-text-rerank` / `gte-rerank-v2` 能直接调通，`qwen3-rerank` 需另写适配器。
- **`relevance_score` 是"单次请求内的相对分"**（官方明确），不可跨请求比较；
  故 `rerank.min-score` 是"本次候选内的相对门槛"，与向量 `min-score` 的绝对相似度语义**不同**。
- `gte-rerank` 已于 **2026-05-30 下线**，勿再使用。

---

## 联网搜索与抓取

### V3.2 自建联网搜索（替代第三方 Tavily）（2026-10-09） · 踩坑记录

- **crux 必须锁 4.x**：5.x 已重构为 Kotlin 协程（`Crux#extractFrom` 是 suspend 函数）
  并**移除了 `articles.ArticleExtractor`**（只剩 LinkUrl / ImageUrl 提取），从 Java 调用需协程桥接；
  4.0 保留同步链式 API：`new ArticleExtractor(HttpUrl, html).extractMetadata().extractContent().getArticle()`。
- **⚠️ crux 4.0 的 `Article.document` 取法有坑（实测踩到并修复）**：
  它把提取出的正文元素**直接挂在 Document 根下**，与自动创建的空 `<body>` **平级**，
  因此 `article.getDocument().body().html()` **恒为空**（正文其实在 `html()` 里，`text()` 有值）。
  必须先 `Jsoup.parse(doc.html())` **重新解析一次**（jsoup 会把游离元素归入 body）再取 body，
  否则转 Markdown 为空、抓取被误判成"提取不到正文"。
  实测对比：不重新解析 → Markdown 长度 0；重新解析后 → 正常提取（样例页 740 字符）。
- **SearXNG 在 Docker 20.10.8 上起不来**：旧 seccomp profile 拦截 glibc 的 `clone3`，
  容器内 `pthread_create` 失败报 `RuntimeError: can't start new thread`（实测容器反复 restarting）。
  与 postgres / opensandbox-server 同因，解法：`security_opt: [seccomp=unconfined]`。
- **SearXNG 默认引擎在国内全部不可用**：镜像默认启用 brave / duckduckgo / google / wikipedia 等，
  实测响应 `unresponsive_engines` 全是 timeout，搜索返回 **0 条结果**；
  而 `baidu` / `bing` / `360search` / `sogou` / `quark` 在默认配置里都是 `disabled: true`，需显式启用。
  覆盖语法（源自容器内 `searx/settings_loader.py#update_settings`）：
  `use_default_settings.engines.keep_only` 只做**筛选**、不改 disabled；自定义 `engines` 段与默认定义
  **按 name 递归合并**（只覆盖写到的字段）。故两者配合：keep_only 只留国内引擎 + engines 段逐条 `disabled: false`。
  bing 建议同时设 `base_url: https://cn.bing.com`（官方注释："for instances hosted in China"）。
- **readability4j 不可用**：虽为纯 Java 且有 `ArticleExtractor`，但其 pom 把
  `logback-core` / `logback-classic 1.2.3` 与 `junit 4.12` 声明为 **compile 依赖**（上游失误），
  会与 Spring Boot 的 logback 冲突，需大量 exclusion 才能用。
- **SearXNG 必须在 `settings.yml` 开启 `search.formats: [html, json]`**，
  否则 `/search?format=json` 返回 403，搜索工具直接不可用。
- **三个不可变更的契约**（改了编排层就废）：
  1. 工具名必须为 `web_search` / `web_extract` —— `AgentOrchestrator` 对其有硬编码特判；
  2. `web_extract` 的参数名必须为 `urls`（数组或单值）—— `enrichWithExtract` 按此名传参；
  3. `web_extract` 的**完整正文必须放在 `sources[0].content`** —— 编排层从这里取全文，
     再经 `cleanMarkdownContent` 清洗后写回搜索来源。
- **中文站点编码**：必须用 `bodyToMono(byte[].class)` + `Jsoup.parse(InputStream, null, url)`
  交给 jsoup 按 `<meta charset>` 判定编码；直接取 `String` 会让 GBK 站点乱码。

### V3.2 自建联网搜索（替代第三方 Tavily）（2026-10-09） · 踩坑记录（抓取侧）

- **列表符号清洗的「逐行行首判断」会静默失效**：最初用
  `(?m)^\s*[•…]\s+` 正则、后改逐行 `stripLeading()` + 行首字符判断，**两种写法实测都不生效**
  （调试确认真值：常量含 U+2022、`indexOf` 返回 1、该符号确在行首，条件却未命中 —— 根因未完全定位，
  疑与不可见字符有关）。**最终改为逐字符扫描**（`stripBullets`）后生效。结论：这类清洗不要依赖
  「行首定位 + 空白判定」，逐字符扫描最可靠。
- **`Character.isWhitespace` 不认 NBSP**：U+00A0 / U+202F 等虽然视觉上是空白，
  `isWhitespace` 返回 **false**，导致「符号后必须紧跟空白」这类校验失效。
- **Java 的 Unicode 转义在词法阶段处理，注释里同样生效**：注释中写 `\uXXXX` 形式的占位说明
  会直接导致**编译失败**（`非法 Unicode 转义`），本项目已实际踩到。

### V3.3 联网能力接入 DeepSeek（已实现，2026-11-02） · 联网抓取统计口径修复（2026-11-02）

**起因**：调用链里 `web[3条]` 看不出成败。查下去发现不只是文案问题 ——

1. `WebStat.extract()` 的 `results` 填的是 `ok + failed`（处理篇数），
   于是"试了 3 个 URL 全失败"和"3 个全成功"在 steps_json 里都是 3，标签都是 `web[3条]`；
2. `WebHealthService.emptyRate()` 用 `results == 0` 判"什么都没拿到"，而它自己的注释写的是
   "搜索没搜到 **与抓取全失败都算**" —— 全失败时 results=3 永远命中不了，抓取侧空结果率被系统性低估。

**改动**：
- `WebStat.extract()`：`results` 改为 `ok`（成功篇数）。失败篇数仍在 `extractFailed`，信息不丢。
- `LlmCallTrace.webTag()`：抓取分支显示 `web[成功/总数]`（`web[2/3]`）；两者皆 0 时退回 `web[0条]`，避免 `web[0/0]`。
- `LlmCallTrace.recordWeb()` 日志行：抓取显示"共处理 N 篇"，成败交给后面的 `抓取2/3`，不用 results 以免重复。
- 前端 `LlmCallLogView`：字段名 `results` 由"保留条数"改"可用条数"（搜索=保留数、抓取=成功数，中性词才两个都对）。
- 新增测试 `webExtractAllFailedReportsZeroResults`，并给原有用例补 `results == 2` 断言。

**影响面核查**：`results()` 的消费方只有三处 —— `emptyRate`（本次要修的）、
`avgKeepRatio`（有 `rawCount > 0` 过滤，抓取不参与）、`buildWeakSamples`（有 `rawCount >= WEAK_RAW_MIN` 过滤）。
`step.rawCount` 只在 `>= 0` 时写入，所以前端 `rawCount != null` 对抓取为 false，不会出现"上游 -1 条"。

**上线后会看到的变化**：健康度的"空结果率"会**上升**。这不是变差，是终于开始统计抓取失败了。
历史数据 `results` 仍是旧口径（ok+failed），趋势图上会有一个台阶 —— 按当前选择不回填；
若要消除，可用 `steps_json` 里本就存在的 `extractOk` 回填。

**验证**：`mvn -o compile` 通过；`LlmCallTraceTest` 12 项全过；`npm run build` 通过。

### V3.3 联网能力接入 DeepSeek（已实现，2026-11-02） · 联网用量"单价未配置"修复（2026-11-03）

**现象**：`agent-tools.web.pricing` 已在 application.yml 配好（deepseek 搜索/抓取 0.005、searxng 0），
但联网健康页的单价列仍是「未配 / 未配」、费用「—」、估算费用 ¥0.00。

**排查路径**（先拿真实响应，不要对着代码猜）：
1. 先排除"改了没重启"：运行进程 `classpath` 指向 `target/classes`，其中 yml 的复制时间
   23:34:31 早于进程启动 23:34:36，配置确实在启动前就位。
2. 用 `.env` 里的 `JWT_SECRET` 本地签一个 admin token，直连
   `GET /api/web-health/usage?days=30`：返回 `pricingConfigured: true`，
   但每个 provider 的 `searchPrice` / `cost` 全是 null —— **配了，但没查着**。
3. 写绑定探针（`YamlPropertySourceLoader` + `Binder`）打印 Map 的实际 key：
   `[deepseekweb_search, deepseekweb_extract, searxngweb_search, searxngweb_extract]`。

**根因**：Spring Boot 绑定 `Map` 的 key 时按 `ConfigurationPropertyName` 归一化，会把冒号这类
非字母数字字符**剔掉**。yml 里写 `"deepseek:web_search"`，内存里是 `deepseekweb_search`；
而 `WebUsageService.price()` 按字面拼 `provider + ":" + tool` 查表，永远 miss。

**为什么原有测试没拦住**：`WebUsageServiceTest` 全部用 `put("deepseek:web_search", …)` 手工
构造 map —— 那是"理想形状"，与真实绑定结果不同。测试通过只证明拼接逻辑自洽，
没有证明"配置真的能进来"。这类"测试用假数据绕过了框架行为"的坑，只有端到端探一次才发现。

**修复**：
- `price()` 两侧归一化后比较（只保留 ASCII 字母数字并转小写），同时兼容
  `deepseek:web_search` / `deepseek-web_search` / `deepseekweb_search` 三种写法。
- 新增 `pricingMatched`：配了单价但没有任何来源命中时置 false，前端提示「单价未匹配到来源」。
  否则界面给出的是一个"算出来的 ¥0.00"，比"未配置"更误导 —— 那等于把本次问题换个形式藏起来。
  只有 `none`（历史数据无 provider）时不提示：那是数据缺失，不是配置错误。
- 测试补两例：①照真实绑定形状（去冒号）构造 map；②key 与来源名对不上时 `pricingMatched=false`。

**验证**：`WebUsageServiceTest` 10 项通过；全量 715 项通过；`npm run build` 通过。
**待验证**：重启后端后页面应显示 `0.005 / 0.005`，估算费用约 ¥0.09（窗口内 13 次搜索 + 5 次抓取）。

### V3.3 修复：DNS 故障被误判成"关键词已收敛"，整次检索提前收口

**现象**：14:30–14:38 日志里每批任务都出现

```
联网搜索预算已用尽, 跳过本次搜索: 已搜 1/8 次, 去重来源 0 条(上轮 0), 原因=上一轮无新增来源
```

`api.deepseek.com` 解析失败的那十几分钟里，搜索全挂 → 来源数不涨 → 我 11-02 加的「零新增来源」闸
把它当成"模型在重复搜索"，第二轮起直接收口。网络一抖，整次联网检索就结束了，不只是少一次搜索。

**排查时发现闸本身还有两个 bug**（比 DNS 更值得修）：

1. **"上一轮"其实是"本轮开始时的快照"**。`distinctSources` 在 `executeTools` 开头算一次就用到底，
   而 `prevRoundDistinctSources[0]` 是上一轮结束时的值 —— 两者指向同一个累积列表，**永远是同一个数**，
   `distinctSources <= prev` 恒真。于是只要上一轮正常结束，**本轮从第二条搜索起必然被拦**：
   一轮并行 3 个关键词实际只跑 1 个，日志却写着"上一轮无新增来源"。这也解释了 11-02 之后
   每次对话的搜索次数为什么都卡在"轮数"这个量级。
2. **搜索失败与"搜到了但没有新站点"共用同一个信号**。前者是外部故障，正确反应是换词重试；
   后者才是收敛证据。混在一起 → 一次 DNS 抖动等于判定收敛。

**修复**：
- 原先只传一个 `int[]`，改成一个跨轮状态对象 `WebRoundState`：`distinctSources`（每执行完一次搜索
  就回写真实值）+ `noGainStreak`（连续几次"执行成功却没带回新来源"）。
- `WebSearchBudget.nextNoGainStreak`：搜索失败**既不累加也不清零**（等价于"这一次没发生"）；
  有新增则清零，无新增才 +1。收敛阈值 `NO_GAIN_THRESHOLD=2` —— 单次撞上同批转载站点很常见，
  连着两次才说明换词也没用。
- 收敛判定不再豁免"本轮第一次搜索"：阈值现在基于真实执行结果，攒够就该停；`max-search-per-turn`
  与 `MAX_TOOL_ROUNDS` 仍是兜底。
- 回灌文案与日志改成"连续 N 次搜索都没有返回新站点"，不再谎称"上一轮"。

**验证**：`WebSearchBudgetTest` 15 项（新增 4 项：失败不计入、失败不清零、有新增清零、单次不收敛）、
`RebuildCompactTest` 9 项，共 24 项通过。未跑全量（按约定只跑相关类）。
**待验证**：重启后端后，同一个多关键词任务应能在一轮里真的并发多个搜索；DNS 故障期间日志应出现
"连续无新增 0 次"的放行记录而不是收口。

### V3.3 修复：搜索结果的排序责任归位（DeepSeek 保序 / SearXNG 自排 / 抓取不再按 URL 特征重排）

**起因**：用户问"search 的排名是官方排好的，还是需要我们内部排"。

**查证结论**：
- **DeepSeek**：官方文档把 `rerank_score` 定义为"排序分数(0~3，综合相关性/权威性/时效性)"，
  第三方对 1000 条结果的实测是 "Results were consistently sorted by that score" ——
  数组顺序即降序，我们只做阈值过滤 + URL 去重，**保序是对的**（`mapResults` 里加了注释固化这个结论）。
- **SearXNG**：多引擎结果的聚合，顺序是引擎之间的混合次序，不代表相关性。之前完全没排，
  清洗又按 limit 截断 —— 等于"随机截前 N 条"。现在 `sortByEngineScore` 按它的 `score` 降序
  就地重排（必须在 `cleanWithReport` 之前，否则好结果先被截掉）；稳定排序，缺 score 的视为 0 分保序。

**修掉的真 bug**：`enrichWithExtract` 的候选此前按 `articleScore`(URL 特征) 降序取前 N 篇。
这个分数只看 URL 里有没有 `/job/`、数字 id、日期，**与相关性无关** ——
官方排第 1 的详情页若路径是 `/careers/backend-engineer`(0 分)，会被排到第 8 位
`/zhaogong/341962660.html`(41 分)之后。"抓最相关的那篇"变成"抓最像文章的那篇"，
`EXTRACT_TOP_N=1` 之后等于"抓错一篇 = 整次搜索没有正文兜底"。

**做法**：
- 新增 `pickExtractCandidates(srcs, max)`：按传入顺序遍历（顺序即相关性），
  用 `articleScore <= UNFETCHABLE_SCORE(-100)` 剔除聚合首页/静态资源/非法 URL（可行性过滤），
  再过滤非具体文章页、已带正文、重复 URL，取前 N。
- `articleScore` 的职责从"排序"降级为"可行性判断"，注释已改写。
- `SearxngSearchProvider` 抽出 `sortByEngineScore`（包级，可单测），在 parse 里清洗前调用。

**验证**：新增 `ExtractCandidateTest` 6 项（保序/前 N 保序/跳过聚合页/跳过已有正文/去重/空入参）、
`SearxngEngineRankTest` 4 项（降序/无 score 保序/缺分排后/空入参）；
连同 `RebuildCompactTest` 12、`WebSearchBudgetTest` 18、`SearchResultCleanerTest` 26，
共 68 项通过；`mvn -o compile` 通过。

---

## 代码执行与容器沙箱

### V3.1 F-43 代码执行沙箱（进行中，2026-09-23） · 联调踩坑记录（2026-09-23，全部来自真实报错）

1. **Docker 20.10.8 旧 seccomp profile 拦 glibc `clone3`**（本项目 postgres 早就踩过同一个坑）：
   - 构建阶段：pip 的 rich 进度条依赖线程 → `can't start new thread`；解法：Dockerfile 设
     `PIP_PROGRESS_BAR=off` / `--progress-bar off`。
   - 运行阶段：Python 服务端必须有线程 → 容器加 `security_opt: seccomp=unconfined`（已加）。
   - **升级 Docker 到新版本后可移除该 workaround**。
2. **PyPI 的 `opensandbox-server` 包不完整**：wheel 与 sdist **都缺**
   `opensandbox_server/services/fast_sandbox/generated`（3 个 protobuf/gRPC 生成文件，共 51KB），
   启动即 `ModuleNotFoundError`；官方镜像走整仓源码安装所以没事。解法：装完包后用 CDN 补齐该目录。
3. **github.com 与 raw.githubusercontent.com 在本网络不可达**（宿主/容器实测 443 超时）：
   改用 `cdn.jsdelivr.net/gh/<owner>/<repo>@<ref>/<path>`（实测 200）。
4. **SDK 必须开 `useServerProxy`**：客户端（宿主应用 / compose 容器）与沙箱不在同一网络，
   直连沙箱 `172.x` 内网 IP 会导致健康检查 **300s 超时** → `SandboxReadyTimeoutException`。
5. **`[docker] network_mode` 必须 `bridge`，且 server 容器也要 `network_mode: "bridge"`**：
   - `networkPolicy`（禁网）仅在 `network_mode='bridge'` 下被支持，自定义网络直接
     400 `SANDBOX::INVALID_PARAMETER`；
   - server 与沙箱必须同处 docker0，否则 server 代理转发 execd 端口报
     502 `BACKEND_CONNECTION_FAILED`。
6. **server 用 `network_mode: "bridge"` 后脱离 compose 网络** → agent 改用
   `host.docker.internal:18080` 访问（bridge 模式下端口映射仍生效）。
7. **`docker compose down <service>` 在 compose v2 下会停掉全部服务**（实测 pg/redis/zipkin 被一并停止）：
   只想重启单个服务请用 `docker compose up -d --force-recreate <service>`。
8. **禁网（networkPolicy）排查进展：egress 已能运行、nftables 规则已应用，但沙箱流量仍未受控**。
   以下均为实测结论：
   - **缺 `[docker] host_ip`**：server 跑在容器内且 `server.host=0.0.0.0` 时，
     探测 egress 用的是 `127.0.0.1`（源码 `_resolve_proxy_host()`），而容器内的 127.0.0.1
     是它自己 → `Connection refused` → 沙箱创建 500。**已修**：`host_ip = "172.17.0.1"`。
   - **默认 `[egress] mode = "dns"` 只做 DNS 代理，不拦 IP 直连**（实测沙箱内
     `socket.create_connection(('8.8.8.8', 53))` 可通）。**已改为 `dns+nft`**。
   - **Windows 保留端口段**导致 Docker 绑定失败（Winsock 10013
     "An attempt was made to access a socket in a way forbidden by its access permissions"）：
     沙箱随机端口 `59587` 落在保留段 `59583-59682` 内 → egress 启动 500。
     **已修**：端口范围收缩到 `40000-49800`（本机保留段见命令
     `netsh int ipv4 show excludedportrange protocol=tcp`；该段会随 Hyper-V/WSL 重启变化）。
   - **仍存在的卡点**：改用 `dns+nft` 后 egress 日志确认
     `nftables static policy applied (table inet opensandbox)`，
     **但沙箱内网络依然可通** → 判断为 egress 的 nft 规则未覆盖到沙箱的网络命名空间
     （egress 自身 `NetworkMode=bridge`，与沙箱疑似各自独立 netns；
     上游源码注释提到 "shared namespace"，**待确认沙箱容器的 NetworkMode 是否应为
     `container:<egress容器>`，以及由哪个配置项决定**）。
   - 结论：**禁网尚未真正生效**，当前防线为 `CodeGuard` 静态审查（可被绕过）。
     F-43 上线前此项必须闭环。

### V3.1 F-43 代码执行沙箱（进行中，2026-09-23） · 已识别的坑（实现时必须遵守）

- **`sandbox.close()` 只释放本地句柄，必须显式 `sandbox.kill()`** 才终止远端沙箱 →
  放 `finally` 中调用，否则沙箱容器堆积（有 `timeout` 兜底但会浪费资源）。
- **不要用 `python -c <code>` 传代码**（引号 / 换行转义地狱）：先 `sandbox.files().write(...)`
  写文件，再 `commands().run("python -I -B /tmp/code.py")`。
- `NetworkPolicy.defaultAction = DENY` 即为禁网（无需额外配置）；将来需要装包时再按 target 加 egress 白名单。
- 审计只记 `codeHash` + 前 200 字符，**不落全文代码**（防敏感内容进审计表）。
- 输出截断与 `TOOL_RESULT_MAX_LEN=6000` 同口径，保证模型上下文 / 落库 / 前端三处一致。

### V4.0 批 5 第 4 项收口：Windows 上容器后端跑通（2026-11-25 实测） · 三个只有真机才暴露的坑

1. **白名单口径**：服务端跑在 Linux 容器里，会把客户端传的 `E:/x` 规范成小写 `e:/x`（无前导斜杠），
   所以 `allowed_host_paths` 必须写 `["e:"]`；写 `"E:/"` 或 `"/e:"` 都对不上。
   生产要收窄到具体工作区目录，别整盘放行。
2. **execd 不认 shell**：`command` 是按空格切分的，`sh -c "pwd; ls"` 只跑了 `pwd`。
   → 改为"写脚本到 `/tmp` + `sh 脚本`"（与 `OpenSandboxService` 同一做法），管道与 `&&` 才生效。
3. **`WriteEntry.mode` 是 int 且服务端按八进制解析**：`.mode(0755)` 会传 `"493"` 被 500 拒绝。
   → 不设 mode，用 `sh 脚本` 显式解释，不需要可执行位。

---

## 测试与构建

### V3.2 测试体系基建（2026-10-10） · 踩坑记录（可复用结论）

- **本机 Docker 20.10.8 的 seccomp 会阻断容器内 initdb**：现象是容器以退出码 1 结束、
  `database system is ready to accept connections` 永远等不到。`docker-compose.yml` 早已用
  `security_opt: [seccomp=unconfined]` 绕过，**Testcontainers 起的容器必须用同样方式绕过**：
  ```java
  .withCreateContainerCmdModifier(cmd ->
          cmd.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")))
  ```
  升级 Docker 到 20.10.10+ 后，这两处（compose 与测试）都可移除。
- **docker-java 的 `HostConfig` 用 fluent 命名**：是 `withSecurityOpts(List)`，
  **不是** `setSecurityOpt(...)`。拿不准时直接 `javap` 查本地 jar，比翻文档快且准。
- **H2 profile 下 `document_chunks` 表建不出来**：H2 不认识 `vector(1536)` 类型，建表语句被拒，
  其后引用该表的 DDL 连带失败（日志表现为 `H2 JdbcSQLSyntaxErrorException: Table "DOCUMENT_CHUNKS"
  not found` 的 WARN）。这与 `application.yml` 的注释一致("H2 默认 profile 不支持 pgvector")。
  **不影响单元测试**（它们不碰该表），但说明 RAG 相关功能只能在 pg profile 下验证 ——
  现在由 `RagVectorStoreIT` 覆盖。
- **改用真实建库脚本后, 测试数据必须满足脚本声明的完整外键链**（第七批一次性暴露）：
  `document_chunks.doc_id → documents(id)`、`document_chunks.kb_id → knowledge_bases(id)`、
  `knowledge_bases.user_id → users(id)`。而 JPA 实体只用普通 `String` 列表达关联字段、
  **没有 `@ManyToOne`**, 所以"实体推导建表"时根本不存在外键, 凭空插入也能成功。
  修复：测试数据自底向上补齐 `users → knowledge_bases → documents → document_chunks`。
  **教训**：实体映射与建库脚本是两套独立来源, 只有"用脚本建表"才能发现二者分歧 ——
  而这个约束在生产环境是真实存在的（写数据必须先满足外键）。
- **本机 `JAVA_HOME` 指向 JDK 8（`D:\jdk1.8.0_202`），而项目要求 JDK 17**：
  跑 Maven 前必须显式切到 JDK 17（`D:\app\jdk17`），否则报 `Method.invoke(Method.java:498)`
  这类 JDK 8 行号的诡异堆栈。`scripts/run-tests.ps1` 已内置"按候选路径挑出 >= 17 的 JDK"。
- **PowerShell 5.1 读取「UTF-8 无 BOM」的 `.ps1` 会按 GBK 解码**：中文注释直接变成乱码，
  导致**解析器报语法错**（报错信息里全是乱码就是该症状，而非真的写错了语法）。
  修复：脚本必须以 **UTF-8 with BOM** 保存 —— 项目既有的 `scripts/backup-db.ps1` 正是带 BOM 的，
  可作为编码惯例参考。
- **`$ErrorActionPreference = 'Stop'` 与外部命令不兼容**：PowerShell 会把**原生命令**
  （`java -version`、`mvn`）写到 stderr 的任何输出都当成错误并抛 `NativeCommandError` ——
  哪怕命令实际成功（实测：JVM 的 `HotSpot warning`、Maven 告警都会触发）。
  结论：调用外部命令的脚本**不要设 `Stop`**，一律用 `$LASTEXITCODE` 判断成败。
- **测试失败先怀疑夹具与预期, 再怀疑产品代码**（本批连续两例）：
  - `SearchResultCleanerTest` 首版用了 `/x` 这种不真实的单层短路径 URL, 被栏目页规则正确过滤掉;
  - `JsonSchemaConverterTest` 误以为 `JsonObjectSchema.builder().build().properties()` 返回 `null`
    （实际返回**空 Map**）。
  两处都不是产品缺陷, 是断言写错。
- **测试夹具的 URL 必须贴近真实形态**：`SearchResultCleanerTest` 初版用了 `/x` 这种单层短路径，
  被 `SHALLOW_SECTION_PATH` 规则正确判为栏目页过滤掉，导致"去重"断言意外变成 0 条。
  **这不是代码 bug, 而是夹具不真实** —— 构造测试输入时应按生产数据的形态来
  （真实文章 URL 一般含数字 ID 或两层以上路径）。
- **`application.yml` 里 `spring.profiles.active: pg` 是写死的**：必须用 `@ActiveProfiles("test")`
  覆盖，否则测试会去连真实 PostgreSQL。**测试配置一律放 profile-specific 文件，不要改主 `application.yml`**。
- **`@SpringBootTest` 会执行 `ApplicationRunner` / `CommandLineRunner`**：它经
  `SpringBootContextLoader` 走 `SpringApplication.run()`，故启动期注册逻辑（工具注册 / 模型注册 /
  预置模板插入）在测试中**真实发生**。好处："注册期转换"这类只在启动时执行的逻辑也被覆盖了
  —— 本次发现的 `web_extract` 缺陷正属此类。
- **别只看 `Tests run` 就给"环境能力"下结论**：本小节曾并存两条自相矛盾的记录 ——
  早期依据 `Tests run: 5, Failures: 0` 断言"该向量列在 H2 下能正常建表"（错误结论），
  而实际建表**一直失败**（原因见上方"H2 profile 下 `document_chunks` 表建不出来"那条：
  Hibernate 建表失败只记 WARN、不中断上下文，故上下文照常启动、测试照常全绿）。
  **教训**：判定"某项能力在当前环境是否可用"，依据应当是 **DDL / 驱动日志**，
  而不是"测试是否全绿" —— 后者只能说明"没有测试踩到那个坑"，不能说明"那个坑不存在"。


---

## 环境与运维

### 环境事故：Docker Desktop 重置导致数据全丢（2026-09-28，已处置） · 踩坑记录

- **PG 数据无法 bind mount 到 Windows 宿主目录**：initdb 启动即报
  `FATAL: data directory "/var/lib/postgresql/data" has invalid permissions`
  `DETAIL: Permissions should be u=rwx (0700) or u=rwx,g=rx (0750)`。
  实测容器内挂载点恒为 `777 root:root`，且 `chmod 700` 后仍为 `777` ——
  Docker Desktop 的宿主目录共享层不保留 Unix 权限位（历史遗留的
  `E:\appdata\docker\pgdata\pgdata` 嵌套空目录，正是此前尝试同一方案失败后的残留）。
  → **结论：Windows 上 PG 数据只能留在命名卷里，安全兜底靠定时 pg_dump 落宿主机目录，
  而不是试图把数据文件搬出 vhdx。** 该方案已回退，compose 中保留命名卷。
- **`$PSScriptRoot` 在 `param()` 默认值里是空串**：PS 5.1 求值参数默认值时该变量尚未赋值，
  `Join-Path (Split-Path -Parent $PSScriptRoot) 'data\backup'` 会报
  `Cannot bind argument to parameter 'Path' because it is an empty string`。
  必须改为在脚本体内解析。
- **`dataFolder` 只管 vhdx，不管 VM 本体**：Hyper-V 的 VM 配置与 4096MB 内存内容文件（`.VMRS`）
  走 Hyper-V 宿主默认路径（`C:\ProgramData\Microsoft\Windows\Hyper-V`）。C 盘仅剩 3.8GB 时 VM 启动
  报 `0x80070070 磁盘空间不足`，必须同时 `Set-VMHost -VirtualMachinePath/-VirtualHardDiskPath`。
- **`filesharingDirectories` 被重置为空会让所有 bind mount 失败**（`FileSharing.DoShareAsync` 异常），
  Hyper-V 后端必须显式共享宿主目录。
- **Docker Desktop 的 "system 代理" 读的是 WinHTTP 而非 WinINET**：本机 WinINET 配了
  `127.0.0.1:7890` 而 WinHTTP 是"直连"，Docker 因此拿不到代理；同时该代理软件当时未运行。
- **PowerShell 5.1 的 `Invoke-WebRequest` 默认走 WinINET 系统代理**，代理不可用时会**全部**报
  "无法连接到远程服务器" —— 据此判断"站点不可达"会误判。用
  `curl.exe --noproxy "*" --ssl-no-revoke` 才准（后者跳过 schannel 的 CRL 检查，
  否则会看到误导性的 `0x80092013 CRYPT_E_REVOCATION_OFFLINE`）。
- **`Get-VHD` 对正在运行的 VM 磁盘报 `AccessDenied`**：是文件被占用，不是权限不足。
- **pg16 的 `PGDATA=/var/lib/postgresql/data`**：bind mount 挂载点必须精确到该目录，
  挂到父目录会多出一层 `pgdata/`（历史遗留的 `E:\appdata\docker\pgdata\pgdata` 即此坑）；
  且 initdb 要求目标目录为空，残留空子目录也会导致初始化失败。


---

## 前端与推送

### 已修复（近期）

- ✅ **≤1240px 时上下文面板连同开关一起消失，平板宽度彻底看不到上下文与历史摘要**（2026-12-02）：
  现象：窗口收窄到 1240 以下后右侧面板消失，会话头的展开开关也同时 `display:none`，
  用户没有任何入口查看本轮带的模型、知识库与历史摘要，压缩掉的内容也无从追溯。
  根因：`ChatView` 与 `ChatContextPanel` 两个断点各自隐藏了面板和开关 —— 只考虑"主区太挤"，
  没检查"这块信息是否仍可达"。
  修复：`ChatContextPanel` 在 ≤1240px 改为右抽屉（遮罩 + Esc 关闭 + 焦点归还会话头开关），
  `ChatView` 保留 `chead-panel` 开关，并以当前宽度决定 `panelOpen` 初值，避免一进对话就被遮罩盖住。
  **防复发**：隐藏任何面板前先确认还有第二个入口能打开它；断点改动必须在 1240 / 960 / 390 三档实际看过。

- ✅ **模型下拉的悬浮详情里拖不动滑块，一按整个下拉和卡片就消失**（2026-11-29）：
  现象：按住滑块时值其实变了（localStorage 也写入了），但下拉立刻收起，第二次没法接着调，
  看起来就是"改不了"。根因：Element Plus 的 `el-slider` 在 `mousedown` 里主动
  `button.focus()`；`el-select` 的 `useFocusController` 在 input `blur` 时把 `expanded` 置 false，
  而它只把「焦点落在自己 tooltip 内」视为合法（`beforeBlur` → `tooltipRef.isFocusInsideContent`）。
  详情卡片是 teleport 到 body 的独立 popper，不在 select 的 tooltip 内，这次 focus 就被当成
  「用户点了外面」。修复：`ModelPicker` 根节点加 `@blur.capture`，`relatedTarget` 落在
  `.model-detail-popper` 里时 `stopPropagation()`，不让这次 blur 传给 el-select。
  **防复发**：下拉里的弹层只要含可聚焦控件（slider / input）都要在根节点做这层拦截；
  用真实浏览器验证过「两个滑块可拖、下拉不收起、点其它模型仍能切换」。

- ✅ **模型下拉里自定义模型的「编辑」图标比文字高约 10px**（2026-11-27）：`.um-opt-edit` 用 `float: right`
  贴右，而 Element Plus 的 `.el-select-dropdown__item` 是 34px 行盒 —— 浮动框对齐的是**行盒顶边**，
  不是文字中线，图标于是贴顶，和模型名差出一大截（实测约 10px）。
  修复：整行内容包进 `.model-opt-row`（`display: flex; align-items: center; height: 100%`），
  图标改 `margin-left: auto` 推到行尾。`height: 100%` 是必需的：只给 `display: flex` 时行容器按内容高度
  贴在 li 顶部，居中仍不成立。同轮把两个分组里的「对话」「自定义」徽章都删了 —— 分组标题已经写明类别，
  徽章是重复信息，内联标签又是另一套基线。
  **防复发**：下拉项里的图标一律由行容器 `align-items: center` 统一，别再用 `float` 给行内元素定位。

- ✅ **用户气泡、回答气泡与底部输入框永远对不齐**（2026-11-27）：三个独立占位叠在一起 ——
  ① 用户消息用 `flex-direction: row-reverse` 把头像挪到右侧，40px 头像 + 14px gap 从右侧吃掉内容列，
  用户气泡列比回答气泡列整体错开 54px（实测 336–762 vs 390–816），谁也不可能同时和输入框对齐；
  ② 输入框 `max-width: 780px`、待办条/附件预览 `844px`、消息行 `900px` 三套宽度各自居中；
  ③ 消息区滚动条（全局 `scrollbar-width: thin`，本机 Windows Chrome 实测 10px）只压缩消息区，
  输入区没有滚动条，输入框右边缘比气泡多出这一条。
  修复：用户消息不带头像与角色名（靠右 + 浅蓝底已足以区分）；输入区新增 `input-col`
  （`max-width:900px` + `padding-left:54px`，与 `.msg-item` 同宽同位）；`.messages` 加
  `scrollbar-gutter: stable`，`ChatView` 把实测的 `offsetWidth - clientWidth` 写到 `--chat-scrollbar-w`，
  输入区右内边距用 `calc(32px + var(--chat-scrollbar-w))` 补齐。
  **防复发**：宽度一律跟随 `.msg-item` 那一列，不要在子块里另开 `max-width` 居中；用户侧不要再加头像占位。
- ✅ **浅色主题下选中代码块，文字整个消失**（2026-11-27）：代码块在两套主题下都固定深底
  （`--dcdr-code-bg: #0b101c`），而全局 `::selection` 会把选中文字刷成 `--dcdr-text-1` ——
  浅色主题下那是近黑色（`#10131c`），深底 + 近黑字等于看不见；选区底色 `--dcdr-accent-wash`
  在深底上也几乎不可见。
  修复：新增 `--dcdr-code-selection` 令牌，在四个深底代码面上单独声明选区
  （`bubble.css` 的 `.msg-bubble pre`、`MessageBubble` 的来源片段、`ThinkingTrace` 的思考代码块、
  `WorkspaceChangePanel` 的 diff 表），固定 `--dcdr-code-fg` 亮字 + 更实的蓝底。
  **不要写成全局 `pre ::selection`** —— 项目里大量 `<pre>`（执行详情、调用链原文、技能内容）
  是浅底，全局规则会把同一个毛病搬过去。

- ✅ **正文里的 `README.md` / `run.sh` 变成蓝色死链**（2026-11-27）：`markdown-it` 开了
  `linkify`，模糊匹配按 TLD 表判断，而 `.md`（摩尔多瓦）、`.sh`（圣赫勒拿）、`.py`（巴拉圭）
  都是真实顶级域 —— 于是模型答技术问题时带的文件名被补成 `<a href="http://README.md">`，
  再套上全局 `a { color: var(--dcdr-accent) }`，正文中间凭空多出一段蓝色英文，点开还打不开。
  修复：新增 `frontend/src/utils/markdownLink.js` 的 `unlinkFileNames()`，只还原「锚文本 == 主机名、
  仅一段主机名、后缀在源码文件白名单里」的自动链接；显式写的 `[text](url)` 与 `www.foo.md`
  这类多段主机名不受影响。顺带把正文链接色从给控件用的强调蓝换成 `--dcdr-accent-soft`
  （hover 回强调蓝），与正文近白色拉开层次又不抢眼；正文内的品牌紫也一并去掉 ——
  行内代码改正文色（靠淡底 + 等宽字体区分），引用角标与来源序号改纯强调蓝。
  由 `markdownLink.test.js` 锁定。

- ✅ **切换一级页面后对话流式状态丢失**（2026-10-27）：`ChatView` 原先由 `v-if` 直接卸载，
  组件内的 `streaming`、流式内容和当前会话全部重建，用户切回来后无法继续查看生成过程。
  现用 Vue `KeepAlive` 只缓存对话页，切走时停用而非卸载，SSE 读取、消息和输入状态均保留；
  其他页面生命周期不变。该方案解决应用内导航，不等同于刷新/关闭浏览器后的服务端任务恢复。
- ✅ **`CsvWriter.lineCount()` 与注释语义相反**（2026-10-11）：注释声明「已写入的行数(不含表头)」，
  但实现是「按行分隔符切分已拼接的整串文本后数段数」，而 `header(...)` 直接复用了 `row(...)`
  —— 于是**表头被一并计入，多算 1 行**。
  修复：改为显式计数（仅 `row(...)` 累加 `dataRows`，`header(...)` 不参与），
  顺带省掉每次调用都对全串文本做一次 `split` 的开销。
  **改动前已确认：`lineCount()` 在生产代码中没有任何调用方**（唯一引用是测试类自身；
  `CostReportService.exportCsv` 虽使用 `CsvWriter` 但未调用它）→ 修改语义无兼容性风险。
  由 `CsvWriterTest#headerIsNotCounted` 锁定。
- ✅ **`cleanMarkdownContent` 页脚截断误删后半篇正文**（2026-10-11）：原实现为「命中页脚关键词即
  从该行起全部截断」且**不区分位置**（源码中 `ratio` 计算后的 if/else 两分支内容完全相同，实际未生效），
  于是正文里一句「请 Subscribe 我们的栏目」会把其后全部正文删掉。已补回位置门槛 ——
  新增常量 `FOOTER_TAIL_RATIO = 0.7`，仅**尾部区域**命中才截断。
  **取舍**：正文中部的真页脚不再被裁剪 —— 误删正文的代价远高于残留一段页脚噪音。
  由 `CleanMarkdownContentTest#footerKeywordInBodyDoesNotTruncate` 锁定
  （该断言此前断言的是"会被误删"，修复后已反转）。
- ✅ **`web_extract` schema 构建静默失败、对 LLM 不可见**（2026-10-11）：根因是
  `JsonSchemaConverter.schemaMap` 返回不可变 `Map.of(...)`，而数组分支需继续追加 `items`，
  抛 `UnsupportedOperationException` 后被 `ToolRegistry.register` 的 catch 吞掉（工具注册成功但
  对模型不可见）。已改为返回可变 `LinkedHashMap`；由 `ApplicationContextTest` 的
  `allStreamingToolsExposedToLlm` 断言兜底（详见上方「待优化 BUG」条目）。
- ✅ **调用链日志丢失「最后一轮」步骤**（2026-09-15）：`doFinally` 执行时机导致 ——
  上游 `tracedRound` / `tracedTool` 用 `doFinally` 记录步骤，晚于下游 `ChatController` 的
  `doFinally` 落库 summary，导致最后一次 LLM 调用 / 工具执行的步骤来不及进入快照
  （单轮对话时表现为「日志里只有 routing」）。改用 `doOnComplete` / `doOnError` / `doOnCancel`。
  存量记录不追溯，修复后新产生的日志才完整。
- ✅ **调用链日志与真实请求一致性改造**（2026-09-15）：排查长期记忆注入时发现日志不完整 ——
  快照层有截断（`systemPrompt` 4000 字符从尾部掐、`messages` 每条 1000 字符），且**编排层拼的 history
  本身就不等于实际发出的 messages**（Provider 会过滤/改写）。改造为：
  - 去掉快照层截断，日志不做内容截断（体积控制下沉到接口层）。
  - 新增 `ChatModelProvider.describeWireRequest(...)`：由 Provider 复用真实组装逻辑产出请求体快照，
    补齐此前日志完全缺失的**工具定义全文 / tool_choice / response_format / 厂商参数**。
  - 接口拆分：列表接口剔除 `systemPrompt` / `messages` / `wireRequest` 三个重字段；
    新增 `GET /api/llm-calls/logs/{id}` 详情接口返回全量（越权与不存在统一 404）。
  - 前端详情抽屉改为按需拉取，新增「实际发给上游的请求体」折叠区。
  - 注意：**存量日志的内容补不回来**（快照是写入时生成的），只有改造后新产生的日志才完整。
- ✅ **测试代码编译失败 —— `mvn package` / `spring-boot:run` 恢复可直接执行**（2026-09-15）：
  `LangChain4jProviderTest:182` 的 `new LangChain4jEmbeddingProvider(config)` 补齐 `LlmCircuitBreaker` 入参
  （用默认配置实例 `new LlmCircuitBreaker(new V3Properties())`，该测试不依赖 Spring 上下文，正常调用不会开断）。
  修复后 `mvn -o test-compile` 通过，`test-compile` 阶段不再中断。
- ✅ **V3.1 F-41 安全加固收口 —— 统一归属框架（Ownership）**（2026-09-14）：
  - 新增 `com.dcdr.agent.auth.ownership` 包：`OwnedEntity` / `ResourceType` / `AuthContext` / `Ownership` /
    `ResourceOwnershipProvider` / `OwnershipRegistry` / `OwnershipGuard`，共 11 个 `ResourceOwnershipProvider`。
  - **声明式接入（Spring Security 官方方案）**：Controller 方法标注
    `@PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")` 即完成校验 ——
    当前用户由 Spring Security 以 SpEL 变量 `principal` 注入，**无需再声明 `ServerWebExchange` 参数**。
    前提：`SecurityConfig` 开启 `@EnableReactiveMethodSecurity`，且被保护方法返回 `Mono`
    （因此接入端点统一返回 `Mono<Result<T>>`，对外 JSON 契约不变；返回 `Flux` 的流式端点改用
    `OwnershipGuard.currentContext()` 手工包一层）。
  - 另提供 `currentContext()`（响应式读取 userId，供需要按用户隔离/写入归属的接口）与
    `check/canAccess`（Service 层与非 HTTP 链路显式调用）。
  - **已实测排除的方案（勿重复踩坑）**：曾自备 `ThreadLocalAccessor` +
    `Hooks.enableAutomaticContextPropagation()`，想让同步 AOP 切面从 `SecurityContextHolder` 取用户 ——
    在「同步返回 `Result<T>` 的 Controller + 同步切面」下 `SecurityContextHolder` 始终为空，
    导致用户访问自己的资源也 404（fail-closed 全量拒绝），已放弃。结论与根因写在 `OwnershipGuard` 类注释中。
  - **修复越权面**：会话 6 个裸奔端点（delete / title / persona / messages / deleteMessages / export）；
    对话内 RAG 的 `ChatRequest.knowledgeBaseIds` 越权检索（在 `ChatController` 入口静默剔除无权限 kbId）。
  - **全量迁移**：知识库 / 文档 / Agent / 工作流 / 工作流执行 / 定时任务 / Webhook / 用户模型配置 /
    反馈 / 创作项目 / 生成记录 共 11 类资源的归属判定全部收敛到 `OwnershipGuard`。
  - **口径统一**：越权与不存在一律 **404**（原先混用 403/404，403 可被用于资源枚举探测）；
    越权尝试统一写审计 `access_denied`；admin 统一放行；匿名仅在 `auth.enabled=false` 时兼容放行。
  - `ProjectEntity` 补 `userId` 归属列 + PG DDL 脚本 `docs/sql/v3.1_schema.sql（归属段落，原 v3.1_ownership_schema.sql）`。
  - 已验证（H2 启动 + 端到端）：**会话域 9 项 + 创作项目域 8 项**横向越权矩阵全部符合预期 ——
    用户 A 访问/删除自己的资源返回 200；用户 B 跨用户读取/改名/改人设/读消息/删消息/导出/删除一律 404。
    详见 `docs/10-完整测试用例文档.md` 第 2.1 节。
  - **迁移状态（全部完成）**：12 类受保护资源的 HTTP 入口均已切换到
    `@PreAuthorize` + `OwnershipGuard.currentContext()`，Controller 方法**不再声明 `ServerWebExchange` 参数**。
    覆盖 SessionController / ProjectController / GenerationController / VideoController / ImageController /
    AgentController / WorkflowController / ScheduledTaskController / WebhookController（管理端点）/
    UserModelController / FeedbackController / KnowledgeBaseController / TemplateMarketController。
    Service 层校验保留作为纵深防御。
  - `ResourceType` 新增 `TEMPLATE_SHARE`（共 12 类），配套 `TemplateShareOwnershipProvider`。
  - **写入侧自动化（V3.1 增强）**：`CurrentUserHolder`（线程局部当前用户）+ `OwnershipFillListener`
    （JPA `@PrePersist` 回调，11 个归属实体通过 `@EntityListeners` 注册）+ `OwnedEntity` 契约。
    insert 前若实体 `userId` 为空则自动填充，**消除"新增写入点漏设归属"导致的无主数据**；
    显式设置过的一律不覆盖。
    - 上下文贯通方式：`SecurityContextWebFilter` 采用「每个请求先清空 → 认证后写入 → 链尾再清空」
      三段式防残留。实测确认 `reactor-http-nio-*` 线程上 JPA 回调可读到当前用户，且**换用户/换线程不串号**。
    - 失效边界：跨异步边界（`boundedElastic`、定时任务、工作流内部）读不到，此时**不填充**（fail-closed），
      需继续显式传 userId —— 现有 Service 签名均保留 userId 参数正是为此。
  - **实测发现一个 V3.0 遗留缺陷（非本次引入）**：市场分享只写 `template_share` 记录，
    未把被分享资源置为 `isPublic`，导致他人**无法克隆**已分享的模板（迁移前 403，现统一 404）。
    已记入 `docs/10-完整测试用例文档.md` 第 2.1 节的 TC-OWN-29，建议后续修复。

- ✅ 刷新页面后 token 使用量消失：`SessionManager.getMessages` 主路径补充 `setTokenUsage(msg.getTokenUsage())`。
- ✅ `application.yml` 的 chat 场景 prompt 含未填充的 `{user_question}` / `{search_context}` 占位符：移除占位符，system 消息保持静态，用户问题与搜索结果由 history（user 消息 + tool 结果）自然提供。
- ✅ agentic 多轮工具调用循环失效：修正每轮 tool_calls 快照与 history 回填逻辑。
- ✅ 工具轮噪声（空气泡）显示在会话记录中：后端过滤 tool 消息、前端聚合为可折叠的「🔧 已调用 N 个工具」。
- ✅ **V3.1 F-44 治理完善（版本管理 + 成本分析，F-34 收尾项）**（2026-09-28）：
  - **落地前先纠正两处「规划与代码不符」**（否则会做出重复能力）：
    ① 规划里的 `cost_records` **不存在** —— F-39 落地用的就是 `llm_usage_logs`，故不新建成本表；
    ② 规划里的 `workflow_definition_versions` **已存在**（V3.0 建的表叫 `workflow_versions`，已含
    `WorkflowEngine.snapshotVersion/listVersions/rollback` 与前端版本弹窗）→ 工作流版本**复用现有表**，
    只新建 Agent 侧同构表。
  - **F-44.1 版本管理**：
    - 新增 `agent_definition_versions`（全量快照，`UNIQUE(agent_id, version)`）+ `AgentDefinitionService`
      的 `snapshotVersion / rollback / listVersions / cloneFromVersion`：创建→v1、更新→max+1、
      回滚→回写快照并**再生成一版**（历史不被覆盖、可继续回滚）；快照失败仅 warn 不阻断主流程（与工作流侧同策略）。
    - **结构化 diff**（新增 `agent/version/{DiffSupport,AgentVersionDiffer,WorkflowVersionDiffer}`）：
      不引 java-diff-utils —— 行级 diff 无法表达"哪个字段/哪个节点改了"。Agent 做字段级；
      工作流把 `dag_json` 与 `steps_json` **统一成"节点/边"两个维度**比较（节点按 `id`/步骤名对齐，
      边按 `source->target(label)`），输出用 TreeMap/TreeSet 保证顺序稳定；工具/知识库列表先排序再比，忽略顺序差异。
    - 端点：`GET /api/agents/{id}/versions`、`POST .../versions/{v}/rollback`、`GET .../versions/{a}/diff/{b}`；
      工作流补 `GET .../versions/{a}/diff/{b}`。全部复用既有 `@PreAuthorize` + `OwnershipGuard`，
      **未新增 `ResourceType`** —— 版本是定义的子资源，归属由父资源判定。
    - 模板市场「发布即钉版本」：`template_shares.source_version` + `ShareRequest.version`（缺省取最新版本，
      显式传入则校验存在、否则 404）；克隆**按该版本快照还原**（`cloneFromVersion`）；
      预置模板与存量分享 `source_version` 为 null 时保持 V3.0 行为（按当前定义克隆）。
  - **F-44.2 成本分析**：
    - 新增 `V3Properties.Cost.pricing`（元/千 token，精确匹配优先、支持前缀匹配）→ `CostTracker.record`
      折算并落 `cost_amount`。**未配置定价的模型落 null 而不是 0**，报表用 `costDataAvailable` 标记让前端金额列
      降级为 `—`（避免把"没定价"显示成"零成本"）。默认 `pricing: {}` 为空 —— 单价是事实数据，
      预设一组编造值会让错误金额静默入库且事后无法与真实计价区分。
    - 新增 `CostReportService`：按 用户/模型/时间 聚合。**周/月趋势在 Java 侧 rollup**（数据库只查天粒度）——
      JPQL 无 `date_trunc`，nativeQuery 会绑死 PostgreSQL 并在 H2（开发/测试）下直接报错（项目已有同类踩坑）。
      新增 5 个区间聚合 `@Query`（统一左闭右开 `[from, to)`）。
    - 端点：`GET /api/monitor/cost/report`（`granularity=day|week|month`、`topN`、`scope`）与
      `GET /api/monitor/cost/export?dimension=trend|model|user|source`（CSV）。
      **用户维度仅在管理员 `scope=global` 下返回**（否则即跨用户信息泄露）；单次查询区间上限 366 天。
    - 新增 `common/CsvWriter`：**UTF-8 BOM**（否则 Windows Excel 打开中文乱码）+ **公式注入转义**
      （`= + - @` 开头加 `'`，用户名/模型名属用户数据）+ RFC4180 转义。不引 Commons CSV（轮子太小，
      且 BOM/注入防护是本项目特有需求）。
  - **前端**：`AgentView.vue` 加「版本历史」弹窗（版本表 + 勾选两版对比 + 回滚；diff 只展示变化字段、左右并排高亮）
    + 编辑框加「变更说明」；`MonitorView.vue` 顶部改为页签（执行监控 / **成本分析** / 回答反馈），
    成本页含 粒度切换、日期区间、趋势条、模型占比、Top 用户、逐卡导出 CSV（不引 echarts，沿用现有手写 CSS 图）。
  - **脚本/配置**：`docs/sql/v3.1_schema.sql（治理段落，原 v3.1_f44_governance_schema.sql）`（幂等）+ `application.yml` 的 `agent.v3.cost.pricing`。
  - **端到端实测**（在 18081 端口另起实例验证，未动 8080 上正在运行的应用）：
    创建→v1、更新→v2、版本列表 2 版；diff 精确列出「描述/角色设定/工具/温度」
    （`工具: [calculator] -> [calculator, time]`、`温度: [0.30] -> [0.80]`）；回滚 v1 后定义还原且历史变 3 版
    （v3 说明"回滚到 v1"）；删除 Agent 后版本快照按 FK 级联清空。
    成本报表插入 3 条临时用量（1/2/8 天前，qwen-max/qwen-plus，chat/workflow/routing）实测：
    周粒度 `2026-W38=600token` / `2026-W39=4500token`（ISO 周 rollup 正确）、月粒度 `2026-09=5100token`、
    总额 0.0696 元、Top 用户回填出 `admin`；**模型占比印证了"成本占比 ≠ token 占比"**
    （qwen-plus 占 58.8% token 但仅 5.2% 金额）；非全局视图 `byUser=null`（权限口径正确）；
    CSV 前 3 字节 `EF BB BF`、`Content-Disposition` 正常、金额列有值。验证后临时数据与测试 Agent 已清理。
  - ⚠️ **需重启应用**加载新代码（`ddl-auto=update` 启动时会补表，但索引/外键以
    `v3.1_schema.sql（治理段落，原 v3.1_f44_governance_schema.sql）` 为准）。
  - ⚠️ 已知限制（沿用工作流侧现状，未引入重试框架）：版本号 `max+1` 存在并发竞态，
    冲突时靠唯一约束兜底、该次快照被静默丢弃（有 warn 日志）。
- ✅ **V3.1 F-47 工具结果体积治理**（2026-09-28）：
  - **落地前纠正原文三处不符**：① `MESSAGE_SNAPSHOT_LIMIT=1000` 在代码中**不存在**
    （`snapshotMessages` 明确"不做内容截断"）；② 「模型/落库/前端三处同口径」**不成立** ——
    实际只有"回灌模型"与"`role=tool` 消息落库"两处截断，**前端下发 `ChatChunk.result` 与
    assistant 正文里拼接的工具结果都没截**（缺口比原文描述更严重）；③ `TokenEstimator` 还承担
    模型未返回 usage 时的兜底估算，不只是上限提示。另：原有工具配置前缀是 `agent-tools.*`，
    本项按"回灌治理属编排层行为"落在 **`agent.tools.result.*`**。
  - **核心：单点收口**。新增 `tool/result/ToolResultCompressor`，在**工具结果产出处**压缩一次，
    "回灌模型 / 下发前端 / 落库"三处共用同一份文本 —— 避免 V3.0 那种"三处各截、必然漏一处"的漂移。
  - **三级降级**：① 超 `spill.threshold`(32KB) 全文落盘，回灌"路径 + 规模 + 前 N 行"，
    模型用新工具 `tool_result_read` 分页取回（**信息不丢**，这是硬截断做不到的）；
    ② 超 `summary.threshold`(20K) 走 LLM 摘要（失败一律回退硬截断），摘要调用本身计入
    `llm_usage_logs`（source=`tool_summary`）—— 否则 F-39/F-44 的成本报表会漏掉这笔费用；
    ③ 超 `max-length`(6000，与 V3.0 同值) 或 token 预算 → **头 70% + 标记 + 尾 30%**（修 F-47.3 只保头部）。
  - **安全**：落盘读取只允许落盘根目录下**当前会话**目录内的文件（`ToolResultSpillStore.resolveSafe`）：
    既防 `../` 路径穿越，也防跨会话读取他人工具结果；会话目录名做非字母数字替换防路径注入。
  - **配套**：`InMemoryChatMemory` 的 `sources` 落库前截断（F-47.6）；`AgentOrchestrator` 删除本地
    `TOOL_RESULT_MAX_LEN`/`truncate`（消除第二种口径）；配置块见 `application.yml` 的 `agent.tools.result.*`。
  - **实测**：新增 `ToolResultGovernanceTest` 11 条用例全绿（压缩口径 / token 预算生效 / 落盘内容完整 /
    窗口预算 / 路径穿越 / 会话隔离 / 分页续读 / 工具契约）。
  - **过程中修掉自身两个缺陷**：① token 预算原用固定系数 0.6 收缩，预算远小于上限时 4 轮收敛不到
    （等于预算失效），改为按「预算 / 实际估算」比例收缩；② 落盘文件名仅毫秒时间戳，同毫秒两次落盘会
    互相覆盖，加序号兜住。
  - **与规划的三处偏差（显式记录）**：① "超总量预算对最旧结果做摘要"改为"触顶后本轮收紧到下限"
    （不回溯改写历史，避免额外模型调用）；② F-47.8 只做日志 + 回灌文本内的截断标记，**未写审计**
    （每次工具调用都写审计会把审计表变成噪声源，与 F-41 口径冲突）；③ 未加摘要超时开关，
    依赖 Provider 的 HTTP 客户端超时。
- ✅ **调用链日志补记「本轮模型输出」**（2026-09-28）：
  - **背景（缺口的真实影响）**：`llm_call_logs` 只有 token/耗时/链路，**没有任何模型输出** ——
    复盘时看到 `LLM=2次 工具=1步` 却不知道这轮答了什么；更关键的是 `ON_CANCEL` / `ON_ERROR` 下
    答案可能**根本没落进 `messages`**（流中断/取消/写库失败），此时链路日志是唯一现场却恰好缺了
    "模型吐到哪一步"，连"中断发生在首 token 之前还是之后"都判断不了。
    澄清一个易误判点：中间轮的答案其实**已间接存在**（下一轮请求的 `messages` 快照里含上一轮 assistant 输出），
    真正缺的是**最后一轮的输出**（它不在任何后续请求中）。
  - **方案：不新增表列，写进既有 `steps_json`**。`LlmCallTrace.recordLlm` 的 `params` 会 `putAll` 进步骤 Map，
    故新增静态工具 `LlmCallTrace.putOutput(params, output)` 统一产出两个字段：
    `outputPreview`（截断 500 字符，与工具参数/结果摘要同口径）+ `outputChars`（原始字符数，用于判断是否被截断）。
    优势：零 DDL 变更、复用既有"列表剔重字段"机制；不足：完整原文只在详情接口可见（这是刻意口径）。
  - **三个记录点全覆盖**：① 流式每一轮（输出在 `tracedRound` 内**就地累积**，卷在模型流上而非下游消费点，
    故 `doOnComplete` / `doOnError` / `doOnCancel` 三条终止路径都能拿到**已产出的部分**——这是本改造最大价值）；
    ② `chatSync` 单轮同步路径（`response.getContent()` 即最终答案）；③ 路由判断（决策 JSON，
    可直接验证"为什么路由到此目标"）。
  - **接口口径（含一次上线后修正）**：`outputPreview` / `outputChars` **列表与详情都返回**。
    最初按"列表只给元数据"的口径把 `outputPreview` 从列表剔除，实测**页面根本看不到输出**
    （正文只在详情抽屉里，要点两层才见；而"看这一轮答了什么"本就是本页面的主要用途）→ 修正为列表也返回：
    预览已截断 500 字符，与 `systemPrompt` / `messages` / `wireRequest` 三个"完整原文"字段
    （单条可达数十 KB）不是一个量级，一并剔除属口径过度。
  - **明确定位：不做全文留档**。完整答案的权威来源仍是 `messages.content` —— 再存一份即双写，
    且流式拼接/后处理/重试下有"存的和用户看到的不一致"风险；同时"答案"定义本身也不清晰
    （是否含 `reasoningContent`、工具轮中间文本等）。故只做**可对账的摘要**，不做内容留档。
  - **前端**（`LlmCallLogView.vue`）：列表卡片**默认显示**「模型输出」行（取最后一轮 LLM 的本轮输出，
    最多 4 行省略）；展开「步骤明细」可逐轮对照（每轮最多 3 行）；详情抽屉新增「本轮模型输出」块，
    超 500 字时提示"完整正文见该会话消息"。
  - 注意：**存量日志的输出补不回来**（快照写入时生成），只有改造后新产生的日志才有该字段。
- ⚠️ **构建环境坑：命令行 `mvn` 默认跑在 JDK 8 上**（本机 `JAVA_HOME=D:\jdk1.8.0_202`），
  而项目要求 Java 17 —— 直接 `mvn compile` 会在 `switch` 箭头语法处（如 `CostReportService`）
  报一大串 **"需要: / 非法的表达式开始 / 需要 class, interface 或 enum" 的级联假错误**，
  极易误判成"代码被改坏了"。正确姿势：`$env:JAVA_HOME='D:\app\jdk17'; mvn -DskipTests compile`
  （IDEA 里用配置好的 JDK 不受影响，所以长期没暴露）。另：`mvn -o` 离线编译会因缺
  `xml-apis:1.4.01` 失败，需联网。


### V3.3 修复：钉钉岗位推送表格转卡片后仍挤成一行

**现象**：每日岗位推荐推送在钉钉里没有排版，9 个字段被 `｜` 连成一条。
原始 Agent 输出本身是合法 Markdown 表格，`NotifyRender.forIm` 也正常转成了列表，
公司名甚至带 `**加粗**`，所以问题不在"没转"。

**根因**：钉钉官方 markdown 的换行要求是「`\n` 前后各两个空格」，单 `\n` 会被折叠。
`appendTable` 生成的三行字段用的是单换行，到客户端就重新拼成了一行；
另外表格第一列携带 `[[1]]` 引用角标，IM 没有来源卡片，角标只增加噪音。

**做法**：
- `NotifyRender` 新增 `IM_LINE_BREAK = "  \n"`，表格转出的标题与字段行统一使用硬换行。
- `forIm` 入口移除 `[[n]]` 角标（只匹配 1~3 位数字，避免误伤普通双中括号）。
- 钉钉仍不支持 Markdown 表格，因此保留"表格 → 岗位卡片"的转换，不尝试伪造表格。
  将来若改用企业微信，可评估切换 `markdown_v2`（官方支持表格），但客户端需 4.1.38+。

**验证**：`NotifyImRenderTest` 新增线上真实输出用例（带 `[[1]]`、9 列）断言硬换行与角标移除；
`NotifyImRenderTest 8 / NotifyTemplateTest 20 / DingtalkBotNotifierTest 10`，共 38 项通过。

### [前端] Mermaid 图的边框看不见（2026-11-27）

- **状态**：✅ 已修复
- **现象**：正文里的 mermaid 图块只剩顶部深色工具条，图区四边没有边框；浅色主题下尤其明显，
  白底图区直接和白色气泡糊在一起；流程图节点框也几乎看不出描边。
- **根因**（两处，都是"颜色按深色背景挑的，却用在了白底上"）：
  1. `.mermaid-block` 的底色固定 `#ffffff`（mermaid 用浅色主题，必须浅底），但边框沿用
     `--dcdr-code-border` = `rgba(255,255,255,0.1)` —— 那是给深色代码块调的，落在白底上
     就是白线条，对比度 1:1。浅色主题的气泡底 (`--dcdr-surface`) 也是 `#ffffff`，整块图没有边界。
  2. mermaid 11 的 default 主题按填充色现算节点描边：`#ECECFF` 填充 → 约 `#cfcff5` 边框，
     在浅紫填充上几乎不可见（`theme-default.js` 的 `mkBorder(primaryColor, darkMode)`）。
- **修复**：新增 `--dcdr-mermaid-bg` / `--dcdr-mermaid-border` 两个主题令牌（浅色白底、深色同气泡），
  `.mermaid-block` 与全屏预览的图层都改用它们；`useMermaid` 在 `themeVariables` 里把
  `primary/secondary/tertiaryBorderColor` 钉回经典值（`#9370DB` / `#aaaa33`），不再依赖浅到看不见的
  自动描边。同时图块底色改为**跟随主题**：按 `<html data-theme>` 在 default / dark 两套主题间
  `initialize`，并用 `MutationObserver` 监听属性变化重画已渲染的图（SVG 颜色写在渲染期的内联样式里，
  不重画就永远停在旧主题）；全屏预览的图也打上 `data-mermaid-src`，一起参与重画。
- **防复发**：白底容器不要复用 `--dcdr-code-*` 色板（它们全部按深色代码块定义）；图块底色与图内
  配色必须同源 —— 只改容器底色会让深色连线在深底上消失。

---

### [前端] 产物面板首轮验收的四个可见缺陷（2026-11-30）

- **状态**：✅ 已修复（本轮提交）
- **现象**：四个都"看得见但不报错"，鼠标用户甚至感知不到：
  1. 点开 PDF 产物 → 预览区一片白，没有任何提示；
  2. 纯键盘操作：Tab 到卡片上的「撤销」按回车 → **打开了预览**，撤销没发生（下载、定位同理）；
  3. 同一空间开两个会话：A 里撤销过 `a.md`，切到 B 后 `a.md` 也显示「已撤销」，可 B 的改动还在；
     B 的 tab 条上还挂着 A 的 tab，点了没反应；
  4. 模型「写 3 个文件 → 看结果 → 再写 1 个」，产物区只出现后半轮的卡片，标题仍写「本轮产出」。
- **根因**：
  1. `/download` 刻意回 `application/octet-stream + nosniff`（防存储型 XSS，这个决定是对的），
     前端 fetch 后直接 `createObjectURL(blob)`。**blob 的 type 仍是 octet-stream**：`<img>` 靠内容
     嗅探碰巧能显示图片，`<iframe>` 不行 —— 浏览器把它当下载请求，内置 PDF 阅读器只认
     `application/pdf`，于是白屏。原注释写着"所以不能直接 `<img src>`"，结论对、修复只做了一半。
  2. 卡片是 `role="button"` + `@keydown.enter.prevent`，里面嵌着三个 `<button>`。keydown 从按钮
     冒泡到卡片，`.prevent` 取消了按钮的默认激活（Enter/Space 触发 click）→ 按钮全是假的。
  3. 产物 id 是 `workspaceId::相对路径`，**不含 sessionId**；而 `tabs` / `reverted` 是全局单例。
  4. 后端把隐藏的工具消息滤掉，`toolCalls` 只挂到其后**第一条可见消息**上，所以一次提问下的多次
     工具往返会落成多条 assistant；前端只取 `rows[last]` 的 opId，前半轮直接丢掉。
- **修复**：blob 按扩展名重贴 MIME（`utils/artifact.js` 的 `mimeOf`）；keydown 改
  `enter.self.prevent`；`tabs` 存 `{id, sessionId}`、`reverted` 按会话分桶；本轮改取**全部消息**
  的 opId 并集（`turnMessagesOf` + `opIdsOfMessages`）。
- **防复发**：
  - blob 预览的两件事必须一起做：**带 token 取字节** + **按扩展名贴 MIME**。只做前者，PDF 静默白屏。
  - 容器上挂 `keydown.prevent` 时，容器里有可聚焦子元素就必须加 `.self`；**修饰符顺序也是语义的一部分**，
    `.prevent.self` 与 `.self.prevent` 行为不同（前者照样吃掉子元素）。
  - 跨会话共享的 UI 状态，其 key 必须含会话维度 —— 否则"看起来是同一个文件"。产物 id 本身不含会话，
    所以状态不能只按 id 存。
  - "一轮"不等于"一条消息"：凡是按轮次聚合的东西，都要以"最后一条 user 之后的所有消息"为界。

---

### [前端] 切换模型时左上角闪一下浮层（2026-12-02）

- **状态**：✅ 已修复（本轮提交）
- **现象**：在输入区的模型下拉里点选一个模型，下拉收起的一瞬间，屏幕左上角会闪一下一块卡片状浮层。
- **根因**：下拉项上的「模型详情」卡片是 `el-popover` + `teleported` 到 body 的浮层。选中模型时下拉被
  `display:none`，卡片的参照元素跟着不可见 —— 参照矩形变成 `0×0`，`@floating-ui` 的 ResizeObserver
  触发重算，把 272px 宽的卡片定位到视口 `(0,0)`；而卡片本身还要等 `hide-after` 160ms 才关
  （`ModelDetailPopover.vue` 的 `:hide-after="160"`），这 160ms 就是"闪一下"。
- **修复**：`ModelPicker` 监听 `el-select` 的 `visible-change`，下关的同一帧把 `:disabled` 传给卡片；
  `el-tooltip` 对 `disabled` 的语义是"置 true 立即关闭"（`element-plus` 的 tooltip watch），
  浮层不再出现"参照元素已隐藏但卡片仍可见"的中间态。
- **防复发**：teleport 到 body 的浮层，不能指望 `mouseleave` + `hide-after` 自己收 —— 宿主容器一隐藏
  （下拉收起、tab 切走、面板折叠）就要主动关闭。自查口径：**浮层会不会在参照元素不可见时仍处于打开态**。
  这个问题只在"边悬停边点击"时复现，纯键盘选择看不到，所以容易漏。

