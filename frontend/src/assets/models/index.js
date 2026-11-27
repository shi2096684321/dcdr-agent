/**
 * 模型图标包的按需加载入口。
 * <p>
 * 图标正文在 {@code pack.js}（单独分包），这里只保留一个模块级 promise：
 * 首屏不背这 16KB，第一次渲染助手头像时才拉取，之后全应用复用同一份。
 * 加载失败只 warn 不重试 —— 图标是装饰，失败时调用方回退平台 logo
 * （与 useMarkdown 的语言包加载同一策略）。
 */
let pending = null

export function loadModelIcons() {
  if (!pending) {
    pending = import('./pack')
      .then((m) => m.MODEL_ICONS)
      .catch((e) => {
        console.warn('[model-icons] 模型图标加载失败, 回退平台 logo', e)
        return {}
      })
  }
  return pending
}
