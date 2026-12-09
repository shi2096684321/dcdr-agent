# validation.md —— Agent 产物交付（显式声明）

> Phase 5 产出。**只记录真实跑过的命令与真实输出。** 未跑的就是未跑，跳过就写跳过。
> 环境：Windows 11 / JDK 17.0.17（`D:\app\jdk17`）/ Maven 3.9.0 / Node 26.13.1。
> 时间：2026-12-03。

---

## 1. 命令与结果

| 命令 | 结果 |
|---|---|
| `mvn -q -o compile -DskipTests` | 通过 |
| `mvn -o test`（全量） | `Tests run: 1152, Failures: 0, Errors: 0, Skipped: 2` |
| `mvn -o test -Dtest=ArtifactRegistryServiceTest` | 14/14 通过 |
| `mvn -o test -Dtest=WorkspaceArtifactServiceTest` | 11/11 通过 |
| `mvn -o test -Dtest=ArtifactPresentToolTest` | 7/7 通过 |
| `mvn -o test -Dtest=ArtifactPathPolicyTest` | 10/10 通过 |
| `mvn -o test -Dtest=WorkspaceAccessTest` | 8/8 通过 |
| `cd frontend && npm run lint` | 通过（ESLint + Stylelint） |
| `cd frontend && npm run test` | 80/80 通过 |
| `cd frontend && npm run build` | 通过（29.77s） |
| `mvn -o test -Dtest=WorkspaceArtifactPgIT` | **5/5 通过**（真实 PostgreSQL，84s） |

**真实 PG 环境**：`local` profile 的数据源是 `jdbc:postgresql://desktop-53p6qfs.tail9db4db.ts.net:5432/dcdr_agent`
（Tailscale 主机），**不是**本机 docker 容器 `dcdr-agent-pg`。容器里只有 1 workspace / 3 users 的旧数据，
本次验证没有写它。`WorkspaceArtifactPgIT#usesRealPostgres` 会断言协议是 `jdbc:postgresql` 且
`information_schema` 里存在 `workspace_artifacts`，防止以后退化成 H2 替身。

**跳过的 2 例**：`ArtifactRegistryServiceTest#rejectsSymlinkEscape` / `#allowsSymlinkInside`
—— Windows 普通权限下 `Files.createSymbolicLink` 抛 `IOException`，用例内 `assumeTrue(false)` 主动跳过。
Linux/管理员环境会真实执行。

**期间修的一处既有失败**：`V40SchemaMigrationTest` 执行 `v4.0_schema.sql` 时缺 `knowledge_bases` 表
（脚本末尾有 `ALTER TABLE knowledge_bases ...`，测试只补了 sessions/workspaces/messages/user_model_configs）。
该失败在本次改动前就存在（`git show HEAD:docs/sql/v4.0_schema.sql` 末尾即有该 ALTER），已补一行最小建表，非本次功能代码。

---

## 2. AC 覆盖矩阵

| AC | 证据（测试方法） | 状态 |
|---|---|---|
| AC-01 | `ArtifactRegistryServiceTest#presentCommitsBeforeReturn` | 已证 |
| AC-02 | `#batchRejectedWhenAnyInvalid` | 已证 |
| AC-03 | `#rejectsMissingFile` | 已证 |
| AC-04 | `#rejectsDirectory` | 已证 |
| AC-05 | `#rejectsSymlinkEscape`（跳过）/ `#allowsSymlinkInside`（跳过）；相对路径登记由 `#presentCommitsBeforeReturn` 间接证明 | **部分未证**（Windows 跳过） |
| AC-06 | `ArtifactPathPolicyTest#enforcesLimit,#limitCountsUniqueOnly`；`ArtifactRegistryServiceTest#rejectsOverLimit` | 已证 |
| AC-07 | `#dedupesNormalizedPathKeepingId`（`republishKeepsId`）；`ArtifactPathPolicyTest#dedupeKeepsFirstForm` | 已证 |
| AC-08 | `ArtifactRegistryServiceTest#allowsUnchangedExistingFile` | 已证 |
| AC-09 | `ArtifactPresentToolTest#noWorkspaceReturnsGuidance` | 已证 |
| AC-10 | `WorkspaceArtifactServiceTest#listReturnsDeclarationsOnly` | 已证 |
| AC-11 | `#revertedEntryStillVisible`（`listReturnsDeclarationsOnly` 中撤回项保留）；前端 `ArtifactCard` 显示"已撤销" | 后端已证；前端仅代码审查 |
| AC-12 | `#missingFileMarkedNotExists`（`listReturnsDeclarationsOnly` 断言 `exists=false`）；前端显示"文件已不存在" | 后端已证；前端仅代码审查 |
| AC-13 | `#listReturnsDeclarationsOnly`（未声明的 `undeclared.md` 不出现） | 已证 |
| AC-14 | `WorkspaceChangeServiceTest` 15 例全绿（未改生产代码） | 已证 |
| AC-15 | `#truncatesAt200` / `#filtersByWindow` | 已证 |
| AC-16 | `#workspaceListDedupesByPathKey` | 已证 |
| AC-17 | `WorkspaceExportServiceTest` 15 例全绿（未改导出生产代码） | 已证 |
| AC-18 | 未新增用例；`WorkspaceExportService` 未改动，缺失文件路径行为未专门验证 | **未证** |
| AC-19 | `ArtifactPresentToolTest#notRegisteredWhenDisabled`（注解断言）；`WorkspaceArtifactServiceTest#fallsBackToJournalWhenDisabled` | 部分已证（未启动容器验证 Bean 不注册） |
| AC-20 | `WorkspaceArtifactServiceTest#declarationsSurviveDisableEnable` | 已证 |
| AC-21 | `WorkspacePropertiesTest#artifactRegistryDisabledByDefault,#shippedYamlEnablesIt` | 已证 |
| AC-22 | 未新增控制器测试；归属校验沿用既有 `requireOwned` | **未证** |
| AC-23 | `ArtifactPresentToolTest#ignoresOwnershipParams` | 已证 |
| AC-24 | `WorkspaceArtifactPgIT#persistsOnRealPostgres`（真实 PG 写入后另起查询读到） | 已证 |
| AC-25 | `WorkspaceArtifactPgIT#rollsBackWithOuterTransaction`（外层事务抛异常 → 0 行）+ `#rejectsBeforeWriting` | 已证 |
| AC-26 | `#dbFailureReturnsFailureText` | 已证 |
| AC-27 | `WorkspaceArtifactServiceTest#sessionQueryIndependentOfOtherSessions` | 已证 |
| AC-28 | `ArtifactPresentToolTest#runsOnCallerThread` | 已证（工具不自行切线程） |
| AC-29 | 见第 1 节命令 | 已证 |
| AC-30 | 文档已改：`docs/02-版本规划/V4.0-规划` §8、18.2.4、`docs/03-设计与实现/04-产物管理设计` §2/§3/§4、`docs/29` 指针页、`docs/03-设计与实现/02-代码地图:89`、`docs/README:43` | 已证 |
| AC-31 | `ArtifactRegistryServiceTest#storesExplanation` | 已证 |
| AC-32 | `#withdrawIsIdempotentAndCapped` | 后端已证；**前端无撤回入口** |
| AC-33 | `#redeclareResetsReverted` | 已证 |

---

## 3. 未完成 / 未验证项（必须如实保留）

1. **控制器撤回端点无自动化测试（AC-22、AC-32 的 HTTP 层）**：端点已实现并通过编译，
   但 `SessionArtifactControllerTest` 未创建。归属校验逻辑照抄现有 `/artifacts`，
   风险低但不是"已验证"。建议补一个 `@WebFluxTest` 或用 `tests/api-smoke.mjs` 覆盖。
3. **前端撤回入口未接线（AC-32）**：`api/workspaces.js` 已封装 `withdrawSessionArtifacts`，
   但产物卡上没有"撤回交付声明"的按钮；现有 `undo` 按钮走的是 `/changes/undo`（文件回滚），语义不同。
   当前状态：后端能力可用，前端只能通过脚本/未来入口触发。
4. **AC-18**：导出缺失文件的跳过与清单未专门验证。
5. **符号链接两例**在 Windows 被跳过（AC-05）。
6. **未做真实浏览器/接口手测**：没有启动 `spring-boot:run`，也没有跑 `tests/api-smoke.mjs`。

---

## 4. 变更文件清单

**后端新增**
- `entity/WorkspaceArtifactEntity.java`
- `repository/WorkspaceArtifactRepository.java`
- `workspace/ArtifactPathPolicy.java`
- `workspace/ArtifactRegistryService.java`
- `tool/workspace/ArtifactPresentTool.java`

**后端修改**
- `workspace/WorkspaceArtifactService.java`（声明优先 + 回退 + 新 DTO）
- `workspace/WorkspaceAccess.java`（`present_files` 计入 READ 档）
- `workspace/WorkspaceProperties.java`（`artifact-registry.*`）
- `controller/SessionWorkspaceController.java`（列表返回 `ArtifactList`、新增撤回端点）
- `resources/application.yml`（开关与回退说明）
- `docs/sql/v4.0_schema.sql`（建表 + 索引 + COMMENT）

**前端修改**
- `utils/toolTrace.js`、`api/workspaces.js`、`stores/artifacts.js`、`components/ArtifactSlot.vue`、`components/ArtifactCard.vue`

**测试新增/修改**
- 新增：`WorkspaceArtifactEntityTest`、`ArtifactPathPolicyTest`、`ArtifactRegistryServiceTest`、`ArtifactPresentToolTest`、`WorkspacePropertiesTest`
- 修改：`WorkspaceArtifactServiceTest`、`WorkspaceArtifactSessionTest`、`WorkspaceAccessTest`、`WorkspaceExportServiceTest`、`WorkspaceExportControllerTest`、`V40SchemaMigrationTest`

---

## 5. Gate 5 结论

**inconclusive**：AC-25 已由真实 PG 集成测试补证（`rollsBackWithOuterTransaction`）；
仍未闭合的是 AC-05（Windows 跳过符号链接）、AC-22（控制器 HTTP 层无测试）、AC-18（导出缺失文件未验证），
以及前端「撤回交付」入口未接线。按本项目的证据标准不能判 pass。

下一步（按优先级）：
1. 补 `SessionArtifactControllerTest`（AC-22/AC-32 HTTP 层）
2. 用 Testcontainers 跑一次真实 PG 的 `@SpringBootTest` 验证事务回滚（AC-25）
3. 接前端"撤回交付"入口（AC-32 的产品闭环）
