import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  countDiffLines,
  extOf,
  fileNameOf,
  kindOf,
  mimeOf,
  opIdsOfMessage,
  opIdsOfMessages,
  previewOf,
  splitArtifactId,
  splitTurnArtifacts,
  turnMessagesOf
} from './artifact.js'

test('extOf 处理多点、无扩展名与大写', () => {
  assert.equal(extOf('report/2026Q4-竞品分析.md'), 'md')
  assert.equal(extOf('a/b/archive.tar.gz'), 'gz')
  assert.equal(extOf('Makefile'), '')
  assert.equal(extOf('.gitignore'), '')
  assert.equal(extOf('IMG.PNG'), 'png')
  assert.equal(extOf(''), '')
})

test('kindOf 覆盖常见类型，未知落到 file', () => {
  assert.equal(kindOf('a.md'), 'markdown')
  assert.equal(kindOf('a.svg'), 'image')
  assert.equal(kindOf('a.csv'), 'table')
  assert.equal(kindOf('a.xlsx'), 'sheet')
  assert.equal(kindOf('a.py'), 'code')
  assert.equal(kindOf('a.log'), 'text')
  assert.equal(kindOf('a.unknownext'), 'file')
})

test('previewOf 决定渲染器：表格走文本，Office 走兜底', () => {
  assert.equal(previewOf('a.md'), 'markdown')
  assert.equal(previewOf('a.png'), 'image')
  assert.equal(previewOf('a.pdf'), 'pdf')
  assert.equal(previewOf('a.html'), 'html')
  assert.equal(previewOf('a.csv'), 'text')
  assert.equal(previewOf('a.xlsx'), 'fallback')
  assert.equal(previewOf('a.docx'), 'fallback')
})

test('splitArtifactId 按第一个 :: 切分，路径里的 :: 不受影响', () => {
  assert.deepEqual(splitArtifactId('ws_1::a/b.md'), { workspaceId: 'ws_1', path: 'a/b.md' })
  assert.deepEqual(splitArtifactId('ws_1::a::b.md'), { workspaceId: 'ws_1', path: 'a::b.md' })
  assert.deepEqual(splitArtifactId(''), { workspaceId: '', path: '' })
  assert.deepEqual(splitArtifactId('a.md'), { workspaceId: '', path: 'a.md' })
})

test('fileNameOf 取最后一段', () => {
  assert.equal(fileNameOf('a/b/c.md'), 'c.md')
  assert.equal(fileNameOf('c.md'), 'c.md')
  assert.equal(fileNameOf(''), '')
})

test('opIdsOfMessage 去重且跳过没有 opId 的调用', () => {
  const msg = {
    toolInvocations: [
      { name: 'workspace_write', opId: 'op1' },
      { name: 'workspace_read' },
      { name: 'workspace_edit', opId: 'op1' },
      { name: 'workspace_delete', opId: 'op2' }
    ]
  }
  assert.deepEqual(opIdsOfMessage(msg), ['op1', 'op2'])
  assert.deepEqual(opIdsOfMessage(null), [])
  assert.deepEqual(opIdsOfMessage({}), [])
})

test('turnMessagesOf 从最后一条用户提问切，两条 assistant 都要留下', () => {
  const list = [
    { role: 'user', id: 'u1' },
    { role: 'assistant', id: 'a1' },
    { role: 'user', id: 'u2' },
    { role: 'assistant', id: 'a2' },
    { role: 'assistant', id: 'a3' }
  ]
  // 关键：a2、a3 是同一条提问后的两次工具往返，只取末条会漏掉 a2 里的 opId
  assert.deepEqual(turnMessagesOf(list).map((m) => m.id), ['a2', 'a3'])
})

test('turnMessagesOf 没有用户消息时退回全部，空列表给空', () => {
  const list = [{ role: 'assistant', id: 'a1' }, { role: 'assistant', id: 'a2' }]
  assert.deepEqual(turnMessagesOf(list).map((m) => m.id), ['a1', 'a2'])
  assert.deepEqual(turnMessagesOf([]), [])
  assert.deepEqual(turnMessagesOf(null), [])
})

test('opIdsOfMessages 取多条消息的并集（一轮可能落成两条 assistant）', () => {
  const m1 = { toolInvocations: [{ opId: 'op1' }] }
  const m2 = { toolInvocations: [{ opId: 'op1' }, { opId: 'op2' }] }
  assert.deepEqual(opIdsOfMessages([m1, m2]), ['op1', 'op2'])
  assert.deepEqual(opIdsOfMessages([null, undefined, {}]), [])
  assert.deepEqual(opIdsOfMessages(null), [])
})

test('mimeOf 给浏览器能内联打开的格式真实 MIME，其余交回空串', () => {
  assert.equal(mimeOf('report/季度汇总.pdf'), 'application/pdf')
  assert.equal(mimeOf('a.PNG'), 'image/png')
  assert.equal(mimeOf('a.jpg'), 'image/jpeg')
  assert.equal(mimeOf('a.svg'), 'image/svg+xml')
  // 文本/代码/表格统一 text/plain：text/markdown、text/csv 会被浏览器当下载
  assert.equal(mimeOf('a.md'), 'text/plain;charset=utf-8')
  assert.equal(mimeOf('a.json'), 'text/plain;charset=utf-8')
  assert.equal(mimeOf('a.csv'), 'text/plain;charset=utf-8')
  assert.equal(mimeOf('a.java'), 'text/plain;charset=utf-8')
  // 没有渲染器的类型，点了只能下载
  assert.equal(mimeOf('a.xlsx'), '')
  assert.equal(mimeOf('a.docx'), '')
  assert.equal(mimeOf('a.zip'), '')
  assert.equal(mimeOf('a.mp4'), '')
  assert.equal(mimeOf(''), '')
})

test('splitTurnArtifacts 的 pool 是未截断的全量，计数要基于它', () => {
  const items = Array.from({ length: 9 }, (_, i) => ({ id: `a${i}`, opId: `op${i}` }))
  const r = splitTurnArtifacts(items, items.map((x) => x.opId), 6)
  assert.equal(r.items.length, 6)
  assert.equal(r.pool.length, 9)
  assert.equal(r.total, 9)
})

test('splitTurnArtifacts 命中本轮时只给本轮的，且标记 exact', () => {
  const items = [
    { id: 'a', opId: 'op2' },
    { id: 'b', opId: 'op1' },
    { id: 'c', opId: 'op9' }
  ]
  const r = splitTurnArtifacts(items, ['op1', 'op2'], 6)
  assert.equal(r.exact, true)
  assert.deepEqual(r.items.map((x) => x.id), ['a', 'b'])
  assert.equal(r.total, 2)
})

test('splitTurnArtifacts 筛不到就退回全量，但不谎称这是本轮', () => {
  const items = [{ id: 'a', opId: null }, { id: 'b', opId: 'op9' }]
  const r = splitTurnArtifacts(items, ['op1'], 6)
  assert.equal(r.exact, false)
  assert.deepEqual(r.items.map((x) => x.id), ['a', 'b'])
  assert.equal(r.total, 2)
})

test('splitTurnArtifacts 无 opId 可用时退回全量并受 limit 限制', () => {
  const items = Array.from({ length: 9 }, (_, i) => ({ id: `a${i}`, opId: `op${i}` }))
  const r = splitTurnArtifacts(items, [], 6)
  assert.equal(r.exact, false)
  assert.equal(r.items.length, 6)
  assert.equal(r.total, 9)
})

test('countDiffLines 只数已渲染片段的增删，equal/skip/hunk 不算', () => {
  const lines = [
    { type: 'equal' },
    { type: 'add' },
    { type: 'add' },
    { type: 'del' },
    { type: 'skip' },
    { type: 'hunk' }
  ]
  assert.deepEqual(countDiffLines(lines), { added: 2, removed: 1 })
})

test('countDiffLines 对空输入给 0，不抛异常', () => {
  assert.deepEqual(countDiffLines([]), { added: 0, removed: 0 })
  assert.deepEqual(countDiffLines(null), { added: 0, removed: 0 })
  assert.deepEqual(countDiffLines(undefined), { added: 0, removed: 0 })
})
