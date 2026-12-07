# Capability Map: 文件版本历史

> Phase 0 产出。2026-12-05 修订：砍掉 `version-restore` 模块——用户心智是「撤回某一次对话」，
> 现有 `SessionRewindService.rewind` 已实现该语义，不需要单文件、按版本的写操作。

## 模块表

| Module id | 职责 | Depends on |
|---|---|---|
| `version-inspect` | 按会话 + 文件路径列出版本链；查看某版相对上一版的 diff；标注内容可用性；(V1.1 新增) 把版本关联到产生它的对话轮次，提供「撤回这一轮」入口 | — |

## 为什么不再拆 restore

- 用户操作语义是「撤回这次对话 → 恢复到该轮之前」，不是「把某文件恢复到某版本」。
- 现有消息气泡上的「撤回」已经调用 `SessionRewindService.rewind(sessionId, messageId, scope)`，
  以消息为锚点把该轮及之后的文件、消息、记忆一起退回（见代码事实）。
- 真正缺的不是「恢复机制」，而是**从版本列表能找到对应轮次并触发已有 rewind**——
  这是 `version-inspect` 的展示增量，不是新的写能力。

## 文件落点

- `specs/file-version-history/SPEC-version-inspect.md`（V1 已实现）
- `specs/file-version-history/SPEC-version-inspect-v1.1.md`（本轮 delta：关联轮次 + 撤回入口）

---

**模块边界已按用户选择收敛为单一模块，delta spec 随之产出。**
