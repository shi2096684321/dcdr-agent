<script setup>
import { computed, ref } from 'vue'
import { ingestTasks, knowledgeDocs, knowledgeStats } from '../data.js'

const keyword = ref('')
const filter = ref('all')
const toast = ref('')
let toastTimer = null

const filters = [
  { value: 'all', label: '全部' },
  { value: 'ready', label: '已就绪' },
  { value: 'processing', label: '处理中' },
  { value: 'failed', label: '失败' }
]

const statusText = { ready: '已就绪', processing: '处理中', failed: '解析失败' }

const docs = computed(() => {
  const word = keyword.value.trim().toLowerCase()
  return knowledgeDocs.filter((doc) => {
    const hitFilter = filter.value === 'all' || doc.status === filter.value
    const hitWord = !word || `${doc.name} ${doc.kb} ${doc.owner}`.toLowerCase().includes(word)
    return hitFilter && hitWord
  })
})

const maxSpark = Math.max(...knowledgeStats.flatMap((item) => item.spark))

function notify(text) {
  toast.value = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = '' }, 2000)
}
</script>

<template>
  <section class="kscreen">
    <header class="head">
      <div class="head__text">
        <h2>知识库</h2>
        <p>文档入库、分块与检索命中，按知识库分组管理。</p>
      </div>
      <div class="head__acts">
        <button class="u-btn" type="button" @click="notify('检索测试（demo）')">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
            <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
          </svg>
          检索测试
        </button>
        <button class="u-btn u-btn--primary" type="button" @click="notify('导入文档（demo）')">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path d="M12 16V4M7.4 8.6L12 4l4.6 4.6M5 19.4h14" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
          </svg>
          导入文档
        </button>
      </div>
    </header>

    <div class="stats">
      <article v-for="stat in knowledgeStats" :key="stat.id" class="stat">
        <div class="stat__top">
          <span class="u-label">{{ stat.label }}</span>
          <span class="stat__spark" aria-hidden="true">
            <i v-for="(point, index) in stat.spark" :key="index" :style="{ height: `${(point / maxSpark) * 100}%` }" />
          </span>
        </div>
        <strong class="stat__value mono">{{ stat.value }}</strong>
        <small class="stat__hint">{{ stat.hint }}</small>
      </article>
    </div>

    <div class="body">
      <div class="main">
        <div class="toolbar">
          <label class="search">
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
              <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
            </svg>
            <input v-model="keyword" class="search__input" type="search" placeholder="搜索文档、知识库或负责人" aria-label="搜索文档" />
          </label>
          <div class="pills" role="group" aria-label="按状态筛选">
            <button
              v-for="item in filters"
              :key="item.value"
              class="dcdr-pill"
              :class="{ 'is-active': filter === item.value }"
              type="button"
              @click="filter = item.value"
            >
              {{ item.label }}
            </button>
          </div>
          <span class="u-hint mono toolbar__count">{{ docs.length }} / {{ knowledgeDocs.length }}</span>
        </div>

        <div class="tablecard">
          <div class="tablewrap">
            <table>
              <thead>
                <tr>
                  <th scope="col">文档</th>
                  <th scope="col">知识库</th>
                  <th scope="col" class="num">分块</th>
                  <th scope="col">状态</th>
                  <th scope="col">更新时间</th>
                  <th scope="col"><span class="sr-only">操作</span></th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="doc in docs" :key="doc.id">
                  <td>
                    <div class="doc">
                      <span class="doc__icon" :class="`is-${doc.status}`" aria-hidden="true">
                        <svg viewBox="0 0 24 24" fill="none">
                          <path d="M6 3.6h7.4L18 8.2v12.2H6z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
                          <path d="M13 3.8V8.6h4.6" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
                        </svg>
                      </span>
                      <span class="doc__text">
                        <strong>{{ doc.name }}</strong>
                        <small>{{ doc.path }} · {{ doc.size }} · {{ doc.owner }}</small>
                      </span>
                    </div>
                  </td>
                  <td><span class="u-tag">{{ doc.kb }}</span></td>
                  <td class="num mono">{{ doc.chunks || '—' }}</td>
                  <td>
                    <span class="status" :class="`is-${doc.status}`">
                      <span class="dcdr-dot" :class="{ 'is-warn': doc.status === 'processing', 'is-danger': doc.status === 'failed' }" />
                      {{ statusText[doc.status] }}
                    </span>
                  </td>
                  <td class="updated">{{ doc.updated }}</td>
                  <td>
                    <button class="u-icon-btn row-more" type="button" :aria-label="`${doc.name} 更多操作`" @click="notify(`文档操作：${doc.name}（demo）`)">
                      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
                        <circle cx="6" cy="12" r="1.4" fill="currentColor" />
                        <circle cx="12" cy="12" r="1.4" fill="currentColor" />
                        <circle cx="18" cy="12" r="1.4" fill="currentColor" />
                      </svg>
                    </button>
                  </td>
                </tr>
                <tr v-if="!docs.length">
                  <td colspan="6" class="empty">没有匹配的文档，换个关键词或筛选条件。</td>
                </tr>
              </tbody>
            </table>
          </div>
          <footer class="tablefoot">
            <span class="u-hint">共 128 个文档 · 已索引 3,412 个分块</span>
            <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="notify('加载更多（demo）')">下一页</button>
          </footer>
        </div>
      </div>

      <aside class="side" aria-label="入库任务">
        <div class="side__head">
          <h3>入库任务</h3>
          <span class="u-tag u-tag--warn">1 个失败</span>
        </div>
        <div class="tasks">
          <div v-for="task in ingestTasks" :key="task.id" class="task">
            <div class="task__row">
              <strong>{{ task.name }}</strong>
              <span class="task__pct">{{ task.state === 'failed' ? '失败' : `${task.progress}%` }}</span>
            </div>
            <p class="task__detail">{{ task.detail }}</p>
            <div class="bar" aria-hidden="true">
              <span :class="`is-${task.state}`" :style="{ width: `${Math.max(task.progress, 3)}%` }" />
            </div>
          </div>
        </div>
        <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="notify('查看全部任务（demo）')">查看全部任务</button>

        <div class="side__note">
          <p class="u-label">检索提示</p>
          <p>命中率按近 7 天真实调用统计；分块数受 1536 维 embedding 限制，换模型需要同步改 schema。</p>
        </div>
      </aside>
    </div>

    <Transition name="toast">
      <p v-if="toast" class="toast" role="status">{{ toast }}</p>
    </Transition>
  </section>
</template>

<style scoped>
.kscreen {
  position: relative;
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding: 22px 24px 28px;
}

/* ---------- 页头 ---------- */
.head {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 18px;
}

.head__text h2 {
  font-size: var(--dcdr-fs-3xl);
  font-weight: 600;
  letter-spacing: -0.01em;
}

.head__text p {
  margin-top: 4px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
}

.head__acts {
  margin-left: auto;
  display: flex;
  gap: 8px;
  flex: none;
}

/* ---------- 指标 ---------- */
.stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.stat {
  padding: 14px 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  transition:
    transform var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease);
}

.stat:hover {
  transform: translateY(-2px);
  border-color: var(--dcdr-border-strong);
}

.stat__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.stat__spark {
  display: flex;
  align-items: flex-end;
  gap: 2px;
  height: 22px;
  width: 56px;
}

.stat__spark i {
  flex: 1;
  min-height: 3px;
  border-radius: 2px;
  background: var(--dcdr-accent);
  opacity: 0.32;
}

.stat__spark i:last-child {
  opacity: 0.9;
}

.stat__value {
  display: block;
  margin-top: 8px;
  font-size: var(--dcdr-fs-4xl);
  font-weight: 600;
  letter-spacing: -0.02em;
}

.stat__hint {
  display: block;
  margin-top: 2px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

/* ---------- 主区 ---------- */
.body {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 296px;
  gap: 16px;
  align-items: start;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 10px;
}

.search {
  position: relative;
  display: flex;
  align-items: center;
  flex: 1;
  max-width: 380px;
}

.search svg {
  position: absolute;
  left: 11px;
  width: 14px;
  height: 14px;
  color: var(--dcdr-text-3);
  pointer-events: none;
}

.search__input {
  width: 100%;
  height: 32px;
  padding: 0 11px 0 32px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-xs);
  transition: border-color var(--dcdr-dur) var(--dcdr-ease), box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.search__input::placeholder {
  color: var(--dcdr-text-3);
}

.search__input:focus {
  border-color: var(--dcdr-accent-line);
  box-shadow: 0 0 0 3px var(--dcdr-accent-wash);
}

.pills {
  display: flex;
  gap: 2px;
}

.pills .dcdr-pill {
  height: 30px;
  font-size: var(--dcdr-fs-xs);
}

.toolbar__count {
  margin-left: auto;
}

/* ---------- 表格 ---------- */
.tablecard {
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  overflow: hidden;
}

.tablewrap {
  overflow-x: auto;
}

table {
  width: 100%;
  min-width: 780px;
  border-collapse: collapse;
  font-size: var(--dcdr-fs-xs);
}

thead th {
  position: sticky;
  top: 0;
  padding: 9px 14px;
  border-bottom: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-2);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  font-weight: 400;
  letter-spacing: 0.02em;
  text-align: left;
  white-space: nowrap;
}

tbody td {
  padding: 10px 14px;
  border-bottom: 1px solid var(--dcdr-border);
  vertical-align: middle;
}

tbody tr {
  transition: background-color var(--dcdr-dur) var(--dcdr-ease);
}

tbody tr:hover {
  background: var(--dcdr-hover);
}

tbody tr:last-child td {
  border-bottom: 0;
}

.num {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.doc {
  display: flex;
  align-items: center;
  gap: 9px;
  min-width: 0;
}

.doc__icon {
  flex: none;
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border-radius: 8px;
  border: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-2);
  background: var(--dcdr-surface-2);
}

.doc__icon svg {
  width: 16px;
  height: 16px;
}

.doc__icon.is-ready {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
}

.doc__icon.is-failed {
  border-color: rgba(255, 143, 163, 0.3);
  background: rgba(255, 143, 163, 0.08);
  color: var(--dcdr-danger);
}

.doc__text {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.doc__text strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.doc__text small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.status {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  white-space: nowrap;
}

.status.is-processing {
  color: var(--dcdr-warning);
}

.status.is-failed {
  color: var(--dcdr-danger);
}

.updated {
  color: var(--dcdr-text-3);
  white-space: nowrap;
}

.row-more {
  width: 26px;
  height: 26px;
  opacity: 0.5;
}

tbody tr:hover .row-more,
.row-more:focus-visible {
  opacity: 1;
}

.empty {
  padding: 36px 14px;
  text-align: center;
  color: var(--dcdr-text-3);
}

.tablefoot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 14px;
  border-top: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
}

/* ---------- 侧栏 ---------- */
.side {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
}

.side__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.side__head h3 {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
}

.tasks {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.task__row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.task__row strong {
  flex: 1;
  min-width: 0;
  font-size: var(--dcdr-fs-xs);
  font-weight: 500;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.task__pct {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.task__detail {
  margin: 3px 0 6px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.bar {
  height: 4px;
  border-radius: 999px;
  background: var(--dcdr-border);
  overflow: hidden;
}

.bar span {
  display: block;
  height: 100%;
  border-radius: inherit;
  background: var(--dcdr-accent);
}

.bar span.is-done {
  background: var(--dcdr-success);
}

.bar span.is-failed {
  background: var(--dcdr-danger);
  opacity: 0.7;
}

.side__note {
  margin-top: 4px;
  padding-top: 12px;
  border-top: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.7;
}

.side__note p + p {
  margin-top: 4px;
}

.toast {
  position: fixed;
  left: 50%;
  bottom: 24px;
  z-index: var(--dcdr-z-palette);
  transform: translateX(-50%);
  padding: 8px 14px;
  border: 1px solid var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-xs);
  box-shadow: var(--dcdr-shadow-pop);
  white-space: nowrap;
}

.toast-enter-active,
.toast-leave-active {
  transition: opacity var(--dcdr-dur) var(--dcdr-ease), transform var(--dcdr-dur) var(--dcdr-ease);
}

.toast-enter-from,
.toast-leave-to {
  opacity: 0;
  transform: translate(-50%, 6px);
}

@media (max-width: 1180px) {
  .body {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 860px) {
  .kscreen {
    padding: 18px 14px 24px;
  }

  .stats {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .head {
    flex-direction: column;
    gap: 12px;
  }

  .head__acts {
    margin-left: 0;
  }

  .toolbar {
    flex-wrap: wrap;
  }

  .toolbar__count {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stat:hover {
    transform: none;
  }
}
</style>
