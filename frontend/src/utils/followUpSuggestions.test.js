import test from 'node:test'
import assert from 'node:assert/strict'
import { normalizeSuggestions } from './followUpSuggestions.js'

test('去掉空串与首尾空白', () => {
  assert.deepEqual(normalizeSuggestions(['  认证失败怎么排查？ ', '', '   ']), ['认证失败怎么排查？'])
})

test('按原文去重, 保留首次出现的写法', () => {
  assert.deepEqual(normalizeSuggestions(['认证失败怎么排查？', '认证失败怎么排查？']), ['认证失败怎么排查？'])
})

test('非数组与非字符串一律忽略', () => {
  assert.deepEqual(normalizeSuggestions(null), [])
  assert.deepEqual(normalizeSuggestions('不是数组'), [])
  assert.deepEqual(normalizeSuggestions(['有效的一条建议', 42, null, { a: 1 }]), ['有效的一条建议'])
})

test('默认最多 3 条, 可覆盖', () => {
  const list = ['一', '二', '三', '四', '五']
  assert.equal(normalizeSuggestions(list).length, 3)
  assert.equal(normalizeSuggestions(list, 2).length, 2)
})
