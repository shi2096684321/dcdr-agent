/**
 * 各厂商单色图标（LobeHub icons 单色版，24×24 viewBox，`fill="currentColor"`）。
 * 例外：mimo.svg 是「品牌方标」造型（见下方说明），用 mask 挖空而不是纯 path 图形。
 * <p>
 * 为什么用 `?raw` 内联成字符串而不是 {@code <img src>}：图标要跟着文字色走
 * （深色主题亮、浅色主题深），`<img>` 里的 SVG 拿不到 `currentColor`。
 * <p>
 * 全部图标单独打成一个异步分包（由 index.js 按需 import）：14 个厂商图标约 20KB，
 * 直接 eager 内联会把入口 JS 顶出包体积预算（实测 +7.8KB gzip；单加一家约 +1.1KB gzip）。
 * 2026-11 补入 hunyuan / minimax / doubao / wenxin / kling（原先这五家落到平台 logo）。
 * mimo（小米 MiMo）同样补入，用的是官网 ico 的「黑底方标 + 白字」造型（官网 favicon 就是它）：
 * 品牌只有「Xiaomi / MiMo」两行合排这一种标识，单放字牌在 16px 图标位上看不出是谁，
 * 套上方标底才像图标。字是挖空的（mask），底用 currentColor —— 这样浅色主题下是黑底白字、
 * 深色主题下自动反过来，不是硬编码黑白两色。
 * <p>
 * 新增厂商只需把 svg 丢进本目录 —— 文件名（小写）就是品牌 key，glob 自动收录。
 */
const modules = import.meta.glob('./*.svg', { query: '?raw', import: 'default', eager: true })

export const MODEL_ICONS = Object.fromEntries(
  Object.entries(modules).map(([path, svg]) => [
    path.replace(/^\.\//, '').replace(/\.svg$/, ''),
    svg
  ])
)
