# V4.0 · BUG 与踩坑记录

> 施工期：2026-11-19 起，已随 **v4.0.0（2026-12-09）** 发布（状态见 `docs/02-版本规划/V4.0-规划.md`）。
> 条目逐字摘自根目录 `BUGS.md`，仅按版本/模块重新分组。

## 模型调用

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

## 批 3 验收与修正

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

## 对话编排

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
- **语义后续调整（2026-12-07）**：上面"只替换回答"的方案只删消息、不回滚该轮的文件改动，
  重跑后模型面对的是"上轮已改过的文件 + 已归档的记忆"，用户看到的"重新生成"实际不是回到同一状态重来。
  按产品口径「重新生成 = 撤回 + 生成」调整为：`ChatView.retry` 先弹专门确认（说明会回滚文件、
  改动进回收区可恢复），再复用 `onRewind(msg, opts)` 走 `rewind(scope=ALL)`，成功才用普通 `send`
  让提问重新落库；取消或撤回失败即中止，不会出现"没撤成又多生成一份"。`ChatRequest#regenerate`
  保留兼容其它调用方，但对话页不再使用。
- **踩坑（2026-12-07）**：第一次把"重新生成"接到撤回时直接复现"非法的消息 ID"。
  根因是 `SessionManager.getMessages` 给前端的 `MessageDTO.id` 是 `sessionId_seq` 运行时合成值
  （注释里也写明"DTO 的 id 是运行时合成值"），而 `SessionRewindService.rewind` 用
  `Long.parseLong(messageId)` 当数据库主键解析 —— 消息气泡上的「撤回」其实一直是坏的，
  直到重新生成也走这条路才暴露。
  修复：`rewind` 增加 `Integer seq` 参数，非 null 时优先用 `findBySessionIdAndSeq` 定位锚点；
  前端 `rewindSession` 透传 `seq`，`ChatView` 用 `msg.seq`（后端收尾已回填、稳定）。
  原 `messageId` 路径保留给文件版本列表（它拿到的是 `checkpoints` 返回的真实数据库 id）。
  教训：**消息列表的 id 不能当数据库主键用**，跨前后端传 id 前先确认它是不是运行时合成值。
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
- **防复发**：`docs/03-设计与实现/02-代码地图.md` 第 7 节那条改成当前口径；改动 `stream()` 的桥接方式时，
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

### [调用链] 正常完成的对话显示"取消"，详情里又找不到取消原因（2026-12-04）
- **状态**：✅ 已修复
- **现象**：`turn=65c891` 完整跑完两轮 LLM + 一次 `workspace_write`：日志里 `done` → `对话完成` →
  `Completed 200 OK`, 没有任何「用户停止 / SSE 断开 / 新请求顶替」。但 `llm_call_logs.end_signal=CANCEL`,
  前端状态显示取消；详情里 6 个步骤 `interrupted` 全为 false、`interruptReason` 全为 null, 看不出是谁停的。
- **根因**：两处问题叠加。① `ChatController` 把 `doFinally(sig -> trace.summary(sig.name()))` 放在
  `SseKeepAlive.wrap(...)` 里；`SseKeepAlive` 的 `publish + merge + takeUntilOther(shared.ignoreElements())`
  会让共享上游在正常完成时也收到 CANCEL（已用 Reactor 3.6.11 最小复现：业务流正常完成，上游
  `doFinally=CANCEL`）。② Reactor 的取值是 `CANCEL`，而 `LlmCallTrace.summary` 与前端 `endLabel`
  只认 `ON_CANCEL`；步骤的 `interruptReason` 又只在 `interrupted=true`（`doOnCancel`）时写，
  这次没有任何一步被取消，于是原因无处可写。
- **修复**：`ChatController` 把汇总 `doFinally` 移到 `sseKeepAlive.wrap(...)` 外、`onErrorResume` 内
  （错误路径仍记 `ON_ERROR`）；`LlmCallTrace.summary` 把 `CANCEL` 归一成 `ON_CANCEL`，
  `LlmCallLogWriter` 在没有任何中断步骤时补一条 `kind=cancel` 收尾步骤带上原因；
  前端 `llmLogSteps.js` / `step-badge.css` /
  `LlmLogDetail.vue` 认识这个新步骤，在时间轴上显示「已中断」+ 原因。
- **防复发**：新增 SSE 包装类时不要在 `wrap` 里面挂依赖终止信号的回调；`doFinally` 的 `sig.name()`
  不等于既有 `endSignal` 取值，归一后才能落库/展示。取消原因是请求级信息，步骤都没中断时也要有兜底展示位。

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

## 代码执行与容器沙箱

### V4.0 批 5 第 4 项收口：Windows 上容器后端跑通（2026-11-25 实测） · 三个只有真机才暴露的坑

1. **白名单口径**：服务端跑在 Linux 容器里，会把客户端传的 `E:/x` 规范成小写 `e:/x`（无前导斜杠），
   所以 `allowed_host_paths` 必须写 `["e:"]`；写 `"E:/"` 或 `"/e:"` 都对不上。
   生产要收窄到具体工作区目录，别整盘放行。
2. **execd 不认 shell**：`command` 是按空格切分的，`sh -c "pwd; ls"` 只跑了 `pwd`。
   → 改为"写脚本到 `/tmp` + `sh 脚本`"（与 `OpenSandboxService` 同一做法），管道与 `&&` 才生效。
3. **`WriteEntry.mode` 是 int 且服务端按八进制解析**：`.mode(0755)` 会传 `"493"` 被 500 拒绝。
   → 不设 mode，用 `sh 脚本` 显式解释，不需要可执行位。

## 前端与推送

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

### [工作区] 撤回较早轮次时"对话删了、文件没退"（2026-12-07）

- **状态**：✅ 已修复（本轮提交）
- **现象**：三轮对话都改过同一个文件，在第 3 轮之后点第 1 轮消息上的「撤回」：提示
  `回滚 0 个文件，删除 N 条消息，跳过 1 个（撤回前被外部修改）` —— 对话被截断，文件仍是最后一轮的
  样子，而且"再撤一次"的入口随消息一起没了。只有"从最后一轮开始一轮一轮往前撤"才生效。
  同一轮内对同一文件先 write 再 edit，撤这一轮也会被跳过。
- **根因**：`SessionRewindService.applyEarliest` 给每个 path 只保留 `seq` 最小的一条（回滚目标，正确），
  但冲突检测也拿**这一条**的 `afterSha` 去和磁盘比对（`applyEntry` 原实现的 `e.afterSha()`）。
  而待回滚集合是"该轮及其之后所有轮"，磁盘现状必然是**最后一条**记录的 `afterSha` —— 两者只在
  "窗口里只有一条记录"时相等，否则一律判成"用户手改过"跳过。消息删除不跟着跳过，于是删完连重试
  入口都没了。同一轮多次写同一文件，"最早"与"最后"同样不是一条，症状一致。
  另有一处同源残留：只有最早那条 op 被标 `reverted`，后几轮作用于同一 path 的 op 留在"进行中"，
  改动面板继续显示这个文件，下一次撤回又会因 afterSha 对不上而误报冲突。
- **修复**：`applyEntry` 增加 `expectedAfterSha` 参数，把"退回到哪份内容"（最早那条的
  `beforeSha`/`existed`）与"撤回前磁盘该是什么样"（范围内最后那条的 `afterSha`）分开；L1 单操作撤销
  仍传该条记录自己的 afterSha（语义是"只退这一次"）。`applyEarliest` 的 op 结算改为按"范围内作用于
  已回滚 path 的全部 op"统计，`rewindFiles` 同时排除 `failed` 记录（失败的操作没落盘，它的 afterSha
  一旦被当成"最后一条"会让整条 path 误判冲突）。
- **防复发**：凡是"按时间窗取日志再回滚"的地方，**目标状态取窗口最早、校验状态取窗口最后**；
  用一条记录同时回答这两个问题，只在窗口里只有一条记录时才是对的（"一个个撤能用"就是这种假象）。
  回归用例：`SessionRewindServiceTest#rewindEarlierTurnComparesLatestAfterSha`、
  `#rewindTurnWithRepeatedWritesToSamePath` —— 两条在旧实现下都失败（`reverted` 为空）。

### [工作区] 撤回提示的"删除 N 条消息"和气泡数对不上（2026-12-07）

- **状态**：✅ 已修复（本轮提交）
- **现象**：撤回一轮对话，提示"删除 6 条消息"，界面上只消失 2 个气泡；对话越长差距越大，
  看起来像删掉了别的内容（用户怀疑是"之前撤回过"导致的）。
- **根因**：`messagesDeleted` 取的是 `countBySessionIdAndSeqGreaterThanEqual`，数的是 messages
  **表行数**。每轮 agentic 工具往返都会落库 `assistant(tool_calls)` 一行 + 每个 tool 结果一行
  （`AgentOrchestrator` 的工具往返落库），而消息列表接口把这两类都滤掉了
  （`SessionManager#isHiddenToolMessage`）。一行对话在库里是 2~8 行，所以"行数"恒大于"气泡数"。
- **修复**：把可见性判定抽成 `MessageVisibility`（system / tool / 只带 tool_calls 的 assistant
  不可见），消息列表与撤回统计共用同一真值源；撤回报告改为统计 `seq >= 锚点` 的**可见**条数。
  删除动作与 `todoService.clear` 的判定仍按**实际行数**——判空看落库，报数看可见。
- **防复发**：凡是报给用户的条数，必须与列表的过滤口径同源；两处各写一份必然漂移。
  回归用例：`SessionRewindServiceTest#rewindBySeqIgnoresCompositeId`（4 行 → 报 2 条）、
  `#rewindAllWithAllDeletesEveryMessage`。

### [前端] 产物抽屉切到「改动」是空白（2026-12-07）

- **状态**：✅ 已修复（本轮提交）
- **现象**：点开一个"改动"类产物，预览区默认停在「改动」，正文一片空白，底栏写着 `+0 −0 与改动前对比`；
  切「全文」正常，右侧改动面板里同一个文件也能正常显示 diff。
- **根因**：`GET /api/sessions/{id}/changes` 返回的 `FileChange`（`WorkspaceChangeService`）把 diff 行放在
  `diff` 字段、增删数与截断标记在**顶层**。`ArtifactPreview.vue` 却按 `diff.lines` 读 —— 它把整个
  `files[0]` 当成了"外面还包一层 `{lines, added, removed}`"的对象，于是 `lines` 恒为 `undefined`，
  `ArtifactDiff` 收到空数组。`WorkspaceChangePanel` 用的是 `f.diff`，所以只有产物抽屉是坏的。
  同一个 JSON 两个消费者，字段层级各猜各的，接口没问题、页面全空。
- **修复**：`ArtifactPreview` 直接按 `FileChange` 的形状读（`change.diff` / `change.added` /
  `change.removed` / `change.diffTruncated` / `change.note`）；diff 为空时不再渲染空表格，改为显示原因
  （二进制 / 快照已被清理 / 后端 `note`）；没有可渲染行时底栏也不出 `+0 −0`。
- **防复发**：字段名以契约为准（后端 record 就是契约），前端不要"猜层级"；空数组一律走"说明原因"分支，
  不渲染空容器 —— 空白容器和"加载失败"在用户眼里没有区别。
  验证：`npm run lint` / `npm run test` / `npm run build`（须在 `frontend/` 目录内执行）。

### [对话] 上游报错但流正常结束时，已生成的后半段看起来"丢了"（2026-12-08）

- **状态**：✅ 已修复（标记层）/ ⬜ 待做（error 信号路径的 partial 落库）
- **现象**：模型吐了一半正文后上游报错（余额不足 / 鉴权失败 / 上游 5xx）。前端当时能看到正文 +
  `[错误]`，但刷新后只剩一条看起来完整的回答；多轮工具往返后尤其明显，用户以为后半段被丢了。
- **根因**：这类错误被 provider 转成 `error` chunk 后**正常 complete**，所以 `finalizeAssistant`
  照常把已生成正文落库了；但 `modelErrorMessage` 的处理只覆盖"整轮内容为空"的分支（写错误文案 +
  `setError(true)`），**已有正文时不打任何标记**。而 `MessageDTO.error` 虽然下发前端，`MessageBubble`
  又只认 `msg.interrupted`，所以 `error=true` 从头到尾没有任何消费者 —— 落了库也看不出是残稿。
  另一类真正的 `error` 信号走 `AgentOrchestrator:1091` 的错误回调，只落一句"模型调用失败: ..."，
  已累积正文确实没进库；那是另一条路径，本次未动。
- **修复**：收尾处新增 `isTruncatedByModelError(...)` 判定 —— 有正文 + 有模型侧错误 + 非提问挂起轮，
  就给落库消息 `setError(true)`，**不改写正文**（流式期间用户看到的就是这段，刷新前后必须一致）；
  `MessageBubble` 在「已中断」旁补 `v-else-if="msg.error"` 的「生成失败，内容可能不完整」提示。
- **防复发**：错误标记必须有消费者；只写 `error=true` 不渲染等于没做。另一条路径（error 信号）
  不能简单照搬：收尾时 `tool_calls` / usage / finishReason / seq 竞争都有既有约束
  （见 `AgentOrchestrator:990`、`:1099`、`:3139`），要先定"残稿进下一轮上下文时怎么标注"再动。
  回归用例：`AgentOrchestratorTruncationTest`（4 项：有正文+报错标记 / 空回答交给兜底 /
  正常回答不标 / 提问轮不标）。

### [前端] ask_user 单选选项点第二下取消不了（2026-12-08）

- **状态**：✅ 已修复（本轮提交）
- **现象**：Agent 提问卡片里单选类型的选项，选中后再次点击没有任何反应；选错了只能改选别的，
  或点「跳过」——而「跳过」会被当成"用户不想回答"发给模型，语义完全不同。
- **根因**：`AskUserCard.onOption` 的多选分支是真 toggle，单选分支却是 `selected[q.id] = [opt.value]`
  无条件赋值，从未判断"这一项已经选过"。
- **修复**：单选也走 toggle —— `current.includes(opt.value) ? [] : [opt.value]`，取消后 `allAnswered`
  变 false、「完成」按钮随之置灰。
- **防复发**：同一组里"多选能取消、单选不能"这种不对称，通常是某条分支漏了判断，不是设计差异。

