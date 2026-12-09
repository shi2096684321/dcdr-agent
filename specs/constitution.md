# constitution.md —— 一人公司多模态 AI 助手工作台

> SDD 项目的不可协商约束。与 `AGENTS.md` 同源：**AGENTS.md 是入口与索引，本文件只保留"任何功能都不能破"的判据**。
> 冲突时以 AGENTS.md 与 `dev-skills/coding-manual.md` 为准；本文件随其变更同步。
> 版本：1.0.0 · 适用：V4.0 未发版期

---

## 零、部署形态（2026-12-03 确定）

0. 产品是**个人本地单机部署**：单实例、单用户为主，数据库与工作区文件都在本机。
   不面向服务器上多用户共用的公共工作台；不实现跨进程锁、租约、多租户配额。
   并发边界 = 进程内锁 + 数据库唯一约束。新增能力不得以"多实例/多租户"为前提做设计。

---

## 一、架构与栈（不可替换）

1. Spring Boot 3.3.5 + **WebFlux** + Java 17。业务链路默认 `Mono`/`Flux`。
2. 持久化：Spring Data JPA + PostgreSQL 16 + pgvector（**维度锁死 1536**）。H2 仅 test scope。
3. LangChain4j core 1.19.0 与 community 1.19.0-beta29 必须成对升级。
4. 前端 Vue 3 + Vite 5 + Element Plus + Pinia；Node 18+。
5. 沙箱只走 opensandbox-server 的 HTTP 接口，应用**不持有 docker.sock**。

## 二、响应式纪律

6. 阻塞调用（文件 IO、JPA、外部 SDK）不得跑在事件循环线程上：切 `Schedulers.boundedElastic()`，或在服务层同步实现后由调用方调度。
7. 不给反应式链路加 `.block()`。

## 三、统一设施（禁止第二套）

8. 返回体一律 `Result`；业务异常一律 `BusinessException`；越权与不存在统一 **404**。
9. 归属校验一律 `OwnershipGuard` / `requireOwned`，工具层还要经 `WorkspaceContextResolver` 复核。
10. HTTP 客户端一律 `WebClientFactory.build()`，禁裸 `WebClient.create()/builder()`。
11. Key 加解密一律 `ApiKeyCipher`，推送渲染一律 `NotifyRender`。
12. **工作区文件访问的唯一入口是 `WorkspacePathResolver`**；任何工具/Service 不得直接拼 `root.resolve()` 后读写。绕过它等于所有沙箱校验作废。

## 四、配置与开关

13. `application.yml` 每个开关都写明"为什么是这个值、代价是什么、关掉回到哪一版"。
14. 涉及权限/费用/写操作的新能力，**代码默认 `false`**，仓库 yml 可覆盖 `true`；关闭即行为回到上一版。
15. 不硬编码版本号、单价、外部 URL、路径前缀。

## 五、数据

16. DDL 以 `docs/sql/vX.Y_schema.sql` 为规范来源，语句全部 `IF NOT EXISTS`、可重复执行。
17. 删除或改语义必须考虑存量数据：解析不了要能降级并保留原值。
18. 不造假数据、不在测试里断言自己构造的常量。

## 六、交付质量

19. 文件粒度硬上限：`views/*.vue` 800 行（`<script setup>` 450）、`components/*.vue` 400、composable/util 300、Java 类 500、单方法 80 行且嵌套 ≤ 3 层。
20. 改公共签名/常量/枚举/DTO 字段前必须 grep 全部调用方。
21. 不顺手重构无关代码；diff 里不混"搬家"与"改行为"。
22. 禁止编造验证结果：没跑过就说"未验证"。

## 七、安全与资产

23. 密钥、webhook、令牌不进代码/文档/测试/提交信息；`.env` 只读不改值。
24. 不删 `.codebuddy/`、`.workbuddy/`、`.trae/`。
25. 日志与响应体不得出现凭据、完整 URI、密钥。

## 八、文档

26. 能力变更同步 `docs/` 对应文件与 `docs/README.md`；`docs/` 文件名不改（全仓 140+ 处引用）。
27. bug 与踩坑写 `docs/bugs/` 对应版本分卷；待优化项写 `docs/02-版本规划/V4.0-规划.md` 第 17 节；历史施工流水在 `docs/archive/TODO-施工流水-至2026-11-25.md`（只读）。

---

## 附：产物域专属约束（本 constitution 的增补，不覆盖以上条款）

28. 产物（artifact）的**事实源只能是可重建的数据**：文件变更日志、显式声明记录，或数据库行；不接受"只存在于内存"的状态。
29. 产物登记不得改变文件内容，不得复制文件；它只回答"哪些文件算交付物"。
30. 任何产物接口都必须先过归属校验，再谈路径；跨用户/跨空间一律 404。
31. 产物列表必须有界（条数、天数、体积），禁止无限扫盘返回给前端。
