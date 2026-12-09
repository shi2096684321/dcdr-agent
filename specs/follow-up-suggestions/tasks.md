# Tasks: follow-up-suggestions

> 对应 `spec.md` V1 + `plan.md`（含 D12–D14）。按依赖顺序排列，每任务一次聚焦 session 完成。
> 任务粒度：≤5 文件、带验收条件、带验证命令。

---

- [x] **T1 — 配置项 + 提示词 + 记账枚举（SC2 的基础）**
  - Acceptance: 新建 `config/FollowUpProperties`（`prefix = agent.chat.followup`，字段 `enabled=false` / `count=3` / `maxChars=16` / `timeoutSeconds=6` / `model=""` / `promptLocation`），靠既有 `@ConfigurationPropertiesScan` 生效、不加额外注册；`CostSource` 新增取值 `follow_up`（**落库字符串 9 字符，不得超 16**），`CostSourceTest` 补一条；`application.yml` 新增 `agent.chat.followup` 段，每个键写明"为什么是这个值 / 代价 / 关掉回到哪一版"，其中 `enabled` 按 plan 第 7 节覆盖为 `true`；新建 `prompts/followup.md`，包含 D14 的三条硬约束（不要评价性语句 / 不要助手口吻开头 / 不确定返回空数组）+ 条数与长度要求 + 与回答同语言。
  - Verify: `mvn -q -o compile -DskipTests`；`mvn -q -o test -Dtest=CostSourceTest`
  - Files: `config/FollowUpProperties.java`（新）、`prompts/followup.md`（新）、`agent/governance/CostSource.java`（改，+1 常量）、`application.yml`（改，+1 段）

- [x] **T2 — 生成服务 + 过滤器 + 单测（SC2/SC3/SC5）**
  - Acceptance: `FollowUpSuggestionService.suggest(userId, sessionId)` 返回 `List<String>`；`enabled=false` 直接返回空列表且**不触碰 provider**；按 `findFirstBySessionIdAndRoleOrderBySeqDesc` 取最后一条 `user` 与最后一条 `assistant`（任一缺失或内容空白即返回空）；用 `PromptTemplateLoader` 载提示词、`null` 走内置兜底；一次 `provider.invoke`（`stream=false`、低温、`json_object`）；解析按 D12 两级容忍（先 `suggestions` 字段，再顶层数组，含 markdown 包裹剥离）；过滤按 D13 六类丢弃且不重试；去重 → 截断 `maxChars` → 截断后 `<8` 字丢弃 → `limit(count)`；超时/异常/非 JSON/结构不符四种情况返回空列表、不打 ERROR；成功时 `costTracker.record(..., CostSource.follow_up, ...)`；类 ≤ 200 行，过滤器为私有纯方法。
  - Verify: `mvn -o test -Dtest=FollowUpSuggestionServiceTest`（覆盖：正常 3 条、开关关闭不调 provider、四种兜底、六类过滤、截断/去重/过短丢弃、记账被调用一次）
  - Files: `agent/suggestion/FollowUpSuggestionService.java`（新）、`test/.../agent/suggestion/FollowUpSuggestionServiceTest.java`（新）

- [x] **T3 — 后端端点 + 归属校验（SC1/SC4）**
  - Acceptance: `POST /api/chat/follow-ups`，body `{sessionId}`（record 内嵌于 Controller，不新增 dto 文件）；缺参/空串 → 400；越权或会话不存在 → 404 且不可区分；正常 → `Result.success(List<String>)`，恒 200；阻塞逻辑走 `Mono.fromCallable(...).subscribeOn(boundedElastic())`（照 `ChatController.java:224-225`），响应式层 `.timeout(timeoutSeconds)` 兜底且**不新建线程池**；不修改 `SecurityConfig`（`/api/chat/**` 已要求 `chat:chat`）。
  - Verify: `mvn -o test -Dtest=ChatControllerFollowUpTest`（覆盖：400、404、200 空数组、开关关闭仍 200）
  - Files: `controller/ChatController.java`（改，+1 端点 +1 record）、`test/.../controller/ChatControllerFollowUpTest.java`（新）

- [x] **T4 — 前端请求层与收尾钩子（SC7）**
  - Acceptance: `api/chat.js` 加 `getFollowUps(sessionId)`，用 `http.js` 既有封装，不新起请求库；`useFollowUpSuggestions.js` 暴露 `{ items, loading, request(sessionId), clear() }`，内部自增序号丢弃过期响应、支持取消在途请求；`useChatStream.js` 的 `onDone` 末尾调用可选回调 `ctx.onRoundDone?.({ sessionId, interrupted })`，**未传回调时不报错、行为不变**；中断轮、非归属会话不触发回调；新一轮 `send` 与切换会话都调 `clear()`。
  - Verify: `cd frontend && npm run test`；`npm run lint`
  - Files: `api/chat.js`（改）、`composables/useFollowUpSuggestions.js`（新）、`composables/useChatStream.js`（改，+≤10 行）

- [x] **T5 — 前端展示与挂载（SC6/SC8）**
  - Acceptance: `FollowUpChips.vue` 渲染 ≤3 条 chip，纯展示 + `pick` 事件，组件 ≤150 行；挂在 `ChatInputBox` 之上（**不进消息列表**，不参与自动滚底）；点击 → `ChatView` 调用输入框已暴露的 `setText` 填入草稿并清空 chips，**不发送**；`items` 为空时不渲染、不占位；`ChatView.vue` 增量 ≤20 行；不改 `ChatChunk` / `ChatResponse` / `ChatInputBox` 的 props。
  - Verify: `npm run lint && npm run test && npm run build`；手工验证 SC6/SC7/SC8（真实一轮对话 → chips 出现 → 点击只填充 → 再发一轮清空 → 中断那轮不请求 → 关开关后无 chips 且主链路行为不变）
  - Files: `components/FollowUpChips.vue`（新）、`views/ChatView.vue`（改，≤20 行）、`utils/followUpSuggestions.test.js`（新，纯函数：截断/去重/清空时机）

- [x] **T6 — 文档同步（项目约定）**
  - Acceptance: `docs/03-设计与实现/02-代码地图.md` 补 `FollowUpSuggestionService` 与端点归属（放在对话链路 / 模型调用相关小节）；`docs/02-版本规划/V4.0-规划.md` 施工状态总览补一条本能力（未发版），顺带把 `CostSource.source` 列 `VARCHAR(16)` 与 `memory_compaction` 17 字符的既有隐患登记到第 17 节待优化项；不新建 docs 文件、不改 docs 文件名。
  - Verify: 人工核对引用；`mvn -q -o compile -DskipTests`
  - Files: `docs/03-设计与实现/02-代码地图.md`、`docs/02-版本规划/V4.0-规划.md`

---

## 依赖顺序

T1 → T2 → T3 → T4 → T5 → T6

T2 依赖 T1 的配置与提示词；T3 依赖 T2 的 Service；T4 与 T3 可并行（前端先按契约开发）；T5 依赖 T4 的 composable；T6 最后。

## 总文件数

新建 8 / 修改 7（其中 2 个文档）。全部在前端 150 行、Java 200 行以内；`ChatView.vue` 已 1910 行，本次只加 ≤20 行，不新增业务逻辑。

## 风险提示（开工前先看）

- T1 的 `CostSource` 取值若写成 `follow_up_suggestion` 会超 `VARCHAR(16)`，被静默截断 —— 固定用 `follow_up`。
- T3 若忘了归属校验，本模块会成为 `ChatController` 里第一个能读他人会话内容的端点：测试必须断言 404。
- T4 若把回调写成必填，会打断既有 `useChatStream` 调用方 —— 必须可选。

---

**请批准任务清单；批准后进入 Phase 4 Implement，按 T1→T6 逐任务实现，每完成一个停下来核对。**
