# research.md —— Agent 产物落盘现状

> Phase 0.5 产出。**只描述代码与文档现状，不含需求与设计。** 所有结论标注 `file:line`。
> 调查范围：`src/main/java/com/dcdr/agent/workspace/`、`tool/workspace/`、`controller/`、`frontend/src/{api,utils,stores,components}/`。
> 采集时间：2026-12-03。后端 V4.0 未发版（最后已发布是 V3.4）。

---

## 1. 结论摘要（先看这四条）

1. **当前代码里，"产物"是事后推导的**：没有产物表、没有产物目录、没有产物登记动作；`WorkspaceArtifactService` 从 append-only 的变更日志按 `added && active` 判据算出来（`WorkspaceArtifactService.java:22-39`）。这是 `spec.md` 要替换的现状。
2. **两条互不相通的落盘通道**：Agent 用 `workspace_write/edit/delete` 写文件并记 journal；图片/视频生成走 `GeneratedImageStorage` 落到 `data/generated`，完全不进 journal，也不进产物卡（`GeneratedImageStorage.java:35,47,71`）。
3. **命令产物在体系外**：`workspace_exec` 的产出不进 journal，工具描述自己写明"不可撤回、不进改动记录"（`WorkspaceExecTool.java:62`）。
4. **归属靠 workspace，不靠用户目录**：所有文件访问经 `WorkspacePathResolver` 六道校验（`WorkspacePathResolver.java:11-35`），越权统一 404。

---

## 2. 写入链路（Agent 文件工具）

| 环节 | 位置 | 事实 |
|---|---|---|
| 工具入口 | `WorkspaceWriteTool.java:29,65-73` | 名 `workspace_write`；`@ConditionalOnProperty(agent.workspace.enabled)`（`:26`） |
| 基类 | `AbstractWorkspaceTool.java:23-29` | `run()` 只把 `BusinessException` 转成模型可读文案，**其余异常上抛**；路径约定写在 `PATH_NOTE`（`:19-20`） |
| 写入 | `WorkspaceFileService#write`（`:504` 起）→ `commitWrite`（`:822` 起）→ `atomicWrite`（同目录 tmp + `ATOMIC_MOVE`，`:855` 起） | 写前算 sha → journal.begin → 快照入回收区 → 写盘 → journal.commit |
| 日志 | `WorkspaceJournal.java:28,75-105,165-189` | append-only JSONL，`<base>/journal/<sessionId>.jsonl`；先 begin 后动文件 |
| 日志状态 | `WorkspaceJournal.java:199-251` | `commit`/`markReverted` 是不带 path 的短记录；读时按 opId 回填 status |
| 工具结果标记 | `WorkspaceJournal.java:133-158` | `[workspace-op:op_xxx]` 文本标记，模型与前端共用；`SessionManager` 回填到 `toolInvocations[i].opId` |

**关键事实**：`write` 的返回值里拼的是"已创建/已覆盖"文案（`WorkspaceFileService.java:536`），**没有任何"我交付了什么"的语义**。

---

## 3. 产物判据（两套，同名不同义）

### 3.1 会话内（产物卡）

`WorkspaceArtifactService#listForSession`（`:136-171`）直接委托 `WorkspaceChangeService#list`（`:106-129`），**不过滤 `added`**——它返回本会话全部 `added/modified/deleted` 文件，前端 `utils/artifact.js` 再分组。`ArtifactItem` 字段：`id(=workspaceId::relPath)/path/name/bytes/changeType/active/added/removed/binary/snapshotMissing/opId/updatedAt/lastSeq`（`:81-86`）。

### 3.2 空间级（跨会话聚合）

`WorkspaceArtifactService#artifactsOf`（`:179-212`）：按路径归并，**首条 `existed=false`** 且至少一条未撤回，才算产物（`:204-205`）；`isActive` = 非 `reverted`/`failed`（`:214-217`）。上限 200 条、回看 365 天（`:45-50`）。

### 3.3 changeType 定义

`WorkspaceChangeService#build`（`:168-170`）：`deletedByLastOp → deleted`；`!first.existed() ? (nowExists ? added : unchanged) : (nowExists ? modified : deleted)`。

**结论**：同一个文件，在"产物卡"里是 `modified` 条目，在"空间产物"里根本不算产物。两个接口都叫 `/artifacts`（`SessionWorkspaceController.java:294`、`WorkspaceController.java:124`）。

---

## 4. 存储布局与配置

| 内容 | 路径规则 | 证据 |
|---|---|---|
| 工作区根 | 用户自选目录，`toRealPath()` 后存 `workspaces.root_path` | `WorkspaceService.java:88-140`、`docs/sql/v3.3_schema.sql:17-31` |
| journal + 回收区 | `trash-location=app-data` → `<data-dir>/workspace-trash/<workspaceId>/{journal,blobs}`；`=workspace` → `<root>/.workspace-trash` | `WorkspaceJournal.java:268-273`、`WorkspaceProperties.java:151-160`、`application.yml:150-157` |
| `data-dir` | 默认 `./data`（**本地相对路径，多实例各一份**） | `application.yml:153` |
| 生成图/视频 | `./data/generated`、`./data/videos`，按 `yyyy/MM/dd` | `GeneratedImageStorage.java:35,47,71`、`application.yml:739-744` |
| 上传 | `./data/uploads` + 日期目录 | `FileController.java:50-72` |
| 导出临时 zip | 系统 tmp，上限 500MB | `WorkspaceExportService.java:182`、`WorkspaceProperties.java:121` |

**没有按用户/租户分目录**：隔离靠 `workspaces.user_id` 与 API 归属校验，磁盘层不隔离。

---

## 5. 元数据与关联

- **无产物表、无 `Artifact` 实体**（全仓检索确认）。事实源是 journal 文件行：`Entry{seq,ts,opId,sessionId,type,path,existed,beforeSha,afterSha,bytes,status,linkTarget}`（`WorkspaceJournal.java:54-68`）。
- 相关表：`workspaces`（`docs/sql/v3.3_schema.sql:17-31`）、`sessions.workspace_id`（`:36`）、`exec_outputs`（`docs/sql/v4.0_schema.sql:53-69`）、`generations`（`docs/sql/v2.0_schema.sql:210-228`，与 workspace 无外键）。
- 产物 ↔ 某一轮：**只有 `opId` 文本标记**这一条链路；无 `messageId`/`runId`/`todoId` 外键。

---

## 6. API 与前端消费

| 能力 | 端点 | 证据 |
|---|---|---|
| 会话产物 | `GET /api/sessions/{id}/artifacts` | `SessionWorkspaceController.java:287-306` |
| 空间产物 | `GET /api/workspaces/{id}/artifacts` | `WorkspaceController.java:118-132` |
| 整文件预览 | `GET /api/workspaces/{id}/file` | `WorkspaceController.java:134-148` |
| 单文件下载 | `GET /api/workspaces/{id}/download` | `WorkspaceController.java:161-178` |
| 打包导出 | `POST /api/workspaces/{id}/artifacts/export` | `WorkspaceController.java:180-208` |
| 改动汇总 | `GET /api/workspaces/{id}/activity` | `WorkspaceController.java:210-225` |

前端：`api/workspaces.js:63-145` 封装；`utils/artifact.js`（237 行）按 `workspaceId::relPath` 分组、按 opId 圈"本轮"；`utils/toolTrace.js:23` 维护工具显示名映射；`stores/artifacts.js`（212 行）；预览组件 `ArtifactPreview.vue` / `ArtifactMedia.vue`（图片/PDF 走 download 取字节 + `createObjectURL`）。生成图走独立匿名 URL `/api/files/generated/**`（`application.yml:603-605`）。

---

## 7. 归属与权限

- 控制器：`OwnershipGuard.currentContext()` + `workspaceService.requireOwned`，越权与不存在同文案 404（`WorkspaceController.java:76-77,113,128-129`；`WorkspaceService.java:69-77`）。
- 工具层：`WorkspaceContextResolver.current()` 再查一次归属，因为 workflow/定时任务不经过 Controller（`WorkspaceContextResolver.java:11-19,32-55`）；`currentSessionId()` 未设置直接 400（`:58-64`）。
- 授权档位：`READ/WRITE/FULL` 决定注入哪些 `workspace_*` 工具，档位由用户选、模型改不了（`WorkspaceAccess.java:8-45,66-103`）。
- **例外**：生成图/上传是匿名白名单，`FileController.resolveWithin` 只校验"根目录内"，无用户归属（`FileController.java:149-183`）。

---

## 8. 生命周期

- `WorkspaceCleanupTask`（cron `agent.workspace.cleanup-cron`，默认 03:30）：回收区 blob 过期清理、已删工作区残留目录、`exec_outputs` 过期（`WorkspaceCleanupTask.java:56,87-167`）。
- **journal 永不清理**；`data/generated`、`data/videos`、`data/uploads` **无任何清理任务**。
- 清理任务**未使用** `ClusterLock`（对照 `MemoryExpirySweeper.java:41-42` 已用），多实例会重复执行。

---

## 9. 已确认的实现风险（供后续 range/AC 参考，不是结论）

| # | 事实 | 证据 |
|---|---|---|
| R1 | 空间产物每次 `Files.list` 全部 `.jsonl` 并逐文件 `readAllLines`，无索引无分页，仅结果截断 | `WorkspaceArtifactService.java:94-120`、`WorkspaceJournal.java:206` |
| R2 | journal 串行化与 seq 都是 **JVM 内** 状态，跨进程写同一 session 文件会交错（产品定为个人本地单实例部署，故不构成缺陷） | `WorkspaceJournal.java:42-45,275-305` |
| R3 | 一次写 = journal + 文件 move + blob 复制 + 审计四步，DB 不参与；`putBlob`/审计失败被吞 | `WorkspaceFileService.java:822-842`、`WorkspaceAuditor.java:52-77` |
| R4 | 图片/视频落盘类近乎复制，`readAllBytes` 全量进内存，无体积/域名/类型校验 | `GeneratedImageStorage.java:62-73` |
| R5 | 两条下载路径风格相反：导出用 `Flux + boundedElastic`，`FileController` 在 `Mono.fromCallable` 里直接 `Files.createDirectories` | `WorkspaceExportService.java:270-298` vs `FileController.java:65-66` |
| R6 | 后端下载上限 50MB（`application.yml:145`），前端内联预览自设 32MB | `ArtifactMedia.vue:66` |
| R7 | 产物卡与改动面板共用 diff 统计（刻意），但空间产物读取另一套判据 | `WorkspaceArtifactService.java:126-134,178-212` |
| R8 | 提示词只要求"最终回复点名产物相对路径与一句话内容"，没有强制交付语义 | `RuntimePromptProvider.java:143` |

---

## 10. 文档现状（2026-12-03 收敛后）

- `docs/03-设计与实现/03-工作区与本地文件操作设计.md`：工作区、沙箱、journal、回收区、撤回的规范来源；不涉及产物判据，无需改动。
- `docs/02-版本规划/V4.0-规划.md` 第 8 节：产物交付的现行结论 = **`present_files` 显式声明 + 元数据入库**；旧推导方案已删除。
- `docs/03-设计与实现/04-产物管理设计.md` 第 2、3 节：产物判据已改为"声明且未撤回"，卡片形态含"交付（未改动）"。
- `docs/03-设计与实现/02-代码地图.md:89`：`WorkspaceArtifactService` 描述已改为"读声明表，开关关闭回退 journal 推导"。

---

## 11. Open questions / not investigated

1. `generations` 与 workspace/会话的业务关联链（是否经 `project`）未追到 Controller。
2. agent run / todo 执行轨迹是否另行记录产物，未逐表核对。
3. 多实例实际部署形态与 `./data` 是否挂共享卷，未查 `docker-compose.ha.yml`。
4. 现有测试对产物接口/导出的覆盖度未统计（未找到对应 `*Test`/`*IT`）。
5. 前端产物卡的刷新时机（流式结束强制刷新）未逐行核对 `ChatView.vue`。
