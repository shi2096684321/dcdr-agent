import test from 'node:test'
import assert from 'node:assert/strict'
import MarkdownIt from 'markdown-it'
import { stablePrefixLength } from './streamMarkdown.js'

/**
 * 流式增量渲染的切分规则(第 12 项)。
 * <p>
 * 切错的后果不是报错而是"内容长歪": 把代码块切成两半会出现两个半截高亮块,
 * 把列表切开会把一个列表渲染成两个。这里逐条钉住这些边界。
 */

const cut = (text) => text.slice(0, stablePrefixLength(text))

test('空文本 / 没有空行 → 不切', () => {
  assert.equal(stablePrefixLength(''), 0)
  assert.equal(stablePrefixLength('只有一行'), 0)
  assert.equal(stablePrefixLength('第一行\n第二行'), 0)
})

test('普通段落: 切在最后一个空行之后', () => {
  const text = '第一段\n\n第二段'
  assert.equal(cut(text), '第一段\n\n')
})

test('围栏代码块内部不切', () => {
  const text = '段落\n\n```js\nconst a = 1\n\nconst b = 2\n'
  // 只能切在「段落」后的空行, 代码块里的空行不算
  assert.equal(cut(text), '段落\n\n')
})

test('闭合的代码块 + 空行 → 可以切', () => {
  const text = '```js\nconst a = 1\n```\n\n正文'
  assert.equal(cut(text), '```js\nconst a = 1\n```\n\n')
})

test('~~~ 围栏同样识别', () => {
  const text = '~~~\na\n\nb\n~~~\n\n后文'
  assert.equal(cut(text), '~~~\na\n\nb\n~~~\n\n')
})

test('列表 / 引用 / 缩进代码跨空行继续 → 不在该空行切', () => {
  assert.equal(stablePrefixLength('- 一\n\n- 二'), 0)
  assert.equal(stablePrefixLength('1. 一\n\n2. 二'), 0)
  assert.equal(stablePrefixLength('> 引用\n\n> 另起一段'), 0)
  assert.equal(stablePrefixLength('    code\n\n    还是代码'), 0)
})

test('列表后面换成普通段落时, 前一个更早的空行仍可切', () => {
  const text = '开头\n\n- 一\n\n- 二'
  assert.equal(cut(text), '开头\n\n')
})

test('$$ 公式块内部不切', () => {
  // 块里那个空行必须跳过; 块闭合之后的空行则可以切
  const text = '前文\n\n$$\na = 1\n\nb = 2\n$$\n\n后文'
  assert.equal(cut(text), '前文\n\n$$\na = 1\n\nb = 2\n$$\n\n')
})

test('未闭合的 $$ 公式块一直吞到结尾', () => {
  const text = '前文\n\n$$\na = 1\n\nb = 2'
  assert.equal(cut(text), '前文\n\n')
})

test('单行 $$x$$ 不算公式块, 不吞掉后面的切分点', () => {
  const text = '前文\n\n$$x+y$$\n\n后文'
  assert.equal(cut(text), '前文\n\n$$x+y$$\n\n')
})

test('未闭合的围栏一直吞到结尾', () => {
  const text = '前文\n\n```js\nconst a = 1\n'
  assert.equal(cut(text), '前文\n\n')
})

test('切点不会超出文本长度', () => {
  const text = '一段\n\n'
  const n = stablePrefixLength(text)
  assert.ok(n <= text.length)
  assert.equal(cut(text), '一段\n\n')
})

/**
 * 最终验收: 切分后的"前缀 HTML + 尾部 HTML"必须和一次性渲染整篇完全一致。
 * 用与本项目相同的 markdown-it 选项(linkify + breaks), 覆盖模型真正常输出的结构。
 */
test('前缀 + 尾部拼接的 HTML 与整体渲染一致', () => {
  const md = new MarkdownIt({ linkify: true, breaks: true })
  const incremental = (text) => md.render(text.slice(0, stablePrefixLength(text))) + md.render(text.slice(stablePrefixLength(text)))
  const samples = [
    '第一段\n\n第二段\n\n第三段',
    '说明:\n\n```js\nconst a = 1\n\nconst b = 2\n```\n\n上述代码…',
    '开头\n\n- 一\n\n- 二\n\n收尾',
    '## 标题\n\n正文一\n\n| a | b |\n| - | - |\n| 1 | 2 |\n\n正文二',
    '段落\n\n> 引用\n\n正常段落',
    '段落\n\n~~~\ncode\n~~~\n\n后文',
    '没有空行的一段文字'
  ]
  for (const s of samples) {
    assert.equal(incremental(s), md.render(s), `切分结果与整体渲染不一致:\n${s}`)
  }
})
