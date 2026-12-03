---
name: "release-notes"
version: "1.0.0"
description: "约定本项目每次版本发布时，必须按统一格式生成发布说明文件。触发场景：用户要求发布版本、生成 Release Notes、打版本 tag 时。"
---

<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->

# release-notes

文件名固定 `RELEASE-v<主>.<次>.<修订>.md`，章节固定（核心特性 / 技术栈 / 快速开始 / 升级说明）。
规划文档转「已发布」时同样走这套，不能只在文档里改个状态就算发布；产出是可直接对外发的 markdown。

**完整规范**：`dev-skills/release-notes.md` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。
