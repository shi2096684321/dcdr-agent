在终端驱动真实浏览器：打开页面 → `snapshot` 取元素 ref → 点按 / 填表 → 截图，用于 UI 流程调试与回归。
调 `playwright-cli`（本机已全局装 v0.1.25），加 `--browser=chrome` 走系统 Chrome，不必下载 Chromium。
默认不写 `@playwright/test` 测试文件；`snapshot` 结果落在 `.playwright-cli/`，要 `cat` 才看得到 ref。
