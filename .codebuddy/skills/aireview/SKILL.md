---
name: "aireview"
version: "1.0.0"
description: "按石准团队的评审口径审查代码改动，输出分级问题清单和可执行改法。触发词：aireview、/aireview、代码评审、帮我 review、审查改动、提交前检查、看看这次改的有没有问题。"
---

<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->

# aireview

回答「**这次改动能不能合**」：先定范围（用户没指定就看 `git diff HEAD`），再按项目基准判风险，输出三段 —— 结论 / 阻断项 / 建议项。
每条问题带 `文件:行号` 与可执行的改法；不评格式偏好，不写「建议多写注释」这类落不了地的评语。

**完整规范**：`dev-skills/aireview.md` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。
