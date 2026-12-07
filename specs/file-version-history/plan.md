# Plan: version-inspect

> 对应 `SPEC-version-inspect.md` V1。只覆盖只读模块；`version-restore` 另走自己的 spec/plan。
> 契约（端点路径、DTO 字段）在人工批准后冻结。

---

## 1. 关键决定

| # | 决定 | 备选 | 为什么 |
|---|---|---|---|
| D1 | 版本链由 `FileVersionService` 从 `journal.read()` 按 path 过滤后**按 seq 升序**生成 | 新建版本表 | journal 已是 append-only 事实源，reverted/failed 状态会被回填；新表要同步两套数据，必然漂移 |
| D2 | 同一 `opId` 多条记录合并为一个版本项，取**最早**那条代表该操作 | 每条记录一个版本 | 递归删除N个文件共用一个 opId，拆开会让「一次操作」在 UI 里变成 N 项 |
| D3 | 版本内容用 `afterSha`，可用性由 `trash.has()` 判定 | 存完整内容进响应 | 内容可能几 MB，列表一次返回十几项会撑爆；前端只在点某版时才取 diff |
| D4 | diff 由后端 `TextDiff.unified` 算好返回 | 前端拿 blob 自己算 | 回收区读取要鉴权和路径解析，放前端等于开一个新读接口；后端已有同一算法 |
| D5 | 单版本 diff 只在 `?version=<opId>` 时计算 | 列表每项都带 diff | 列表首屏要快；diff 是按需操作 |
| D6 | Controller 用 `ownershipGuard.currentContext().flatMap(ctx -> onBlocking(...))` | `Mono.fromCallable + boundedElastic` | 与同文件已有 `/changes` 端点同构，减少风格分叉 |

---

## 2. 数据流

```
GET /api/sessions/{id}/files/versions?path=<rel>&version=<opId>
  └─ ownershipGuard.currentContext()
       └─ onBlocking:
            requireSession(id) → 检查 workspaceId → requireOwned(workspace)
            → resolver.resolve(workspace, path, READ)   // 越界/.. 400，沿用既有文案
            → journal.read(workspace, sessionId)
                 ├─ 过滤 path + status != failed
                 ├─ 按 opId 分组取最早 Entry → 按 seq 升序 → VersionItem 列表
                 └─ isCurrent: 最后一条 successful Entry 的 opId
            → 若带 version:
                 找该 opId 的 Entry → trash.readBlobOrNull(afterSha)
                 → null 则 contentAvailable=false，不返回 diff
                 → 非 null 则 decode → TextDiff.unified(上一版内容, 本版内容)
            → Result.success(VersionList{items, selectedDiff?})
```

**只读保证**：整条链路不调用 `journal.begin/commit/markReverted`、`trash.stash/putBlob/restore`、`fileService.write/edit/delete`。SC7 靠这条约束 + 测试断言落地。

---

## 3. 文件清单

**新建（4）**
| 文件 | 职责 | 行数上限 |
|---|---|---|
| `workspace/FileVersionService.java` | 版本链组装 + 单版 diff | ≤ 200 |
| `dto/FileVersionDtos.java` | `VersionItem` / `VersionList` record | ≤ 100 |
| `test/.../FileVersionServiceTest.java` | 服务层单测 | ≤ 300 |
| `frontend/src/api/fileVersions.js` | 一个 GET 封装 | ≤ 40 |

**修改（1）**
| 文件 | 改动 |
|---|---|
| `controller/SessionWorkspaceController.java` | 加 1 个 GET 端点，风格照 `:268-284` 的 `/changes` |

**前端（2）**
| 文件 | 职责 | 行数上限 |
|---|---|---|
| `frontend/src/components/FileVersionList.vue` | 版本列表 + 单版 diff 展示 | ≤ 350 |
| `frontend/src/components/WorkspaceChangePanel.vue` | 文件行展开处挂列表（最小 diff） | 不增超 400 |

**测试（1）**：`frontend/src/utils/fileVersions.test.js`（格式化 / isCurrent 判定）

---

## 4. DTO 形状（待批准后冻结）

```java
record VersionItem(
    String opId,
    String ts,              // journal 写入时刻 ISO-8601
    String type,            // CREATE / MODIFY / EDIT / DELETE / ...
    String afterSha,
    boolean contentAvailable,  // trash.has(workspace, afterSha)
    boolean isCurrent          // 最后一条 successful Entry
) {}

record VersionList(
    String path,
    List<VersionItem> items,
    TextDiff.Result selectedDiff,  // 仅带 ?version= 时有值
    String selectedOpId
) {}
```

`afterSha` 为空（DELETE）时 `contentAvailable=false`，前端标「删除操作，无内容」。

---

## 5. 风险与缓解

| 风险 | 缓解 |
|---|---|
| journal 某行损坏 | `journal.read()` 已跳过损坏行并 warn；版本链少一项但不伪造 |
| `afterSha` blob 被清理 | `trash.has()` 返回 false → `contentAvailable=false`；不返回空 diff 冒充 |
| 用户对文件做了外部手改 | 本模块只读不比较磁盘；「当前版本」按 OQ3 批准口径实现，UI 不把历史版当现状 |
| 版本列表过长（同文件改 100 次） | V1 先不分页，靠 journal 单会话量级；SC 里不加条数上限（若要加上线前补） |
| 前端 diff 组件与改动面板不一致 | 复用 `TextDiff.Result.lines` 的 `{type, oldNo, newNo, text, skipped}` 口径，由 `FileVersionList.vue` 渲染，不另写 diff 算法 |

---

## 6. 实施顺序与验证检查点

1. **T1 后端 DTO + Service**：`FileVersionDtos` + `FileVersionService` + `FileVersionServiceTest`
   - Checkpoint：`mvn -o test -Dtest=FileVersionServiceTest` 通过；SC1/SC2/SC3/SC7 有断言
2. **T2 后端端点**：`SessionWorkspaceController` + `FileVersionControllerTest`
   - Checkpoint：SC4（越权 404）、SC5（越界 400）有测试
3. **T3 前端 API + 组件**：`fileVersions.js` + `FileVersionList.vue` + `WorkspaceChangePanel.vue` 挂载 + 单测
   - Checkpoint：`npm run test && npm run build`；SC6 通过代码审查确认（无 E2E）

每步完成人工过一次再进入下一步。

---

## 7. Open Questions 落到计划的影响

- OQ1（ts 口径）：计划已按 **journal 写入时刻**写；若批准时改口径，只动 `VersionItem.ts` 的赋值处。
- OQ2（diff 位置）：计划已按 **后端算** 写；若改前端算，D4/D5 与 T1/T3 工作量对调，需重新批准。
- OQ3（当前版本定义）：计划已按 **最后一条 successful Entry** 写；若改成磁盘 sha 匹配，Service 要多读一次磁盘文件算 sha，T1 增加一条测试。

---

**请批准计划或指出要改的 D/OQ 决定；批准后进入 Phase 3 Tasks。**
