# Tasks: version-inspect V1.1

> 对应 `SPEC-version-inspect-v1.1.md` + `plan-v1.1.md`。3 个任务，按依赖顺序。

---

- [ ] **T1 — 共享判定 + DTO + 版本关联（SC1.1/1.2/1.3/1.7）**
  - Acceptance:
    1. `SessionRewindService.belongsToTurn(entryTs, messageCreatedAt)` / `previewOf(content)` 两个 static 抽好，`rewindFiles` 改用它们且行为不变
    2. `VersionItem` + `messageId` / `messageSeq` / `messagePreview`
    3. `FileVersionService` 注入 `MessageRepository`，每个版本按 `[msg.createdAt-1s, nextMsg.createdAt)` 归轮，找不到轮次填 null/0/null
    4. 列版本/看 diff 仍纯只读
  - Verify: `mvn -o test -Dtest=FileVersionServiceTest,SessionRewindServiceTest`（含抽方法后原有撤回行为回归）
  - Files: `SessionRewindService.java`、`FileVersionDtos.java`、`FileVersionService.java`、`FileVersionServiceTest.java`、`SessionRewindServiceTest.java`（≤5）

- [ ] **T2 — 前端轮次展示 + 撤回按钮（SC1.4/1.5/1.6）**
  - Acceptance:
    1. `turnLabel(seq, preview)` 纯函数 + 单测
    2. `FileVersionList.vue` 版本项显示「第 N 轮 · 摘要」，有 `messageId` 时显示「撤回这一轮」按钮（确认框文案说明会一起撤该轮所有改动与对话）
    3. 点击调 `rewindSession(sessionId, messageId, 'ALL')`，成功后 `reload()` 版本链 + `emit('changed')` 让改动面板刷新
    4. 无 messageId 时不显示按钮、不报错
  - Verify: `npm run test && npm run build`
  - Files: `fileVersions.js`、`fileVersions.test.js`、`FileVersionList.vue`（3）

- [ ] **T3 — 文档同步**
  - Acceptance: `docs/03-设计与实现/03-工作区与本地文件操作设计` 6.4.9 补 V1.1 一句（版本关联轮次 + 复用 rewind，无新恢复逻辑）
  - Verify: 人工核对 + `mvn -o compile -DskipTests`
  - Files: `docs/03-设计与实现/03-工作区与本地文件操作设计.md`

---

## 依赖顺序

T1 → T2 → T3

## 总文件数

修改 8（含 3 测试），新建 0。
