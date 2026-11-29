/**
 * 各厂商单色图标（LobeHub icons 单色版，24×24 viewBox，`fill="currentColor"`）。
 * <p>
 * 为什么用 `?raw` 内联成字符串而不是 {@code <img src>}：图标要跟着文字色走
 * （深色主题亮、浅色主题深），`<img>` 里的 SVG 拿不到 `currentColor`。
 * <p>
 * 全部图标单独打成一个异步分包（由 index.js 按需 import）：13 个厂商图标约 18KB，
 * 直接 eager 内联会把入口 JS 顶出包体积预算（实测 +7.8KB gzip）。
 * 2026-11 补入 hunyuan / minimax / doubao / wenxin / kling（原先这五家落到平台 logo）。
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
