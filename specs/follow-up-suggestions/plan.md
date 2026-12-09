# Plan: follow-up-suggestions

> 对应 `spec.md` V1（已批准）。单能力，一次一个端点、一次小模型调用。
> 契约（端点路径、返回体、配置键）在人工批准后冻结。

---

## 1. 关键决定

| # | 决定 | 备选 | 为什么 |
|---|---|---|---|
| D1 | 端点 `POST /api/chat/follow-ups`，放 `ChatController` | 新建 Controller | `/api/chat/**` 已要求 `chat:chat`（`SecurityConfig.java:98`），自动继承鉴权，不动白名单 |
| D2 | 不进 SSE 流，前端在 `onDone` 之后异步请求 | 在 tail 里插 `suggestions` 块 | 小模型调用 5~8s 会延后 `done` 体感；`onDone` 已清流状态，再收帧要改状态机；且免动 `ChatChunk` 契约 |
| D3 | 上下文由后端按 `sessionId` 查库 | 前端回传问答正文 | 不信任客户端正文；assistant 保证在 `done` 之前落库（`AgentOrchestrator.java:3268-3371`），所以前端收到 `done` 立刻请求一定查得到 |
| D4 | 新增 `findFirstBySessionIdAndRoleOrderBySeqDesc`，按 **role 过滤 + seq 排序** | 按 `seq` 取相邻两条 / 按 `createdAt` | user 与 assistant 之间可能夹 `role=tool`（`AgentOrchestrator.java:3699-3702`），重新生成不写新 user（`:3685`）；`createdAt` 同毫秒会撞（`MessageRepository.java:36-38` 已注明） |
| D5 | 一次 `provider.invoke`，`stream=false` + `json_object` + 低温度 | 流式解析 / 多轮调用 | 只要 3 条短句，非流式最省事；写法照 `MemoryAutoExtractor.java:164-177` |
| D6 | 超时由响应式层 `.timeout(6s)` 兜底，**不新建线程池** | 照 `QueryRewriteService.java:77` 自建 executor | constitution 第 9 条禁止第二个线程池；Controller 本就把阻塞调用放 `boundedElastic`（`ChatController.java:224-225`） |
| D7 | `CostSource` 新增取值 `follow_up`（9 字符） | `follow_up_suggestion`（20 字符） | 列是 `VARCHAR(16)`（`docs/sql/v3.0_schema.sql:116`），长名字会被静默截断；9 字符不需要动 schema。前端报表按 `bySource` 直出（`MonitorView.vue:286`），无需改动 |
| D8 | 提示词用新配置键 `agent.chat.followup.prompt-location`，注入 `PromptTemplateLoader` | 塞进 `agent.system-prompt.runtime.*` | 后者会注入每轮主对话的 system 消息（`RuntimePromptProvider`），污染主链路前缀缓存；`PromptTemplateLoader.load()` 失败返回 null 正合"静默兜底"（`PromptTemplateLoader.java:43-56`） |
| D9 | 新建 `config/FollowUpProperties`（`agent.chat.followup`），照 `RagProperties.QueryRewriteConfig` 形态 | 散用 `@Value` | 需要 `enabled/count/maxChars/timeoutSeconds/model` 一组值；`@ConfigurationPropertiesScan` 已覆盖（`JavaAgentApplication.java:18`），无需注册 |
| D10 | 前端复用 `ChatInputBox` 已暴露的 `setText` 回填草稿 | 给 `ChatInputBox` 加 props | `setText` 已存在且被 `quickSend` 用着（`ChatInputBox.vue:275`、`ChatView.vue:1257`），零改动即可填入 |
| D11 | 前端回调经 `useChatStream` 的 `ctx` 参数传入（`onRoundDone`），composable 自己不调新接口 | 在 useChatStream 里直接 import 新 api | 保持 composable 只依赖注入的 `ctx`；未传回调时跳过，不破坏既有调用 |
| D12 | 输出契约 `{"suggestions":[...]}`；解析容忍**顶层数组**与 markdown 代码块包裹 | 直接要顶层数组 | `json_object` 模式要求顶层是对象；但部分模型仍会返裸数组或裹 ```json，两个都要认，否则白花一次调用 |
| D13 | 加内容过滤器：空/占位词（`done`/`none`/`暂无`）、评价性语句（`很好`/`thanks`/`looks good`）、助手口吻开头（`我可以`/`让我`/`Here's`/`Let me`）、多句、含换行或 markdown 符号 → 丢弃，**不重试** | 只做长度截断 | 行业里决定观感的是"宁缺毋滥"：长度截断挡不住"需要我继续深入吗"这类空话，这类句子反而比没有更伤信任 |
| D14 | prompt 写死三条硬约束：不要评价性语句 / 不要以助手口吻开头 / **不确定时返回空数组** | 只要求"3 条相关追问" | Claude Code 的实测口径是"不确定就闭嘴"，比强行凑满 3 条更稳；空数组由前端静默处理，已有降级链 |

---

## 2. 数据流

```
前端 onDone（useChatStream.js:593-659）
  └─ 非中断 && 仍在归属会话 → ctx.onRoundDone({ sessionId })
       └─ useFollowUpSuggestions.request(sessionId)   // 可 AbortController 取消
            └─ POST /api/chat/follow-ups  {"sessionId": "..."}
                 └─ ChatController.followUps()
                      ├─ 归属校验（OwnershipGuard，SESSION 已有 provider）→ 越权 404
                      └─ onBlocking:
                           FollowUpSuggestionService.suggest(userId, sessionId)
                             ├─ enabled=false → []（不碰 provider）
                             ├─ messageRepo: 最后一条 user + 最后一条 assistant
                             │    └─ 任一缺失或 assistant 内容为空 → []
                             ├─ prompt = loader.load(agent.chat.followup.prompt-location) ?: 内置兜底
                             ├─ provider.invoke(ChatRequest{stream=false, temperature=0.3,
                             │        responseFormat=json_object}, [system, user])
                             ├─ costTracker.record(..., CostSource.follow_up, ...)   // usage 为空也照常跳过
                             ├─ 解析（容忍顶层数组 / markdown 包裹）
                             ├─ 过滤器（空 / 占位 / 评价性 / 助手口吻 / 多句 / 格式符）→ 丢弃不重试
                             └─ 去重 → 截断(maxChars) → 丢过短 → limit(count)
                      → Result.success(List<String>)
  └─ 成功 → chips 渲染；[] 或失败 → 不渲染
  └─ 点击 → inputBox.setText(text) + 清 chips（不发送）
```

**降级链**：开关关 → `[]`；会话不是对话（无 assistant）→ `[]`；provider 异常 / 超时 / 非 JSON / 结构不符 → `[]`。四者都不抛、不打 ERROR。

**竞态**：请求带自增序号，响应回来时序号已旧或 `sessionId` 已切走则丢弃；新 `send`、切会话、中断都清空 chips 与在途请求。

---

## 3. 文件清单

**后端新建（3）**
| 文件 | 职责 | 行数上限 |
|---|---|---|
| `agent/suggestion/FollowUpSuggestionService.java` | 取上下文 / 组请求 / 解析 / 过滤 / 截断 / 兜底（过滤器为私有纯方法，便于单测） | ≤ 200 |
| `config/FollowUpProperties.java` | `agent.chat.followup` 一组配置 | ≤ 60 |
| `src/main/resources/prompts/followup.md` | 生成 3 条追问的提示词（外置） | — |

**后端修改（4）**
| 文件 | 改动 |
|---|---|
| `controller/ChatController.java` | +1 个 POST 端点（风格照 `:207-233` 的非流式接口） |
| `repository/MessageRepository.java` | +1 个派生查询 `findFirstBySessionIdAndRoleOrderBySeqDesc` |
| `agent/governance/CostSource.java` | +1 个取值 `follow_up` |
| `src/main/resources/application.yml` | +`agent.chat.followup` 段，含"为什么/代价/回退语义"注释 |

**前端新建（2）**
| 文件 | 职责 | 行数上限 |
|---|---|---|
| `frontend/src/components/FollowUpChips.vue` | 3 个 chip，纯渲染 + `pick` 事件 | ≤ 150 |
| `frontend/src/composables/useFollowUpSuggestions.js` | 请求、竞态、清空时机 | ≤ 150 |

**前端修改（3）**
| 文件 | 改动 |
|---|---|
| `frontend/src/api/chat.js` | +`getFollowUps(sessionId)`，用 `http.js` 既有封装 |
| `frontend/src/composables/useChatStream.js` | `onDone` 末尾调用可选回调 `ctx.onRoundDone`（+≤10 行，不动既有分发） |
| `frontend/src/views/ChatView.vue` | 挂 `<FollowUpChips>`（`ChatInputBox` 之上）、接 `pick`、传回调（+≤20 行；该文件已 1910 行，只降不升） |

**测试新建（2）**
| 文件 | 覆盖 |
|---|---|
| `test/.../agent/suggestion/FollowUpSuggestionServiceTest.java` | 解析/截断/去重/四种兜底/开关 |
| `src/test/java/.../controller/ChatControllerFollowUpTest.java` | 400 缺参、404 越权、开关关返回空数组 |

---

## 4. 契约形状（批准后冻结）

```java
// POST /api/chat/follow-ups
record FollowUpRequest(String sessionId) {}
// → Result<List<String>>，恒 200（除 400 缺参 / 404 越权）
```

```yaml
agent:
  chat:
    followup:
      enabled: false          # 代码默认；仓库 yml 覆盖为 true（见 D-spec adjust 2）
      count: 3
      max-chars: 16
      timeout-seconds: 6
      model: ""               # 空 = ModelRegistry.getDefaultChatProvider()
      prompt-location: classpath:prompts/followup.md
```

```javascript
// composable 对外
{ items, loading, request(sessionId), clear() }
```

---

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 模型返回不是合法 JSON / 包了一层 markdown 代码块 | 按 D12 先取 `suggestions` 字段；取不到再尝试顶层数组；仍失败则 `[]`；不抛、不打 ERROR（spec SC3） |
| 建议"泛"或者只有 1~2 条 | 按 D13 过滤器丢掉空话，允许少于 3 条；不补齐、不重试。用户看到 2 条真实建议，好过 3 条里有 1 条废话 |
| 超时后阻塞调用仍在跑，`boundedElastic` 线程被占 | 单次小请求 + 6s 上限，量级可接受；若压测发现堆积，再讨论把超时下沉到 provider 层 |
| 归属校验漏掉（`ChatController` 现有端点**不做** session 归属） | 新端点必须显式校验，测试断言越权 404（SC4）；这是本模块唯一安全边界 |
| `sessionId` 属于"会话存在但一轮都没答完" | 查不到 assistant 直接 `[]`，不报错 |
| 建议文案与回答语言不一致 | prompt 明确"使用与回答相同的语言"，不做代码侧语言探测 |
| `CostSource` 列长 | 取值压到 9 字符；顺带发现既有 `memory_compaction`（17 字符）已超 `VARCHAR(16)`，靠 `ddl-auto` 撑住，属既有隐患，本次不改 schema |
| 前端 chips 与消息列表滚动打架 | chips 固定在输入框上方（不是消息流末尾），不参与 `rows` 计算，不影响自动滚底 |

---

## 6. 实施顺序与验证检查点

1. **T1 后端服务层**：`FollowUpProperties` + `CostSource.follow_up` + `MessageRepository` 派生查询 + `FollowUpSuggestionService` + `followup.md` + `FollowUpSuggestionServiceTest`
   - Checkpoint：`mvn -o test -Dtest=FollowUpSuggestionServiceTest` 通过；SC2（关闭不调 provider）、SC3（四种兜底）、SC5（截断/去重）有断言
2. **T2 后端端点**：`ChatController` + `application.yml` + `ChatControllerFollowUpTest`
   - Checkpoint：SC1（契约）、SC4（越权 404、缺参 400）通过；`mvn -q -o compile -DskipTests` 干净
3. **T3 前端**：`api/chat.js` + `useFollowUpSuggestions.js` + `useChatStream` 回调 + `FollowUpChips.vue` + `ChatView` 挂载 + 单测
   - Checkpoint：`npm run lint && npm run test && npm run build`；SC6/SC7 手工验证（真实一轮对话 → chips 出现 → 点击只填充 → 再发一轮清空 → 中断那轮不请求）
4. **T4 文档**：`docs/03-设计与实现/02-代码地图.md` 对应段落 + `docs/02-版本规划/V4.0-规划.md` 施工状态（按 AGENTS.md §5.9，不新建 docs 文件）

每步人工过一次再进下一步。

---

## 7. 对已批准 spec 的两处调整（需你确认）

1. **SC2 的"前端不发请求"这一半做不到**：前端要跳过请求就得知道开关状态，得额外加一个配置查询接口。建议改为——**关闭时后端短路（不调 provider、返回 `[]`），前端照发一次本地请求但拿到空数组不渲染**。一次本机 HTTP GET 的成本可忽略，比多开一个配置接口划算。若你要求前端硬跳过，T3 需加一个开关下发（+1 端点）。
2. **OQ3 按"仓库 yml 覆盖 `true`"落地**：沿用本仓既有"代码默认 `false`、yml 覆盖 `true`"的先例（`application.yml:774-782`），这样你开箱就能看见。要改成保持关闭的话，把 yml 里那一行去掉即可，其余不动。

其余 OQ 已按 spec 的倾向落定：OQ1 独立接口（D2）、OQ2 后端查库（D3）、OQ4 新增 `CostSource.follow_up`（D7）。

---

**请批准计划或指出要改的 D / 两处调整；批准后进入 Phase 3 `tasks.md`，本轮不动代码。**
