---
name: "playwright"
description: "Use when the task requires automating a real browser from the terminal (navigation, form filling, snapshots, screenshots, data extraction, UI-flow debugging) via `playwright-cli` or the bundled wrapper script."
---

<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->

# playwright

在终端驱动真实浏览器：打开页面 → `snapshot` 取元素 ref → 点按 / 填表 → 截图，用于 UI 流程调试与回归。
调 `playwright-cli`（本机已全局装 v0.1.25），加 `--browser=chrome` 走系统 Chrome，不必下载 Chromium。
默认不写 `@playwright/test` 测试文件；`snapshot` 结果落在 `.playwright-cli/`，要 `cat` 才看得到 ref。

**完整规范**：`dev-skills/vendor/playwright/SKILL.md` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。

**本项目适配层**：`dev-skills/vendor/playwright/PROJECT.md` —— 上游口径与本项目的差异、已由工具强制的护栏。执行前必须一起读，否则会按上游的 React 口径产出错误结论。
