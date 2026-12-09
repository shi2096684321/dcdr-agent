# tasks.md —— Agent 产物交付（显式声明）

> Phase 3 产出。每个任务 ≤ 3 个文件，测试先行，声明它满足的 AC。
> 执行：一个任务一个独立上下文（constitution 全文 + 该任务 AC + 对应契约 + plan 章节）。
> 全量命令见 `plan.md` 第 7 节。

---

## 1. 数据层与纯策略

- [x] **TASK-01** 建表、实体、Repository [P]（AC-24）
  - Modifies: `docs/sql/v4.0_schema.sql`
  - Creates: `src/main/java/com/dcdr/agent/entity/WorkspaceArtifactEntity.java`, `src/main/java/com/dcdr/agent/repository/WorkspaceArtifactRepository.java`
  - Test first: 先写 `src/test/java/com/dcdr/agent/workspace/WorkspaceArtifactEntityTest.java` 断言字段映射与唯一键注解；本任务内不连库，持久化由 TASK-03 验证
  - Done when: `mvn -q -o compile -DskipTests` 通过；DDL 追加段落含 `IF NOT EXISTS` 与 COMMENT；实体字段与 `data-model.md` 逐列一致

- [x] **TASK-02** 路径归一化与准入策略 [P]（AC-05、AC-06、AC-07）
  - Creates: `src/main/java/com/dcdr/agent/workspace/ArtifactPathPolicy.java`, `src/test/java/com/dcdr/agent/workspace/ArtifactPathPolicyTest.java`
  - Test first: 先写测试（反斜杠、`./`、`.//`、含 `..` 拒绝、归一化去重、20/21 边界、大小写保留）
  - Done when: `mvn test -Dtest=ArtifactPathPolicyTest` 全绿；纯函数，无 IO、无 Spring 依赖，类 ≤ 150 行

## 2. 登记服务

- [x] **TASK-03** `present()`：全量校验 + 单事务 upsert（AC-01、AC-02、AC-03、AC-04、AC-08、AC-24、AC-25、AC-26）
  - Depends on: TASK-01, TASK-02
  - Creates: `src/main/java/com/dcdr/agent/workspace/ArtifactRegistryService.java`, `src/test/java/com/dcdr/agent/workspace/ArtifactRegistryServiceTest.java`
  - Test first: 越界、软链逃逸/内放行、不存在、目录、未改动文件、整批原子、DB 异常、跨实例可读
  - Done when: `mvn test -Dtest=ArtifactRegistryServiceTest` 全绿；失败时 0 行写入；异常转 `BusinessException` 文案，不抛原始 SQL

- [x] **TASK-04** 撤回与重声明复位（AC-32、AC-33）
  - Depends on: TASK-03
  - Modifies: `src/main/java/com/dcdr/agent/workspace/ArtifactRegistryService.java`, `src/test/java/com/dcdr/agent/workspace/ArtifactRegistryServiceTest.java`
  - Test first: 撤回幂等、不改 `updated_at`、>200 条拒绝、重声明复位 `reverted`
  - Done when: `mvn test -Dtest=ArtifactRegistryServiceTest` 全绿；撤回不触碰 journal 与磁盘

- [x] **TASK-05** 交付说明字段（COULD）（AC-31）
  - Depends on: TASK-03
  - Modifies: `src/main/java/com/dcdr/agent/workspace/ArtifactRegistryService.java`, `src/test/java/com/dcdr/agent/workspace/ArtifactRegistryServiceTest.java`
  - Test first: `explanation` 落库、超 512 字符拒绝
  - Done when: 列表能返回该字段；不做富文本，不解析 Markdown

## 3. 工具层与配置

- [x] **TASK-06** `present_files` 工具与工具族登记（AC-09、AC-19、AC-23、AC-28）
  - Depends on: TASK-03, TASK-07
  - Creates: `src/main/java/com/dcdr/agent/tool/workspace/ArtifactPresentTool.java`, `src/test/java/com/dcdr/agent/tool/workspace/ArtifactPresentToolTest.java`
  - Modifies: `src/main/java/com/dcdr/agent/workspace/WorkspaceAccess.java`
  - Test first: 未绑定工作区返回引导、参数不含归属字段、关闭时不注册、调用线程不变
  - Done when: `mvn test -Dtest=ArtifactPresentToolTest,WorkspaceAccessTest` 全绿；工具 schema 与 `contracts/artifact-tool.md` 一致

- [x] **TASK-07** 配置项与默认值 [P]（AC-21）
  - Depends on: TASK-01
  - Modifies: `src/main/java/com/dcdr/agent/workspace/WorkspaceProperties.java`, `src/main/resources/application.yml`
  - Creates: `src/test/java/com/dcdr/agent/workspace/WorkspacePropertiesTest.java`
  - Test first: 代码默认值为 `false`；yml 中为 `true`（分别断言）
  - Done when: yml 注释写明回退语义（关闭 = 回到 journal 推导、表不写入）

## 4. 列表读取

- [x] **TASK-08** 会话产物列表：声明优先 + 关闭回退（AC-10、AC-11、AC-12、AC-13、AC-15、AC-27）
  - Depends on: TASK-03, TASK-07
  - Modifies: `src/main/java/com/dcdr/agent/workspace/WorkspaceArtifactService.java`, `src/test/java/com/dcdr/agent/workspace/WorkspaceArtifactServiceTest.java`
  - Test first: 只返回声明、撤回可见、磁盘缺失标记、未声明不出现、200 截断 + 30/365 窗口、会话查询只读本会话
  - Done when: `mvn test -Dtest=WorkspaceArtifactServiceTest` 全绿；旧推导方法保留为私有回退，开关关闭路径有测试覆盖

- [x] **TASK-09** 空间聚合去重（AC-16、AC-20）
  - Depends on: TASK-08
  - Modifies: `src/main/java/com/dcdr/agent/workspace/WorkspaceArtifactService.java`, `src/test/java/com/dcdr/agent/workspace/WorkspaceArtifactServiceTest.java`
  - Test first: 跨会话同路径取最近、状态随最近一次、关闭再开启声明仍可读
  - Done when: 空间接口 ≤200 条；`exists` 实时判断

- [x] **TASK-10** 不变项回归（AC-14、AC-17、AC-18）
  - Depends on: TASK-08
  - Creates: `src/test/java/com/dcdr/agent/workspace/WorkspaceChangeServiceTest.java`, `src/test/java/com/dcdr/agent/workspace/WorkspaceExportServiceTest.java`
  - Test first: write/edit/delete 三种 changeType 与统计不变；导出路径与集合不变；缺失文件不整包失败
  - Done when: `mvn test -Dtest=WorkspaceChangeServiceTest,WorkspaceExportServiceTest` 全绿；本任务**不改**生产代码，若测试需要改生产代码说明 TASK-08 越界，停止回报

## 5. 控制器

- [ ] **TASK-11** 会话产物接口与撤回端点（AC-22、AC-32）
  - Depends on: TASK-04, TASK-08
  - Modifies: `src/main/java/com/dcdr/agent/controller/SessionWorkspaceController.java`
  - Creates: `src/test/java/com/dcdr/agent/controller/SessionArtifactControllerTest.java`
  - Test first: 非属主 404、撤回幂等、响应为 `ArtifactList{items,truncated}`
  - Done when: Swagger 描述更新；阻塞调用仍走 `onBlocking`

## 6. 前端

- [x] **TASK-12** 工具名与接口封装（AC-32）
  - Depends on: TASK-11
  - Modifies: `frontend/src/utils/toolTrace.js`, `frontend/src/api/workspaces.js`
  - Test first: `toolTrace.test.js` 补 `present_files` 映射断言；`api` 层新增撤回函数
  - Done when: `npm run test` 通过；`npm run lint` 无新增错误

- [x] **TASK-13** 产物卡状态渲染与局部更新（AC-11、AC-12）
  - Depends on: TASK-12
  - Modifies: `frontend/src/stores/artifacts.js`, `frontend/src/components/ArtifactSlot.vue`
  - Test first: store 单测断言撤回后条目保留并标 `reverted`、`exists=false` 时显示"已不存在"
  - Done when: 不整页刷新；`npm run build` 通过；组件仍 ≤ 400 行

## 7. 文档

- [x] **TASK-14** 文档核对与收尾（AC-30）
  - Depends on: TASK-08
  - Modifies: `docs/02-版本规划/V4.0-规划.md`, `docs/03-设计与实现/04-产物管理设计.md`, `docs/03-设计与实现/02-代码地图.md`
  - Test first: 先跑 `grep -rn "不引入 \`present_files\`" docs/*.md docs/*/*.md | grep -v archive/`，确认当前无命中
  - Done when: 代码地图补上 `ArtifactRegistryService` / `ArtifactPresentTool` / `workspace_artifacts`；第 17 节 P13 状态改为已实现

## 8. 验证

- [x] **TASK-15** 全量验证与证据留档（AC-29）
  - Depends on: TASK-05, TASK-06, TASK-09, TASK-10, TASK-13, TASK-14
  - Test first: 无新测试，重跑既有矩阵
  - Done when: `mvn -q -o compile -DskipTests`、`mvn test -Dtest=ArtifactRegistryServiceTest,WorkspaceArtifactServiceTest,ArtifactPresentToolTest,WorkspaceArtifactEntityTest,ArtifactPathPolicyTest`、`cd frontend && npm run lint && npm run test && npm run build` 全部通过；输出粘进 `validation.md`
