# Spec: follow-up-suggestions — V1

Status: implemented（2026-12-08；验收证据见 `tasks.md` 与 plan 各 checkpoint）
Module id: `follow-up-suggestions`（单能力，无 capability map）
依赖：无（复用 `ModelRegistry` / `CostTracker` / `OwnershipGuard` / `Result`）

---

## ASSUMPTIONS I'M MAKING

1. **走独立异步接口，不进 SSE 流**。理由：若把建议块插在 `done` 之前，一次小模型调用（5~8s）会延后"回答结束"的体感；且 `useChatStream` 的 `onDone` 已清流状态，再收帧要改状态机。契约零变更 = `ChatChunk` / `ChatResponse` 都不动。
2. **建议只填进输入框，不直接发送**。误触不会产生一次真实调用（省钱，也不给用户"被代表"的感觉）。
3. **数量 3 条，单条中文 ≤ 16 字**（英文按 ≤ 40 字符折算）。超出截断；截断后不足 8 字的丢弃。
4. **不落库、不建表**。每轮重算，刷新即消失；历史轮次不补发建议。
5. **生成输入只取本轮一轮问答**：user 问题全文 + assistant 回答前 800 字（超长截断）。不塞历史，避免 token 随轮次增长。
6. **失败一律静默降级为空列表**：超时（6s）、provider 异常、返回非 JSON、JSON 结构不符、条数为 0 —— 全部返回 `[]`，前端不渲染，不弹错误、不写日志 ERROR 级。
7. **中断轮次不生成**：`interrupted` 路径（`AgentOrchestrator.java:1174-1175`）与审批/续跑链路不触发前端请求。
8. **开关 `agent.chat.follow-up.enabled`**，代码默认 `false`，`application.yml` 注释写明"关掉 = 不请求、不渲染、行为回到上一版"（是否在仓库 yml 覆盖 `true` 见 Open Question 3）。
9. **sessionId 由前端传，后端按 session 取本轮内容**；不信任前端回传的回答正文（可被伪造，且省一次大请求体）。若查库成本不可接受才退化为前端传文本（见 Open Question 2）。
10. 归属校验沿用 `OwnershipGuard`，越权与不存在统一 **404**；不返回"这个会话不属于你"这类可枚举信息。

以上任何一条不对请直接改——它们决定接口形状和前端落点。

---

## 1. Objective

用户在一轮回答结束后，往往不知道还能接着问什么，只能自己组织下一句。本能力在这时给出 **3 条与当前回答相关的追问**，点一下填进输入框，改一改就能发。

用户故事：
- US1 回答流式结束后 1~2 秒内，输入框上方出现 3 条短追问；慢的话不影响我先看答案、继续打字。
- US2 我点其中一条，内容填进输入框（不自动发送），可以改。
- US3 我不想看这批建议：继续打字或再发一轮，它们自动收起，不残留。
- US4 关闭开关后，这个能力完全消失（不请求、不占位），其余对话行为与上一版一致。

## 2. Commands

```powershell
$env:JAVA_HOME = 'D:\app\jdk17'
$env:PATH = "D:\app\jdk17\bin;$env:PATH"
$mvn = 'D:\Maven\apache-maven-3.9.0\bin\mvn'
& $mvn -q -o test -Dtest=FollowUpSuggestionServiceTest,ChatControllerTest
cd e:\program\back-end\dcdr-agent\frontend; npm run lint; npm run test; npm run build
```

## 3. Project Structure

- 新增 `src/main/java/com/dcdr/agent/agent/suggestion/FollowUpSuggestionService.java`（≤ 200 行：取上下文 / 组请求 / 解析 / 截断 / 兜底）
- 新增 `src/main/resources/prompts/followup.md`（提示词外置，按 AGENTS.md 第 5.6 条）
- 修改 `src/main/java/com/dcdr/agent/controller/ChatController.java`（+1 个 `POST /api/chat/follow-ups`）
- 修改 `src/main/java/com/dcdr/agent/config/…`（挂新开关配置项，字段随既有配置类风格）
- 修改 `src/main/resources/application.yml`（新增开关 + "为什么/代价/回退语义"注释）
- 新增 `src/test/java/com/dcdr/agent/agent/suggestion/FollowUpSuggestionServiceTest.java`
- 新增 `frontend/src/components/FollowUpChips.vue`（≤ 150 行：纯渲染 + 抛 `pick` 事件）
- 新增 `frontend/src/composables/useFollowUpSuggestions.js`（≤ 150 行：请求、竞态处理、清空时机）
- 修改 `frontend/src/api/chat.js`（+ `getFollowUps()`）
- 修改 `frontend/src/composables/useChatStream.js`（`onDone` 尾部触发一次；不改现有分发逻辑）
- 修改 `frontend/src/views/ChatView.vue`（只加挂载与事件转接，**不新增业务逻辑**；该文件已 1910 行，本次改动只降不升）

## 4. Code Style

后端：`Mono<Result<List<String>>>`，模型调用与查库走 `Schedulers.boundedElastic()`；
`ChatRequest` 用 `stream=false` + 低温度 + `responseFormat=json_object`，写法对齐
`MemoryAutoExtractor.java:164-177` 与 `QueryRewriteService.java:128-139`（超时 + 失败回退）；
记账走 `CostTracker.record(...)`，不在本服务里自己算钱。
前端 Vue 3 `<script setup>`，接口封装只在 `api/`，组件不写 axios，`v-for` 带 key，卸载时取消在途请求。

## 5. Testing Strategy

- `FollowUpSuggestionServiceTest`：正常返回 3 条 / 条数与长度截断 / 非 JSON 兜底 / 空数组兜底 / provider 抛异常兜底 / 开关关闭时不调用 provider。
- `ChatControllerTest`：body 缺 sessionId → 400；越权 sessionId → 404；开关关闭 → `Result` 空数组且 200。
- 前端：`useFollowUpSuggestions` 的纯函数（截断、去重、清空时机）进 `frontend/src/utils/*.test.js`（`node --test`，零依赖）。
- 不做浏览器 E2E（本机无 PG，沿用项目口径）；手工验证：一轮真实对话后 chips 出现、点击填入、再发一轮后清空。

## 6. Boundaries

- **Always do**：归属校验先于取内容；失败静默为 `[]`；开关关闭时连模型调用都不发生；前端在途请求要能取消。
- **Ask first**：改 `CostSource` 枚举取值（会影响统计口径与既有落库数据）；把建议写进 SSE 流；建议落库。
- **Never do**：不把建议塞进 `done` 之前拖慢收尾；不改 `ChatChunk` / `ChatResponse` 契约；不信任前端回传的回答正文做归属判断；不用第二次全量 LLM 调用（只允许一次小请求）；不在前端拼长提示词。

## 7. Success Criteria

- SC1 `POST /api/chat/follow-ups`（body `{sessionId}`）返回 `Result<List<String>>`；成功时 3 条，失败/关闭时为 `[]`，HTTP 恒 200。
- SC2 开关 `agent.chat.follow-up.enabled=false` 时：接口返回 `[]`，且 provider 未被调用（测试断言调用次数为 0），前端不发请求。
- SC3 超时（>6s）、provider 异常、返回非 JSON、JSON 结构不符 —— 四种情况都返回 `[]`，无 500，无 ERROR 日志。
- SC4 越权或不存在 sessionId → 404，与"不存在"不可区分。
- SC5 单条超过长度上限被截断，截断后过短的丢弃；返回条数 ≤ 3，且无重复项。
- SC6 前端：一轮回答结束后出现 chips（≤ 3 条）；点击只填入输入框、不发送；再次发送或切换会话即清空。
- SC7 中断（`interrupted`）的一轮不触发建议请求。
- SC8 对 `ChatChunk` / `ChatResponse` / 数据库无任何变更：本能力交付后 `mvn test` 与既有 SSE 回归行为不变。

## 8. Out of Scope (Deferred)

- 建议持久化与历史轮次回溯（需要新表）。
- 多轮个性化（按用户偏好/历史高频问题排序）。
- 首屏"猜你想问"（空会话引导卡片已存在，不做替换）。
- 多语言与自动语言跟随（V1 跟随回答语言，不做显式切换）。
- 建议点击埋点与采纳率统计。

## 9. Open Questions

1. **接口形态**：独立异步接口（推荐，见假设 1），还是插进 SSE 流？后者会延后 `done` 5~8s。
2. **上下文来源**：后端按 sessionId 查本轮 user/assistant（推荐，防伪造），还是前端回传两段文本（省一次查库）？若走后者，需限长并校验归属。
3. **仓库 yml 默认值**：代码默认 `false` 无争议；`application.yml` 是否覆盖成 `true`（你要开箱即见），还是保持关、由使用者自己开？
4. **`CostSource`**：新增一个 `FOLLOW_UP_SUGGESTION` 取值，还是复用现有"辅助调用"取值？前者语义清楚但要 grep 统计口径与前端筛选清单。

---

**请批准或指出要改的 Assumption / SC；批准后再进入 Phase 2 Plan（`specs/follow-up-suggestions/plan.md`），本轮不动代码。**
