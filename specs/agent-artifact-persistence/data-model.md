# data-model.md —— 产物声明

> Phase 2。规范 DDL 以 `docs/sql/v4.0_schema.sql` 为准（本文件同步维护，不是第二真值源）。

---

## 1. 表：`workspace_artifacts`

一行 = 一次「某会话声明某文件为交付物」。**不存文件内容**，只存定位与展示所需事实。

| 列 | 类型 | 约束 | 说明 |
|---|---|---|---|
| `id` | `VARCHAR(64)` | PK | `art_` + `System.nanoTime()`（与 journal 的 `op_` 同风格，项目不用 UUID 主键），**仅内部主键，不对外暴露**；对外 id 仍是 `workspaceId::path` |
| `workspace_id` | `VARCHAR(64)` | NOT NULL | 冗余以便空间聚合少一次 join；由会话解析得出，不接受模型输入 |
| `session_id` | `VARCHAR(64)` | NOT NULL | 声明所属会话；与 workspace 的绑定关系由会话表保证 |
| `path` | `VARCHAR(512)` | NOT NULL | 模型声明的**相对路径**（清洗后原样），用于展示与下载 |
| `path_key` | `VARCHAR(512)` | NOT NULL | 归一化键：反斜杠→`/`、消解 `.`、去掉前导 `./`、折叠重复分隔符；**大小写保留**（AC-07）。含 `..` 的路径在声明阶段已拒绝 |
| `name` | `VARCHAR(255)` | NOT NULL | 文件名，列表展示用，避免前端切字符串 |
| `bytes` | `BIGINT` | NOT NULL DEFAULT 0 | 声明时的体积快照（AC-10） |
| `source` | `VARCHAR(32)` | NOT NULL DEFAULT `present_files` | 本期唯一取值（前端显示为「显式声明」）；为将来自动登记预留 |
| `explanation` | `VARCHAR(512)` | NULL | 可选的一句话交付说明 |
| `reverted` | `BOOLEAN` | NOT NULL DEFAULT false | 声明是否被用户撤回；与磁盘是否存在无关（A5）。置 true 时**不刷新** `updated_at` |
| `first_declared_at` | `TIMESTAMP` | NOT NULL | **首次**声明时间；写入后不变。刻意不叫 `created_at`，避免与空间接口对外字段 `createdAt`（=最近声明时间）同名不同义 |
| `updated_at` | `TIMESTAMP` | NOT NULL | **最近一次**声明时间；对外 `declaredAt`（会话接口）、`createdAt`（空间接口）、排序、时间窗口都用它 |

### 索引与约束

```sql
CREATE TABLE IF NOT EXISTS workspace_artifacts (
    id            VARCHAR(64)  PRIMARY KEY,
    workspace_id  VARCHAR(64)  NOT NULL,
    session_id    VARCHAR(64)  NOT NULL,
    path          VARCHAR(512) NOT NULL,
    path_key      VARCHAR(512) NOT NULL,
    name          VARCHAR(255) NOT NULL,
    bytes         BIGINT       NOT NULL DEFAULT 0,
    source        VARCHAR(32)  NOT NULL DEFAULT 'present_files',
    explanation   VARCHAR(512),
    reverted          BOOLEAN      NOT NULL DEFAULT false,
    first_declared_at TIMESTAMP  NOT NULL,
    updated_at        TIMESTAMP  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_workspace_artifact_path
    ON workspace_artifacts(session_id, path_key);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_ws_time
    ON workspace_artifacts(workspace_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_session_time
    ON workspace_artifacts(session_id, updated_at);

COMMENT ON TABLE workspace_artifacts IS 'Agent 显式声明的交付物(V4.0 产物落盘); 文件内容仍在工作区原位';
COMMENT ON COLUMN workspace_artifacts.path_key IS '归一化相对路径, 用于去重; 大小写敏感';
COMMENT ON COLUMN workspace_artifacts.reverted IS '声明是否被用户撤回, 与磁盘文件是否存在无关';
```

**长度校验**：`path`/`path_key` 超过 512 字符直接拒绝登记（文案说明上限），避免插入失败变成 500。

---

## 2. 实体映射

`WorkspaceArtifactEntity` → 表 `workspace_artifacts`，字段同名驼峰映射。
不使用 `OwnedEntity`（归属由 workspace 决定，加 `user_id` 会产生第二份归属真值）。

> `@Index.columnList` 写的是**实体属性名**（JPA 规范），DDL 里是 **snake_case 列名**；两者不是两份定义。

```java
@Entity
@Table(name = "workspace_artifacts", indexes = {
        @Index(name = "idx_workspace_artifact_ws_time", columnList = "workspaceId,updatedAt"),
        @Index(name = "idx_workspace_artifact_session_time", columnList = "sessionId,updatedAt"),
        @UniqueConstraint(name = "uq_workspace_artifact_path", columnNames = {"sessionId", "pathKey"})
})
```

`updated_at` 由服务层显式赋值（`Instant.now()`），不用 JPA 审计，因为 upsert 语义要求"重声明即刷新"。

---

## 3. 关系

```
workspaces (1) ──< workspace_artifacts (N)      // workspace_id
sessions   (1) ──< workspace_artifacts (N)      // session_id
sessions   (N) >── (1) workspaces               // 既有 sessions.workspace_id
```

- **不加外键**：与项目其它表一致（`workspaces` / `sessions` 之间也未建 FK），删除会话时产物行由后续清理任务处理；本期不删。
- **与 journal 的关系**：无外键、无同步。journal 是"改了什么"，本表是"交付了什么"；列表组装时按 `path_key` 在同一会话内关联一次。

---

## 4. 不变量

1. `(session_id, path_key)` 唯一 —— 同一会话同一路径只有一条。
2. `path_key` 必须是相对路径，且不以 `/` 开头（服务层校验；DB 层不加 check，避免历史数据阻塞迁移）。
3. `reverted=false` 不代表文件存在；`exists` 永远是查询时对磁盘的实时判断。
4. 一行一旦写入，`id`、`path`、`path_key`、`first_declared_at` 不再变化（重复声明不改变 path 的书写形式，
   只刷新 `bytes`、`explanation`、`updated_at`，并把 `reverted` 复位为 `false`）；
   撤回端点只把 `reverted` 改为 `true`，**且不刷新 `updated_at`**
   （否则排序与时间窗口会被撤回动作重置）。
5. 删除会话不级联删除产物行（本期无清理任务），列表查询已按 session 存在性过滤。

---

## 5. 存储估算

单会话常见 5–30 条，单空间几百条；行宽约 600 字节（路径占大头）。
10 万行约 60MB，`(session_id, path_key)` 唯一索引约 15MB —— 无需分区。
