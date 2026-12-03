# V3.2 · BUG 与踩坑记录

> 施工期：2026-10-14 ~ 2026-10-21（V3.2-ui 发布 2026-10-21）。
> 条目逐字摘自根目录 `BUGS.md`，仅按版本/模块重新分组。

## RAG 与检索

### V3.2 RAG 重排（Rerank）接入百炼（2026-10-08） · 踩坑记录

- **同族模型的 rerank 端点并不统一，不能混用**：`qwen3.7-text-rerank` 走
  `/api/v1/services/rerank/text-rerank/text-rerank`（嵌套 `input`/`parameters`），
  而 `qwen3-rerank` 走 `/compatible-api/v1/reranks`（扁平结构）。SDK `TextReRank` 固定前者
  → 只有 `qwen3.7-text-rerank` / `gte-rerank-v2` 能直接调通，`qwen3-rerank` 需另写适配器。
- **`relevance_score` 是"单次请求内的相对分"**（官方明确），不可跨请求比较；
  故 `rerank.min-score` 是"本次候选内的相对门槛"，与向量 `min-score` 的绝对相似度语义**不同**。
- `gte-rerank` 已于 **2026-05-30 下线**，勿再使用。

## 联网搜索与抓取

### V3.2 自建联网搜索（替代第三方 Tavily）（2026-10-09） · 踩坑记录

- **crux 必须锁 4.x**：5.x 已重构为 Kotlin 协程（`Crux#extractFrom` 是 suspend 函数）
  并**移除了 `articles.ArticleExtractor`**（只剩 LinkUrl / ImageUrl 提取），从 Java 调用需协程桥接；
  4.0 保留同步链式 API：`new ArticleExtractor(HttpUrl, html).extractMetadata().extractContent().getArticle()`。
- **⚠️ crux 4.0 的 `Article.document` 取法有坑（实测踩到并修复）**：
  它把提取出的正文元素**直接挂在 Document 根下**，与自动创建的空 `<body>` **平级**，
  因此 `article.getDocument().body().html()` **恒为空**（正文其实在 `html()` 里，`text()` 有值）。
  必须先 `Jsoup.parse(doc.html())` **重新解析一次**（jsoup 会把游离元素归入 body）再取 body，
  否则转 Markdown 为空、抓取被误判成"提取不到正文"。
  实测对比：不重新解析 → Markdown 长度 0；重新解析后 → 正常提取（样例页 740 字符）。
- **SearXNG 在 Docker 20.10.8 上起不来**：旧 seccomp profile 拦截 glibc 的 `clone3`，
  容器内 `pthread_create` 失败报 `RuntimeError: can't start new thread`（实测容器反复 restarting）。
  与 postgres / opensandbox-server 同因，解法：`security_opt: [seccomp=unconfined]`。
- **SearXNG 默认引擎在国内全部不可用**：镜像默认启用 brave / duckduckgo / google / wikipedia 等，
  实测响应 `unresponsive_engines` 全是 timeout，搜索返回 **0 条结果**；
  而 `baidu` / `bing` / `360search` / `sogou` / `quark` 在默认配置里都是 `disabled: true`，需显式启用。
  覆盖语法（源自容器内 `searx/settings_loader.py#update_settings`）：
  `use_default_settings.engines.keep_only` 只做**筛选**、不改 disabled；自定义 `engines` 段与默认定义
  **按 name 递归合并**（只覆盖写到的字段）。故两者配合：keep_only 只留国内引擎 + engines 段逐条 `disabled: false`。
  bing 建议同时设 `base_url: https://cn.bing.com`（官方注释："for instances hosted in China"）。
- **readability4j 不可用**：虽为纯 Java 且有 `ArticleExtractor`，但其 pom 把
  `logback-core` / `logback-classic 1.2.3` 与 `junit 4.12` 声明为 **compile 依赖**（上游失误），
  会与 Spring Boot 的 logback 冲突，需大量 exclusion 才能用。
- **SearXNG 必须在 `settings.yml` 开启 `search.formats: [html, json]`**，
  否则 `/search?format=json` 返回 403，搜索工具直接不可用。
- **三个不可变更的契约**（改了编排层就废）：
  1. 工具名必须为 `web_search` / `web_extract` —— `AgentOrchestrator` 对其有硬编码特判；
  2. `web_extract` 的参数名必须为 `urls`（数组或单值）—— `enrichWithExtract` 按此名传参；
  3. `web_extract` 的**完整正文必须放在 `sources[0].content`** —— 编排层从这里取全文，
     再经 `cleanMarkdownContent` 清洗后写回搜索来源。
- **中文站点编码**：必须用 `bodyToMono(byte[].class)` + `Jsoup.parse(InputStream, null, url)`
  交给 jsoup 按 `<meta charset>` 判定编码；直接取 `String` 会让 GBK 站点乱码。

### V3.2 自建联网搜索（替代第三方 Tavily）（2026-10-09） · 踩坑记录（抓取侧）

- **列表符号清洗的「逐行行首判断」会静默失效**：最初用
  `(?m)^\s*[•…]\s+` 正则、后改逐行 `stripLeading()` + 行首字符判断，**两种写法实测都不生效**
  （调试确认真值：常量含 U+2022、`indexOf` 返回 1、该符号确在行首，条件却未命中 —— 根因未完全定位，
  疑与不可见字符有关）。**最终改为逐字符扫描**（`stripBullets`）后生效。结论：这类清洗不要依赖
  「行首定位 + 空白判定」，逐字符扫描最可靠。
- **`Character.isWhitespace` 不认 NBSP**：U+00A0 / U+202F 等虽然视觉上是空白，
  `isWhitespace` 返回 **false**，导致「符号后必须紧跟空白」这类校验失效。
- **Java 的 Unicode 转义在词法阶段处理，注释里同样生效**：注释中写 `\uXXXX` 形式的占位说明
  会直接导致**编译失败**（`非法 Unicode 转义`），本项目已实际踩到。

## 工具系统

### 待优化 BUG · [BUG] `web_extract` 的 schema 构建静默失败，导致该工具对 LLM 不可见

- **状态**：✅ 已修复（2026-10-11，按方案 a 修改 `schemaMap` 返回可变 Map）；
  2026-10-10 由新建的 `ApplicationContextTest` 发现
- **现象**：启动日志出现
  `ERROR ToolRegistry - 注册 web_extract 的 ToolSpecification 失败, 已注册执行但不暴露给 LLM`。
  工具注册数显示 9 个，但真正暴露给模型的 `ToolSpecification` 只有 8 个 ——
  模型永远不知道 `web_extract` 存在，**「搜索后串联抓取正文」这条链路实际是断的**，
  且不报错、不影响启动。
- **根因**：`JsonSchemaConverter.schemaMap`（`JsonSchemaConverter.java:232-237`）两个分支
  都返回**不可变 Map**：
  ```java
  if (description == null) return Map.of("type", type);
  return Map.of("type", type, "description", description);
  ```
  而 `fromSchemaElement` 的 `JsonArraySchema` 分支（`:187-192`）需要在该 Map 上补 `items`：
  ```java
  Map<String, Object> m = schemaMap("array", a.description());
  if (a.items() != null) m.put("items", fromSchemaElement(a.items()));  // ← 抛 UnsupportedOperationException
  ```
  其他基础类型（string / integer / boolean / enum）都是 `return schemaMap(...)` 直接返回、
  不再修改，故不受影响；`WebExtractTool` 是项目里**唯一**使用 `JsonArraySchema`（数组参数 `urls`）
  的工具，因此只有它中招。
- **修复方案**（二选一，推荐 a）：
  a. `schemaMap` 改为返回可变 Map（`new LinkedHashMap<>()` + 条件 `put`），语义上
     "供调用方继续扩展的 schema Map" 更合理，一处根治；
  b. 仅让 `JsonArraySchema` 分支自建可变 Map（改动更局部）。
  **验证方式**：修完后 `mvn test -Dtest=ApplicationContextTest` 应全绿
  （`allStreamingToolsExposedToLlm` 断言"所有 `supportsStreaming()` 的工具都必须出现在
  `getStreamingToolSpecifications()` 中"，正是为此类静默失败兜底）。
- **为什么长期没被发现**：异常被 `ToolRegistry.register` 的 `catch` 吞掉（只记 ERROR 日志、
  不阻断启动）；`mvn compile` 完全无感；只有"实际发起对话并观察模型是否调用该工具"才可能察觉。

- ✅ **`web_extract` schema 构建静默失败、对 LLM 不可见**（2026-10-11）：根因是
  `JsonSchemaConverter.schemaMap` 返回不可变 `Map.of(...)`，而数组分支需继续追加 `items`，
  抛 `UnsupportedOperationException` 后被 `ToolRegistry.register` 的 catch 吞掉（工具注册成功但
  对模型不可见）。已改为返回可变 `LinkedHashMap`；由 `ApplicationContextTest` 的
  `allStreamingToolsExposedToLlm` 断言兜底（详见本卷「工具系统」中同名的待优化 BUG 条目）。

## 前端

- ✅ **`CsvWriter.lineCount()` 与注释语义相反**（2026-10-11）：注释声明「已写入的行数(不含表头)」，
  但实现是「按行分隔符切分已拼接的整串文本后数段数」，而 `header(...)` 直接复用了 `row(...)`
  —— 于是**表头被一并计入，多算 1 行**。
  修复：改为显式计数（仅 `row(...)` 累加 `dataRows`，`header(...)` 不参与），
  顺带省掉每次调用都对全串文本做一次 `split` 的开销。
  **改动前已确认：`lineCount()` 在生产代码中没有任何调用方**（唯一引用是测试类自身；
  `CostReportService.exportCsv` 虽使用 `CsvWriter` 但未调用它）→ 修改语义无兼容性风险。
  由 `CsvWriterTest#headerIsNotCounted` 锁定。

- ✅ **`cleanMarkdownContent` 页脚截断误删后半篇正文**（2026-10-11）：原实现为「命中页脚关键词即
  从该行起全部截断」且**不区分位置**（源码中 `ratio` 计算后的 if/else 两分支内容完全相同，实际未生效），
  于是正文里一句「请 Subscribe 我们的栏目」会把其后全部正文删掉。已补回位置门槛 ——
  新增常量 `FOOTER_TAIL_RATIO = 0.7`，仅**尾部区域**命中才截断。
  **取舍**：正文中部的真页脚不再被裁剪 —— 误删正文的代价远高于残留一段页脚噪音。
  由 `CleanMarkdownContentTest#footerKeywordInBodyDoesNotTruncate` 锁定
  （该断言此前断言的是"会被误删"，修复后已反转）。

## 测试与构建

### V3.2 测试体系基建（2026-10-10） · 踩坑记录（可复用结论）

- **本机 Docker 20.10.8 的 seccomp 会阻断容器内 initdb**：现象是容器以退出码 1 结束、
  `database system is ready to accept connections` 永远等不到。`docker-compose.yml` 早已用
  `security_opt: [seccomp=unconfined]` 绕过，**Testcontainers 起的容器必须用同样方式绕过**：
  ```java
  .withCreateContainerCmdModifier(cmd ->
          cmd.getHostConfig().withSecurityOpts(List.of("seccomp=unconfined")))
  ```
  升级 Docker 到 20.10.10+ 后，这两处（compose 与测试）都可移除。
- **docker-java 的 `HostConfig` 用 fluent 命名**：是 `withSecurityOpts(List)`，
  **不是** `setSecurityOpt(...)`。拿不准时直接 `javap` 查本地 jar，比翻文档快且准。
- **H2 profile 下 `document_chunks` 表建不出来**：H2 不认识 `vector(1536)` 类型，建表语句被拒，
  其后引用该表的 DDL 连带失败（日志表现为 `H2 JdbcSQLSyntaxErrorException: Table "DOCUMENT_CHUNKS"
  not found` 的 WARN）。这与 `application.yml` 的注释一致("H2 默认 profile 不支持 pgvector")。
  **不影响单元测试**（它们不碰该表），但说明 RAG 相关功能只能在 pg profile 下验证 ——
  现在由 `RagVectorStoreIT` 覆盖。
- **改用真实建库脚本后, 测试数据必须满足脚本声明的完整外键链**（第七批一次性暴露）：
  `document_chunks.doc_id → documents(id)`、`document_chunks.kb_id → knowledge_bases(id)`、
  `knowledge_bases.user_id → users(id)`。而 JPA 实体只用普通 `String` 列表达关联字段、
  **没有 `@ManyToOne`**, 所以"实体推导建表"时根本不存在外键, 凭空插入也能成功。
  修复：测试数据自底向上补齐 `users → knowledge_bases → documents → document_chunks`。
  **教训**：实体映射与建库脚本是两套独立来源, 只有"用脚本建表"才能发现二者分歧 ——
  而这个约束在生产环境是真实存在的（写数据必须先满足外键）。
- **本机 `JAVA_HOME` 指向 JDK 8（`D:\jdk1.8.0_202`），而项目要求 JDK 17**：
  跑 Maven 前必须显式切到 JDK 17（`D:\app\jdk17`），否则报 `Method.invoke(Method.java:498)`
  这类 JDK 8 行号的诡异堆栈。`scripts/run-tests.ps1` 已内置"按候选路径挑出 >= 17 的 JDK"。
- **PowerShell 5.1 读取「UTF-8 无 BOM」的 `.ps1` 会按 GBK 解码**：中文注释直接变成乱码，
  导致**解析器报语法错**（报错信息里全是乱码就是该症状，而非真的写错了语法）。
  修复：脚本必须以 **UTF-8 with BOM** 保存 —— 项目既有的 `scripts/backup-db.ps1` 正是带 BOM 的，
  可作为编码惯例参考。
- **`$ErrorActionPreference = 'Stop'` 与外部命令不兼容**：PowerShell 会把**原生命令**
  （`java -version`、`mvn`）写到 stderr 的任何输出都当成错误并抛 `NativeCommandError` ——
  哪怕命令实际成功（实测：JVM 的 `HotSpot warning`、Maven 告警都会触发）。
  结论：调用外部命令的脚本**不要设 `Stop`**，一律用 `$LASTEXITCODE` 判断成败。
- **测试失败先怀疑夹具与预期, 再怀疑产品代码**（本批连续两例）：
  - `SearchResultCleanerTest` 首版用了 `/x` 这种不真实的单层短路径 URL, 被栏目页规则正确过滤掉;
  - `JsonSchemaConverterTest` 误以为 `JsonObjectSchema.builder().build().properties()` 返回 `null`
    （实际返回**空 Map**）。
  两处都不是产品缺陷, 是断言写错。
- **测试夹具的 URL 必须贴近真实形态**：`SearchResultCleanerTest` 初版用了 `/x` 这种单层短路径，
  被 `SHALLOW_SECTION_PATH` 规则正确判为栏目页过滤掉，导致"去重"断言意外变成 0 条。
  **这不是代码 bug, 而是夹具不真实** —— 构造测试输入时应按生产数据的形态来
  （真实文章 URL 一般含数字 ID 或两层以上路径）。
- **`application.yml` 里 `spring.profiles.active: pg` 是写死的**：必须用 `@ActiveProfiles("test")`
  覆盖，否则测试会去连真实 PostgreSQL。**测试配置一律放 profile-specific 文件，不要改主 `application.yml`**。
- **`@SpringBootTest` 会执行 `ApplicationRunner` / `CommandLineRunner`**：它经
  `SpringBootContextLoader` 走 `SpringApplication.run()`，故启动期注册逻辑（工具注册 / 模型注册 /
  预置模板插入）在测试中**真实发生**。好处："注册期转换"这类只在启动时执行的逻辑也被覆盖了
  —— 本次发现的 `web_extract` 缺陷正属此类。
- **别只看 `Tests run` 就给"环境能力"下结论**：本小节曾并存两条自相矛盾的记录 ——
  早期依据 `Tests run: 5, Failures: 0` 断言"该向量列在 H2 下能正常建表"（错误结论），
  而实际建表**一直失败**（原因见上方"H2 profile 下 `document_chunks` 表建不出来"那条：
  Hibernate 建表失败只记 WARN、不中断上下文，故上下文照常启动、测试照常全绿）。
  **教训**：判定"某项能力在当前环境是否可用"，依据应当是 **DDL / 驱动日志**，
  而不是"测试是否全绿" —— 后者只能说明"没有测试踩到那个坑"，不能说明"那个坑不存在"。
