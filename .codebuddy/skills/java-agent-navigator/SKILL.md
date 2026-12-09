---
name: "java-agent-navigator"
description: "Navigates the java-agent codebase via the project code map (docs/03-设计与实现/02-代码地图.md) to locate classes, modules, links, and configs without full-repo searches. Invoke FIRST when the user asks about any code location, module responsibility, call chain, or config key in this project."
---

<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->

# java-agent-navigator

回答「XX 在哪 / 怎么实现 / 调用链是什么」之前，先读 `docs/03-设计与实现/02-代码地图.md` 定位，再局部 Read / 精确 Grep。
地图已覆盖包结构、核心链路、配置键 —— 有它就不该全库搜索。
产出：带文件路径（必要时行号）的定位结果；地图与代码不符时以代码为准，并提醒更新地图。

**完整规范**：`dev-skills/java-agent-navigator.md` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。
