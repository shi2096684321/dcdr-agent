/**
 * 追问建议的前端兜底：渲染前去掉空串与重复、限量。
 * <p>
 * 后端已经过滤并截断过一次，这里只做最后一道 —— 不改写文案、不补条目。
 * 后端开关关闭时返回空数组，调用方据此不渲染即可，不需要另一个"能力查询"接口。
 */
export const MAX_SUGGESTIONS = 3

/**
 * @param {unknown} list 后端返回的建议数组
 * @param {number} [max] 最多保留几条
 * @returns {string[]} 干净的建议文案
 */
export function normalizeSuggestions(list, max = MAX_SUGGESTIONS) {
  if (!Array.isArray(list)) return []
  const seen = new Set()
  const result = []
  for (const item of list) {
    if (typeof item !== 'string') continue
    const text = item.trim()
    if (!text || seen.has(text)) continue
    seen.add(text)
    result.push(text)
    if (result.length >= max) break
  }
  return result
}
