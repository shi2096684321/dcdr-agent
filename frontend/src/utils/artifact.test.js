import { test } from 'node:test'
import assert from 'node:assert/strict'
import {
  extOf,
  fileNameOf,
  kindOf,
  opIdsOfMessage,
  previewOf,
  splitArtifactId,
  splitTurnArtifacts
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
