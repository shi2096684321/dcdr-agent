<template>
  <div class="al-wrap">
    <div class="al-search">
      <input v-model="keyword" type="search" placeholder="搜索文件名或路径" />
      <button v-if="canBack" type="button" class="al-link" @click="$emit('back')">返回预览</button>
    </div>

    <div class="al-rows">
      <button
        v-for="a in filtered"
        :key="a.id"
        type="button"
        class="al-row"
        :class="{ on: a.id === activeId }"
        @click="$emit('select', a)"
      >
        <span class="al-name" :class="{ dead: a.changeType === 'deleted' }">{{ a.name }}</span>
        <span class="al-stat">{{ statText(a) }}</span>
        <span class="al-path">{{ a.path }}</span>
        <span v-if="reverted.includes(a.id)" class="al-tag">已撤销</span>
      </button>
      <p v-if="!filtered.length" class="al-empty">没有匹配的产物</p>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { fmtBytes } from '@/utils/format'

/**
 * 产物清单（抽屉里的「查看全部」）。
 * <p>单独拆出来是因为 ArtifactPanel 已经贴着 400 行的硬上限；这里只负责"列出来 + 搜"，
 * 选中后干什么交给上层。
 */
const props = defineProps({
  items: { type: Array, default: () => [] },
  activeId: { type: String, default: '' },
  /** 已撤销的 id，列表里要标出来 —— 撤销后直接消失会让人以为按钮没生效 */
  reverted: { type: Array, default: () => [] },
  canBack: { type: Boolean, default: false }
})

defineEmits(['select', 'back'])

const keyword = ref('')

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return props.items
  return props.items.filter(
    (a) => a.name.toLowerCase().includes(kw) || a.path.toLowerCase().includes(kw)
  )
})

function statText(a) {
  if (a.changeType === 'deleted') return `已删除 −${a.removed || 0}`
  if (a.changeType === 'modified') {
    return a.binary ? '内容被覆盖' : `+${a.added || 0} −${a.removed || 0}`
  }
  return fmtBytes(a.bytes) || '—'
}
</script>

<style scoped>
.al-wrap { display: flex; flex-direction: column; flex: 1; min-height: 0; }

.al-search {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--dcdr-border);
}

.al-search input {
  flex: 1;
  height: 30px;
  padding: 0 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: 8px;
  background: var(--dcdr-surface);
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-sm);
  font-family: inherit;
}

.al-search input:focus { outline: none; border-color: var(--dcdr-accent-line); }

.al-rows { flex: 1; overflow: auto; padding: 6px 8px 24px; }

.al-row {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 1px 10px;
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 9px;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.al-row:hover { background: var(--dcdr-hover); }
.al-row.on { background: var(--dcdr-accent-wash); }

.al-name {
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.al-name.dead { text-decoration: line-through; color: var(--dcdr-text-3); }

.al-stat { grid-row: 1; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); align-self: center; }

.al-path {
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.al-tag { grid-column: 2; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); text-align: right; }

.al-empty { padding: 24px; text-align: center; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); }

.al-link {
  border: 0;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
  padding: 2px 4px;
  border-radius: 6px;
}

.al-link:hover { background: var(--dcdr-accent-wash); }
</style>
