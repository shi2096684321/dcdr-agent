# 前端优化方案（样式 + 加载/渲染性能）

> 范围：`frontend/src` 下全部 `.vue` 与 `styles/*.css`
> 状态：**21 项全部落过代码**，其中 15（拆分 ChatView）与 21（工程化）为部分完成；
> 2 / 5 / 18 / 19 / 20 另有明确的未做子项，逐项见下表与「变更记录」
> 日期：2026-11-25 建立，2026-11-26 最终状态
>
> 第一部分为样式（1–8），第二部分为加载与渲染性能（9–15），第三部分为运行时 / 网络 / 可访问性（16–21）。

## 总览与进度跟踪

> 状态：⬜ 未开始 · 🟨 进行中 · ✅ 完成 · ⏸ 待确认。改完一项就更新这里，并在「变更记录」里记一行。

| # | 项目 | 优先级 | 主要文件 | 风险 | 状态 |
|---|---|---|---|---|---|
| 1 | 去掉 `transition: all` | P0 | 多个 .vue | 低 | 🟨 已改代码，待验证 |
| 2 | 毛玻璃前缀 + 降级 | P0 | base.css + 7 个组件 | 低 | 🟨 已改代码，待验证（第 3 步"常驻面板去 blur"未做） |
| 3 | 侧栏折叠不动画 width | P0 | ChatView | 中 | 🟨 折中方案已改（仍动画 width，加 contain），待验证 |
| 4 | CreativeView 变量统一 | P1 | CreativeView | 低 | 🟨 已改代码，待验证 |
| 5 | 硬编码颜色抽令牌 | P1 | theme.css + 多组件 | 中 | 🟨 已改代码，待验证（按钮 `#fff`、预览遮罩未动） |
| 6 | z-index 分层 | P1 | theme.css + 弹层组件 | 中 | 🟨 已改代码，待验证 |
| 7 | 气泡样式去重 | P1 | ChatView / MessageBubble | 中 | 🟨 已改代码，待验证 |
| 8 | 移动端断点 | P2 | ChatView / QuestionNav | 中 | 🟨 已改代码，待验证（仅聊天页） |
| 9 | 视图异步加载 + KeepAlive max | P0 | App.vue | 低 | 🟨 已改代码，待验证（KeepAlive max 不需要，见变更记录） |
| 10 | Element Plus 按需 + 图标去全局 | P0 | main.js / vite.config.js | 中 | 🟨 已改代码，待 `npm install` + 验证（样式仍整包） |
| 11 | 气泡 HTML 缓存 / v-memo | P0 | MessageBubble / ChatView | 中 | 🟨 缓存已改，待验证；v-memo / content-visibility 暂不做 |
| 12 | 流式增量渲染 | P0 | ChatView / useMarkdown | 高 | ✅ 已改：`utils/streamMarkdown.stablePrefixLength` + `streamHtml` 前缀缓存，单测覆盖切分规则与"拼接 = 整体渲染" |
| 13 | highlight.js 语言按需 | P1 | useMarkdown.js | 中 | 🟨 已改代码，待验证 |
| 14 | 体积分析 + 分包 + 压缩 | P1 | vite.config.js | 低 | 🟨 分析 + 分包已改，待 `npm install` 验证；压缩不做（见变更记录） |
| 15 | 拆分 ChatView | P1 | ChatView | 高 | 🟨 已拆出 `ChatInputBox`（草稿归子组件，打字不再重渲染消息列表）与 `ChatContextPanel`；侧栏 / 消息区 / 逻辑 composable 未拆，见变更记录 |
| 16 | 轮询在标签页后台不停 | P1 | Creative / ScheduledTask / WebSearchEval / TaskConversation | 低 | 🟨 已改代码，待验证（原"KeepAlive 下不停"判断有误，见变更记录） |
| 17 | axios 超时 + 401 去重/刷新 | P0 | api/http.js | 中 | ✅ 已改（后端 `/api/auth/refresh` 已存在，无需新增接口）：默认 30s + 长接口按 URL 放宽到 10 分钟、并发 401 单飞续签并重放一次、跳登录去重；`api/stream.js` 的 SSE 补同样的续签重放。待联调验证 |
| 18 | 图片懒加载 + 尺寸 | P1 | 多组件 + useMarkdown | 低 | 🟨 已改代码，待验证（宽高未写，见变更记录） |
| 19 | 首屏骨架 + 资源提示 | P1 | index.html | 低 | 🟨 骨架已加，待验证；资源提示 / SVG 图标未做 |
| 20 | 可访问性 | P1 | 多组件 + base.css | 低 | 🟨 部分完成，待验证（`kb-item` / `gtab` 键盘可达已补；其余 `div @click` 与装饰性图标未做，见变更记录） |
| 21 | 工程化（lint / 体积检查 / 错误上报） | P1 | 构建 / CI | 低 | 🟨 ESLint + Stylelint 护栏、体积预算、错误兜底已加；**上报通道（Sentry / 自建接口）未接**，见变更记录 |

## 统一执行路线

| 阶段 | 内容 | 目的 |
|---|---|---|
| 0 | 第 14 项只装 visualizer，跑 `vite build` + Lighthouse | **记录基线**（见下方表格） |
| 1 | 16、1、2、9、18 | 低风险快改，见效明显 |
| 2 | 10、11、14（分包/压缩）、13 | 首屏体积 + 聊天渲染 |
| 3 | 4、5、6、20 | 令牌与可访问性整理（深/浅主题各回归一次） |
| 4 | 17（确认后端后）、19、3、7、8 | 交互与布局 |
| 5 | 12、15、21 | 较大改动，单独排期 |

每个阶段建议单独一个提交 / PR，便于回滚。

## 基线与对比数据

> 阶段 0 填写基线，之后每个阶段结束补一列。

| 指标 | 基线 | 阶段 1 | 阶段 2 | 阶段 3+ |
|---|---|---|---|---|
| 主包 JS（gzip） | | | | |
| 首屏 CSS（gzip） | | | | |
| Lighthouse 性能分 | | | | |
| LCP | | | | |
| TBT | | | | |
| 200 条消息会话滚动帧率 | | | | |
| 后台每分钟请求数（进过创意页后） | | | | |

> **2026-11-26 实测（改动全部完成后跑 `npm run build`）**：入口 `index-*.js` 90.2 KB gzip、
> 首屏 CSS 20.6 KB gzip；分包 `element-plus` 293.6 KB、`markdown` 53.3 KB、`vue-vendor` 35.1 KB、
> `axios` 17.3 KB（均 gzip）。
> **阶段 0 的基线没有在改代码前采集，已无法回溯**，所以上表"基线"列留空、不与本行对比；
> 后续要看趋势请用 `npm run build:analyze` 生成 `dist/stats.html`。
> `element-plus` 单 chunk 909.7 KB（raw）仍超 `chunkSizeWarningLimit: 800`，所以构建照旧打警告 ——
> 要消掉得把这组再拆（如 table / date-picker 单独按需），属第 14 项后续。

## 变更记录

| 日期 | 内容 |
|---|---|
| 2026-11-25 | 建立文档：样式 1–8、性能 9–15、运行时/网络/可访问性 16–21；代码尚未修改。文件由 `frontend-style-optimization.md` 更名为 `frontend-optimization.md` |
| 2026-11-25 | 第 16 项：新增 `composables/usePolling.js`（KeepAlive 切走 / 标签页隐藏时暂停，恢复时补拉）；CreativeView 线程池轮询、ScheduledTaskView 计时与刷新、TaskConversationView 等待轮询改用它；WebSearchEvalView 补 onActivated/onDeactivated；ScheduledTaskView 空闲时 clock 改为每分钟更新。视频生成轮询保持原样（有任务才跑）。待 `npm run dev` 验证 |
| 2026-11-25 | 第 1、2 项：`theme.css` 新增 `--dcdr-transition-props`；12 个文件共 53 处 `transition: all` 改为 `transition: <时长> <曲线>; transition-property: var(--dcdr-transition-props)`（ChatView 15、CreativeView 12、MessageBubble 9、KnowledgeBaseView 8、GenerationDetailDialog 4 等）；所有 `backdrop-filter` 补 `-webkit-` 前缀（12 处）；`base.css` 新增减少透明度 / ≤768px 时关闭毛玻璃的降级规则。待验证 |
| 2026-11-25 | 第 9 项：`App.vue` 中 CreativeView、KnowledgeBaseView、ExpertHub、AutoHub、OpsHub、MemoryView、AdminView 改为 `defineAsyncComponent` 按需加载（工作台内二级页随容器一起拆包）；ChatView、AuthView 保持同步。登录后（`loadModels` 末尾）空闲时预取 KnowledgeBase / Creative。核对后发现 KeepAlive 只包了两个 ChatView 实例，其余视图切走即卸载，`:max` 无意义，未加。待 `npm run build` 对比体积 |
| 2026-11-25 | **更正第 16 项**：全项目只有 App.vue 一处 `<KeepAlive>`，且只包 ChatView。CreativeView、ScheduledTaskView 等切走时会卸载，原有 `onUnmounted` 清理本来就有效，"进过创意页后每 6s 后台请求"的判断是错的。已改的 `usePolling` 仍然有用：浏览器标签页切到后台时暂停轮询、回来补拉；若以后这些视图被放进 KeepAlive 也能正确暂停。ScheduledTaskView 空闲时 clock 改为每分钟更新也仍有效。优先级下调为 P1，验证清单第 1 条改为验证"标签页隐藏时轮询暂停" |
| 2026-11-25 | 第 10 项：`main.js` 去掉 `app.use(ElementPlus)` 和全量图标注册；`vite.config.js` 加 `unplugin-vue-components` + `ElementPlusResolver({ importStyle: false })`（`dirs: []`、`dts: false`）；`package.json` devDependencies 加 `unplugin-vue-components`。**样式仍整包引入**：`element.css` 有 41 条 `.el-*` 覆盖依赖加载顺序，按需样式留待后续。图标核对：只有 AdminView / AuthView / AppHeader 用到，均已局部 import。`ElMessage` / `ElMessageBox` 一直是从 `element-plus` 具名 import，不受影响；`v-loading`（约 30 处）由插件自动解析。未引入 `unplugin-auto-import`（项目没有不 import 就直接用 `ElMessage` 的写法） |
| 2026-11-25 | 第 18 项：**更正**——消息图片和来源 favicon 原本已有 `loading="lazy"`，原文档"全都没有"不准确。本次：`useMarkdown.js` 新增 image 渲染规则，正文 markdown 图片统一加 `loading="lazy" decoding="async" referrerpolicy="no-referrer"`；MessageBubble 图片 / favicon、ChatView 生成图补 `decoding="async"`，favicon 补 `referrerpolicy="no-referrer"` 和 `alt=""`；CreativeView 胶片条 `.cell-img`、SkillMarketView 图标补 `loading="lazy" decoding="async"`（后者加 `referrerpolicy`）。logo / 头像是本地小图且在首屏，未加 lazy。宽高属性未写：头像 / favicon 尺寸已由 CSS 固定，不会跳动；消息图片尺寸未知，可后续让后端返回宽高后用 `aspect-ratio` 占位 |
| 2026-11-26 | 第 11 项：`MessageBubble.vue` 正文改为 `bubbleHtml` computed（只在 `displayContent` / `msg.sources` 变化时重新跑 markdown-it + 高亮）；来源卡片标题与正文改为 `sourceHtml` computed（依赖来源列表与 `expandedSources`），模板不再直接调 `renderBubble()` / `renderInline()` / `sourceBodyHtml()`。原函数保留未删。**暂不做**：① `v-memo`——ChatView 每行 MessageBubble 依赖全局 `streaming`、`editingSeq`、`v-model:editBuffer`、提问 / 审批卡片插槽等，依赖列不全会导致不刷新，风险大于收益；② `content-visibility: auto`——`.turn` 行被问题导航 / 滚到底逻辑测量位置，估算高度会让定位跳动，需单独验证。长对话的进一步优化留给第 12 项（流式增量）和虚拟列表 |
| 2026-11-26 | 第 13 项：`useMarkdown.js` 静态语言从 24 种减为 12 种（bash、css、java、javascript、json、markdown、python、shell、sql、typescript、xml、yaml；Java 保留是因为后端是 Java 项目）。其余 12 种（c、cpp、csharp、diff、dockerfile、go、ini、kotlin、nginx、php、ruby、rust）改为 `import()` 按需加载，`LAZY_LANGS` 显式登记常见别名（cs / c# / rs / golang / kt / rb / patch / toml 等）。首次出现时先输出纯文本并触发下载，加载完成后自增响应式 `langVersion`；`highlightCode` 读取它，所以 MessageBubble 的 `bubbleHtml` computed、ThinkingTrace / 流式气泡模板会自动重渲染出高亮版本。下载失败时下次再试。注意：WorkflowView 等非响应式调用处首次遇到冷门语言只显示纯文本，下次渲染才高亮 |
| 2026-11-26 | 第 4、5、6 项：**第 6 项**——`theme.css` 新增 `--dcdr-z-viewer`(200) / `--dcdr-z-modal`(3000) / `--dcdr-z-palette`(3200) / `--dcdr-z-preview`(9999)，替换 WorkspaceSelector(3000、3100→modal+100)、WorkspaceChangePanel、ExecOutputPanel(3000)、CommandPalette(3000→palette，现在稳定压在抽屉之上)、Image/CodePreviewModal(9999)、GenerationDetailDialog(200/210) 共 10 处，数值除命令面板外不变。**第 5 项**——深 / 浅两套新增 `--dcdr-shadow-xs` / `-sm` / `-sm-hover` / `--dcdr-mask` / `-strong`，**浅色取值等于原硬编码值**（外观不变），深色加重以便可见；替换 MessageBubble 5 处、ChatView 3 处阴影（`.msg-image` 及 hover、`.msg-bubble`、`.source-card`、`.fb-picker`）和两个抽屉遮罩。GenerationDetailDialog 那套写死的深色查看器、各按钮的 `#fff`、Image/CodePreviewModal 的遮罩色**未动**：它们设计上可能就是固定深色，需确认后再抽 `--dcdr-viewer-*`。**第 4 项**——CreativeView 与全局 1:1 对应的 12 个本地变量直接替换为 `--dcdr-*` 并删除定义；本页特有的 8 个（bg-glow、surface、surface-2、surface-hover、accent-glow、radius-card、radius-input、ease）改名 `--cv-*`；共替换 154 处引用，检查后无残留无前缀变量 |
| 2026-11-26 | 第 5 项（续）：按决定把 GenerationDetailDialog 改为**跟随主题**。`theme.css` 深 / 浅两套新增 19 个 `--dcdr-viewer-*` 令牌（背景、面板、描边、输入底、格子、按钮、四级文字、紫色强调、成功色、阴影）。**深色取值 = 原硬编码值**，深色外观不变；浅色下右侧信息面板变白底深字，左侧看图舞台仍保持偏暗遮罩（看图需要对比）。关闭按钮压在暗色舞台上，两套主题都保留白色。等宽字体改用全局 `--dcdr-font-mono`。新增一条 `.vp-btn:hover`（原来普通按钮没有悬停态）。紫 / 绿半透明底色两套共用未拆 |
| 2026-11-26 | 第 3、7、8 项：**第 7 项**——新建 `styles/bubble.css`，放 ChatView 与 MessageBubble 中**逐字相同**的 22 条规则（头像、图片、`.msg-bubble.streaming`、正文 pre/code/p/img/表格、代码块栏与按钮）；两个组件用 `<style scoped src="@/styles/bubble.css">` 引入（仍 scoped，`:deep` 与优先级不变），放在组件自身样式之前，并删掉各自的副本。两边内容不同的（`.msg-bubble` 本体、`.msg-content`、`.msg-role`、`@keyframes` 等）留在原处。**第 3 项**——没有改成 transform（要重做侧栏 / 主区域布局），折中：`.sidebar` 加 `flex: none; contain: layout`，`.sidebar > *` 固定 `min-width: 240px`，折叠动画中只裁切、不再每帧重排会话标题；未用 `contain: paint`，以免裁掉下拉 / 浮层。**第 8 项**——ChatView 新增 ≤768px 断点：侧栏变绝对定位浮层抽屉（实色底 + 阴影），消息区 / 输入区内边距收紧，图片 `max-width: 100%`；脚本侧窄屏默认收起侧栏，选中会话后自动收回。QuestionNav 窄屏隐藏 `.qnav-dock`，MessageBubble 图片同样放开宽度。右侧面板已由原有 1240px 断点隐藏。其他页面（知识库、工作流、定时任务等同构侧栏）未适配。过程中一次并行写入互相覆盖，ChatView 的断点块丢失后已补回并复查 |
| 2026-11-26 | 第 14 项：`vite.config.js` 改为函数式配置；新增 `rollup-plugin-visualizer`，**只在 `npm run build:analyze`（`vite build --mode analyze`）时**生成 `dist/stats.html`（treemap，含 gzip / brotli 体积），用 mode 而不是环境变量是为了 Windows cmd / PowerShell 通用、不加 cross-env。`manualChunks` 用**函数形式**拆出 `vue-vendor`（vue / @vue / pinia）、`element-plus`（EP 及其专属依赖）、`markdown`（markdown-it 系 + highlight.js core）、`axios`；对象形式会把 element-plus 整包拉进来、抵消第 10 项，故不用。刻意不归组：highlight.js 语言包（第 13 项按需）、mermaid / katex / echarts（懒加载路径）、lodash-es / dayjs（mermaid 也依赖，归进 EP 组会把 mermaid 专用部分拉进首屏）。`chunkSizeWarningLimit` 调到 800。`package.json` 加 devDependency `rollup-plugin-visualizer` 和脚本 `build:analyze`（注意它不会触发 `prebuild` 的 Node 版本检查）。**压缩不做**：`docker/nginx/nginx.conf` 只把 `/` 反代给后端、不直接托管 dist，预压缩产物不会被用到；要压缩应在 nginx 开 `gzip on`（或由后端处理），属于部署配置，未改 |
| 2026-11-26 | 第 19、20 项：**第 19 项**——`index.html` 的 `#app` 内放静态骨架（顶栏 / 图标轨道 / 侧栏三条 / 居中 logo 占位），只用内联 `<style>`，颜色随已有防闪烁脚本设好的 `data-theme` 走深 / 浅两套；尊重 `prefers-reduced-motion`；≤768px 只留顶栏 + 主区。Vue `mount('#app')` 时整块替换，无需额外脚本。字体预加载未做（woff2 由 Vite 加 hash，需插件注入）；SVG favicon 未做（需要设计稿）。**第 20 项**——**更正**：`base.css` 原本已有全局 `:focus-visible` 焦点环，IconRail / ThemeToggle 原本已有 `aria-label`，原文档"没有统一焦点样式"不准确。本次：① 13 个文件共 35 个**纯图标按钮**（按钮内去掉 SVG 后只剩 «»× 等符号或为空）按已有 `title` 补 `aria-label`（ChatView 18、KnowledgeBaseView 4、MessageBubble 2、AgentView 2 等）；有可见文字的按钮跳过，不重复标注；② `base.css` 新增 `.sr-only`；③ ChatView 消息区加 `role="status" aria-live="polite"` 的隐藏播报，开始回答时说"DCDR 正在回答"、结束时说"回答完成"，不逐字朗读流式正文；④ 会话列表项加 `role="button"`、`tabindex`、`aria-current`，支持 Enter / 空格切换（重命名时 tabindex=-1 让给输入框）。**未做**：知识库 `.kb-item`、创意页 `.gtab` 等其余 `div @click` 的键盘支持；AppHeader 里装饰性 `v-html` 图标的 `aria-hidden`（旁边都有可见文字，影响小）。过程中 ChatView 两处并行编辑互相覆盖，会话项改动丢失后已单独补回并复查 |
| 2026-11-26 | **提交前评审后的修正**：① 第 11 + 13 项组合缺陷——按需高亮语言下载完成后 `langVersion` 自增会让 `bubbleHtml` 重算，`v-html` 整块替换 innerHTML，已画好的 mermaid / KaTeX 节点被清空且不会重画（`watch` 当时只监听正文文本）。`MessageBubble` 的重画触发改为 `watch(bubbleHtml, paintRichContent)`；② 第 2 项的降级规则在 ≤768px 下全局关 blur 后，`AppHeader` / `HubShell` 的 `--dcdr-header-bg`（深色仅 3% 白）变得几乎全透明，二者各补一条 ≤768px 实色底；③ 第 16 项更正——`usePolling` 的 `onActivated/onDeactivated` 对当前 4 个视图都不生效（只有 ChatView 在 KeepAlive 里），注释已写明"当前只有标签页隐藏那一路生效"，`WebSearchEvalView` 的 `onActivated` 去掉重复 `startPoll`（`loadOverview` 内部已按状态处理），并注明本页轮询仍走本地 timer、未接 `usePolling`；④ 第 13 项——语言包加载失败记入 `langFailed` 集合，本页生命周期内不再重试（动态 import 的失败会被模块系统缓存，重试只会再 reject 并重复 warn）；⑤ 第 9 / 8 项小修：`ChatView` 窄屏侧栏跟随 `matchMedia('(max-width:768px)')` 的 change 事件自动收起（拖宽时不替用户展开），读屏播报区分"回答完成 / 回答失败"；`CreativeView` 进页面时线程池统计不再请求两次；⑥ 第 16 项把 `ScheduledTaskView` 的 `onUnmounted` 连同 `</script>` 闭合标签一起删掉了，`vite build` 报 "Element is missing end tag"，已补回；同时 `package.json` 新增的两个 devDependency 之前没装、`package-lock.json` 没同步，已 `npm install` 并提交 lock（`npm run build` 现已通过，element-plus chunk 931KB / gzip 301KB，仍超 `chunkSizeWarningLimit` 800，需要时再用 `build:analyze` 看能否把 table / date-picker 拆出去） |
| 2026-11-26 | **第 17 项（补齐）**：核代码发现后端**已有** `POST /api/auth/refresh`（`AuthController#refresh`，入参 `{refreshToken}`、返回 `AuthResponse`），"需确认后端 refresh 接口"这个阻塞点解除，按方案实现：① `api.create({ timeout: 30s })`；② 长耗时接口靠 `LONG_URL_PATTERNS` 在请求拦截器里放宽到 10 分钟，而不是让十几个 `api/*.js` 调用点各传一遍（清单：`agents/generate`、`workflows/execute` 与 `executions/{id}/resume`、知识库 `documents` / `split-preview` / `search`、`scheduled-tasks/{id}/trigger|notify-test`、`notify-config/test`、`files/upload`、`skills/import`、`skill-market/install`、`sessions/{id}/rewind`）——**这是本次最容易埋雷的地方**：不排除这些接口，加超时等于把"同步跑工作流 / 文档入库"直接判死；③ 401/419 先单飞续签再重放一次（`_retry` 防循环、并发共用一个刷新 promise、用 `AxiosHeaders.set` 换 token 避免与已归一化的 `authorization` 并存），续签失败才清登录态；④ `auth:unauthorized` 去重（token 已被清过就不再派发，多请求同时 401 只弹一次）；⑤ `extractMessage` 补 `ECONNABORTED` / `ERR_NETWORK` 的中文提示，别把 axios 英文 message 丢给用户。**顺带修了一个新发现的问题**：`api/stream.js` 走原生 fetch、绕过了拦截器，access token 过期时 401 响应体不是 `data:` 行，表现为"回答静默结束、一个字都没有"且不跳登录——现在 401 时同样续签重放一次，失败才清登录态并提示。验证：`npm run build` + `npm test` 通过；续签链路需用真实过期 token 联调，未做 |
| 2026-11-26 | **第 20 项（补齐两项）**：知识库 `.kb-item`、创意页 `.gtab`（图片 / 视频切换）按 ChatView 会话项同一套写法补 `role="button"` + `tabindex` + Enter / Space（`.kb-item` 用 `.self` 修饰符，避免抢内层「删除」按钮的按键；`.gtab` 用 `aria-pressed` 表达选中）。**仍未做**：其余 `div @click`（创意页胶片条、工作区选择器的路径项、各类 `@click.stop` 包装层，多数是事件委托 / 阻止冒泡而非"按钮"语义）、AppHeader 装饰性 `v-html` 图标的 `aria-hidden`（旁边都有可见文字）。**第 21 项未做**的原因：ESLint / Stylelint 会给一个从没 lint 过的仓库一次性带来大量历史告警，需先定"只拦新增"还是"全量修"；错误上报要先有 Sentry key 或自建接口，否则 `app.config.errorHandler` 只能 console，属半成品。**第 12、15 项仍未做**：流式增量渲染与拆分 ChatView 都要真机 / 长对话验证，按原文"单独排期" |
| 2026-11-26 | **第 15 项（部分完成）**：ChatView 3177 → 2815 行，拆出两个子组件。**`ChatInputBox.vue`（368 行）**——输入区整体搬走，含已选附件预览、任务清单进度、不支持工具调用的提示、Plan 确认条、工作区三个面板、textarea、已选 chips、动作按钮、上下文占用圆环、发送/停止键。**关键决策：草稿（输入框内容）归子组件所有**，不是 `v-model` 传下去 —— 只要父组件的渲染函数读到它（`:model-value="input"` 也算读），每敲一个字仍然要重跑整棵消息列表，等于没拆；父组件只在发送 / 插话 / 文生图 / 回填时通过 `defineExpose` 的 `getText()` / `setText()` / `clear()` 取用（原 13 处 `input.value` 全部改走这三个口）。`sendDisabled` 一并搬进子组件（它要读草稿），父组件改为传 `interjecting`。输入框自适应高度与 resize 监听也跟着搬走（只依赖草稿与附件数）。工作区面板的 ref 通过 `defineExpose().refreshPanels()` 收口，父组件 6 处 `changePanelRef/execOutputRef.value?.refresh()` 合并成 1 处调用。**`ChatContextPanel.vue`（189 行）**——右侧上下文面板 + 折叠后的展开按钮，纯展示 + 4 个事件；`v-model:open` 保持父组件的 `panelOpen`。两处都同步搬走了自己的 scoped 样式（含 1240 / 768 两个断点里的对应规则，否则 `[data-v]` 不同会静默失效）。**验证**：`npm run build` 通过、`npm test` 30/30、`npm run lint` 0 error、`npm run size` 在预算内；另写了一个一次性脚本比对「父组件传入的 prop / 监听的 emit」与「子组件声明的 prop / defineModel / defineEmits」，29 个 prop、17 个 emit 完全对应（Vue 对多余或缺失的 prop 都是静默的，构建不会报，所以单独校了一遍）。**未拆**：侧栏（会话列表 + 内联重命名 + 导出下拉，交互最密、收益最低——它只在会话列表变化时重绘）、消息区（`v-for` + 流式气泡 + 滚动手柄 + 插槽，与流式逻辑耦合最深）、以及脚本层的 `useChatStream` / `useSessionList` composable（纯逻辑搬家，对渲染无收益，且要搬状态所有权，风险最高）。这三块建议在能真机回归时单独做 |

| 2026-11-26 | **第 21 项（部分完成）**：① `eslint.config.js`——`js.configs.recommended` + `flat/essential`，**不启用** `strongly-recommended` / `recommended`（会给从没 lint 过的仓库一次带进上千条风格告警），`no-unused-vars` 降为 warn、`no-console` 关闭、`vue/multi-word-component-names` 关闭；首跑 2 error（`useCodeBlock` 里模板字符串中多余的 `\/` 转义，改成 `</script>` 字面量，字符串内容不变——该字符串只进 iframe `srcdoc` 与 Blob，不会内联进宿主页）+ 8 warning（既有死代码，未动无关文件）。② `stylelint.config.js`——**刻意不 extends `stylelint-config-standard`**，只开 `declaration-property-value-disallowed-list` 三条护栏：`transition: all`（第 1 项）、`transition-property: all`、裸 `z-index: 3000–3999`（第 6 项弹层区间，不含侧栏 60 / 顶栏 2 这类局部层级）；`.vue` 走 `postcss-html`。用探针文件确认规则真会报错，随后删除；当前全仓 0 命中。③ `scripts/check-bundle-size.mjs` + `bundle-budget.json`——按 gzip 体积校验入口 / 各分包 / 总量，超出退出码 1（已用"把上限改成 1 KB"的方式验证过失败路径）；预算 = 实测 +10%。④ `utils/errorReporter.js` + `main.js` 接入 `app.config.errorHandler` / `unhandledrejection` / `window error`（资源 404 无 error 对象则跳过），同一条错误 5 秒内只记一次；**上报通道留 `setErrorReporter`，尚未接 Sentry 或自建接口**（没有 DSN / 接口地址就不硬接）。新增脚本：`npm run lint:js` / `lint:css` / `lint` / `size`，**未挂进 build**（否则历史告警会挡开发）。验证：`npm run lint` 0 error（7 条既有死代码 warning）、`npm run build` 通过、`npm run size` 全项在预算内 |
| 2026-11-26 | **第 12 项（完成）**：新增 `utils/streamMarkdown.js` 的 `stablePrefixLength(text)`——逐行扫描找"已闭合、再追加也不会变"的前缀长度，跳过围栏代码块（``` / ~~~）、`$$` 公式块、以及"上一行是列表 / 引用 / 缩进代码"的空行（这些块在 markdown 里跨空行继续，切开会把一个 `<ul>` 拆成两个）。`ChatView` 把模板里的 `v-html="renderStreamBubble(streamRenderContent)"` 换成 `streamHtml` computed：前缀渲染一次缓存 HTML，每帧只渲染尾巴再拼接；来源列表变化或文本回退（新一轮回答）时缓存作废。原来 80ms 的节流保留——它管"每秒渲染几次"，本项管"每次渲染多重"，两者正交。**新增 13 条单测**（`npm test` 30 条全绿），其中一条用与项目相同的 markdown-it 选项验证"前缀 HTML + 尾部 HTML === 整篇渲染"，覆盖段落 / 代码块含空行 / 列表 / 表格 / 引用 / `~~~` / 无空行七种样本。**已知限制**：`<pre>` / `<script>` 这类可以跨空行的 HTML 块理论上会被切到（模型极少直接输出裸 HTML 块），且流结束后落库消息由 MessageBubble 整篇重渲染，最终展示不受影响。**未做**：真机长回答帧率对比（需要登录后跑一次真实流式回答，本机后端 8080 / PG / Redis 在跑但没有可用账号，未擅自使用用户会话） |

## 现状（做得好的）

- 字体本地 woff2 + `font-display: swap`
- 已有 `prefers-reduced-motion` 处理（`base.css`、`stores/theme.js`）
- `!important` 仅 6 处；颜色大多走 `--dcdr-*` 令牌，`theme.css` 有完整的深/浅两套取值

---

## P0 — 性能（建议优先）

### 1. 去掉 `transition: all`（约 50 处）

**问题**：`all` 会把 width / padding / height 等布局属性也纳入过渡，hover 时可能触发重排、出现意外动画。

**涉及文件**：ChatView、CreativeView（约 13 处）、KnowledgeBaseView、MessageBubble、GenerationDetailDialog、AgentContextPicker、CodePreviewModal、LlmCallLogView、RoutingView。

**方案**：在 `theme.css` 的 `:root` 加一个公共属性列表，再统一替换：

```css
/* theme.css :root */
--dcdr-transition-props: color, background-color, border-color, box-shadow, opacity, transform, filter;
```

```css
/* 之前 */
transition: all 0.2s ease;
/* 之后 */
transition: 0.2s ease;
transition-property: var(--dcdr-transition-props);
```

可用正则批量替换：`transition:\s*all\s+([^;]+);` → `transition: $1; transition-property: var(--dcdr-transition-props);`

> 注意：确认没有元素依赖 `all` 来过渡 width/height（如折叠动画），有的话单独写明属性。

### 2. 减少 / 降级毛玻璃 `backdrop-filter`

**问题**：常驻的 AppHeader、HubShell、ChatView 左侧栏 + 右侧 `.context-panel`、QuestionNav 同屏叠加多层 blur（4–24px），滚动消息区时每帧都要重算模糊，集显 / 高分屏易掉帧。另外仅 QuestionNav 写了 `-webkit-` 前缀，Safari 下其它地方不生效。

**位置**：

| 文件 | 模糊 |
|---|---|
| AppHeader.vue | 14px |
| HubShell.vue | 14px |
| ChatView.vue `.sidebar` / `.context-panel` | 14px ×2 |
| QuestionNav.vue | 16px |
| CommandPalette.vue | 6px |
| GenerationDetailDialog.vue | 12px / 24px |
| CreativeView.vue | 20px / 12px / 4px |

**方案**：
1. 所有 `backdrop-filter` 前补 `-webkit-backdrop-filter`。
2. 在 `base.css` 末尾加全局降级：

```css
@media (prefers-reduced-transparency: reduce), (max-width: 768px) {
  *, *::before, *::after {
    -webkit-backdrop-filter: none !important;
    backdrop-filter: none !important;
  }
}
```

3. （可选）常驻面板（侧栏、顶栏、右侧面板）直接去掉 blur，改用 `--dcdr-surface` 实色或略高不透明度的 glass，只在弹窗遮罩保留。

### 3. 侧栏折叠不要动画 `width`

**问题**：`.sidebar { transition: width 0.25s }` 每帧都会重排整个聊天区。

**方案**（二选一）：
- 改为 `transform: translateX(-100%)` 滑出，主区域一次性切换 margin / grid 列宽；
- 或至少给消息区 `.messages-wrap` 加 `contain: layout paint;`，限制重排范围。

---

## P1 — 一致性 / 可维护性

### 4. CreativeView 的变量命名统一

**问题**：CreativeView 在 `.creative-mode` 上自建了一套无前缀变量（`--text`、`--text-2`、`--surface`、`--border`、`--accent`、`--ease`、`--radius-pill` 等），其余组件都用 `--dcdr-*`。

**方案**：
- 与全局 1:1 对应的直接替换并删除本地定义：

| 本地 | 全局 |
|---|---|
| `--bg-base` | `--dcdr-bg` |
| `--border` / `--border-strong` | `--dcdr-border` / `--dcdr-border-strong` |
| `--text` / `--text-2` / `--text-3` | `--dcdr-text-1` / `-2` / `-3` |
| `--accent` / `--accent-2` | `--dcdr-accent` / `--dcdr-accent-2` |
| `--success` / `--warning` / `--danger` | `--dcdr-success` / `-warning` / `-danger` |
| `--radius-pill` | `--dcdr-radius-pill` |

- 本页特有的（`--bg-glow`、`--surface`、`--surface-2`、`--surface-hover`、`--accent-glow`、`--radius-card`、`--radius-input`、`--ease`）改名为 `--cv-*` 前缀，避免和全局冲突。
- 顺便评估 `--ease` 是否可直接用 `--dcdr-ease`（曲线不同：本页 `0.4,0,0.2,1` vs 全局 `0.2,0.8,0.2,1`）。

### 5. 硬编码颜色抽成令牌

**分布**（含 `#xxx` / `rgba()` 的颜色/背景/边框）：GenerationDetailDialog 24、theme.css 23（定义处，正常）、CreativeView 18、MessageBubble 14、ChatView 12、WorkflowView 9、MonitorView 6。

**方案**：在 `theme.css` 深 / 浅两套里补充：

```css
/* 深色 */
--dcdr-shadow-xs: 0 2px 8px rgba(0, 0, 0, 0.18);
--dcdr-shadow-sm: 0 4px 12px rgba(0, 0, 0, 0.3);
--dcdr-mask: rgba(3, 5, 12, 0.5);
--dcdr-mask-strong: rgba(3, 5, 12, 0.55);

/* 浅色 */
--dcdr-shadow-xs: 0 2px 8px rgba(0, 0, 0, 0.04);
--dcdr-shadow-sm: 0 4px 12px rgba(0, 0, 0, 0.1);
--dcdr-mask: rgba(15, 23, 42, 0.35);
--dcdr-mask-strong: rgba(15, 23, 42, 0.45);
```

替换对象举例：
- `.msg-image` 的 `box-shadow: 0 4px 12px rgba(0,0,0,0.1)` → `var(--dcdr-shadow-sm)`（ChatView、MessageBubble）
- `.source-card` 的 `0 2px 8px rgba(0,0,0,0.04)` → `var(--dcdr-shadow-xs)`
- `.wc-mask`（WorkspaceChangePanel）、`.eo-mask`（ExecOutputPanel）遮罩 → `var(--dcdr-mask)` / `var(--dcdr-mask-strong)`
- 按钮上的 `color: #fff` → `var(--dcdr-text-inverse)`
- GenerationDetailDialog 整块是写死的深色（`rgba(38,41,56,.97)`、`#f4f6fb`、`#c2c8d6`、紫色 `rgba(139,127,245,…)`），浅色主题下不跟随。如果它设计上就固定为深色查看器可保留，但建议抽成 `--dcdr-viewer-*` 一组令牌集中管理。

### 6. z-index 分层

**现状**：200 / 210 / 3000 / 3100 / 9999 散落各处；ExecOutputPanel、WorkspaceChangePanel、WorkspaceSelector、CommandPalette 都是 3000，同时出现时谁在上取决于 DOM 顺序。

**方案**：`theme.css :root` 加：

```css
--dcdr-z-viewer: 200;    /* GenerationDetailDialog */
--dcdr-z-modal: 3000;    /* 抽屉 / 遮罩：ExecOutputPanel、WorkspaceChangePanel、WorkspaceSelector */
--dcdr-z-palette: 3200;  /* CommandPalette 永远在普通弹层之上 */
--dcdr-z-preview: 9999;  /* ImagePreviewModal、CodePreviewModal */
```

对应替换：`3000 → var(--dcdr-z-modal)`、`3100 → calc(var(--dcdr-z-modal) + 100)`、`9999 → var(--dcdr-z-preview)`、CommandPalette 的 3000 → `var(--dcdr-z-palette)`、GenerationDetailDialog 的 200/210 → `var(--dcdr-z-viewer)` / `+ 10`。

> 注意 Element Plus 弹层默认从 2000 起递增，确认自定义层级和 EP 的 `ElMessage` / `ElDialog` 叠放关系符合预期。

### 7. 气泡正文样式去重

**问题**：`.msg-image`、`.msg-bubble :deep(.code-action)` 等在 ChatView（流式气泡）和 MessageBubble（完成气泡）各写一份。

**方案**：抽 `styles/bubble.css`（非 scoped，用 `.msg-bubble` 作命名空间），两边都引用，删除重复规则。

---

## P2 — 响应式

### 8. 移动端适配

**现状**：全项目仅 3 处 `@media`（AgentView、ChatView、base.css）；侧栏固定 240px、右侧面板 300px、图片 `max-width: 280px`。

**方案**：加 `≤768px` 断点：

```css
/* ChatView.vue */
@media (max-width: 768px) {
  .sidebar { position: absolute; inset: 0 auto 0 0; z-index: 60;
             background: var(--dcdr-surface); box-shadow: var(--dcdr-shadow-pop); }
  .sidebar.collapsed { box-shadow: none; }
  .context-panel { display: none; }
  .msg-image { max-width: 100%; }
}

/* QuestionNav.vue */
@media (max-width: 768px) { .qnav, .qnav-toggle { display: none; } }

/* MessageBubble.vue */
@media (max-width: 768px) { .msg-image { max-width: 100%; } }
```

后续可考虑：窄屏默认折叠侧栏、点击遮罩关闭、输入区 padding 收紧、IconRail 改底部栏。

---

## 建议执行顺序

1. 一个提交：第 1、2 项（基本是批量替换，风险低、收益最明显）
2. 一个提交：第 4、5、6 项（令牌整理，改完在深/浅两套主题下各过一遍）
3. 一个提交：第 3、7 项（涉及布局与结构）
4. 一个提交：第 8 项（移动端，需要真机 / DevTools 设备模式验证）

## 验证清单

- [ ] 深色 / 浅色主题切换后各页面颜色、阴影正常
- [ ] hover、侧栏折叠、弹窗打开无异常动画
- [ ] 同时打开工作区选择 + 命令面板 + 图片预览，层级正确
- [ ] Safari 下毛玻璃生效
- [ ] 系统开启“减少透明度”后毛玻璃关闭
- [ ] Chrome DevTools Performance 录制聊天区滚动，对比改前后的帧率
- [ ] 375px / 768px 宽度下聊天页可用

---

# 第二部分：加载与渲染性能

> 技术栈：Vue 3.4 + Vite 5 + Element Plus 2.7 + Pinia
> 注意：以下基于代码阅读，**尚未跑构建测体积**，改动前先做第 14 项拿到基线数据。

## 现状（做得好的）

- mermaid（约 3MB）、KaTeX 已用 `import()` 懒加载（`useMermaid.js`、`useMath.js`）
- highlight.js 只引 `lib/core` + 按语言注册
- echarts 按需引入（`echarts/core` + 指定图表/组件）
- 流式输出 80ms 节流渲染（`ChatView.vue` 的 `STREAM_RENDER_INTERVAL`）
- 消息区滚动监听已用 `requestAnimationFrame` 合并

## P0 — 首屏加载

### 9. 视图组件异步加载

**问题**：`App.vue` 同步 import 了全部视图（ChatView、CreativeView、KnowledgeBaseView、ExpertHubView、AutoHubView、OpsHubView、MemoryView、AdminView、AuthView），全部进主包。

**方案**：

```js
import { defineAsyncComponent } from 'vue'
// 首屏保留同步：AuthView、ChatView
const CreativeView = defineAsyncComponent(() => import('@/views/CreativeView.vue'))
const KnowledgeBaseView = defineAsyncComponent(() => import('@/views/KnowledgeBaseView.vue'))
const AdminView = defineAsyncComponent(() => import('@/views/AdminView.vue'))
// ...其余同理
```

- `<KeepAlive>` 加 `:max="5"`，避免访问过的视图常驻内存。
- 可在空闲时预取常用视图：`requestIdleCallback(() => import('@/views/KnowledgeBaseView.vue'))`。

### 10. Element Plus 按需引入 + 图标去全局注册

**问题**：`main.js` 中 `app.use(ElementPlus)` + `element-plus/dist/index.css` 全量引入；并循环注册了 `@element-plus/icons-vue` 的全部图标（数百个）为全局组件。

**方案**：

```bash
npm i -D unplugin-vue-components unplugin-auto-import
```

```js
// vite.config.js
import AutoImport from 'unplugin-auto-import/vite'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

plugins: [
  vue(), appVersionPlugin,
  AutoImport({ resolvers: [ElementPlusResolver()] }),
  Components({ resolvers: [ElementPlusResolver()] }),
]
```

- 删除 `main.js` 中的 `app.use(ElementPlus)`、`import 'element-plus/dist/index.css'` 和图标循环。
- 图标改为用到处局部 import：`import { Search } from '@element-plus/icons-vue'`。
- 保留 `element-plus/theme-chalk/dark/css-vars.css`（暗色变量）。
- 注意：`ElMessage` / `ElMessageBox` 这类函数式调用的样式需确认被自动引入（AutoImport 会处理）；按需后 `theme.css` 对 EP 变量的覆盖仍有效。

## P0 — 聊天渲染

### 11. 消息气泡 HTML 缓存

**问题**：`MessageBubble.vue` 模板里 `v-html="renderBubble(displayContent)"`，模板内调用函数 → 组件任何更新都会重跑 markdown-it + 高亮。`ChatView` 中 `v-for="row in rows"` 全量渲染所有消息，长对话越来越卡。

**方案**：

```js
// MessageBubble.vue
const bubbleHtml = computed(() =>
  renderBubbleHtml(displayContent.value, props.msg?.sources, { mermaid: true }))
```

```html
<div class="msg-bubble" v-html="bubbleHtml" ...></div>
```

- 已完成的消息行可加 `v-memo="[row.key, row.msg?.content, row.msg?.feedback]"` 跳过重渲染（注意把影响展示的字段都列进依赖）。
- 长对话低成本优化：消息行加
  ```css
  .msg-row { content-visibility: auto; contain-intrinsic-size: auto 200px; }
  ```
  需验证与「问题导航」定位、滚到底部逻辑是否冲突。
- 彻底方案：虚拟列表（消息高度不定，成本较高，后续再议）。

### 12. 流式渲染增量化

**问题**：每 80ms 对**全文**重新跑 markdown，回答越长每帧越重，总开销 O(n²)。

**方案**：
- 按「已闭合块」切分：遇到 `\n\n` 且不在 ``` 代码块 / `$$` 公式内时，前面部分视为稳定。
- 稳定部分渲染一次后缓存 HTML，每次只重渲染末尾未完成的一段，拼接输出。
- 引用编号 / sources 需在拼接时保持一致；流式结束后整体再渲染一次兜底。

## P1 — 体积与构建

### 13. highlight.js 语言按需加载

**问题**：`useMarkdown.js` 静态注册 24 种语言，全部进主包。

**方案**：静态只保留 `javascript`、`typescript`、`json`、`bash`、`python`、`xml`；其余遇到时动态加载：

```js
const loaders = {
  go: () => import('highlight.js/lib/languages/go'),
  rust: () => import('highlight.js/lib/languages/rust'),
  // ...
}
async function ensureLang(lang) {
  if (hljs.getLanguage(lang) || !loaders[lang]) return
  hljs.registerLanguage(lang, (await loaders[lang]()).default)
}
```

首次遇到未加载语言时先输出纯文本，加载完成后触发该气泡重渲染（与 mermaid 的处理方式一致）。

### 14. 构建配置：体积分析 + 分包 + 压缩

**问题**：`vite.config.js` 没有任何 `build` 配置。

**方案**：

```bash
npm i -D rollup-plugin-visualizer vite-plugin-compression
```

```js
import { visualizer } from 'rollup-plugin-visualizer'
import compression from 'vite-plugin-compression'

plugins: [
  // ...
  visualizer({ filename: 'dist/stats.html', gzipSize: true, brotliSize: true }),
  compression({ algorithm: 'brotliCompress' }),
],
build: {
  rollupOptions: {
    output: {
      manualChunks: {
        'vue-vendor': ['vue', 'pinia'],
        'element-plus': ['element-plus'],
        'markdown': ['markdown-it', 'highlight.js/lib/core'],
        'echarts': ['echarts/core', 'echarts/charts', 'echarts/components', 'echarts/renderers'],
      },
    },
  },
  chunkSizeWarningLimit: 800,
},
```

- **先跑一次 visualizer 记录基线**，第 9、10、13 项改完后对比。
- 若部署在 Nginx，也可直接开 `gzip_static` / `brotli_static` 配合预压缩产物。

### 15. 拆分 ChatView.vue

**问题**：约 166KB / 2700+ 行，输入框、知识库选择等任一状态变化都会让整个 ChatView 进入更新。

**方案**：拆为 `ChatSidebar`、`ChatInput`、`KbSelector`、`ChatMessages` 等子组件；逻辑抽 composable（如 `useChatStream`、`useSessionList`）。顺带：
- `selectedKbIds` 的 `watch(..., { deep: true })` 去掉 deep（数组整体替换即可触发），并加 300ms 防抖再保存。

## 性能部分执行顺序

1. 第 14 项（只加 visualizer）→ 记录基线体积与 Lighthouse 分数
2. 第 9、10 项 → 首屏体积
3. 第 11、12 项 → 长对话 / 流式卡顿
4. 第 13、14（分包压缩）项
5. 第 15 项（重构，单独排期）

## 性能验证清单

- [ ] `vite build` 后主包体积（gzip）对比基线
- [ ] Lighthouse：LCP、TBT 对比
- [ ] 首次进入各视图正常加载，KeepAlive 切换状态保留
- [ ] EP 组件、`ElMessage`、暗色主题样式按需引入后无缺失
- [ ] 200+ 条消息的会话：滚动帧率、发送新消息延迟
- [ ] 长回答（>5k 字，含代码块/公式/mermaid）流式输出流畅，结束后渲染结果与全量渲染一致
- [ ] 冷门语言代码块首次出现能正确高亮

---

# 第三部分：运行时 / 网络 / 可访问性

## P0

### 16. KeepAlive 下轮询不会停（后台持续请求）

**问题**：`App.vue` 用 `<KeepAlive>` 缓存视图，切走时组件只是 **deactivated**，不会 unmounted。而定时器都只在 `onUnmounted` 里清理：

| 文件 | 定时器 |
|---|---|
| CreativeView.vue | `threadTimer` 每 6s 拉线程池状态；视频轮询 3s + 1s 计时 |
| ScheduledTaskView.vue | `clockTimer` 每 1s 改 `clock`（触发整页重渲染）+ `pollTimer` 3s |
| WebSearchEvalView.vue | `pollTimer` |
| TaskConversationView.vue | `waitTimer` |

结果：用户只要进过一次创意页，之后在任何页面都会每 6s 请求一次；浏览器标签页切到后台也照样跑。项目里也没有任何 `visibilitychange` 处理。

**方案**：抽一个通用 composable：

```js
// composables/usePolling.js
import { onActivated, onDeactivated, onMounted, onUnmounted } from 'vue'
export function usePolling(fn, interval, { immediate = true } = {}) {
  let timer = null
  const start = () => { if (!timer && !document.hidden) { if (immediate) fn(); timer = setInterval(fn, interval) } }
  const stop = () => { clearInterval(timer); timer = null }
  const onVis = () => (document.hidden ? stop() : start())
  onMounted(() => { start(); document.addEventListener('visibilitychange', onVis) })
  onActivated(start)
  onDeactivated(stop)
  onUnmounted(() => { stop(); document.removeEventListener('visibilitychange', onVis) })
  return { start, stop }
}
```

- 线程池状态、定时任务刷新改用 `usePolling`。
- 视频生成轮询是「有任务才跑」，后台可以继续，但页面隐藏时可把间隔放大到 10s+。
- 1s 的 `clock` 计时器只驱动倒计时文本：把用到它的部分拆成小组件，避免整页每秒重渲染。

### 17. axios 没有超时，401 处理会重复触发

**问题**（`api/http.js`）：
- `axios.create({ baseURL: '/' })` 没有 `timeout`，后端卡住时按钮会一直转圈。
- 有 `dcdr_refresh_token`，但 401 时直接清空并跳登录，没有用它静默刷新。
- 同时并发多个请求都 401 时，会派发多次 `auth:unauthorized`、弹多次提示。

**方案**：

```js
export const api = axios.create({ baseURL: '/', timeout: 30000 })

let refreshing = null
api.interceptors.response.use(r => r, async (error) => {
  const { config, response } = error
  if (response?.status === 401 && !config._retry && localStorage.getItem('dcdr_refresh_token')) {
    config._retry = true
    refreshing ||= refreshToken().finally(() => { refreshing = null })  // 并发请求共用同一次刷新
    try { await refreshing; return api(config) } catch { /* 刷新失败走下面 */ }
  }
  // ...清理 + 派发事件；在 App.vue 侧对 auth:unauthorized 做一次性去重
  return Promise.reject(error)
})
```

> 文件上传、图片/视频生成等长请求单独传更大的 `timeout`；SSE 流（`stream.js`）已有空闲超时，不受影响。
> 是否要静默刷新取决于后端是否提供 refresh 接口，需和后端确认。

## P1

### 18. 图片加载优化

**问题**：全项目 `<img>` 都没有 `loading` / `decoding`，也没有宽高。

**方案**：
- 消息里的图片（`MessageBubble` `.msg-image`、`ChatView` 生成图）、CreativeView 胶片条 `.cell-img`、SkillMarket 图标、来源 favicon 加 `loading="lazy" decoding="async"`。
- 已知尺寸的（头像、favicon、logo）写上 `width` / `height`，避免加载时布局跳动（CLS）。
- markdown-it 渲染出的正文图片：在 `useMarkdown.js` 的 image 渲染规则里统一加 `loading="lazy"`。
- favicon 来自第三方域名，可加 `referrerpolicy="no-referrer"`，顺带避免泄露页面地址。

### 19. 首屏骨架与资源提示（`index.html`）

**问题**：`#app` 为空，JS 下载和解析完之前是纯底色空白。

**方案**：
- `#app` 里直接放一个极简的静态骨架（顶栏 + 侧栏 + 居中 logo，用内联样式），Vue 挂载时会自动替换。
- 对首屏用到的等宽字体加预加载（Vite 构建后文件名带 hash，可用插件注入或只预加载 400 字重）。
- favicon 现在是 PNG，可补一个 SVG 版本，体积更小、高分屏更清晰。

### 20. 可访问性

**问题**：`aria-label` / `role` / `:focus-visible` 全项目合计约 20 处，而大量按钮是纯图标（`v-html` 注入 SVG：IconRail、AppHeader、折叠按钮、删除/重命名/导出按钮等），读屏软件只能读到「按钮」。

**方案**：
- 所有纯图标按钮加 `aria-label`（可复用已有的 `title` 文案）；装饰性 SVG 加 `aria-hidden="true"`。
- 在 `base.css` 统一加焦点样式：
  ```css
  :focus-visible { outline: 2px solid var(--dcdr-accent); outline-offset: 2px; }
  ```
- 用 `div @click` 做的可点击项（如 `.session-item`、`.kb-item`、`.gtab`）改为 `<button>`，或补 `role="button" tabindex="0"` 与回车/空格键处理。
- 流式回答区域加 `aria-live="polite"`（只在结束时播报，避免逐字朗读）。

### 21. 工程化

- 加 ESLint（`eslint-plugin-vue`）+ Stylelint：可以用 `declaration-property-value-disallowed-list` 直接禁止 `transition: all`、裸 `z-index` 数字和硬编码颜色，防止第 1、5、6 项改完后又回来。
- 现在只有两个工具函数的单测，可在 CI 中加 `vite build` + 包体积上限检查（如 `size-limit`）。
- 生产环境加前端错误上报（Sentry 或自建接口），`app.config.errorHandler` 统一捕获组件错误。

## 第三部分验证清单

- [ ] 进过创意页后切到聊天页，Network 面板不再有周期性 `thread-pool` 请求
- [ ] 浏览器标签页切后台，轮询停止；切回后立即刷新一次
- [ ] 后端断开时请求在 30s 内报错，而不是一直转圈
- [ ] 多请求同时 401 只跳一次登录页、只弹一次提示
- [ ] 长对话中图片滚动到才加载；头像/图标加载时不跳动
- [ ] 只用键盘（Tab / Enter）可以完成：切换会话、新建会话、发送消息

---

# 第四部分：设计系统与列表交互（V4.0 收口）

前三部分是"逐项修问题"，这一部分是把修完的东西**固定成规则**，避免下次又从零散实现开始长。
所有条目都已落地，改动集中在 `frontend/src`，无接口变更。

## 9. 字号阶梯：24 种 → 10 档

**改动前**：全站 `font-size` 有 24 种取值，其中 `9 / 9.5 / 10`、`10.5 / 11 / 11.5`、`12 / 12.5`、
`13 / 13.5` 长期混用。密集面板里 1px 的差肉眼分辨不出，但同一行的行高与基线会对不齐。

**现在**：`theme.css` 定义十档令牌，`body` 默认 `--dcdr-fs-base`：

| 令牌 | 值 | 用途 |
|---|---|---|
| `--dcdr-fs-2xs` | 10px | 元信息：时间戳 / 徽标 / 表头 |
| `--dcdr-fs-xs` | 11px | 次要说明、密集表格 |
| `--dcdr-fs-sm` | 12px | 表格正文、标签、胶囊 |
| `--dcdr-fs-base` | 13px | 正文（body 默认） |
| `--dcdr-fs-md` | 14px | 表单控件、卡片标题 |
| `--dcdr-fs-lg` | 15px | 面板小节标题、页头标题 |
| `--dcdr-fs-xl` | 16px | 抽屉/弹窗标题 |
| `--dcdr-fs-2xl` | 18px | 图标按钮字号 |
| `--dcdr-fs-3xl` | 20px | 紧凑指标数字、markdown h1 |
| `--dcdr-fs-4xl` | 24px | 统计卡大数、页面主标题 |

归并映射（一次性替换 39 个文件、250 处）：`8.5/9/9.5 → 10`、`10.5/11.5 → 11`、`12.5 → 12`、
`13.5 → 13`、`14.5 → 14`、`17 → 16`、`21 → 20`、`22/23 → 24`。
保留 `56px` / `72px` 两处装饰性图标字号。

> 新增界面从阶梯里挑，不要再写半像素值。真要突破阶梯，先在 `theme.css` 加一档并说明理由。

## 10. 公共组件：页头 / 统计卡 / 空状态 / 骨架 / 错误

加载与错误两块已在上一批（`ErrorState` + `useLoadError` + `SkeletonState`）建立，本批补齐另外三个：

| 组件 | 用途 | 取代了什么 |
|---|---|---|
| `PageHeader.vue` | 标题 + 一句说明 + 右侧操作区，`block` 模式用于成段说明 | 12 个页面各写一份 `.tb-title/.tb-sub/.tb-actions` 与 `.xx-header` |
| `StatCard.vue` | 标签 + 大数字（+ 单位/脚注），`dense` 用于表格上方指标条 | 监控 / 管理后台 / 检索健康度 / 调用链四套统计卡（字号曾分别 23/24/24/21） |
| `EmptyState.vue` | 图标 + 标题 + 提示 + 可选操作，三档尺寸 | 20 余处"暂无 XX"，含 emoji 当图标、字号 12–24px 不等 |

分工要记牢：**`EmptyState` 是"没有数据"，`ErrorState` 是"取数据失败"**。
把失败画成空态，用户会以为数据丢了 —— 这是上一批修掉的主要风险，别再退回去。

已接入：调用链、压缩记录、监控、长期记忆、检索健康度、管理后台、专家、技能管理、技能市场、
知识库、定时任务、联网评测、模板市场。

## 11. 格式函数：只有一份实现

**改动前**：日期/数字/耗时格式化在 15 个视图各写一份，同一列数据在不同页面长成
`2026/11/27 10:59:00`、`2026-11-27 10:59`、`11-27 10:59` 三种样子；`null` 有时 `-`、有时 `—`、
有时空串。耗时有的用 `"3.2 s"`（带空格）、有的 `"3.2s"`。

**现在**：统一在 `utils/format.js`，空值一律返回 `-`：

| 函数 | 输出 | 备注 |
|---|---|---|
| `fmtDate` | `2026-11-27` | 兼容 ISO / 空格分隔 / 时间戳 / Jackson 数组 |
| `fmtDateTime` | `2026-11-27 10:59` | 列表默认口径 |
| `fmtDateTimeSec` | `2026-11-27 10:59:30` | 审计、调用链 |
| `fmtRelative` | `刚刚` / `12 分钟前` / `昨天 10:59` / `11-20 10:59` | 未来时间退回绝对时间 |
| `fmtNumber` | `1,234,567` | 千分位 |
| `fmtCompact` | `1.2k` / `1.2M` | 只用于比量级 |
| `fmtPercent` | `87%` | **入参是 0~1 的比值** |
| `fmtBytes` | `1.5 KB` | 1024 进制 |
| `fmtDuration` | `850ms` / `3.2s` / `1m20s` | 亚秒级不换算成 `0.9s` |

`utils/zip.js` 与 `utils/toolTrace.js` 里各自那份 `formatDuration` / `formatCost` 已删除。
单测见 `utils/format.test.js`（边界：空值、非法串、1m60s 进位、1024 进制）。

## 12. 列表的搜索与分页

**原则**：后端已分页的表格（调用链、压缩记录、路由、审计、工作流执行、技能市场、模板市场）
不在前端再切一刀；**接口一次返回全量的列表**（技能、报告、任务、会话）用
`composables/useListQuery.js` 做本地过滤 + 分页。

```js
const { keyword, page, pageSize, items, total, reset } = useListQuery(reports, {
  search: (r) => [r.file, r.timestamp],
  pageSize: 12
})
```

它处理了三个容易漏的点：

1. 过滤后当前页越界（第 5 页只剩 1 条时再搜索）→ 自动回到最后一页；
2. 数据源整体变短 → 页码收敛，不停在空白页；
3. 关键字变化 → 回到第 1 页（否则在第 3 页搜索会直接看到空列表）。

已接入：联网评测（历史报告搜索 + 分页）、技能管理（分页）、定时任务（侧栏搜索）。
单测见 `composables/useListQuery.test.js`。

> 分页器**只要列表非空就显示**（不按"是否超过一页"隐藏）—— 数据不足一页时藏起来，
> 用户会以为这一页不支持翻页，也看不到入口去改每页条数。这条在调用链页写死过一次，别再犯。

## 13. 响应式断点：1280 / 980

`≤1280px`：

- 统计卡 4 列 → 2 列（监控、管理后台）；
- 图表 2 列 → 1 列（监控）；
- 调用链指标条 5 列 → 3 列，表格间距从 12px 收到 8px。

`≤980px`：

- 调用链指标条 3 列 → 2 列；
- 数据表保持列语义，改为**容器横向滚动**而不是隐藏列：
  `.log-table { overflow: auto }` + `.lt-head/.lt-row { min-width: 820px }`，
  压缩记录表 `min-width: 880px`。

为什么不做"窄屏隐藏次要列"：这两张表是排查工具（调用链、压缩记录），
藏掉"用户消息 / 说明"这类列等于让人看不到判断依据，横向滚动更诚实。

实测（`target/ui-review/narrow.mjs`）：1024px 下九列表格恰好不滚动；900px 下表格横向滚动
且整页无横向溢出（`documentElement.scrollWidth == innerWidth`）。

## 14. Element Plus 中文语言包

`App.vue` 根部包一层 `<el-config-provider :locale="zhCn">`（该组件只渲染插槽，不产生额外 DOM）。
不配的话，分页显示 `Total 12`、下拉空态 `No Data`、日期面板 `Nov 2026`、确认框按钮 `OK / Cancel`，
与全站中文混在一起。`ElMessage` / `ElMessageBox` 也能读到 —— 全局配置是模块级共享的。

## 第四部分验证清单

- [x] `npm run lint` 0 error 0 warning（清理了 7 条历史遗留未使用声明）
- [x] `npm run test` 45/45（新增 `format` 9 组、`useListQuery` 6 组）
- [x] `vite build` 通过
- [x] 全站 21 个页面截图走查无报错、无横向溢出（1440 默认宽度）
- [x] 1024 / 900 两档窄屏走查：统计卡降列、表格横向滚动、无整页横向滚动条
- [ ] Safari 实机复核毛玻璃与新组件（沿用第三部分的待办）
