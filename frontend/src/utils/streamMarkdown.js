/**
 * 流式增量渲染的切分工具(第 12 项)。
 * <p>
 * 背景: 流式气泡每 80ms 把**全文**重新喂给 markdown-it 再整块替换 innerHTML, 回答越长
 * 每帧越重, 总开销 O(n²)。这里负责找出"已经闭合、再往后追加也不会变"的前缀长度,
 * 调用方把那一段渲染一次后缓存, 之后每帧只渲染尾部。
 * <p>
 * 只认 block 级边界(空行), 且避开三个会让"前缀 + 尾部"≠"整体"的情况:
 * 1. 围栏代码块 ``` / ~~~ 内部(空行是代码的一部分);
 * 2. `$$` 显示公式块内部(同上);
 * 3. 上一行是列表项 / 引用 / 缩进代码 —— 这些块在 markdown 里跨空行继续,
 *    切开会把一个 `<ul>` 拆成两个、把一段引用拆成两段。
 * <p>
 * 切分只是**渲染优化**: 流结束后落库消息会由 MessageBubble 整篇重渲染一次,
 * 所以即使某次启发式判断偏保守(少切), 或极少数语法上切得不够完美, 最终展示也是正确的。
 */

/** 行首的围栏标记(``` 或 ~~~, 允许最多 3 个空格缩进) */
const FENCE_LINE = /^\s{0,3}(`{3,}|~{3,})/
/** 列表项: - / * / + 或 1. / 1) */
const LIST_LINE = /^\s{0,3}([-*+]|\d{1,9}[.)])\s/
/** 引用 */
const QUOTE_LINE = /^\s{0,3}>/
/** 缩进代码块(4 空格或 tab 起头) */
const INDENTED_LINE = /^(?: {4,}|\t)/

/**
 * 上一行是否属于"跨空行继续"的块。是的话, 这个空行不能当切分点。
 * @param {string} line
 */
function continuesAcrossBlankLine(line) {
  return LIST_LINE.test(line) || QUOTE_LINE.test(line) || INDENTED_LINE.test(line)
}

/**
 * 找出可以安全切分的前缀长度。
 * <p>
 * 返回 0 表示"整段都还不稳定"(没有合适的空行, 或一直在代码块 / 公式里)。
 *
 * @param {string} text 当前累积的 markdown 文本
 * @returns {number} 可直接用于 `text.slice(0, n)` 的长度
 */
export function stablePrefixLength(text) {
  if (!text || typeof text !== 'string') return 0

  const lines = text.split('\n')
  let offset = 0
  let fence = ''      // 当前打开的围栏标记(取前 3 个字符, 如 '```')
  let inMath = false  // 是否在 $$ ... $$ 块内
  let lastSafe = 0
  let prevNonEmpty = ''

  for (const line of lines) {
    offset += line.length + 1 // 行尾的 \n
    const trimmed = line.trim()

    if (fence) {
      if (trimmed.startsWith(fence)) fence = ''
      if (trimmed) prevNonEmpty = line
      continue
    }
    if (inMath) {
      if (trimmed.endsWith('$$')) inMath = false
      if (trimmed) prevNonEmpty = line
      continue
    }

    const fenceMatch = line.match(FENCE_LINE)
    if (fenceMatch) {
      fence = fenceMatch[1].slice(0, 3)
      prevNonEmpty = line
      continue
    }
    // 单行 $$x$$ 不算块起始; 只有"开了没在本行闭合"才进入公式块
    if (trimmed.startsWith('$$') && !(trimmed.length > 2 && trimmed.endsWith('$$'))) {
      inMath = true
      prevNonEmpty = line
      continue
    }

    if (!trimmed) {
      // 空行: 只有上一块不会被空行续上时才登记为切分点。
      // 位置取"下一行的开头", 也就是 offset(空行自身长度为 0, offset 已越过它的换行符)。
      if (prevNonEmpty && !continuesAcrossBlankLine(prevNonEmpty)) {
        lastSafe = Math.min(offset, text.length)
      }
      continue
    }

    prevNonEmpty = line
  }

  return lastSafe
}
