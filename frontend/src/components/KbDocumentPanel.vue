<template>
  <!-- 文档表：从 KnowledgeBaseView 搬出，只为让那个已超行的页面不再增长。
       搜索 / 筛选 / 分页只做本地派生，不请求接口 —— 文档列表本身已经在父组件里。 -->
  <div class="doc-panel">
    <h3 class="sr-only">文档列表</h3>
    <div class="doc-toolbar">
      <label class="doc-search">
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
          <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
        <input v-model="keyword" type="search" placeholder="搜索文档名" aria-label="搜索文档" />
      </label>
      <div class="doc-filters" role="group" aria-label="按状态筛选">
        <button
          v-for="f in filters"
          :key="f.value"
          class="dcdr-pill"
          :class="{ 'is-active': filter === f.value }"
          type="button"
          @click="filter = f.value; page = 1"
        >{{ f.label }}</button>
      </div>
      <span class="doc-count mono">{{ filtered.length }} / {{ documents.length }}</span>
    </div>

    <div class="doc-head">
      <span class="dh-name">文档</span>
      <span class="dh-size">大小 · 分块</span>
      <span class="dh-status">状态</span>
      <span class="dh-act"></span>
    </div>
    <div class="doc-list">
      <div v-for="doc in paged" :key="doc.id" class="doc-item">
        <span class="doc-name" :title="doc.filename">{{ doc.filename }}</span>
        <span class="doc-meta">{{ fmtBytes(doc.fileSize) }} · {{ doc.chunkCount || 0 }} 块</span>
        <span class="doc-status" :class="'st-' + String(doc.status || '').toLowerCase()">
          <span class="dcdr-dot" :class="dotTone(doc.status)" aria-hidden="true" />
          {{ statusLabel(doc.status) }}
          <el-tooltip v-if="doc.errorMsg" :content="doc.errorMsg" placement="top">
            <span class="error-hint">!</span>
          </el-tooltip>
        </span>
        <span class="doc-actions">
          <button v-if="(doc.chunkCount || 0) > 0" class="doc-action-btn" @click="emit('open-chunks', doc)" title="查看分块">
            <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M8 6h12"/><path d="M8 12h12"/><path d="M8 18h12"/><path d="M4 6h.01"/><path d="M4 12h.01"/><path d="M4 18h.01"/></svg>
          </button>
          <template v-if="canEdit">
            <button class="doc-action-btn" @click="emit('reprocess', doc)" title="重新入库"
                    :disabled="doc.status === 'indexing'" aria-label="重新入库">
              <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M20 12A8 8 0 1 1 17.2 6.1"/><path d="M20 4.6V9.4H15.2"/></svg>
            </button>
            <button class="doc-action-btn danger" @click="emit('remove', doc)" title="删除" aria-label="删除">
              <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M4.6 7.2H19.4"/><path d="M9.4 7.2V5.4C9.4 4.8 9.8 4.4 10.4 4.4H13.6C14.2 4.4 14.6 4.8 14.6 5.4V7.2"/><path d="M6.6 7.2L7.4 19C7.4 19.6 7.9 20 8.5 20H15.5C16.1 20 16.6 19.6 16.6 19L17.4 7.2"/></svg>
            </button>
          </template>
        </span>
      </div>
      <SkeletonState v-if="loading && !documents.length" variant="list" :avatar="false" :rows="5" />
      <ErrorState v-if="error" :message="error" @retry="emit('retry')" />
      <EmptyState v-else-if="!documents.length && !loading" class="empty-docs" size="sm"
                  icon="file" title="暂无文档" hint="支持 PDF / Word / TXT / Markdown / HTML" />
      <div v-else-if="!paged.length && !loading" class="doc-none">没有匹配的文档，换个关键词或筛选条件。</div>
    </div>

    <div class="doc-foot">
      <span class="mono">共 {{ filtered.length }} 个文档 · {{ totalChunks }} 个分块</span>
      <div class="doc-pager">
        <button type="button" :disabled="page <= 1" @click="page--">上一页</button>
        <span class="mono">{{ page }} / {{ pageCount }}</span>
        <button type="button" :disabled="page >= pageCount" @click="page++">下一页</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import SkeletonState from './SkeletonState.vue'
import ErrorState from './ErrorState.vue'
import EmptyState from './EmptyState.vue'

/** 页面私有组件：只画文档列表并把操作抛回父组件，请求与确认框仍留在 KnowledgeBaseView。 */
const props = defineProps({
  documents: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' },
  canEdit: { type: Boolean, default: false }
})
const emit = defineEmits(['open-chunks', 'reprocess', 'remove', 'retry'])

const filters = [
  { value: 'all', label: '全部' },
  { value: 'completed', label: '已就绪' },
  { value: 'active', label: '处理中' },
  { value: 'failed', label: '失败' }
]
const PAGE_SIZE = 10
const keyword = ref('')
const filter = ref('all')
const page = ref(1)

const filtered = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  return props.documents.filter((d) => {
    const status = String(d.status || '').toLowerCase()
    const byStatus = filter.value === 'all'
      || (filter.value === 'active' ? ['pending', 'indexing'].includes(status) : status === filter.value)
    return byStatus && (!q || String(d.filename || '').toLowerCase().includes(q))
  })
})
const pageCount = computed(() => Math.max(1, Math.ceil(filtered.value.length / PAGE_SIZE)))
const paged = computed(() => {
  // 筛选后页数可能变小：这里直接夹住，不额外 watch 页码（派生状态不留第二份）
  const current = Math.min(page.value, pageCount.value)
  return filtered.value.slice((current - 1) * PAGE_SIZE, current * PAGE_SIZE)
})
const totalChunks = computed(() => filtered.value.reduce((sum, d) => sum + (d.chunkCount || 0), 0))

function statusLabel(s) {
  return { pending: '待解析', indexing: '解析中', completed: '已就绪', failed: '失败' }[s] || s
}
function dotTone(s) {
  const status = String(s || '').toLowerCase()
  if (status === 'failed') return 'is-danger'
  if (status === 'pending' || status === 'indexing') return 'is-warn'
  return ''
}
function fmtBytes(n) {
  if (!n) return '0 B'
  return n >= 1024 * 1024 ? (n / 1024 / 1024).toFixed(1) + ' MB' : Math.round(n / 1024) + ' KB'
}
</script>

<style scoped>
.doc-panel {
  flex: 1; min-width: 0; display: flex; flex-direction: column;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner); overflow: hidden;
}
.doc-toolbar {
  display: flex; align-items: center; gap: 10px; flex: none;
  padding: 10px 16px; border-bottom: 1px solid var(--dcdr-border);
}
.doc-search {
  display: inline-flex; align-items: center; gap: 6px;
  height: 30px; padding: 0 10px; min-width: 180px; max-width: 260px; flex: 1;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint); color: var(--dcdr-text-3);
}
.doc-search svg { width: 14px; height: 14px; flex: none; }
.doc-search input { width: 100%; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); }
.doc-search input::placeholder { color: var(--dcdr-text-3); }
.doc-search:focus-within { border-color: var(--dcdr-accent-line); box-shadow: 0 0 0 3px var(--dcdr-accent-wash); }
.doc-filters { display: flex; gap: 4px; flex: none; }
.doc-count { margin-left: auto; flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }

.doc-head {
  display: flex; align-items: center; gap: 10px; height: 36px; flex: none;
  padding: 0 16px; background: var(--dcdr-surface-faint);
  border-bottom: 1px solid var(--dcdr-border);
}
.doc-head span { font-size: var(--dcdr-fs-2xs); letter-spacing: 0.02em; color: var(--dcdr-text-3); }
.dh-name { flex: 1; }
.dh-size { width: 150px; flex: none; text-align: right; }
.dh-status { width: 88px; flex: none; }
.dh-act { width: 96px; flex: none; }

.doc-list { flex: 1; overflow-y: auto; }
.doc-item {
  display: flex; align-items: center; gap: 10px; height: 54px; padding: 0 16px;
  border-bottom: 1px solid var(--dcdr-border); transition: background 0.15s ease;
}
.doc-item:last-child { border-bottom: none; }
.doc-item:hover { background: var(--dcdr-hover); }
.doc-name { flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.doc-meta { width: 150px; flex: none; text-align: right; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.doc-status {
  width: 88px; flex: none; display: flex; align-items: center; gap: 4px;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-success);
}
.doc-status.st-indexing, .doc-status.st-pending { color: var(--dcdr-warning); }
.doc-status.st-failed { color: var(--dcdr-danger); }
.error-hint { color: var(--dcdr-danger); cursor: help; font-weight: 700; }
.doc-actions { width: 96px; flex: none; display: flex; gap: 4px; justify-content: flex-end; }
.doc-action-btn {
  display: inline-flex; align-items: center; justify-content: center;
  width: 26px; height: 26px; border: none; border-radius: 7px; background: transparent;
  cursor: pointer; color: var(--dcdr-text-3); transition: 0.15s; transition-property: var(--dcdr-transition-props);
}
.doc-action-btn .ic { width: 15px; height: 15px; }
.doc-action-btn:hover { background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.doc-action-btn.danger:hover { background: var(--dcdr-accent-wash); color: var(--dcdr-danger); }
.doc-action-btn:disabled { opacity: 0.4; cursor: not-allowed; }

.empty-docs { height: 100%; min-height: 200px; justify-content: center; }
.doc-none { padding: 48px 16px; text-align: center; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }

.doc-foot {
  display: flex; align-items: center; justify-content: space-between; gap: 10px; flex: none;
  height: 40px; padding: 0 16px; border-top: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
}
.doc-pager { display: flex; align-items: center; gap: 8px; }
.doc-pager button {
  height: 26px; padding: 0 8px; border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner); background: transparent;
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs); cursor: pointer;
}
.doc-pager button:hover:not(:disabled) { border-color: var(--dcdr-accent-line); color: var(--dcdr-accent); }
.doc-pager button:disabled { opacity: 0.4; cursor: not-allowed; }

@media (max-width: 768px) {
  .doc-toolbar { flex-wrap: wrap; }
  .doc-search { max-width: none; }
  .doc-count { margin-left: 0; }
  .dh-size, .doc-meta { width: 96px; }
}
</style>
