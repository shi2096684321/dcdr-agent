# plan.md —— Agent 产物交付（显式声明）

> Phase 2 产出。输入：`spec.md`（Approved）、`constitution.md`、`research.md`。
> 契约在 Gate 2 通过后冻结，见 `contracts/`。

---

## 1. 架构决策

| # | 决策 | 备选 | 理由 |
|---|---|---|---|
| D1 | 产物元数据入库（`workspace_artifacts` 表） | JSONL 注册表（已废弃的原设计） | 需要唯一约束、稳定 id、按会话/空间有界查询；PG 已在栈内，JSONL 要自己实现去重与并发 |
| D2 | 文件内容留在工作区原位 | 复制到产物目录 / 对象存储 | 副本会与源文件不一致；`constitution` 28 要求事实源可重建，副本反而是第二份真相 |
| D3 | 产物列表**只读声明**，开关关闭才回退 journal 推导 | 无声明时自动回退推导 | 隐式回退会让 AC-13 在"零声明会话"里失效；宁可空，不可混 |
| D4 | `ArtifactItem` 字段全部保留，仅列表响应外包 `ArtifactList{items,truncated}` | 换 DTO 形状 / 塞 `truncated` 进 `Result` | 前端按现有字段渲染，换形状要同时改三处；`truncated` 只影响会话列表一个端点，外包一层的改动最小且能扩分页 |
| D5 | 交付工具归入工作区工具族，计入 READ 档 | 平台机制工具（`PLATFORM_TOOLS`） | 它要读工作区判断文件是否存在，属于"文件族"能力；平台工具会被白名单豁免，反而绕过档位授权 |

**关键时序（为什么强一致可行）**：`present_files` 不写文件，只做「校验 + upsert 一行」。一次工具调用内完成，
返回前已提交，因此 AC-01 的"工具返回即可读到"不需要额外同步机制。

---

## 2. 组件清单

### 2.1 新增

| 文件 | 职责 | 行数预算 |
|---|---|---|
| `entity/WorkspaceArtifactEntity.java` | 产物声明行；`(session_id, path_key)` 唯一 | ≤ 90 |
| `repository/WorkspaceArtifactRepository.java` | 按会话/空间查询、按 `(session,path_key)` upsert 查找 | ≤ 30 |
| `workspace/ArtifactPathPolicy.java` | 纯函数：路径清洗、归一化、去重、上限与长度校验；无 IO、无 Spring 依赖，便于穷举测试 | ≤ 150 |
| `workspace/ArtifactRegistryService.java` | 校验 + 登记 + 撤回 + 查询；**唯一**写入口。同步实现，由工具执行线程（`boundedElastic`）承载，控制器侧走 `onBlocking`（AC-28） | ≤ 220 |
| `tool/workspace/ArtifactPresentTool.java` | `present_files` 工具：参数解析、上限、逐条错误文案 | ≤ 110 |
| `test/.../ArtifactRegistryServiceTest.java` | 纯单测（`@TempDir` + mock repository） | ≤ 250 |

### 2.2 修改

| 文件 | 改动 | 风险 |
|---|---|---|
| `workspace/WorkspaceArtifactService.java` | `list` / `listForSession` 增加"声明优先"分支；旧逻辑原样保留为私有回退方法 | 中：两套口径需同一处收敛 |
| `workspace/WorkspaceAccess.java` | `READ_TOOLS` 增加 `present_files` | 低：`WorkspaceAccessTest` 会断言 |
| `workspace/WorkspaceProperties.java` | 嵌套 `ArtifactRegistry{enabled=false, maxFilesPerCall=20}` | 低 |
| `controller/SessionWorkspaceController.java` | 新增撤回端点；`/artifacts` 描述与 Swagger 类型更新 | 低 |
| `resources/application.yml` | `agent.workspace.artifact-registry.*`，写清回退语义 | 低 |
| `docs/sql/v4.0_schema.sql` | 追加建表 + 索引 + COMMENT（`IF NOT EXISTS`） | 低 |
| `frontend/src/utils/toolTrace.js` | `present_files` 显示名 | 低 |
| `frontend/src/api/workspaces.js` | 撤回接口封装 | 低 |
| `frontend/src/stores/artifacts.js` | 撤回后局部更新列表（不整页刷新） | 中 |

### 2.3 不改（明确边界）

`WorkspaceFileService`、`WorkspaceJournal`、`WorkspaceChangeService`、`WorkspaceExportService`、
`WorkspacePathResolver`、`WorkspaceTrashService`、提示词文件均不改。

---

## 3. 数据流

```
模型 → present_files(files[], explanation?)
        └─ ArtifactPresentTool
             ├─ WorkspaceContextResolver.current() / currentSessionId()   // 归属，不接受入参
             ├─ 上限与空列表校验
             ├─ 逐条：normalizePath → WorkspacePathResolver.resolve(..., READ)
             │        → Files.isRegularFile → Files.size
             └─ 全部通过 → ArtifactRegistryService.present()（一次事务 upsert N 行）
                    └─ 失败则整批不写，返回逐条判定

GET /api/sessions/{id}/artifacts
        └─ WorkspaceArtifactService.listForSession
             ├─ 开关开 → repository.findBySessionId → 关联 journal 的 FileChange（一次读，同一会话）
             └─ 开关关 → 旧逻辑（journal 推导）

GET /api/workspaces/{id}/artifacts?days
        └─ 开关开 → repository.findByWorkspaceIdAndUpdatedAtAfter（≤200，按 path_key 去重，取最近）
             └─ 开关关 → 旧逻辑（逐会话读 journal）
```

**关联 journal 的边界**：只读**当前会话**的 journal（`journal.read(workspace, sessionId)`），
用于补 `added/removed/changeType/opId`；不遍历空间下其它会话 —— 这是 AC-27 的落点。

---

## 4. 契约要点（详见 `contracts/`）

- 工具入参：`files: string[]`（必填）、`explanation: string`（可选）；**不出现** `sessionId`/`workspaceId`。
- 会话产物响应：保持 `ArtifactItem` 现有 13 个字段，**新增** `exists`、`source`、`explanation`、`declaredAt`、`reverted`（5 个）。
- 空间产物响应：保持 `Artifact` 现有 5 个字段，**新增** `reverted: boolean`、`exists: boolean`。
- 撤回：`POST /api/sessions/{id}/artifacts/withdraw`，body `{paths: string[]}`，幂等，返回受影响条目的最新状态。
- 所有端点沿用 `Result` 包装与 404 口径。

---

## 5. 兼容、回退与发布

| 场景 | 行为 |
|---|---|
| 开关关闭 | `present_files` 不注册；`/artifacts` 走旧推导；不写表 |
| 开关开启、会话从未声明 | `/artifacts` 返回空列表（**这是行为变化**：老会话产物卡会清空） |
| 开关开启、有声明 | 只返回声明条目 |
| 表不存在 | 启动期 `ddl-auto=update` 补表；DDL 脚本同样可重复执行 |
| 回滚 | 置 `false` 重启；表数据保留不删，再次开启仍可读 |

**发布说明必须写**：升级后历史会话的产物卡会变空，因为那些文件从未被显式声明过；改动面板不受影响。

---

## 6. 任务拆分预览（Phase 3 展开为 tasks.md）

1. T1 数据层：实体 + Repository + DDL（AC-24、AC-25）
2. T2 登记服务：校验、批量原子、幂等 upsert、撤回、持久化异常、重新声明复位（AC-01～AC-08、AC-25、AC-26、AC-32、AC-33）
3. T3 工具：schema、上限、错误文案、开关条件、线程（AC-02、AC-06、AC-09、AC-19、AC-23、AC-28）
4. T4 列表读取：会话视图 + 空间聚合 + 回退分支（AC-10～AC-18、AC-27）
5. T5 控制器：撤回端点 + 归属校验（AC-22、AC-32）
6. T6 配置与文档：yml、开关默认值、关闭再开启、docs 收尾（AC-20、AC-21、AC-30）
7. T7 前端：工具显示名、撤回封装、状态渲染（AC-11、AC-12）
8. T8 测试与验证：单测矩阵、编译、lint、不变项回归（AC-29、AC-14、AC-17）

每个任务 ≤ 3 个文件、必须声明它满足的 AC 编号。

---

## 7. 验证策略

- 后端：`mvn -q -o compile -DskipTests`；`mvn test -Dtest=ArtifactRegistryServiceTest,WorkspaceAccessTest,WorkspaceArtifactServiceTest`。
- 单测矩阵（对应 AC-29）：越界 / 软链逃逸 / 不存在 / 目录 / 空列表 / 20 与 21 / `a.md` vs `./a.md` / 撤回幂等 / 磁盘删除 / 整批原子 / 开关回退。
- 前端：`npm run lint && npm run test`（若改 `toolTrace.js`、`stores/artifacts.js`）。
- 手工回归：同一会话写 `src/X.java` 不声明 → 产物卡无、改动面板有；写 `report.md` 并声明 → 产物卡有；声明 `/etc/passwd` → 失败；撤回后卡片标记；删磁盘文件后标记"已不存在"；导出 zip 路径不变。

---

## 8. 风险

| 风险 | 影响 | 缓解 |
|---|---|---|
| 模型漏调 `present_files` | 产物卡空 | 工具描述 + `RuntimePromptProvider` 收尾要求点名交付文件；不靠提示词做边界 |
| 老会话产物卡清空 | 用户以为功能坏了 | 发布说明写明；改动面板仍是完整来源 |
| 唯一约束的路径长度 | 超长路径插入失败 | 登记前拒绝 > 512 字符的路径，文案说明 |
| 与 journal 统计口径漂移 | 卡片 +N −M 与改动面板不一致 | 复用 `WorkspaceChangeService` 的 `FileChange`，不自己算 diff |
| 空间聚合去重后状态冲突 | 两会话对同一文件给出不同结论 | 统一取最近一次声明（A3） |
| 多实例 | **不在产品边界内**（个人本地单机） | 不引入 `ClusterLock`；进程内锁 + 唯一约束即并发边界 |

---

## 9. Gate 2 检查表

- [x] 每条 `[MUST]` AC 至少映射到一个组件（见第 2 节与第 6 节）
- [x] 无 AC 未覆盖的技术抽象（组件均可追到 AC）
- [x] 技术选型均在 `constitution.md` 内（JPA/PG、Result、BusinessException、PathResolver）
- [x] 契约已落文件、Gate 2 通过后冻结
- [x] 回退路径明确（开关 + 旧逻辑保留）
