# 来源与更新说明（第三方技能）

本目录是 **openai/skills 的原样快照**，文件内容未改动。本项目与上游的差异写在 `PROJECT.md`。

| 项 | 值 |
|---|---|
| 上游仓库 | https://github.com/openai/skills |
| 路径 | `skills/.curated/playwright/` |
| 拉取 commit | `49f948faa9258a0c61caceaf225e179651397431`（2026-06-24） |
| 拉取日期 | 2026-11-27 |
| 已保留 | `SKILL.md`、`references/cli.md`、`references/workflows.md`、`scripts/playwright_cli.sh`、`LICENSE.txt`、`NOTICE.txt` |
| 未保留 | `assets/`（两张展示图，无功能作用）、`agents/openai.yaml`（Codex 专属清单，本环境不读） |

## 它其实是 Microsoft playwright-cli 的派生版

`NOTICE.txt` 写明本技能源自 `microsoft/playwright-cli` 的 `skills/playwright-cli/SKILL.md`，
Apache-2.0。`scripts/playwright_cli.sh` 的全部作用就是：

```bash
npx --yes --package @playwright/cli playwright-cli "$@"
```

**所以它不提供新能力**，只是免去全局安装的一层包装。本机已全局装了 `playwright-cli`
（见 `PROJECT.md`），且 CodeBuddy 侧另有一个更完整的同名技能（300 行命令参考），
**优先用那个；本目录作离线参考与本机异常时的兜底。**

## 如何升级

```bash
gh api repos/openai/skills/commits/main --jq .sha    # 换新 commit
# 重新拉取上述 6 个文件，更新本表的 commit 与日期
node tools/sync-skills.mjs
```
