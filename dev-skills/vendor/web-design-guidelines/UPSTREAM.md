# 来源与更新说明（第三方技能，勿在此目录内改规则）

本目录是 **vercel-labs/agent-skills 的原样快照**，逐字节未改动。改规则请提 PR 给上游，
本项目与上游的差异写在同目录的 `PROJECT.md`（Vue 3 映射表）。

| 项 | 值 |
|---|---|
| 上游仓库 | https://github.com/vercel-labs/agent-skills |
| 路径 | `skills/web-design-guidelines/` |
| 拉取 commit | `5a37a6329fbad3666c3207392a6a7c0110e92efb`（2026-11-20） |
| 拉取日期 | 2026-11-27 |
| 包含文件 | `SKILL.md`、`references/command.md` |

## 规则本体是嵌套快照

`references/command.md` 本身又是**另一份上游文件**的快照 —— 它来自
[`vercel-labs/web-interface-guidelines`](https://github.com/vercel-labs/web-interface-guidelines)
的 `command.md`，由 SKILL.md 钉在 commit `434b7f91` 上，并声明了 SHA-256：

```
d246b026f4f29b5823a9cc857f9edf3d2507002e055e32040cadeaf3b38e0234
```

2026-11-27 实测该哈希**与文件一致**（`sha256sum references/command.md`），说明快照完整。

## 为什么不改它的规则

一旦改动，上面的哈希就失效，既看不出改了什么，也无法判断上游是否已修掉。本项目与上游的
差异统一写在同目录的 `PROJECT.md`（Vue 3 + Element Plus 的映射表）。

## 如何升级

```bash
# 1. 看上游最新 commit
gh api repos/vercel-labs/agent-skills/commits/main --jq .sha

# 2. 重新拉取本目录（两条路径都要）
#    skills/web-design-guidelines/SKILL.md
#    skills/web-design-guidelines/references/command.md

# 3. 校验新快照的哈希，并同步更新上面表格里的 commit 与日期
sha256sum references/command.md

# 4. 重新生成各工具的壳
node tools/sync-skills.mjs
```

## 规则集的实际适用面

`command.md` 里约 120 条规则，其中约 1/5 是 React / Next.js 专属（`<Link>`、`nuqs`、
`suppressHydrationWarning`、`focus-visible:ring-*` 等），Vue 项目需要按
同目录 `PROJECT.md` 的映射表换算后再判。
