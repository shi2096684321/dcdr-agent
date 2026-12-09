# dcdr-agent v4.0.0

基于 Spring Boot + Vue 3 的 Agent 编排平台。V4.0 把「聊天」与「在目录里干活」拆成两种会话模式：
对话（chat）只负责问答与生成，空间（agent）可以读写文件、执行命令、迭代到完成并交付产物。
本版一次交付 26 个施工项（批 1–5），并随版加入创作模式自定义图片/视频模型、追问建议与产物面板改进。

> 发布日期: 2026-12-09 ｜ 对应分支: `feature/v4.0.0` ｜ 前序里程碑: [v3.4.0](RELEASE-v3.4.0.md) ｜ 版本规划: [docs/02-版本规划/V4.0-规划.md](../02-版本规划/V4.0-规划.md)

## ✨ 核心特性

### 双模式：对话 / 空间

- **会话用途落库**：`sessions.mode`（`chat` / `agent`），列表可按用途过滤；存量绑过工作区的会话回填为 `agent`
- **工具注入三态**：`ToolScope` 按模式/空间授权过滤 —— 对话无文件工具；空间未绑空间无；已绑按 READ / WRITE / FULL 档位给
- **提示词三态**：新增 `agent:mode` 行为契约，空间未绑给引导、已绑且命令关闭时明写"不能执行命令"
- **轮次预算分模式**：`agent.loop.max-tool-rounds.chat=10`、`.agent=25`，到顶收尾并明示未完成
- **双入口**：导航「对话 / 空间」两个一级入口（⌘1 / ⌘2），两侧各自保留流式状态
- **`ChatView` 模式差异**：侧栏文案、按空间分组、欢迎页、空间徽标、模型选择器与命令开关等按模式渲染

### 空间内命令执行

- **`workspace_exec` 七道闸**：登录 → 部署级开关 → 空间级开关 → 授权档位 → 命令黑名单 → 超时（整棵进程树）→ 输出截断与审计
- **命令审批**：A 形态（`inline`，默认）轮末确认 + token 绑定命令哈希；B 形态（`resume`）挂起落库、从落库点续跑
- **Plan 模式**：先出计划、确认后执行；`agent.plan.enabled` 默认 `false`，关闭时行为回到批 2
- **输出留存**：`exec_outputs` 落库，会话内可回看与检索，带保留期清理
- **容器级沙箱**：OpenSandbox 挂载空间根到 `/workspace`，双向路径换算；默认后端仍是 `host`
- **单会话预算**：`agent.loop.max-tokens-per-session`（0 = 不约束），按 token 口径而非金额

### 产物交付与空间主页

- **显式声明产物**：模型调用 `present_files` 声明交付文件，服务端按 READ 意图校验路径后登记 `workspace_artifacts`；文件仍在空间原位，不复制
- **产物面板**：产物列表 / 预览 / 并排 diff（可拖拽），改动面板继续只读 journal，两条链路解耦
- **导出**：单文件下载（≤ 50MB）与批量 zip（≤ 500MB / 200 条目），zip 内为相对空间根的路径
- **跨会话改动汇总**：`/api/workspaces/{id}/activity?days=`，只读、无汇总表
- **空间主页**：只读文件树 + 产物聚合

### 长任务与协作能力

- **任务清单 `todo_write`**：多步任务把进度落到 `todo_items` 与前端进度条；默认开启
- **子智能体 `task`**：全新上下文里完成独立子任务，只回结案报告；`agent.subagent.enabled` 默认 `false`（最多 12 轮，token 代价需显式接受）
- **中途插话**：流式中可再发一句，在轮次边界并入历史，不中断模型调用；`agent.interject.enabled` 默认 `false`
- **可视化组件 `show_widget`**：受限 HTML/SVG 经前后端双层白名单 + sandbox iframe 渲染，上限 100KB；`agent.widget.enabled` 默认 `false`

### 创作模式自定义模型

- **自定义模型扩展为三类**：对话（OpenAI 兼容 `/chat/completions`）、图片（OpenAI 兼容 `/images/generations`）、视频（可灵 / 万相协议）
- **创作页入口**：图片 / 视频面板的模型下拉末尾可「＋ 新增自定义模型」，保存后直接选中；管理弹窗支持新增 / 编辑 / 删除
- **列表展示**：内置 / 自定义分组、品牌图标、协议与生成能力说明，与对话模型下拉同构
- **归属与类型校验**：`custom:` 前缀按提交人解析；拿对话模型当图片模型用直接 404
- **兼容说明**：自定义图片模型暂只支持文生图（带参考图会返回 400）；可灵官方 JWT 鉴权未实现，当前为 Bearer

### 对话体验与修复

- **追问建议**：一轮回答结束后生成 3 条短追问，点击只填草稿不自动发送；`agent.chat.followup.enabled` 仓库配置默认 `true`
- **浅色主题产物改动**：diff 仍为深色底，增删行改用固定的深底亮色令牌，修复浅色主题下深绿/深红文字看不清
- **模式切换**：创作页选过图片/视频模型后切回对话/空间，自动恢复最近一次对话模型，不再把图片模型带进对话输入框

## 📦 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Spring Boot 3.3.5 · Java 17 · WebFlux · Spring Data JPA · PostgreSQL(+pgvector) |
| AI 框架 | LangChain4j 1.19.0（core）+ 1.19.0-beta29（community） |
| 前端 | Vue 3 · Vite 5 · Element Plus · Pinia · 自建设计令牌层 |
| 协议 | SSE 流式 · REST · Function Calling |
| 沙箱 | opensandbox-server（自托管，可选） |
| 可观测 | Micrometer Tracing · Zipkin · Prometheus · Actuator |
| 测试 | JUnit 5 · Mockito · Testcontainers（`mvn verify`）· `tests/api-smoke.mjs` |

## 🚀 快速开始

```bash
# 后端（Java 17）—— 两项密钥必填，未设置则拒绝启动
export JWT_SECRET=$(openssl rand -hex 32)
export MODEL_API_KEY_SECRET=$(openssl rand -hex 32)
mvn spring-boot:run

# 前端（Node 18+）
cd frontend && npm install && npm run dev
```

建库脚本按版本顺序执行：`sql/v2.0_schema.sql` → `v3.0` → `v3.1` → `v3.2` → `v3.3` → `v3.4` → `v4.0`。
`v4.0_schema.sql` 全部使用 `IF NOT EXISTS` / 可重复执行的 `ALTER`；`ddl-auto: update` 下启动也会自动补列。

## 🔄 升级说明

- **执行 `docs/sql/v4.0_schema.sql`**：新增 `sessions.mode`、`workspaces.exec_enabled`、`exec_outputs`、
  `exec_approval_requests`、`todo_items`、`workspace_artifacts`、`user_model_configs.model_type / i2v_model` 等；
  `docker compose up` 的全新库会自动按 `v2.0 → v4.0` 顺序执行
- **存量会话**：绑过工作区的自动回填为 `agent`，其余保持 `chat`，行为与升级前一致
- **存量空间**：`exec_enabled` 默认 `false`，升级后没有任何空间能执行命令，需要逐个显式打开
- **能力开关默认关闭**：子智能体、中途插话、可视化组件、Plan 模式、部署级命令执行均为 `false`；
  关掉等于回到上一批行为（见 `application.yml` 每项注释）
- **旧前端兼容**：`GET /api/sessions` 不传 `mode` 不过滤；`POST /api/sessions` 不传 `mode` 按 `chat`
- **自定义模型**：老库里没有 `model_type` 的配置按对话模型处理；本版之前创建的图片/视频自定义模型
  需删掉重建（旧代码忽略了类型字段）

## ✅ 验证

- 后端单元 / 装配测试 **1201 条，0 失败，4 跳过**（`mvn -o test`）
- `mvn -o compile -DskipTests` 通过
- 前端 `npm run test` **95 条通过**
- 前端 `npm run lint`、`npm run build` 通过

## ⚠️ 已知限制

- **命令执行是宿主能力**：默认关闭；打开后模型可在当前用户权限下起进程、访问网络，回收区救不回来；
  不承诺与容器等价的隔离。生产环境请从 WRITE 档 + 审批模式起步
- **容器沙箱要求相对路径**：空间根固定挂到 `/workspace`，命令里写死的宿主绝对路径在容器内不成立
- **产物范围仅工作区文件**：命令产物、图片/视频暂不进产物体系
- **自定义图片模型只支持文生图**：参考图会被拒绝（400）；视频仅支持可灵 / 万相两套协议
- **健康检查可能显示 DOWN**：`/actuator/health` 会探测所有远程模型 Provider，全部不可达即判 DOWN，业务接口不受影响
- **单机定位**：个人本地单实例，不做跨进程锁 / 租约 / 租户配额

## 📝 说明

V4.0 的核心判断是：**「聊天」和「在目录里干活」不是同一种会话**。前者不该碰磁盘、不该执行命令；
后者需要完整的文件读写、命令执行、审批、计划、产物与撤回闭环。把两者塞进同一个会话，要么让聊天
承担不该有的风险，要么让工作缺少必要的工具与边界。

因此本版把模式做成数据（`sessions.mode`）、把工具做成三态注入、把危险能力做成默认关闭的显式开关；
26 个施工项全部落地，但每一项都能单独回退。创作模式的自定义模型沿同一思路：类型决定调用协议，
而不是把不同生成链路硬塞进一个 Provider。

详细设计与取舍见 [`docs/02-版本规划/V4.0-规划.md`](../02-版本规划/V4.0-规划.md)，产物管理见
[`docs/03-设计与实现/04-产物管理设计.md`](../03-设计与实现/04-产物管理设计.md)，工作区操作见
[`docs/03-设计与实现/03-工作区与本地文件操作设计.md`](../03-设计与实现/03-工作区与本地文件操作设计.md)。
