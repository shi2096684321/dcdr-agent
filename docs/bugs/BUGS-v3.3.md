# V3.3 · BUG 与踩坑记录

> 施工期：2026-10-21 ~ 2026-11-04（V3.3 发布 2026-11-04）。
> 条目逐字摘自根目录 `BUGS.md`，仅按版本/模块重新分组。

## 联网搜索与抓取

### V3.3 联网能力接入 DeepSeek（已实现，2026-11-02） · 联网抓取统计口径修复（2026-11-02）

**起因**：调用链里 `web[3条]` 看不出成败。查下去发现不只是文案问题 ——

1. `WebStat.extract()` 的 `results` 填的是 `ok + failed`（处理篇数），
   于是"试了 3 个 URL 全失败"和"3 个全成功"在 steps_json 里都是 3，标签都是 `web[3条]`；
2. `WebHealthService.emptyRate()` 用 `results == 0` 判"什么都没拿到"，而它自己的注释写的是
   "搜索没搜到 **与抓取全失败都算**" —— 全失败时 results=3 永远命中不了，抓取侧空结果率被系统性低估。

**改动**：
- `WebStat.extract()`：`results` 改为 `ok`（成功篇数）。失败篇数仍在 `extractFailed`，信息不丢。
- `LlmCallTrace.webTag()`：抓取分支显示 `web[成功/总数]`（`web[2/3]`）；两者皆 0 时退回 `web[0条]`，避免 `web[0/0]`。
- `LlmCallTrace.recordWeb()` 日志行：抓取显示"共处理 N 篇"，成败交给后面的 `抓取2/3`，不用 results 以免重复。
- 前端 `LlmCallLogView`：字段名 `results` 由"保留条数"改"可用条数"（搜索=保留数、抓取=成功数，中性词才两个都对）。
- 新增测试 `webExtractAllFailedReportsZeroResults`，并给原有用例补 `results == 2` 断言。

**影响面核查**：`results()` 的消费方只有三处 —— `emptyRate`（本次要修的）、
`avgKeepRatio`（有 `rawCount > 0` 过滤，抓取不参与）、`buildWeakSamples`（有 `rawCount >= WEAK_RAW_MIN` 过滤）。
`step.rawCount` 只在 `>= 0` 时写入，所以前端 `rawCount != null` 对抓取为 false，不会出现"上游 -1 条"。

**上线后会看到的变化**：健康度的"空结果率"会**上升**。这不是变差，是终于开始统计抓取失败了。
历史数据 `results` 仍是旧口径（ok+failed），趋势图上会有一个台阶 —— 按当前选择不回填；
若要消除，可用 `steps_json` 里本就存在的 `extractOk` 回填。

**验证**：`mvn -o compile` 通过；`LlmCallTraceTest` 12 项全过；`npm run build` 通过。

### V3.3 联网能力接入 DeepSeek（已实现，2026-11-02） · 联网用量"单价未配置"修复（2026-11-03）

**现象**：`agent-tools.web.pricing` 已在 application.yml 配好（deepseek 搜索/抓取 0.005、searxng 0），
但联网健康页的单价列仍是「未配 / 未配」、费用「—」、估算费用 ¥0.00。

**排查路径**（先拿真实响应，不要对着代码猜）：
1. 先排除"改了没重启"：运行进程 `classpath` 指向 `target/classes`，其中 yml 的复制时间
   23:34:31 早于进程启动 23:34:36，配置确实在启动前就位。
2. 用 `.env` 里的 `JWT_SECRET` 本地签一个 admin token，直连
   `GET /api/web-health/usage?days=30`：返回 `pricingConfigured: true`，
   但每个 provider 的 `searchPrice` / `cost` 全是 null —— **配了，但没查着**。
3. 写绑定探针（`YamlPropertySourceLoader` + `Binder`）打印 Map 的实际 key：
   `[deepseekweb_search, deepseekweb_extract, searxngweb_search, searxngweb_extract]`。

**根因**：Spring Boot 绑定 `Map` 的 key 时按 `ConfigurationPropertyName` 归一化，会把冒号这类
非字母数字字符**剔掉**。yml 里写 `"deepseek:web_search"`，内存里是 `deepseekweb_search`；
而 `WebUsageService.price()` 按字面拼 `provider + ":" + tool` 查表，永远 miss。

**为什么原有测试没拦住**：`WebUsageServiceTest` 全部用 `put("deepseek:web_search", …)` 手工
构造 map —— 那是"理想形状"，与真实绑定结果不同。测试通过只证明拼接逻辑自洽，
没有证明"配置真的能进来"。这类"测试用假数据绕过了框架行为"的坑，只有端到端探一次才发现。

**修复**：
- `price()` 两侧归一化后比较（只保留 ASCII 字母数字并转小写），同时兼容
  `deepseek:web_search` / `deepseek-web_search` / `deepseekweb_search` 三种写法。
- 新增 `pricingMatched`：配了单价但没有任何来源命中时置 false，前端提示「单价未匹配到来源」。
  否则界面给出的是一个"算出来的 ¥0.00"，比"未配置"更误导 —— 那等于把本次问题换个形式藏起来。
  只有 `none`（历史数据无 provider）时不提示：那是数据缺失，不是配置错误。
- 测试补两例：①照真实绑定形状（去冒号）构造 map；②key 与来源名对不上时 `pricingMatched=false`。

**验证**：`WebUsageServiceTest` 10 项通过；全量 715 项通过；`npm run build` 通过。
**待验证**：重启后端后页面应显示 `0.005 / 0.005`，估算费用约 ¥0.09（窗口内 13 次搜索 + 5 次抓取）。

### V3.3 修复：DNS 故障被误判成"关键词已收敛"，整次检索提前收口

**现象**：14:30–14:38 日志里每批任务都出现

```
联网搜索预算已用尽, 跳过本次搜索: 已搜 1/8 次, 去重来源 0 条(上轮 0), 原因=上一轮无新增来源
```

`api.deepseek.com` 解析失败的那十几分钟里，搜索全挂 → 来源数不涨 → 我 11-02 加的「零新增来源」闸
把它当成"模型在重复搜索"，第二轮起直接收口。网络一抖，整次联网检索就结束了，不只是少一次搜索。

**排查时发现闸本身还有两个 bug**（比 DNS 更值得修）：

1. **"上一轮"其实是"本轮开始时的快照"**。`distinctSources` 在 `executeTools` 开头算一次就用到底，
   而 `prevRoundDistinctSources[0]` 是上一轮结束时的值 —— 两者指向同一个累积列表，**永远是同一个数**，
   `distinctSources <= prev` 恒真。于是只要上一轮正常结束，**本轮从第二条搜索起必然被拦**：
   一轮并行 3 个关键词实际只跑 1 个，日志却写着"上一轮无新增来源"。这也解释了 11-02 之后
   每次对话的搜索次数为什么都卡在"轮数"这个量级。
2. **搜索失败与"搜到了但没有新站点"共用同一个信号**。前者是外部故障，正确反应是换词重试；
   后者才是收敛证据。混在一起 → 一次 DNS 抖动等于判定收敛。

**修复**：
- 原先只传一个 `int[]`，改成一个跨轮状态对象 `WebRoundState`：`distinctSources`（每执行完一次搜索
  就回写真实值）+ `noGainStreak`（连续几次"执行成功却没带回新来源"）。
- `WebSearchBudget.nextNoGainStreak`：搜索失败**既不累加也不清零**（等价于"这一次没发生"）；
  有新增则清零，无新增才 +1。收敛阈值 `NO_GAIN_THRESHOLD=2` —— 单次撞上同批转载站点很常见，
  连着两次才说明换词也没用。
- 收敛判定不再豁免"本轮第一次搜索"：阈值现在基于真实执行结果，攒够就该停；`max-search-per-turn`
  与 `MAX_TOOL_ROUNDS` 仍是兜底。
- 回灌文案与日志改成"连续 N 次搜索都没有返回新站点"，不再谎称"上一轮"。

**验证**：`WebSearchBudgetTest` 15 项（新增 4 项：失败不计入、失败不清零、有新增清零、单次不收敛）、
`RebuildCompactTest` 9 项，共 24 项通过。未跑全量（按约定只跑相关类）。
**待验证**：重启后端后，同一个多关键词任务应能在一轮里真的并发多个搜索；DNS 故障期间日志应出现
"连续无新增 0 次"的放行记录而不是收口。

### V3.3 修复：搜索结果的排序责任归位（DeepSeek 保序 / SearXNG 自排 / 抓取不再按 URL 特征重排）

**起因**：用户问"search 的排名是官方排好的，还是需要我们内部排"。

**查证结论**：
- **DeepSeek**：官方文档把 `rerank_score` 定义为"排序分数(0~3，综合相关性/权威性/时效性)"，
  第三方对 1000 条结果的实测是 "Results were consistently sorted by that score" ——
  数组顺序即降序，我们只做阈值过滤 + URL 去重，**保序是对的**（`mapResults` 里加了注释固化这个结论）。
- **SearXNG**：多引擎结果的聚合，顺序是引擎之间的混合次序，不代表相关性。之前完全没排，
  清洗又按 limit 截断 —— 等于"随机截前 N 条"。现在 `sortByEngineScore` 按它的 `score` 降序
  就地重排（必须在 `cleanWithReport` 之前，否则好结果先被截掉）；稳定排序，缺 score 的视为 0 分保序。

**修掉的真 bug**：`enrichWithExtract` 的候选此前按 `articleScore`(URL 特征) 降序取前 N 篇。
这个分数只看 URL 里有没有 `/job/`、数字 id、日期，**与相关性无关** ——
官方排第 1 的详情页若路径是 `/careers/backend-engineer`(0 分)，会被排到第 8 位
`/zhaogong/341962660.html`(41 分)之后。"抓最相关的那篇"变成"抓最像文章的那篇"，
`EXTRACT_TOP_N=1` 之后等于"抓错一篇 = 整次搜索没有正文兜底"。

**做法**：
- 新增 `pickExtractCandidates(srcs, max)`：按传入顺序遍历（顺序即相关性），
  用 `articleScore <= UNFETCHABLE_SCORE(-100)` 剔除聚合首页/静态资源/非法 URL（可行性过滤），
  再过滤非具体文章页、已带正文、重复 URL，取前 N。
- `articleScore` 的职责从"排序"降级为"可行性判断"，注释已改写。
- `SearxngSearchProvider` 抽出 `sortByEngineScore`（包级，可单测），在 parse 里清洗前调用。

**验证**：新增 `ExtractCandidateTest` 6 项（保序/前 N 保序/跳过聚合页/跳过已有正文/去重/空入参）、
`SearxngEngineRankTest` 4 项（降序/无 score 保序/缺分排后/空入参）；
连同 `RebuildCompactTest` 12、`WebSearchBudgetTest` 18、`SearchResultCleanerTest` 26，
共 68 项通过；`mvn -o compile` 通过。

## 前端

- ✅ **切换一级页面后对话流式状态丢失**（2026-10-27）：`ChatView` 原先由 `v-if` 直接卸载，
  组件内的 `streaming`、流式内容和当前会话全部重建，用户切回来后无法继续查看生成过程。
  现用 Vue `KeepAlive` 只缓存对话页，切走时停用而非卸载，SSE 读取、消息和输入状态均保留；
  其他页面生命周期不变。该方案解决应用内导航，不等同于刷新/关闭浏览器后的服务端任务恢复。

## 推送

### V3.3 修复：钉钉岗位推送表格转卡片后仍挤成一行

**现象**：每日岗位推荐推送在钉钉里没有排版，9 个字段被 `｜` 连成一条。
原始 Agent 输出本身是合法 Markdown 表格，`NotifyRender.forIm` 也正常转成了列表，
公司名甚至带 `**加粗**`，所以问题不在"没转"。

**根因**：钉钉官方 markdown 的换行要求是「`\n` 前后各两个空格」，单 `\n` 会被折叠。
`appendTable` 生成的三行字段用的是单换行，到客户端就重新拼成了一行；
另外表格第一列携带 `[[1]]` 引用角标，IM 没有来源卡片，角标只增加噪音。

**做法**：
- `NotifyRender` 新增 `IM_LINE_BREAK = "  \n"`，表格转出的标题与字段行统一使用硬换行。
- `forIm` 入口移除 `[[n]]` 角标（只匹配 1~3 位数字，避免误伤普通双中括号）。
- 钉钉仍不支持 Markdown 表格，因此保留"表格 → 岗位卡片"的转换，不尝试伪造表格。
  将来若改用企业微信，可评估切换 `markdown_v2`（官方支持表格），但客户端需 4.1.38+。

**验证**：`NotifyImRenderTest` 新增线上真实输出用例（带 `[[1]]`、9 列）断言硬换行与角标移除；
`NotifyImRenderTest 8 / NotifyTemplateTest 20 / DingtalkBotNotifierTest 10`，共 38 项通过。
