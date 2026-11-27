import { test } from 'node:test'
import assert from 'node:assert/strict'
import { nextTick, ref } from 'vue'
import { useListQuery } from './useListQuery.js'

const rows = [
  { id: 1, name: '周报汇总', cron: '0 9 * * 1', agent: '文档写手' },
  { id: 2, name: '依赖体检', cron: '0 10 * * 1', agent: '架构师' },
  { id: 3, name: '每日站会', cron: '0 9 * * 1-5', agent: '文档写手' }
]

test('关键字：按 search 指定的字段匹配，忽略大小写', async () => {
  const list = ref(rows)
  const q = useListQuery(list, { search: (r) => [r.name, r.agent] })

  q.keyword.value = '文档写手'
  assert.equal(q.total.value, 2)

  q.keyword.value = '  站会  '
  assert.equal(q.total.value, 1)
  assert.equal(q.items.value[0].id, 3)

  q.keyword.value = ''
  assert.equal(q.total.value, 3)
})

test('关键字：空格分隔多个词时要求全部命中', async () => {
  const list = ref(rows)
  const q = useListQuery(list, { search: (r) => [r.name, r.cron] })
  // 「0 9」出现在两条 cron 里，「站会」只在一条 —— 两个词都要命中
  q.keyword.value = '0 9 站会'
  assert.equal(q.total.value, 1)
  assert.equal(q.items.value[0].id, 3)
})

test('分页：按 pageSize 切片，翻页取到对应区间', () => {
  const list = ref(rows)
  const q = useListQuery(list, { pageSize: 2 })

  assert.equal(q.items.value.length, 2)
  assert.equal(q.pageCount.value, 2)

  q.page.value = 2
  assert.equal(q.items.value.length, 1)
  assert.equal(q.items.value[0].id, 3)
})

test('搜索后页码回到第一页，避免停在第 3 页看到空列表', async () => {
  const list = ref(rows)
  const q = useListQuery(list, { pageSize: 1, search: (r) => [r.name] })

  q.page.value = 3
  q.keyword.value = '体检'
  await nextTick()
  assert.equal(q.page.value, 1)
  assert.equal(q.items.value[0].id, 2)
})

test('数据源变短时页码自动收敛，不会停在空白页', async () => {
  const list = ref(rows)
  const q = useListQuery(list, { pageSize: 2 })

  q.page.value = 2
  list.value = rows.slice(0, 1)
  await nextTick()
  assert.equal(q.page.value, 1)
  assert.equal(q.items.value.length, 1)
})

test('reset 清空关键字并回到第一页', async () => {
  const list = ref(rows)
  const q = useListQuery(list, { pageSize: 1 })
  q.keyword.value = '站会'
  q.page.value = 1
  q.reset()
  await nextTick()
  assert.equal(q.keyword.value, '')
  assert.equal(q.page.value, 1)
  assert.equal(q.total.value, 3)
})
