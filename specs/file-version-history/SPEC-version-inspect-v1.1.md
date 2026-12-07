# Spec Delta: version-inspect V1.1 — 版本关联轮次 + 撤回入口

Status: proposed
Mode: Delta（基于 `SPEC-version-inspect.md` V1，已实现）
Module id: `version-inspect`
基线：`SPEC-version-inspect.md` + 已落盘的 `FileVersionService` / `FileVersionList.vue`

---

## ASSUMPTIONS I'M MAKING

1. **不写任何新的恢复逻辑**。用户点「撤回这一轮」直接调现有 `rewindSession(sessionId, messageId, 'ALL')`——文件 + 消息 + 记忆一起退，是既有语义。
2. 版本 → 轮次的关联口径**复用 `SessionRewindService.rewindFiles` 的时间边界判定**：journal 条目 `ts >= 用户消息 createdAt - 1s` 且 `< 下一条用户消息 createdAt` 归该轮。同一口径抽成共享方法，两处不能各写一份。
3. `VersionItem` 新增 `messageId` / `messageSeq` / `messagePreview`（用户可能看不懂 opId，显示「第 N 轮：问题摘要」更直观）。
4. 一个版本找不到所属轮次（老会话、消息被清过、时间对不上）时 `messageId=null`，前端**不显示撤回按钮**，不报错。
5. 撤回按钮只在「已绑定工作区 + 该版本可撤回」时可用；撤回后版本链和改动面板一起刷新（复用现有刷新链路）。
6. 本 delta 不改变 V1 的任何只读约束：列版本/看 diff 仍不写状态；只有用户主动点撤回才走写操作。

以上任何一条不对请纠正——尤其第 2 条（关联口径）决定实现要不要动 `SessionRewindService`。

---

## 1. Objective

V1 让用户看到了文件的版本链，但用户看的是 `v1/v2/v3` + 时间戳，跟自己的提问对不上。
用户的心智是「我那次让它改文件是哪一轮、我要撤那一轮」。V1.1 把版本挂到**对话轮次**上，并提供「撤回这一轮」入口，复用已有的整轮撤回能力。

用户故事：
- US1 我在版本列表里看到「第 3 轮：帮我加个页脚」，知道这一版是哪次对话产生的。
- US2 我点这一版的「撤回这一轮」，文件、消息、记忆一起退到那轮之前——跟消息气泡上的「撤回」效果完全一致。
- US3 某版找不到对应轮次，我不看到撤回按钮，也不会报错。

## 2. Commands

```powershell
$env:JAVA_HOME='D:\program\back-end\java\jdk\jdk17'
$env:PATH="D:\program\back-end\java\jdk\jdk17\bin;$env:PATH"
$mvn='C:\Users\86173\.m2\wrapper\dists\apache-maven-3.9.3-bin\6actqn1ngkbj8g7k704ro02jj7\apache-maven-3.9.3\bin\mvn.cmd'
& $mvn -o test -Dtest=FileVersionServiceTest,FileVersionControllerTest,SessionRewindServiceTest
cd e:\program\back-end\dcdr-agent\frontend; npm run test; npm run build
```

## 3. Project Structure

- 修改 `src/main/java/com/dcdr/agent/dto/FileVersionDtos.java`（`VersionItem` +3 字段）
- 修改 `src/main/java/com/dcdr/agent/workspace/FileVersionService.java`（注入 `MessageRepository`，关联轮次）
- 修改 `src/main/java/com/dcdr/agent/workspace/SessionRewindService.java`（抽出共享的时间边界判定方法，本体继续用它）
- 修改 `src/test/java/com/dcdr/agent/workspace/FileVersionServiceTest.java`（关联正确/找不到轮次）
- 修改 `frontend/src/components/FileVersionList.vue`（显示轮次摘要 + 撤回按钮）
- 修改 `frontend/src/utils/fileVersions.js` + `.test.js`（轮次文案）

## 4. Code Style

Java 17 + WebFlux；共享判定方法命名表达意图（如 `belongsToTurn(entryTs, messageCreatedAt)`），注释写「为什么 ±1 秒」；
抽方法时**不改 rewind 行为**（coding-manual 4.1：搬家不改行为）；
前端按钮文案与消息气泡的「撤回」一致，点击前给确认提示（与 `MessageActions` 同口径）。

## 5. Testing Strategy

- `FileVersionServiceTest`：版本正确关联到轮次、跨轮版本不串、找不到轮次时 messageId=null。
- `SessionRewindServiceTest`：抽出共享方法后原有撤回测试全绿（行为不漂移）。
- `fileVersions.test.js`：轮次摘要文案。
- 不做浏览器 E2E。

## 6. Boundaries

- **Always do**：关联口径与 rewind 共用一份；找不到轮次就不显示按钮；撤回前确认。
- **Ask first**：改撤回范围（FILES/ALL）；改时间边界口径；让单文件也能撤。
- **Never do**：不写第二套回退逻辑；不让版本列表的「撤回」与消息气泡的「撤回」行为不一致；不在列版本时写状态。

## 7. Success Criteria（本 delta 新增）

- SC1.1 `VersionItem` 含 `messageId` / `messageSeq` / `messagePreview`，按版本所属轮次填充。
- SC1.2 版本 `ts` 落在某用户消息 `createdAt - 1s` 与该消息下一条用户消息 `createdAt` 之间时，归属该轮；边界口径与 `rewind` 一致（共享方法单一真值源）。
- SC1.3 找不到所属轮次时三个字段为空/0，前端不显示撤回按钮、不报错。
- SC1.4 前端版本项显示「第 N 轮 · <问题摘要>」而非裸 opId。
- SC1.5 点「撤回这一轮」调用 `rewindSession(sessionId, messageId, 'ALL')`，效果与消息气泡上的「撤回」一致（文件 + 消息 + 记忆一起退）。
- SC1.6 撤回后版本链与改动面板刷新，被撤的轮次及之后不再出现在版本链。
- SC1.7 V1 的只读约束不变：仅列版本/看 diff 时，journal/blob/磁盘均不变。

## 8. Out of Scope (Deferred)

- 单文件、单版本的「恢复到某版」——用户心智不是这个，砍掉。
- 「只撤中间某一轮、保留后续」——现有 rewind 语义是撤该轮及之后全部，本 delta 不改。
- 跨会话轮次关联。
- 恢复动作本身可再撤回外的任何新写能力。

## 9. Open Questions

1. 轮次摘要取用户消息内容前 40 字（与 `Checkpoint.preview` 一致）——直接复用 `checkpoints` 接口的数据，还是让版本接口自己算？（倾向 Service 内复用同一格式化方法）
2. 一个轮次改了多个文件时，版本列表里每个文件的版本都挂同一 messageId——撤回按钮点任意一个都撤整轮，是否符合预期？（按你的选择「现有 rewind 够用」，应是）

---

**请批准或指出要改的 Assumption / SC；批准后进入 Phase 2 Plan。**
