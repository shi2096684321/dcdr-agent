# 契约：`present_files` 工具

> Gate 2 通过后冻结。改动需走 `/sdd-change`。
> 约束来源：`spec.md` AC-02～AC-09、AC-23、AC-32；`constitution.md` 12、13。

---

## 1. 工具名与归属

| 项 | 值 |
|---|---|
| 名称 | `present_files`（`ArtifactPresentTool.NAME`，单一常量） |
| 类别 | 工作区工具族，计入 `WorkspaceAccess.READ_TOOLS` |
| 注册条件 | `agent.workspace.artifact-registry.enabled=true` **且** `agent.workspace.enabled=true` |
| 流式 | `supportsStreaming()` 返回 `false`（无增量输出） |

**不加入** `ToolRegistry.PLATFORM_TOOLS`：它需要读取工作区，属于文件族能力，必须受档位与 Agent 白名单约束。

---

## 2. 入参 Schema

```json
{
  "type": "object",
  "properties": {
    "files": {
      "type": "array",
      "items": { "type": "string" },
      "description": "要交付的文件路径, 当前工作区内的相对路径(如 report.md), 不能是绝对路径, 不能包含 .."
    },
    "explanation": {
      "type": "string",
      "maxLength": 512,
      "description": "可选的一句话说明这些文件是什么, 给用户看"
    }
  },
  "required": ["files"]
}
```

- 入参中**不存在** `sessionId` / `workspaceId` / `path`（单数）。多传的键被忽略（AC-23）。
- `files` 元素先 `trim`；空字符串元素视为非法项。

---

## 3. 逐条校验（顺序固定）

| 序 | 校验 | 失败文案（模型可见） | 对应 AC |
|---|---|---|---|
| 1 | 会话已绑定工作区 | `当前会话未绑定空间。请先选择要操作的空间, 再让我读写文件。` | AC-09 |
| 2 | `files` 非空 | `files 不能为空` | AC-06 |
| 3 | `explanation` 长度 ≤ 512（可选字段） | `交付说明过长（上限 512 字符）` | 本契约 |
| 4 | 逐条相对路径清洗（空串、绝对路径、盘符、UNC、**包含 `..`**） | 沿用 `WorkspacePathResolver` 的原始文案 | AC-05 |
| 5 | 归一化（`\`→`/`、消解 `.`、去前导 `./`、折叠重复分隔符）→ 去重 → 计数 ≤ `maxFilesPerCall`（默认 20）；同时校验 `path` 与 `path_key` 均 ≤ 512 字符 | `一次最多交付 <max> 个文件, 当前 N 个` / `路径过长（上限 512 字符）: <path>` | AC-06、AC-07 |
| 6 | `WorkspacePathResolver.resolve(ws, path, READ)`（越界、软链逃逸、deny、档位） | 沿用 `WorkspacePathResolver` 的原始文案 | AC-05 |
| 7 | 目标 `Files.exists` | `文件不存在: <path>` | AC-03 |
| 8 | 目标 `Files.isRegularFile` | `不是普通文件: <path>` | AC-04 |

> **7 必须在 8 之前**：不存在的路径 `isRegularFile` 也返回 false，顺序反了会让"不存在"被报成"不是普通文件"，
> AC-03 与 AC-04 的文案就无法区分。
> **5 必须在 6 之前**：上限按"归一化去重后"的条目数算，计数不依赖路径解析。

**原子性**：先对全部条目跑完 1–8，全部通过才写库；任一条失败 → 0 行写入（AC-02、AC-25）。

**逐条判定文案**（AC-02）：任一条失败时，失败结果按原顺序逐行列出每个路径的判定，例如：

```text
操作失败: 3 个文件中 1 个不合法, 本次未交付任何文件
- report.md: 合法
- ../etc/passwd: 路径越界, 工作区外
- chart.png: 合法
```

---

## 4. 成功返回（模型可见文本）

```text
已交付 3 个文件:
- report.md (12.4 KB)
- chart.png (88.1 KB)
- summary.csv (2.0 KB)
说明: 本次任务的完整报告与图表
[workspace-artifact:3]
```

- 体积用 1 位小数的 KB/MB；`说明` 行仅在传了 `explanation` 时出现。
- **强一致（AC-01）**：`present()` 在一个事务内提交后才返回本文案；因此工具返回成功时，
  紧接着的列表查询必然能读到这些条目，不存在异步落库窗口。
- 末尾标记 `[workspace-artifact:N]` 供前端识别（**不复用** `[workspace-op:]`，否则会被误判为可撤回操作）。
- 失败返回：`操作失败: <原因>`，与 `AbstractWorkspaceTool.run` 的既有约定一致。
- **持久化失败**（AC-26）：写库抛异常 → `操作失败: 产物登记失败, 请稍后重试`；**不得**返回成功文案，
  也不得在异常后补写部分行。

---

## 5. 副作用

- 写 `workspace_artifacts`（N 行，一次事务）。事务失败 → 全部回滚，工具返回失败文案（AC-25、AC-26）。
- upsert 语义：已存在（同 `session_id + path_key`）则刷新 `bytes`、`explanation`、`updated_at`，
  并把 `reverted` **复位为 false**；`id` 与 `first_declared_at` 不变（AC-07）。
- **不写** journal、不复制文件、不改文件、不改回收区、不发审计事件（审计由 Controller 层按需另议，本期不加）。
- 执行线程：工具由 `AgentOrchestrator.executeTools` 同步调用，该链已调度在 `boundedElastic` 上；
  本工具不额外切线程，也**不得**在事件循环上执行（AC-28）。

---

## 6. 配置

| 键 | 代码默认 | yml 默认 | 关闭时 |
|---|---|---|---|
| `agent.workspace.artifact-registry.enabled` | `false` | `true` | 工具不注册；列表回退 journal 推导；不写表 |
| `agent.workspace.artifact-registry.max-files-per-call` | `20` | `20` | — |

---

## 7. 兼容性

- 工具名与参数对齐 WorkBuddy 的 `present_files`，但**语义更窄**：只接受工作区内相对路径，本期不接受 http/https URL。
- 旧会话没有声明记录，工具出现不会回溯历史文件。
