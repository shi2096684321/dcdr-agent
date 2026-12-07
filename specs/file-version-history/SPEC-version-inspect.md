# Spec: version-inspect — V1

Status: proposed
Module id: `version-inspect`（见 `capability-map.md`）
依赖：无

---

## ASSUMPTIONS I'M MAKING

1. 版本范围 = **单会话内、单文件路径**；不跨会话、不跨工作区聚合。
2. 数据来源 = **现有 journal + 回收区快照**，不建新表、不新增快照存储。
3. 「版本」= journal 里该路径的一条带 `path` 的 `Entry`；同一个 `opId` 的多条记录（递归删除）合并为一个版本项。
4. 版本内容优先取该条 `afterSha` 的 blob；`afterSha` 为空（DELETE）或 blob 已清理时标注 `contentAvailable=false`，不伪造内容。
5. 归属校验沿用 `OwnershipGuard` + `requireOwned`，越权与不存在统一 404。
6. 前端入口在 `WorkspaceChangePanel` 已展开的文件行里，不新开页面。

以上任何一条不对请纠正——它们决定接口形状和前端落点。

---

## 1. Objective

用户在对话里让 agent 反复改同一个文件，今天只能看到「一行净变化 + 一份最新 diff」，看不到改过几版。
本能力让用户**看到这个文件在本会话里的版本链，并能逐版查看当时的 diff**，纯只读，不改文件。

用户故事：
- US1 我在改动面板展开一个文件，能看到它在本会话改过几版，每版的时间、操作类型、是否当前版本。
- US2 我点某版，能看到那一版相对上一版的 diff，确认它是不是我要的。
- US3 某个版本的快照已被清理时，界面明确说「内容不可用」，不给我空白页。

## 2. Commands

```powershell
$env:JAVA_HOME='D:\program\back-end\java\jdk\jdk17'
$env:PATH="D:\program\back-end\java\jdk\jdk17\bin;$env:PATH"
$mvn='C:\Users\86173\.m2\wrapper\dists\apache-maven-3.9.3-bin\6actqn1ngkbj8g7k704ro02jj7\apache-maven-3.9.3\bin\mvn.cmd'
& $mvn -o test -Dtest=FileVersionServiceTest,FileVersionControllerTest
cd e:\program\back-end\dcdr-agent\frontend; npm run test; npm run build
```

## 3. Project Structure

- 新增 `src/main/java/com/dcdr/agent/workspace/FileVersionService.java`（只读：journal → 版本链 + diff）
- 新增 `src/main/java/com/dcdr/agent/dto/FileVersionDtos.java`（`VersionItem` / `VersionList`）
- 修改 `src/main/java/com/dcdr/agent/controller/SessionWorkspaceController.java`（1 个 GET 端点）
- 新增 `src/test/java/com/dcdr/agent/workspace/FileVersionServiceTest.java`
- 新增 `frontend/src/api/fileVersions.js`
- 新增 `frontend/src/components/FileVersionList.vue`（版本列表 + 单版 diff）
- 修改 `frontend/src/components/WorkspaceChangePanel.vue`（展开行内挂列表）
- 新增 `frontend/src/utils/fileVersions.test.js`

## 4. Code Style

Java 17 + WebFlux；Controller 返回 `Mono<Result<...>>`，阻塞调用走已有 `onBlocking(...)`；
统一 `Result` / `BusinessException`；路径经 `WorkspacePathResolver`；
diff 复用 `WorkspaceChangeService` 的 `TextDiff.unified` 口径，不写第二套；
注释写「为什么」。前端 Vue 3 `<script setup>`，API 放 `api/`，组件 ≤ 400 行。

## 5. Testing Strategy

- `FileVersionServiceTest`：版本链按 seq 升序、同 opId 合并、blob 缺失标注、diff 生成、越权 404。
- `FileVersionControllerTest`：端点参数校验与归属。
- `fileVersions.test.js`：版本链格式化与「当前版本」判定。
- 不做浏览器 E2E（本机无 PG，沿用项目口径）。

## 6. Boundaries

- **Always do**：归属校验先于路径；内容不可用时明示；只读，不动磁盘。
- **Ask first**：版本判据变更（如把 DELETE_LINK 算可恢复版本）；跨会话聚合。
- **Never do**：不建表/不新建快照；不伪造缺失内容；不写第二套 diff 算法；不把历史版本当文件现状展示。

## 7. Success Criteria

- SC1 `GET /api/sessions/{id}/files/versions?path=<relPath>` 返回 `VersionList`：按 seq 升序，每项含 `opId / ts / type / afterSha / contentAvailable / isCurrent`。
- SC2 同一 `opId` 的多条记录只出一个版本项。
- SC3 传 `?version=<opId>` 时返回该版相对上一版的 diff（复用 `TextDiff` 口径）；内容不可用时不返回伪造 diff。
- SC4 越权访问返回 404，与不存在不可区分。
- SC5 路径不在工作区（越界 / `..`）返回 400，沿用 `WorkspacePathResolver` 文案。
- SC6 前端改动面板展开文件后显示版本列表，点某版显示 diff，内容不可用时给明确提示。
- SC7 本模块全部端点为只读：调用后 journal 行数、回收区 blob 数、磁盘文件内容均不变。

## 8. Out of Scope (Deferred)

- 恢复到某版 —— 属 `version-restore` 模块。
- 跨会话/跨工作区版本聚合。
- 任意两版对比（v1 ↔ v3）—— 本版只做「某版相对上一版」。
- 二进制文件的版本 diff —— 只列版本、标注不可 diff。

## 9. Open Questions

1. 版本的 `ts` 用 journal 写入时刻，还是关联的消息时间？（倾向 journal，更准）
2. diff 由后端算好返回，还是前端拿内容自己算？（倾向后端复用 `TextDiff`，避免前端拿 blob 的鉴权复杂度）
3. 「当前版本」= 最后一个 successful `Entry`，还是磁盘当前内容 sha 对应的版本？（若用户手改过，两者不一致）

---

**请批准或指出要改的 Assumption / SC；批准后进入 Phase 2 Plan。**
