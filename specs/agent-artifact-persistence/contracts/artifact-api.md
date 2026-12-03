# 契约：产物 HTTP 接口

> Gate 2 通过后冻结。既有字段全部保留、取值路径不变；**两处语义变化**：
> `active` 从"文件改动未被撤回"改为"交付声明未被撤回"；`bytes` 从"磁盘当前大小"改为"声明时的快照"。
> `updatedAt` 在无 journal 记录时回落到 `declaredAt`。
> 约束来源：`spec.md` AC-10～AC-16、AC-22、AC-32。

---

## 1. 会话产物列表（修改）

`GET /api/sessions/{id}/artifacts`

| 项 | 值 |
|---|---|
| 权限 | 会话属主或 admin；否则 404 |
| 未绑定工作区 | `200` + 空数组（保持现状） |
| 查询参数 | `days`（可选，默认 30，上限 365，超限按 365；只影响返回，不删数据） |
| 响应 | `Result<ArtifactList>`，`ArtifactList{ items: ArtifactItem[], truncated: boolean }` |

> **为什么外包一层**：AC-15 要求显式标出截断。放 `Result` 外层会动全局契约；放 `ArtifactItem` 里则每条重复。
> 包裹对象只影响本端点，前端取值从 `res.data` 改为 `res.data.items`（一处 + store 一处）。

`ArtifactList.truncated` = 该会话声明总数 > 200 时为 `true`。

`ArtifactItem` 字段（**前 13 个保持不变**，末尾新增 5 个）：

| 字段 | 类型 | 来源 | 说明 |
|---|---|---|---|
| `id` | string | `workspaceId::path` | 对外稳定标识（前端 key 与关联用）。`path` 取首次声明时的清洗形式，重复声明不改写 → id 稳定 |
| `path` | string | `path` | 相对路径 |
| `name` | string | `name` | 文件名 |
| `bytes` | long | `bytes` | 声明时快照 |
| `changeType` | string | journal | `added/modified/deleted/unchanged`；无改动记录时为 `unchanged` |
| `active` | boolean | `!reverted` | 声明是否仍有效 |
| `added` | int | journal | 无记录为 0 |
| `removed` | int | journal | 无记录为 0 |
| `binary` | boolean | journal | 无记录为 false |
| `snapshotMissing` | boolean | journal | 无记录为 false |
| `opId` | string\|null | journal | 该路径最后一次写入的操作 id |
| `updatedAt` | string(ISO-8601) | journal 优先 | 该路径最后一次写入时间；无记录时回落到 `declaredAt` |
| `lastSeq` | long | journal | 无记录为 0 |
| `exists` | boolean | **实时 stat** | 新增：磁盘上是否仍存在 |
| `source` | string | 表 | 新增：本期恒为 `present_files` |
| `explanation` | string\|null | 表 | 新增：交付说明 |
| `declaredAt` | string(ISO-8601) | 表 `updated_at` | 新增：**最近一次声明时间**（AC-07 的"声明时间"指它；不是首次声明时间） |
| `reverted` | boolean | 表 | 新增：明确的撤回状态（等价于 `!active`，保留两个名字是为了前端可读） |

排序：**按 `declaredAt` 倒序**（不是 `updatedAt`）；条数 > 200 时取前 200 并置 `truncated=true`。
时间窗口按 `declaredAt` 过滤（默认 30 天，上限 365）。

> `active` 的语义随数据源改变：旧实现表示"该文件本轮改动未被撤回"，新实现表示"该交付声明未被撤回"。
> 前端只把它当"是否有效"用，渲染与筛选逻辑无需改。
> `source` 的唯一取值是 `present_files`，前端显示文案为「显式声明」，后端不下发中文。

---

## 2. 空间产物聚合（修改）

`GET /api/workspaces/{id}/artifacts?days=30`

| 项 | 值 |
|---|---|
| 权限 | 空间属主或 admin；否则 404 |
| `days` | 默认 30，上限 365，超限按 365（不报错） |
| 响应 | `Result<List<Artifact>>`，按 `createdAt`（最近一次声明时间）倒序，≤200 条（沿用现有 `MAX_ITEMS`，UNCHANGED） |

`Artifact` 字段（原有 5 个不变，新增 2 个）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `sessionId` | string | 最近一次声明的会话 |
| `sessionTitle` | string | 该会话标题 |
| `path` | string | 相对路径 |
| `createdAt` | string | 最近一次声明时间（字段名沿用旧名；值为表 `updated_at`，**不是** `first_declared_at`） |
| `bytes` | long | 声明时快照 |
| `reverted` | boolean | 新增 |
| `exists` | boolean | 新增，实时 stat |

去重：按 `path_key` 归一化后合并，时间/标题/`reverted` 取最近一次；`exists` 实时判断（A3）。

---

## 3. 撤回声明（新增）

`POST /api/sessions/{id}/artifacts/withdraw`

请求：

```json
{ "paths": ["report.md", "./chart.png"] }
```

| 项 | 值 |
|---|---|
| 权限 | 会话属主或 admin；否则 404 |
| 校验 | `paths` 非空、≤200 个；每个路径归一化后匹配本会话声明 |
| 幂等 | 已撤回的再次撤回 → `200`，返回当前状态 |
| 未匹配 | 不报错，在响应中列为 `notFound`（不区分"从未声明"与"已删除"，避免探测） |
| 权限判据 | 按**会话属主**校验（admin 可代操作），与现有 `/artifacts` 端点同一实现；不另按工作区属主判 |
| 响应 | `Result<WithdrawResult>` |

```json
{
  "withdrawn": [
    { "path": "report.md", "id": "ws_1::report.md", "reverted": true, "declaredAt": "2026-12-03T10:12:33Z" }
  ],
  "notFound": ["missing.md"]
}
```

`withdrawn[]` 返回被撤回条目的**最新状态**（AC-32 要求的 id 可从这里取），前端据此局部更新列表，不整页刷新。

- **只改 `reverted=true`，不改 `updated_at`/`first_declared_at`**；**不动文件、不动 journal**。
  理由：`declaredAt`（= `updated_at`）是排序与时间窗口的键，撤回若刷新它，会让一条 300 天前的声明重新出现在窗口内。
- **重新声明会复位 `reverted=false`**：模型再次交付同一路径，表示它重新成为有效交付物，`updated_at` 同时刷新。
- 撤回不会触发文件回滚；要回滚文件请用 `/changes/undo`（既有端点）。

---

## 4. 导出（不变）

`GET /api/workspaces/{id}/download`、`POST /api/workspaces/{id}/artifacts/export` 的请求与响应**完全不变**。
产物声明不参与导出集合计算（AC-17）。

---

## 5. Gate 2 决策记录（无遗留偏差）

| 决策 | 取值 | 理由 |
|---|---|---|
| 会话产物响应结构 | `Result<ArtifactList>` 包裹 | AC-15 需要显式 `truncated`；改全局 `Result` 代价更大；只影响两个前端取值点 |
| 空间产物响应结构 | `Result<List<Artifact>>` 保持不变 | AC-15 只约束单会话；空间侧条数上限固定 200，前端不需要截断标记 |
| `createdAt` 字段名 | 沿用旧名，值改为"最近声明时间" | 避免前端改字段；语义在 Swagger 描述里写清 |
| 撤回粒度 | 批量 `paths`，单条传一个元素 | 一次操作删多张卡片是真实场景，且幂等更容易实现 |

---

## 6. 错误口径

| 场景 | HTTP | body |
|---|---|---|
| 未登录 | 401 | 由安全链统一处理 |
| 会话/空间不存在或非属主 | 404 | `Result{code:404}`，文案与"不存在"一致 |
| `paths` 为空 | 400 | `paths 不能为空` |
| `paths` 超过 200 | 400 | `一次最多撤回 200 条` |
| DB 不可用 | 500 | `产物服务暂不可用`（不暴露 SQL） |
