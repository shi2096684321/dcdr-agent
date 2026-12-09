# AGENTS.md —— 给 AI 编码助手的项目入口

> 本文件是 AI 助手进入本仓库的**第一读**：项目是什么、代码在哪、怎么编译、哪些约定不能破。
> 结构级变更（新增模块/换构建方式/改分层）时同步更新本文件；细节一律以 `docs/` 为准，本文件不复制细节。

---

## 1. 这是什么

| 项 | 值 |
|---|---|
| 名称 | 一人公司多模态 AI 助手工作台 |
| 坐标 | `com.dcdr:dcdr-agent:4.0.0` |
| 主类 | `com.dcdr.agent.JavaAgentApplication` |
| 形态 | 单体 WebFlux 后端 + Vue3 前端 + Tauri 桌面宠物（独立子项目） |
| 部署形态 | **个人本地单机**（单实例、单用户为主）。不做服务器多租户公共工作台：不实现跨进程锁/租约/租户配额，并发边界 = 进程内锁 + DB 唯一约束 |
| 规模 | 后端约 490 个 java 源文件，前端约 23000 个文件（含 node_modules） |

产品形态：对话即入口，背后是专家（Agent）/ 知识库 RAG / 工作流 DAG / 定时任务 / 多模态生成 /
成本与链路治理。**V4.0.0 已发布（2026-12-09）**，26 个施工项（批 1–5）全部交付
（状态表见 `docs/02-版本规划/V4.0-规划.md` 的"施工状态总览"，发布说明见 `docs/release/RELEASE-v4.0.0.md`）。

---

## 2. 技术骨架（不要擅自替换）

| 层 | 选型 | 硬约束 |
|---|---|---|
| 后端 | Spring Boot 3.3.5 + **WebFlux（响应式）** + Java 17 | 业务链路默认返回 `Mono`/`Flux`，禁止在事件循环线程上阻塞 |
| AI | LangChain4j 1.19.0（core）+ 1.19.0-beta29（community） | 两套 BOM 主版本必须配对，升级时一起动 |
| 持久化 | Spring Data JPA + PostgreSQL 16 + pgvector | H2 仅 `test` scope，**不是**开发库；数据源在主配置 `application.yml`（原 `pg` profile 已并入） |
| 缓存/协调 | Redis（可选） | `agent.v3.cluster.backend=memory` 时不建立任何连接 |
| 前端 | Vue 3 + Vite 5 + Element Plus + Pinia + ECharts | Node 必须 18+（Vite 5 限制） |
| 沙箱 | opensandbox-server（自托管） | 应用只连 HTTP，**不持有 docker.sock** |

---

## 3. 目录地图

```
src/main/java/com/dcdr/agent/
  controller/     REST 入口（34 个控制器，全部 /api/**）
  agent/          对话编排核心：AgentOrchestrator / 路由 / 定义与版本 / 工作流 / 记忆 / 治理 / 反馈
                  ├─ loop/       agentic 工具循环（轮次上限、token 预算、收尾）
                  ├─ workflow/   WorkflowEngine（steps 顺序 / dag 拓扑双模式）
                  ├─ memory/     ChatMemory + longterm/ + strategy/（摘要压缩）
                  ├─ subagent/   子智能体（task 工具，全新上下文）
                  └─ todo/ interject/ prompt/ market/ tenant/ session/ creative/ image/ ...
  workspace/      空间（工作区）：文件读写、命令执行、审批、Plan 模式、产物导出
  rag/            知识库：reader / splitter / embedding / retrieval / tool
  model/          模型 Provider：langchain4j 适配、熔断装饰器、registry
  tool/           工具系统：ToolRegistry / ToolScope / plugin / mcp / workspace / widget
  auth/           JWT + RBAC + ownership（统一归属框架，越权统一 404）
  entity/ dto/ repository/ service/ config/ common/ admin/ audit/ cluster/ eval/ notify/ skill/
src/main/resources/
  application.yml        主配置（几乎所有开关都在这里，且每条都写了"为什么"）
  agent-models.yml       内置模型清单（chat/image/video/audio），由 application.yml 的
                         spring.config.import 引入；改型号/端点/思考档位只动这个文件
  application-local.yml  本机私有覆盖（gitignore；profile=local，如连内网/远端库）
  prompts/               system prompt 外置文件（identity / chat / runtime-*）
src/test/java/...        包结构与主代码镜像；*Test = surefire，*IT = failsafe
frontend/src/            views/（页面）· api/（接口封装）· components/ · stores/ · composables/
desktop-pet/             Tauri 桌宠，独立 package.json，与后端无编译期依赖
docs/                    需求/设计/规划/发布说明/sql/评测，索引见 docs/README.md
dev-skills/              IDE 开发辅助技能本体（唯一真值源，工具无关；与产品运行时技能无关；各工具的 SKILL.md 壳由此生成）
config/notify/           推送消息模板（<渠道code>/<success|failed>.md）
scripts/                 备份恢复与主从演练脚本（索引 scripts/README.md）
tools/                   仓库维护脚本（sync-skills.mjs：技能本体 → 各工具 SKILL.md 壳）
tests/api-smoke.mjs      真实 HTTP 接口回归（不 mock）
```

后端包职责的完整版（含每个类的用途、核心链路图）在 **`docs/03-设计与实现/02-代码地图.md`** —— 找代码先看它，
不要一上来全局搜索。

---

## 4. 构建与运行

### 4.1 本机前置（Windows，实测）

```powershell
# 系统默认 JAVA_HOME 可能指向不存在的 JDK8，编译前显式指定 JDK17
$env:JAVA_HOME = 'D:\app\jdk17'
$env:PATH = "D:\app\jdk17\bin;$env:PATH"
# Maven: D:\Maven\apache-maven-3.9.0\bin\mvn
```

项目要求 **Java 17**（见 `pom.xml` 的 `java.version`）。注意 `docs/03-设计与实现/02-代码地图.md` 第 6 节仍写着
"必须 JDK21"，那是过时信息，以 `pom.xml` 为准。

### 4.2 常用命令

```powershell
mvn -q -o compile -DskipTests      # 离线快编（依赖已缓存时最快）
mvn -q compile -DskipTests         # 首次/依赖有变更
mvn spring-boot:run                # 启动，默认 profile=local（有 application-local.yml 就连它的库，否则 localhost:5432）
mvn test                           # 单元 + 装配测试：零外部依赖、秒级，可随手跑
mvn verify                         # 集成测试（*IT，Testcontainers 起真实 PG+pgvector；缺 Key 自动跳过）
```

前端：

```bash
cd frontend && npm install
npm run dev        # http://localhost:5173，/api 已代理到 8080
npm run build
npm run test       # node --test：工具函数单测，零依赖，秒级
npm run lint       # ESLint(硬错误) + Stylelint(护栏: 禁 transition:all / 裸 z-index 3000+)
npm run size       # 需先 build：按 gzip 校验包体积预算(scripts/bundle-budget.json)
```

### 4.3 依赖中间件

```bash
docker compose up -d     # postgres 5432 / redis 6379 / zipkin 9411 / searxng 8888 / opensandbox-server 18080
```

首次 `docker compose up` 时会自动执行 `docs/sql/v2.0|v3.0|v3.1|v3.2|v3.3|v3.4|v4.0_schema.sql`，
不要手工建表。

### 4.4 密钥与环境变量

- 本地运行与 compose 共用根目录 `.env`（`spring.config.import=optional:file:.env[.properties]`）。
- 启动期 `SecretGuard` 会校验 `JWT_SECRET` / `MODEL_API_KEY_SECRET`：为空或使用内置默认值**直接拒绝启动**。
- `.env` 已 gitignore，里面是**真实密钥**。**禁止**把 `.env` 的键值写进任何文件、日志、提交信息或回答里；
  需要举例时一律用 `<随机十六进制>` 之类占位。

### 4.5 已知的"看起来坏了其实正常"

- `/actuator/health` 返回 **DOWN 是预期**：`LlmProviderHealthIndicator` 探测所有远程模型 provider，
  全部不可达即判 DOWN，业务接口不受影响。
- 不配模型 Key 时：对话返回 `code=200` 但正文是"调用失败: ..."，知识库文档 `failed`，检索 500。

---

## 5. 编码约定（改代码前逐条过一遍）

1. **先复用，再动手**。项目有统一设施：`Result`（统一返回）、`BusinessException`（业务异常）、
   `OwnershipGuard`（归属/越权）、`ApiKeyCipher`（Key 加密）、`WebClientFactory`（HTTP 客户端）、
   `NotifyRender`（推送渲染）。**禁止**另起第二个 Result / 第二个线程池 / 第二套加解密。
2. **WebClient 必须由 `common/util/WebClientFactory.build()` 构造**。裸 `WebClient.create()` /
   `WebClient.builder()` 会新开连接池与线程资源，绕过统一超时与代理配置 —— 这是硬约束，不是建议。
3. **响应式纪律**：Controller/Service 默认 `Mono`/`Flux`；确实要阻塞（文件 IO、外部 SDK、DB 批量）
   就 `subscribeOn(Schedulers.boundedElastic())`。不给反应式链路加 `.block()`。
4. **配置即注释**。`application.yml` 里每个开关都写明"为什么设成这个值、代价是什么"。
   新增配置项照此办理：光写键名不算写完。
5. **能力开关的默认值**。涉及权限/费用/写操作的新能力默认 **false**，并保证"关掉 = 行为回到上一版"；
   在 yml 注释里写清回退语义。当前多个能力是"代码默认 false、仓库 yml 覆盖 true"，
   改之前先看 yml 里的实际值，别只看 Java 里的默认值。
6. **提示词外置**。人设/场景/运行时约束放 `src/main/resources/prompts/*.md`，通过
   `agent.system-prompt.*-location` 引用；不要在 Java 里拼长字符串提示词。
7. **数据库变更**：实体加字段 → `ddl-auto=update` 会补表/列，但**不带 COMMENT、部分索引**；
   规范来源仍是 `docs/sql/vX.Y_schema.sql`，脚本全部 `IF NOT EXISTS` 可重复执行。
   pgvector 维度锁死 1536，换 embedding 模型必须同步改 schema。
8. **前端**：页面放 `views/`，接口封装放 `api/`（每模块一个文件），不要在组件里直接写 axios。
9. **文档同步**：新增/变更能力同步更新 `docs/` 对应文件与 `docs/README.md` 索引；
   文档分层、命名与状态见 `docs/00-文档规范.md`，发布后不再改名（v4.0 已完成一次按阶段的目录重组）。
10. **提交前**跑 `mvn -q -o compile -DskipTests`（后端）与 `npm run lint && npm run test && npm run build`（动过前端）；
    动到样式或依赖时再补一次 `npm run size`（需先 build）。
11. **文件粒度**（到线就拆，拆时只搬家不改行为）：`views/*.vue` ≤ 800 行（`<script setup>` ≤ 450）、
    `components/*.vue` ≤ 400、composable/util ≤ 300、Java 类 ≤ 500、单方法 ≤ 80。细则见
    `dev-skills/coding-manual.md` 4.1。

---

## 6. 禁止事项

- 不删 `.codebuddy/`、`.workbuddy/`、`.trae/`（AI 工具配置与记忆，属项目资产）。
- 不把密钥、webhook、令牌写进代码/文档/测试；`.env` 只读不改值。
- 不擅自重写大文件或做无关重构；改哪里读哪里，用最小 diff。
- 不硬编码版本号、单价、外部 URL —— 走配置项，并在 yml 里说明。
- 不为了"更干净"而改动既有的包结构与命名。
- bug 与踩坑按版本号写进 `docs/bugs/` 对应分卷（索引见 `BUGS.md`，模板在索引页）；
  待优化项写 `docs/02-版本规划/V4.0-规划.md` 第 17 节；V4.0 进度看同一文件的"施工状态总览"。
  2026-11-25 之前的施工流水在 `docs/archive/TODO-施工流水-至2026-11-25.md`，只读，不再维护根目录 TODO 清单。

---

## 7. 已知坑（最常踩的 5 条）

> **改某个模块前，先从 `BUGS.md` 索引找到对应版本分卷，再在 `docs/bugs/` 里搜这个模块名。** 下面只列最常踩的 5 条，完整的现象 / 根因 / 修复都在版本分卷里。


- **Spring Boot 3.3 的 Zipkin 键名是 `management.zipkin.tracing.*`**，写成 3.4 的
  `management.tracing.export.zipkin.*` 会静默失效。
- **PostgreSQL JPQL**：`(:p IS NULL OR col = :p)` 对 `LocalDateTime` 失效，用 `COALESCE`；
  `CONCAT` 的参数要 `CAST(:p AS string)`。
- **`/api/models` 不能加进 permit-paths**：白名单路径不解析 Token，`SecurityContext.getUserId()`
  会恒为 null，用户自定义模型列表就拼不出来。
- **DashScope embedding**：`text-embedding-v4` 才稳定返回 1536 维；qwen3.x-embedding-flash
  即使传 `dimensions=1536` 也只回 1024，入库必然报维度错。
- **Windows 下容器后端执行命令恒不可用**（宿主路径与容器内路径无法一致），属设计结论不是配置问题。

其余坑（工具调用 thinking 开关、`SecurityContextWebFilter` 非 `@Component`、
`ResponseHandle.cancel()` 空实现、记忆/上下文策略）见 `docs/03-设计与实现/02-代码地图.md` 第 7 节；
搜不到类时也先看它的第 2 节包结构速查，再全局搜索。

---

## 8. 按任务找文档

| 我要… | 看 |
|---|---|
| 文档怎么管 / 新文档放哪 | `docs/00-文档规范.md` |
| 用户怎么用（最终用户） | `docs/01-产品与需求/03-用户手册.md` |
| 项目计划 / 里程碑 / 风险 | `docs/01-产品与需求/04-项目计划与里程碑.md` |
| 找某个功能在哪个类 | `docs/03-设计与实现/02-代码地图.md` |
| 把项目跑起来 / 部署 / 升级 | `docs/05-部署与运维/01-本地运行与部署教程.md` |
| 知道产品做什么、边界在哪 | `docs/01-产品与需求/01-产品定位.md` |
| 理解架构与选型理由 | `docs/03-设计与实现/01-设计说明书.md` |
| 查某个版本改了什么 | `docs/release/RELEASE-*.md` |
| 看规划（当前 V4.0） | `docs/02-版本规划/V4.0-规划.md`（第 18 节是批 1 交付记录） |
| 查 bug 与踩坑 | `BUGS.md`（索引）→ `docs/bugs/`（按版本分卷） |
| 查待优化项 | `docs/02-版本规划/V4.0-规划.md` 第 17 节 |
| 查 2026-11-25 之前的历史决策 | `docs/archive/TODO-施工流水-至2026-11-25.md`（按主题搜） |
| 多实例 / 高可用 / 备份恢复 | `docs/05-部署与运维/02-部署与高可用.md`（含备份恢复与灾备演练）/ `docs/05-部署与运维/03-多实例与高可用演练.md` |
| 全部文档索引 | `docs/README.md` |

---

## 9. 开发辅助技能（给 IDE 用；勿直接改壳）

> **边界**：本节技能只服务于开发/评审/发布流程（CodeBuddy、Trae 等 IDE），**不是产品运行时的技能**。
> 产品运行时技能在数据库 `skill_definitions` 表，由 `SkillInitializer` / `SkillService` 管理（见 `docs/03-设计与实现/05-专家与技能体系.md`）。

技能按「本体 / 壳」两层放：

```
dev-skills/<name>.md                    ← 本体：唯一真值源，完整规范写在这，工具无关
dev-skills/vendor/<name>/               ← 第三方技能整包（SKILL.md + references/ + PROJECT.md…）
.codebuddy/skills/<name>/SKILL.md       ← 壳：frontmatter + 2 行摘要 + 指针，自动生成
.trae/skills/<name>/SKILL.md            ← 壳（同上）
```

装新技能、改技能的完整步骤见 **`dev-skills/README.md`**。

壳里的 `name` / `description` / 摘要正文全部由脚本从本体生成，**所以不存在「改了一处漏了另一处」**。
摘要写在自写本体 frontmatter 的 `summary:`（`|` 块标量，2 行以内）或第三方目录的 `SUMMARY.md`，
别省 —— 只写「去读某个文件」的壳，打开后看不出这技能是干什么的；也别写「这技能是什么」，那是 description 的职责。
技能格式（SKILL.md + YAML frontmatter）是跨工具通用的，只有目录名是工具特定的 ——
这就是为什么要拆两层，换工具不需要重写规范。

| 技能 | 用途 |
|---|---|
| `coding-manual` | 本项目的编码手册：动手前先讲思路等确认、选型顺序、影响面评估、方法粒度 |
| `aireview` | 按团队评审口径审查改动，输出分级问题清单 |
| `release-notes` | 生成版本发布说明 |
| `java-agent-navigator` | 先读代码地图定位类与调用链，避免全库搜索 |

第三方技能放 `dev-skills/vendor/<name>/`，整包保留上游文件（可能含 `references/`、`scripts/`），
旁边必有 `UPSTREAM.md`（来源 commit + 拉取日期 + 升级方法）和 `PROJECT.md`（本项目适配层）。
**上游文件不改一个字节** —— 改了就无法与上游比对；差异一律写进 `PROJECT.md`。

| 第三方技能 | 用途 | 前置条件 |
|---|---|---|
| `web-design-guidelines` | 按 Vercel Web Interface Guidelines 审查 UI（无障碍/焦点/表单/动效/排版） | 无；`PROJECT.md` 有 React→Vue 换算表，**评审前必读** |
| `playwright` | 终端驱动真实浏览器：截图、快照、点按、UI 流程回归 | `playwright-cli` 已全局装（v0.1.25），`--browser=chrome` 走系统 Chrome |

**落盘代码前先加载 `coding-manual`** —— 上面第 5 节只是摘要，完整口径在技能里。

改技能的正确姿势：

```bash
# 1. 只改本体，不要改壳（改了壳下次同步会被覆盖）
# 2. 同步到各工具
node tools/sync-skills.mjs
# 3. 提交前确认没漂（有漂移退出码 1，可挂进 pre-commit）
node tools/sync-skills.mjs --check
```

换开发工具（Claude Code / Cursor / Codex…）时：看 `tools/sync-skills.mjs` 顶部的 `TOOLS` 表，
加一行目录映射，然后 `--tools=<新工具>` 生成即可。不认 `SKILL.md` 的工具（如 Cursor 的
`.cursor/rules`）只能靠 `AGENTS.md` 兜底 —— 所以**第 5 节的硬约束必须保持简短且完整**。
