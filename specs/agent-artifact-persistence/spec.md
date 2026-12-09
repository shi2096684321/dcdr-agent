# spec.md —— Agent 产物交付（显式声明）

Status: Planned（Gate 1 批准 2026-12-03 · Gate 2 契约已冻结）
Mode: Delta
Baseline: docs/02-版本规划/V4.0-规划.md 第 8 节的推导式交付（2026-12-03 前的实现口径）+ specs/research.md 第 3 节
Version: 1.3.0 —— AC 改为可被 sdd-check 解析的标题格式，每条 MUST 带 Proof
Constitution: specs/constitution.md

---

## 1. 概览

把「产物」从**事后推导**改成**显式交付**：模型在任务收尾时声明哪些文件是交付物，系统校验路径在当前会话工作区内后登记；改动面板继续回答"动了哪些文件"，两者数据源分离。

**为什么改**（来自 research 第 3 节）：现行判据 `首条 existed=false && 未撤回` 会把随手新建的 `src/X.java`、临时脚本、`node_modules` 产物一并算作交付物；而真正想交付的文件若在会话开始前就存在，则永远进不了产物视图。

**本 spec 只覆盖工作区文件**（用户已确认）。图片/视频生成、命令产出文件、上传附件不在本期范围。

---

## 2. 用户故事

| # | 角色 | 想要 | 以便 |
|---|---|---|---|
| US1 | 使用 Agent 模式的用户 | 只看到我真正要拿走的交付物 | 不必在几十个改动文件里翻找 |
| US2 | 使用 Agent 模式的用户 | 交付物点开能预览、能下载、能打包 | 拿到结果即完成任务 |
| US3 | 使用 Agent 模式的用户 | 模型说交付了 A，产物视图里就一定有 A | 不必怀疑"它到底做了没有" |
| US4 | 运维 / 部署者 | 关掉开关就回到当前行为 | 升级可控、可回滚 |
| US5 | 使用普通对话的用户 | 没有工作区时一切不受影响 | 不出现多余的工具与空面板 |

---

## 3. Boundaries

**Always do**

- 任何文件路径判定都复用既有工作区路径校验（越界、软链逃逸、敏感路径、授权档位），不新增第二套。
- 声明只记录元数据，**不复制文件、不改文件内容、不改文件位置**。
- 归属校验先于路径校验；越权与不存在对外同口径。
- 开关关闭时行为等同当前版本，磁盘数据保持可读。
- DDL 幂等（`IF NOT EXISTS`），可重复执行。

**Ask first**

- 修改会话产物列表接口的响应字段（前端已消费）。
- 引入对象存储或把产物内容搬出工作区。
- 改动变更日志（journal）的行格式。

**部署边界（2026-12-03 补充）**

- 产品是个人本地单机部署（单实例、单用户为主）。本功能不实现跨进程锁、租约、多租户配额；
  并发边界是进程内锁 + 数据库唯一约束。
- 不为"服务器多用户公共工作台"做隔离设计；归属校验保留是为了防误操作与越权，不是为了租户隔离。

**Never do**

- 让模型传 `sessionId` / `workspaceId` 决定归属。
- 用提示词当作路径边界（提示词只是引导，边界在服务端）。
- 在事件循环线程上做文件统计或写库。
- 把「已撤回」的产物静默从列表中删掉（用户会以为文件丢了）。

---

## 4. 验收标准（MoSCoW）

> 统计：36 条 AC —— `[MUST]` 29 · `[SHOULD]` 3 · `[COULD]` 1 · `[WONT]` 3
> 标签：`[ADDED]` 新增行为 · `[MODIFIED]` 改变现有行为 · `[UNCHANGED]` 不得破坏
> Proof 里的测试类尚未创建，Phase 4 先写测试再实现；命令格式 `mvn test -Dtest=类#方法` 可直接重跑。

### 4.1 声明交付

### AC-01: [MUST] [ADDED]

Given 会话已绑定工作区且模型可调用交付工具，When 模型声明 `report.md` 且该文件存在于工作区内，Then 工具返回成功文案（含相对路径），且在该工具返回**之前**登记已提交，同一会话的产物列表立即可读到它（强一致）。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#presentCommitsBeforeReturn`

### AC-02: [MUST] [ADDED]

Given 模型一次声明 3 个文件、其中 1 个路径在工作区外，When 工具执行，Then **3 个都不登记**；返回失败文案，并对 3 个路径逐一给出「合法 / 不合法」判定。判定口径与 AC-03～AC-05 相同：只要最终不可登记（越界、软链外、不存在、非普通文件），即判不合法并说明原因。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#batchRejectedWhenAnyInvalid`

### AC-03: [MUST] [ADDED]

Given 模型声明一个不存在的路径，When 工具执行，Then 返回失败文案（"文件不存在"），不产生登记。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#rejectsMissingFile`

### AC-04: [MUST] [ADDED]

Given 模型声明一个目录，When 工具执行，Then 返回失败文案（"不是普通文件"），不产生登记。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#rejectsDirectory`

### AC-05: [MUST] [ADDED]

Given 模型声明的路径经软链（含多级链）最终指向工作区外，When 工具执行，Then 拒绝并返回失败文案，不产生登记；最终目标在工作区内且为普通文件则放行（判定依据是**最终解析出的真实路径**）。登记与返回给前端的路径是**模型给出的相对路径**（清洗后），不是绝对路径；重复声明时沿用首次的书写形式，以保证 id 稳定。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#rejectsSymlinkEscape,#allowsSymlinkInside`

### AC-06: [MUST] [ADDED]

Given 模型声明空列表，或**去重、归一化后**的唯一路径数超过 20，When 工具执行，Then 拒绝并说明限制（恰好 20 个仍合法），不产生登记；两种情形的文案可区分。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#rejectsEmptyList,#rejectsOverLimit`

### AC-07: [MUST] [ADDED]

Given 同一会话对**归一化后相等**的路径声明两次，When 第二次执行，Then 列表里仍只有一条，其 **id 保持不变**、声明时间更新为第二次的时间，排序按该时间。归一化：反斜杠转 `/`、消解 `.`、去掉前导 `./`、折叠重复分隔符；**大小写不敏感合并本期不做**（Windows 上 `A.md` 与 `a.md` 视为两条，已知限制）。含 `..` 的路径在声明阶段直接拒绝。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#dedupesNormalizedPathKeepingId`

### AC-08: [MUST] [ADDED]

Given 模型声明一个本次请求中未被修改过的已存在文件，When 工具执行，Then 允许登记（交付语义不依赖"是否新建/是否改动"）。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#allowsUnchangedExistingFile`

### AC-09: [MUST] [ADDED]

Given 会话未绑定工作区，When 模型调用交付工具，Then 工具返回失败文案并引导"先选择空间"，不登记、不抛未处理异常。

**Proof:** `mvn test -Dtest=ArtifactPresentToolTest#noWorkspaceReturnsGuidance`

### AC-32: [MUST] [ADDED]

Given 用户对某条已存在的声明执行撤回，When 操作成功，Then 该条 `已撤回=true` 且 id 不变；再次撤回同一路径返回成功（幂等），不报错、不新增条目；一次请求超过 200 个路径时拒绝且不产生任何变更。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#withdrawIsIdempotentAndCapped`

### AC-33: [MUST] [ADDED]

Given 某条声明已被撤回，When 模型再次声明同一路径，Then 该条恢复为未撤回、`id` 不变，排序按本次声明时间。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#redeclareResetsReverted`

### 4.2 产物列表

### AC-10: [MUST] [MODIFIED]

Given 开关开启，When 读取会话产物列表，Then 只返回**已声明**的条目（**含已撤回的**），字段至少含：稳定 id、相对路径、文件名、字节数（声明时的快照值）、声明时间、来源（本期恒为「显式声明」）、是否仍存在（读取时实时判断）、是否已撤回（声明状态）；按声明时间倒序。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#listReturnsDeclarationsOnly`

### AC-11: [MUST] [MODIFIED]

Given 某文件被声明后用户撤回了该声明，When 在默认时间窗口内读取产物列表，Then 该条目仍在列表中且 `已撤回=true`，不静默消失（超出窗口后按 AC-15 不再返回）。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#revertedEntryStillVisible`

### AC-12: [MUST] [MODIFIED]

Given 已声明文件在磁盘上被用户删除，When 读取产物列表，Then 该条目标记 `已存在=false`（读取时实时反映），接口不返回 5xx，且 `已撤回` 仍保留原值（两个字段独立）。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#missingFileMarkedNotExists`

### AC-13: [MUST] [ADDED]

Given **开关开启**且模型只写了文件但没有声明，When 读取产物列表，Then 该文件**不出现**；同一文件仍出现在改动面板。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#undeclaredFileAbsent`

### AC-14: [MUST] [UNCHANGED]

Given 同一会话依次执行 `write`（新建）、`edit`（修改）、`delete`（删除），When 读取会话改动面板，Then 每个文件的 `changeType`、`added`、`removed`、`active` 与改动前的实现给出相同值。

**Proof:** `mvn test -Dtest=WorkspaceChangeServiceTest#changeTypesUnchanged`

### AC-15: [MUST] [ADDED]

Given 单会话声明总数超过 200，When 读取产物列表，Then 按声明时间倒序取最新 200 条并在响应中置 `truncated=true`（只表示条数截断）。时间窗口默认 30 天、入参上限 365 天（超过按 365 处理，不报错），超出窗口的条目不返回；窗口同样作用于已撤回条目，**只影响返回结果，不删除数据**。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#truncatesAt200AndFiltersWindow`

### 4.3 空间聚合与导出

### AC-16: [MUST] [MODIFIED]

Given 空间下多个会话都声明过产物，When 读取空间产物，Then 按相对路径去重（归一化规则与 AC-07 相同），声明时间、会话标题、是否已撤回均取最近一次声明；`是否仍存在` 按磁盘实时判断（与 AC-12 同口径）。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#workspaceListDedupesByPathKey`

### AC-17: [MUST] [UNCHANGED]

Given 用户导出 zip，When 打包完成，Then 导出集合仍由用户选择（`paths`）或天数决定，zip 内路径仍相对空间根，与改动前一致。

**Proof:** `mvn test -Dtest=WorkspaceExportServiceTest#exportUnchangedByDeclarations`

### AC-18: [SHOULD] [ADDED]

Given 用户选中的路径中有文件在磁盘上已不存在，When 打包，Then 不因单条缺失整包失败，并在结果中列出缺失路径。

**Proof:** `mvn test -Dtest=WorkspaceExportServiceTest#exportSkipsMissingWithReport`

### 4.4 开关与回退

### AC-19: [MUST] [ADDED]

Given 开关关闭，When 模型侧观察可用工具，Then 看不到交付工具；产物列表回退为当前的推导判据；新声明不写入。

**Proof:** `mvn test -Dtest=ArtifactPresentToolTest#notRegisteredWhenDisabled,#WorkspaceArtifactServiceTest#fallsBackToJournalWhenDisabled`

### AC-20: [MUST] [ADDED]

Given 开关曾开启并产生过声明，When 关闭后再打开，Then 关闭前产生的声明仍可读且未被标记为撤回，新声明正常生效。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#declarationsSurviveDisableEnable`

### AC-21: [MUST] [ADDED]

两条独立断言：(a) 只按**代码字段默认值**构造时，该项为**关闭**——交付工具不注册、列表走旧判据；(b) 仓库自带的 `application.yml` 中该项被显式写成 `true`。测试分别断言这两处，不以"未设环境变量的运行结果"代替。

**Proof:** `mvn test -Dtest=WorkspacePropertiesTest#artifactRegistryDisabledByDefault` + `grep -n "artifact-registry" src/main/resources/application.yml`

### 4.5 权限与边界

### AC-22: [MUST] [UNCHANGED]

Given 用户访问不属于自己的工作区产物（列表/预览/下载/导出），Then 一律 404，与"不存在"不可区分。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#foreignWorkspaceReturnsNotFound`

### AC-23: [MUST] [UNCHANGED]

Given 模型在参数或自由文本里写出任意 workspaceId / sessionId，When 调用交付工具，Then 归属仍取执行上下文，工具参数声明中不存在这两个字段，结果不受影响。

**Proof:** `mvn test -Dtest=ArtifactPresentToolTest#ignoresOwnershipParams`

### 4.6 数据与一致性

### AC-24: [MUST] [ADDED]

Given 声明成功，Then 元数据在重启后仍可查询（不依赖进程内存）。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#persistsAcrossInstances`

### AC-25: [MUST] [ADDED]

Given 一次声明包含 3 个文件，When 写入过程中任一文件出错，Then 3 条全部不可见（要么全有、要么全无）；同一批原样重试时，不新增条目、id 不变、声明时间更新为最后一次。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#batchIsAtomic`

### AC-26: [MUST] [ADDED]

Given 数据库不可用，When 模型调用交付工具，Then 返回可读的失败文案，模型知道"这次没交付成功"，不返回成功。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#dbFailureReturnsFailureText`

### 4.7 非功能

### AC-27: [MUST] [ADDED]

Given 同一空间下有 100 个会话与 1000 个会话两种数据规模，When 读取**单个会话**的产物，Then 返回条数与 `truncated` 只由该会话自身数据决定，不因其他会话数量变化；实现允许对返回的 ≤200 条各做一次磁盘状态判断，但不允许为组装该响应读取其他会话的存储记录。

**Proof:** `mvn test -Dtest=WorkspaceArtifactServiceTest#sessionQueryIndependentOfOtherSessions`

### AC-28: [MUST] [UNCHANGED]

Given 交付工具在反应式链路中执行，Then 文件统计与数据库写入不占用事件循环线程。

**Proof:** `mvn test -Dtest=ArtifactPresentToolTest#runsOnCallerThread`

### AC-29: [SHOULD] [ADDED]

单元测试覆盖：越界、软链逃逸、不存在、目录、空列表、超限（正好 20 个通过、21 个拒绝）、归一化重复声明（`a.md` 与 `./a.md` 合并）、撤回后状态与幂等、磁盘删除后状态、整批原子性、开关关闭回退。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest,WorkspaceArtifactServiceTest,ArtifactPresentToolTest`

### AC-30: [SHOULD] [ADDED]

文档同步：`docs/02-版本规划/V4.0-规划.md` 第 8 节只保留现行方案（旧推导结论已删除）；旧设计稿 `docs/29` 已删除，索引不再引用；`docs/README.md` 与实际一致。

**Proof:** `grep -rn "不引入 \`present_files\`" docs/*.md docs/*/*.md | grep -v archive/`（应无输出）

### AC-31: [COULD] [ADDED]

声明时可附一句交付说明，产物列表返回该说明（对齐主流实现的 explanation 字段）。

**Proof:** `mvn test -Dtest=ArtifactRegistryServiceTest#storesExplanation`

### 4.8 明确不做

### AC-W1: [WONT]

不新增固定产物目录（如 `.agent-output/`）。

### AC-W2: [WONT]

不把图片/视频/命令产物纳入本期；它们仍走各自通道。

### AC-W3: [WONT]

不引入对象存储、内容寻址或产物内容副本。

---

## 5. 假设（Assumption，已代替 NEEDS CLARIFICATION）

- **A1 原子性**：一次声明中的任一文件不合法，整批不登记。理由：部分成功会让"模型说交付了 3 个、实际只有 2 个"变成常态，而用户无从判断。
- **A2 撤回可见**：撤回后条目保留并标记，而不是删除。此处"撤回"专指**用户撤销该条交付声明**；磁盘文件被删是另一状态（"已不存在"），两者可同时成立。理由：产物卡是"这次任务给了什么"的凭证，静默消失等于丢失证据。
- **A3 空间去重键**：空间聚合按 `(workspace, 归一化相对路径)` 去重（归一化规则与 AC-07 相同），时间、标题、状态都取最近一次声明。理由：同一文件被两个会话先后声明时，用户要的是"这个文件现在算不算交付物"，不是两张互相矛盾的卡。
- **A4 归属来源**：归属只从执行上下文取（会话 → 工作区 → 属主），工具入参不暴露。
- **A6 部署形态**：单实例本地部署。因此不引入 `ClusterLock`、不做跨进程文件锁；唯一键冲突按"同会话重复声明"处理即可。
- **A5 状态口径**：对外用两个**独立布尔**表达——`已撤回`（声明状态）与 `已存在`（磁盘现状），不合成枚举；因此"已撤回且已不存在"是合法的组合，不是第四种状态。本期不引入"过期"（无清理任务）。

---

## 6. 开放问题

无。

---

## 7. Gate 1 通过条件（自查）

- [x] 每条 `[MUST]` 可独立测试（有 Given/When/Then 与 Proof）
- [x] 覆盖错误路径：不存在、目录、越界、软链、空列表、超限、DB 不可用
- [x] 覆盖边界：未绑定工作区、重复声明、撤回后、外部删除、关闭开关
- [x] AC 内无技术选型、类名、表名、端点路径（Proof 行例外：它必须指向一个测试）
- [x] 与 `specs/research.md` 无冲突（research 描述现状，本文描述变更）
- [x] 与 `specs/constitution.md` 无冲突（开关默认 false、唯一路径入口、404 口径、DDL 幂等）

---

## Handoff

Goal: 让 Agent 的「交付物」由模型显式声明产生，并经服务端路径校验后登记，产物视图不再混入随手新建的中间文件。

Done when:
- [ ] 模型声明工作区内存在的文件后，会话产物列表立刻出现该条目（AC-01）
- [ ] 一次声明中含越界路径时，整批不登记并返回逐条原因（AC-02、AC-05）
- [ ] 未声明的新建文件不出现在产物列表、但仍出现在改动面板（AC-13、AC-14）
- [ ] 撤回后条目保留并标记，外部删除后标记"已不存在"且不 5xx（AC-11、AC-12）
- [ ] 开关关闭时交付工具不注入、产物列表回退旧判据（AC-19）
- [ ] 非属主访问产物接口一律 404（AC-22）
- [ ] `mvn test -Dtest=ArtifactRegistryServiceTest` 全绿，且 `mvn -q -o compile -DskipTests` 通过

Isolation: 每个 Phase 4 任务用独立上下文（constitution 全文 + 该任务的 AC + 对应 contract + plan 章节），任务之间不携带上下文；只在 `workspace/` 与 `tool/workspace/` 内新增文件，不改 journal 行格式与其他模块。

Permissions: 可写 `src/main/java/com/dcdr/agent/{workspace,tool/workspace}/`、`src/main/java/com/dcdr/agent/{entity,repository}/`（仅新增产物相关文件）、`src/main/resources/application.yml`、`docs/sql/v4.0_schema.sql`、`frontend/src/{utils,api,stores}/`、`frontend/src/components/`（仅产物卡）、`src/test/java/com/dcdr/agent/{workspace,tool/workspace}/`。其余文件需确认。

Stop if: 需要改「变更日志行格式」、需要迁移已有产物数据、或需要新增第二个路径校验入口时停止并回报。
