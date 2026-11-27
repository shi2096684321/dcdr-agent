import { computed, ref, watch } from 'vue'

/**
 * 客户端列表查询：关键字过滤 + 分页。
 *
 * <p>适用场景：接口一次返回全量数据（技能、模板、报告、任务、会话这类数量天然有限的集合），
 * 但列表会长到需要翻页或按关键字找。后端已经分页的表格（调用链、审计日志）不要用它 ——
 * 那种情况下在本地再切一刀会把「第 2 页只有 3 条」算错。
 *
 * <pre>
 * const { keyword, page, pageSize, items, total, raw, reset } = useListQuery(reports, {
 *   search: (r) => [r.name, r.model, r.id],
 *   pageSize: 10
 * })
 * </pre>
 *
 * <p>三个容易踩的点，这里都处理了：
 * <ul>
 *   <li>过滤后当前页可能已越界（第 5 页只剩 1 条时再搜索），自动回到最后一页；</li>
 *   <li>数据源整体变短时同样收敛页码，不会停在空白页上；</li>
 *   <li>关键字匹配忽略大小写与首尾空格，多词用空格分隔时按「全部命中」处理。</li>
 * </ul>
 *
 * @param source 响应式数据源（ref / computed / 数组）
 * @param options.search 返回参与匹配的字段数组；不传则用 JSON 串全文匹配
 * @param options.pageSize 每页条数，默认 20
 * @param options.pageSizes 可选每页条数（配合 el-pagination 的 sizes）
 */
export function useListQuery(source, options = {}) {
  const { search, pageSize: initialSize = 20 } = options

  const keyword = ref('')
  const page = ref(1)
  const pageSize = ref(initialSize)

  const raw = computed(() => {
    const v = typeof source === 'function' ? source() : source
    return Array.isArray(v) ? v : (v?.value ?? [])
  })

  const terms = computed(() =>
    String(keyword.value || '')
      .trim()
      .toLowerCase()
      .split(/\s+/)
      .filter(Boolean)
  )

  const filtered = computed(() => {
    const list = raw.value
    if (!terms.value.length) return list
    return list.filter((item) => {
      const hay = search
        ? search(item).filter((v) => v != null).join(' ')
        : JSON.stringify(item)
      const text = hay.toLowerCase()
      return terms.value.every((t) => text.includes(t))
    })
  })

  const total = computed(() => filtered.value.length)
  const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize.value)))

  // 页码越界自动收敛：搜索把结果变少、或数据源刷新后变短时都会触发
  watch([total, pageSize], () => {
    if (page.value > pageCount.value) page.value = pageCount.value
    if (page.value < 1) page.value = 1
  })

  const items = computed(() => {
    const start = (page.value - 1) * pageSize.value
    return filtered.value.slice(start, start + pageSize.value)
  })

  /** 关键字变化时回到第一页 —— 否则在第 3 页搜索会直接看到空列表 */
  watch(keyword, () => { page.value = 1 })

  function reset() {
    keyword.value = ''
    page.value = 1
  }

  return { keyword, page, pageSize, items, filtered, total, pageCount, raw, reset }
}
