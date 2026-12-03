# 本项目适配层（Vue 3 + Element Plus）

上游 `references/command.md` 是 **React / Next.js 口径**，直接照搬会给本项目挑出错误的刺。
评审时：先读 `references/command.md` 拿规则，再按下表换算，最后按上游的 `file:line` 格式输出。

## 一、规则换算表

| 上游写法（React/Next） | 本项目等价物 |
|---|---|
| `focus-visible:ring-*` | `:focus-visible { box-shadow: 0 0 0 3px ... }`，颜色取 `--dcdr-accent-*` |
| `<Link>`（Next 路由） | `<router-link>`；纯导航禁止 `@click` + `router.push` 挂在 `div` 上 |
| `nuqs` / `useSearchParams` 同步状态 | `useRoute()` + `router.replace({ query })`，同样要求 URL 反映 filters/tabs/分页 |
| `min-w-0`、`truncate`、`line-clamp-*` | 通用 CSS，原样适用 |
| `virtua` 虚拟列表 | `el-table-v2` 或 `el-virtual-list`；`v-for` 超过 50 项未虚拟化同样算问题 |
| `<video autoplay muted loop playsinline>` | 通用，原样适用 |
| `priority` / `fetchpriority` | 通用（`<img>` 上加属性），原样适用 |
| `beforeunload` / 路由守卫 | `onBeforeRouteLeave` + 已有的 `src/utils/unsavedGuard.js` |
| `outline-none` + `focus-visible` 替代 | Element Plus 会覆盖 outline，检查 `element.css` 里补的 `:focus-visible` 是否被覆盖 |

**整组跳过**：`Hydration Safety` 全节（本项目是纯 SPA，无 SSR，`suppressHydrationWarning` 无对应物）、
`lang="en"` 相关的 `Intl` 示例（只保留"不要硬编码日期/数字格式"这条原则）。

## 二、本项目已有的护栏（不要重复报）

这些已由工具强制，评审时不必再列：

- `transition: all` —— stylelint 直接报错（见 `stylelint.config.js`、`styles/theme.css` 注释）
- 裸 `z-index` ≥ 3000 —— stylelint 拦；浮层层级一律从 `--dcdr-z-*` 取
- 组件里写死颜色（`#fff` / `#606266`）—— 约定只用 `--dcdr-*` 令牌

## 三、本项目要额外查的（上游没有）

- **双主题**：改了颜色的地方，`[data-theme="light"]` 下是否还能看（深色是默认主题）
- **令牌优先**：能用一个 `--dcdr-*` 表达的，不要新起一个写死的值
- **中文排版**：上游的 `…` / 弯引号 / 不换行空格规则要遵守，但**章节引用写「第 N 节」**，
  不用 `§`（全项目已替换 148 处，属于硬约定）
- **包体积**：新增依赖要先看 `scripts/bundle-budget.json`，`npm run size` 会拦

## 四、输出

沿用上游格式（按文件分组、`file:line`、只说结论不写长篇解释），末尾额外给一行
「本次命中 N 条，其中 M 条属于双主题/令牌类」。没有问题的文件写 `✓ pass`。
