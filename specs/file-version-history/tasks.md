# Tasks: version-inspect

> 对应 `SPEC-version-inspect.md` V1 + `plan.md`。按依赖顺序排列，每任务一次聚焦 session 完成。
> 任务粒度：≤5 文件、带验收条件、带验证命令。

---

- [ ] **T1 — DTO + 版本链服务（SC1/SC2/SC3/SC7）**
  - Acceptance: `FileVersionService.versions(workspace, sessionId, path, selectedOpId)` 从 journal 按 path 过滤、按 seq 升序组装版本链；同 opId 合并取最早；`isCurrent` 为最后成功记录；`contentAvailable` 由 `trash.has()` 判定；带 `version` 时用 `TextDiff.unified` 算上一版→本版的 diff；全程不写 journal/blob/磁盘。
  - Verify: `mvn -o test -Dtest=FileVersionServiceTest`（覆盖：顺序、opId 合并、blob 缺失标注、diff 生成、只读断言）
  - Files: `dto/FileVersionDtos.java`（新）、`workspace/FileVersionService.java`（新）、`test/.../FileVersionServiceTest.java`（新）

- [ ] **T2 — 后端端点（SC4/SC5）**
  - Acceptance: `GET /api/sessions/{id}/files/versions?path=&version=` 走 `ownershipGuard.currentContext().flatMap(ctx -> onBlocking(...))`；先 `requireSession` → `requireOwned` → `resolver.resolve(READ)`；越权 404 与不存在不可区分；越界/.. 返回 400 沿用既有文案；未绑工作区返回空清单。
  - Verify: `mvn -o test -Dtest=FileVersionControllerTest`（覆盖：越权 404、越界 400、正常返回）
  - Files: `controller/SessionWorkspaceController.java`（改，1 个方法）、`test/.../FileVersionControllerTest.java`（新）

- [ ] **T3 — 前端 API + 版本列表组件（SC6）**
  - Acceptance: `fileVersions.js` 封装一个 GET；`FileVersionList.vue` 按 `VersionItem` 渲染列表（序号/时间/类型/当前标记/内容不可用提示），点某版触发 `?version=` 拉 diff 并用现有 diff 口径渲染；`WorkspaceChangePanel.vue` 在文件行展开区挂列表；组件 ≤ 400 行。
  - Verify: `cd frontend && npm run test && npm run build`；人工代码审查 SC6
  - Files: `api/fileVersions.js`（新）、`components/FileVersionList.vue`（新）、`components/WorkspaceChangePanel.vue`（改）、`utils/fileVersions.test.js`（新）

- [ ] **T4 — 文档同步（项目约定）**
  - Acceptance: `docs/03-设计与实现/04-产物管理设计.md` 或对应文档补一句版本历史入口；`docs/03-设计与实现/02-代码地图.md` 补 `FileVersionService`；`docs/README.md` 索引无需改（文件不改）。
  - Verify: 人工核对文档引用；`mvn -o compile -DskipTests` 确认无编译错误
  - Files: `docs/03-设计与实现/02-代码地图.md`、`docs/03-设计与实现/04-产物管理设计.md`

---

## 依赖顺序

T1 → T2 → T3 → T4（T2 依赖 T1 的 Service；T3 依赖 T2 的端点；T4 最后）

## 总文件数

新建 7 / 修改 3，均无超 400 行上限风险。

---

**请批准任务清单；批准后进入 Phase 4 Implement，按 T1→T4 逐任务实现，每完成一个停下来核对。**
