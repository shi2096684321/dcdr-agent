/**
 * 引用来源（联网搜索 / 知识库片段）的展示工具。
 *
 * <p>从 MessageBubble 抽出，因为拆出来的 MessageSources 与正文上方的汇总行都要用同一套
 * host 解析与 favicon 取值 —— 两处各写一份，域名大小写或协议处理稍有差别就会出现
 * "同一条来源两个图标"。
 */

/** 取 URL 的 host，失败返回空串（来源里的 URL 常常是模型随手写的，不能假设合法） */
export function hostOf(url) {
  if (!url) return ''
  try {
    const u = url.startsWith('http') ? url : 'https://' + url
    return new URL(u).host || ''
  } catch (e) {
    return ''
  }
}

/**
 * 按域名取 favicon。
 * <p>用 Google s2 服务：国内可访问，比自建 CDN 更通用；取不到时 img 会 onerror 隐藏，
 * 不影响其余布局。
 */
export function faviconOf(url) {
  const host = hostOf(url)
  if (!host) return ''
  return `https://www.google.com/s2/favicons?domain=${encodeURIComponent(host)}&sz=32`
}

/** 汇总行用: 前 N 个不重复域名的 favicon（同域多条来源只出一个图标） */
export function topFavicons(sources, limit = 4) {
  if (!Array.isArray(sources) || !sources.length) return []
  const seen = new Set()
  const out = []
  for (const s of sources) {
    const h = hostOf(s?.url)
    if (h && !seen.has(h)) {
      seen.add(h)
      out.push(faviconOf(s.url))
    }
    if (out.length >= limit) break
  }
  return out
}

/** favicon 加载失败: 隐藏 img, 避免显示裂图 */
export function hideBrokenFavicon(e) {
  if (e?.target) e.target.style.display = 'none'
}
