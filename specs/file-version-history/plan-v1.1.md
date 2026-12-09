# Plan: version-inspect V1.1 — 版本关联轮次 + 撤回入口

> 对应 `SPEC-version-inspect-v1.1.md`。只做展示增量 + 复用现有 rewind，不写任何新恢复逻辑。

---

## 1. 关键决定

| # | 决定 | 备选 | 为什么 |
|---|---|---|---|
| D1 | 时间边界判定抽成 `SessionRewindService.belongsToTurn(entryTs, messageCreatedAt)` 静态方法，`rewindFiles` 与 `FileVersionService` 共用 | 两处各写一份 ±1s | 口径漂移的后果是「版本说属第 3 轮、撤回却退到第 4 轮」，用户会直接失去信任 |
| D2 | 轮次摘要复用 `Checkpoint.preview` 的格式化（前 40 字 + `…`）抽成 `SessionRewindService.previewOf(content)` | 版本接口另写一套 | 同一个用户消息在两处显示不同摘要，看起来像两个不同的问题 |
| D3 | `FileVersionService` 注入 `MessageRepository`，只取用户消息（`findBySessionIdOrderBySeqAsc`）按 seq 排 | 复用 `/checkpoints` 接口 | 那是 Controller 层 DTO；Service 直接读 Repository 更短，且同一会话的消息列表本来就要按 seq 用 |
| D4 | 版本按 `ts` 落入 `[msg.createdAt - 1s, nextMsg.createdAt)` 归轮；第一个用户消息之前归「无轮次」 | 按 journal 顺序硬配对 | 时间口径与 rewind 一致（D1）；消息可能跨轮、工具调用可能延后 |
| D5 | 前端「撤回这一轮」直接调现有 `rewindSession(..., 'ALL')`，带确认框（与 `MessageActions.onRewind` 同文案口径） | 新写单文件恢复端点 | 用户选择"现有 rewind 够用"；零新写逻辑 |
| D6 | 找不到轮次时三个字段为空，`FileVersionList` 不渲染撤回按钮，也不显示「第 N 轮」 | 显示「未知轮次」+ 可点 | 老会话数据对不上时，给一个点了会报错的按钮比不显示更糟 |

---

## 2. 数据流

```
GET /files/versions?path=...
  → FileVersionService.versions()
       ├─ journal.read() → 按 path 过滤、按 opId 合并（V1 已有）
       ├─ messageRepository.findBySessionIdOrderBySeqAsc(sessionId) → 用户消息列表
       └─ 每个版本 Entry:
            ts → 找所属用户消息区间（belongsToTurn + 下一条消息边界）
                 ├─ 找到 → messageId / messageSeq / previewOf(content)
                 └─ 找不到 → null / 0 / null
  → VersionItem 多三个字段返回

前端 FileVersionList:
  版本项显示「第 N 轮 · <preview>」
  有 messageId → 显示「撤回这一轮」按钮（确认框）
  点击 → rewindSession(sessionId, messageId, 'ALL') → 刷新版本链 + emit('changed') 让改动面板刷新
```

---

## 3. 文件清单

**修改（6）**
| 文件 | 改动 |
|---|---|
| `workspace/SessionRewindService.java` | + `belongsToTurn` / `previewOf` 两个 static；`rewindFiles` 改用共享方法（行为不变） |
| `dto/FileVersionDtos.java` | `VersionItem` +3 字段 |
| `workspace/FileVersionService.java` | + `MessageRepository` 注入，关联轮次 |
| `frontend/src/components/FileVersionList.vue` | 显示轮次摘要 + 撤回按钮 + 确认 + 刷新 |
| `frontend/src/utils/fileVersions.js` | + `turnLabel(seq, preview)` |
| `docs/03-设计与实现/03-工作区与本地文件操作设计.md` | 6.4.9 补一句 V1.1 轮次关联 |

**测试（3）**
| 文件 | 覆盖 |
|---|---|
| `test/.../FileVersionServiceTest.java` | 关联正确/跨轮不串/找不到轮次 |
| `test/.../SessionRewindServiceTest.java` | 抽方法后原撤回行为全绿（回归） |
| `frontend/src/utils/fileVersions.test.js` | `turnLabel` 文案 |

---

## 4. 关联算法（伪码）

```java
List<MessageEntity> userMsgs = messages.stream().filter(m -> "user".equals(m.getRole())).toList();
for (VersionItem v : versions) {
    Instant ts = Instant.parse(v.ts());
    for (int i = 0; i < userMsgs.size(); i++) {
        MessageEntity m = userMsgs.get(i);
        Instant start = toInstant(m.getCreatedAt()).minusSeconds(1);
        Instant end = i + 1 < userMsgs.size() ? toInstant(userMsgs.get(i+1).getCreatedAt()) : Instant.MAX;
        if (!ts.isBefore(start) && ts.isBefore(end)) {
            v.setTurn(m.getId(), m.getSeq(), previewOf(m.getContent()));
            break;
        }
    }
    // 都不匹配 → messageId=null, 前端不显示按钮
}
```

`belongsToTurn` 只封装 `!ts.isBefore(start)` 这一个判定，边界（下一条消息）由调用方给——保持 `rewindFiles` 只用「>= boundary」的原语义不变。

---

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| 抽方法改坏 rewind | 只抽纯判定，不碰 `applyEarliest`；`SessionRewindServiceTest` 全量回归（D1） |
| 版本时间与消息时间跨秒 | 沿用 ±1s 口径（D1） |
| 用户消息被清过/老会话 | messageId=null，不显示按钮（D6） |
| 一个轮次多文件都显示撤回按钮 | 每个按钮都撤整轮，与消息气泡一致；确认框写明「会一起撤回这一轮的所有改动和对话」 |
| 撤回后前端版本链刷新时机 | 复用现有 `emit('changed')` 与 `store.load(force)`，不新造刷新链路 |

---

## 6. 实施顺序与检查点

1. **T1 后端共享方法 + DTO + Service 关联**
   - Checkpoint：`mvn -o test -Dtest=FileVersionServiceTest,SessionRewindServiceTest` 全绿；SC1.1–1.3、SC1.7
2. **T2 前端轮次展示 + 撤回按钮**
   - Checkpoint：`npm run test && npm run build`；SC1.4–1.6
3. **T3 文档同步**
   - Checkpoint：`docs/03-设计与实现/03-工作区与本地文件操作设计` 6.4.9 补 V1.1 说明；编译通过

每步人工过一次再进入下一步。

---

**请批准计划或指出要改的 D 决定；批准后进入 Phase 3 Tasks。**
