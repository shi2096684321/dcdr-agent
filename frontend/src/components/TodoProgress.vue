<template>
  <div class="td-card" :class="{ done: allDone }">
    <button class="td-head" type="button" @click="open = !open" :title="open ? '收起清单' : '展开清单'">
      <span class="td-label">任务</span>
      <span class="td-count mono">{{ done }}/{{ total }}</span>
      <span class="td-bar"><i :style="{ width: percent + '%' }"></i></span>
      <span class="td-current">{{ currentText }}</span>
      <svg class="td-chev" :class="{ flipped: open }" viewBox="0 0 24 24" fill="none"
           stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
        <path d="M8 10l4 4 4-4" />
      </svg>
    </button>

    <div v-if="open" class="td-list">
      <div v-for="(it, i) in items" :key="i" class="td-item" :class="it.status">
        <span class="td-mark">{{ mark(it.status) }}</span>
        <span class="td-text">{{ it.text }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  /** [{text, status}]，status = pending / in_progress / done */
  items: { type: Array, default: () => [] },
  done: { type: Number, default: 0 },
  total: { type: Number, default: 0 }
})

const open = ref(false)

const percent = computed(() => (props.total ? Math.round((props.done / props.total) * 100) : 0))
const allDone = computed(() => props.total > 0 && props.done >= props.total)
const currentText = computed(() => {
  if (allDone.value) return '全部完成'
  const doing = props.items.find((it) => it.status === 'in_progress')
  return doing ? doing.text : '待开始'
})

const mark = (status) => (status === 'done' ? '✓' : status === 'in_progress' ? '▸' : '○')
</script>

<style scoped>
/* 进度条常驻输入区上方: 它回答的是"还剩几步", 属于"这轮要花多久"的信息, 不是消息内容 */
.td-card {
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint); overflow: hidden;
}
.td-card.done { border-color: var(--dcdr-border); opacity: .85; }
.td-head {
  width: 100%; display: flex; align-items: center; gap: 8px;
  padding: 6px 10px; border: none; background: transparent; cursor: pointer;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); text-align: left;
}
.td-head:hover { background: var(--dcdr-hover); }
.td-label { flex: none; color: var(--dcdr-text-3); }
.td-count { flex: none; color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs); }
.td-bar { flex: none; width: 76px; height: 4px; border-radius: 2px; background: var(--dcdr-hover); overflow: hidden; }
.td-bar i { display: block; height: 100%; background-image: var(--dcdr-accent-grad); transition: width .25s ease; }
.td-current {
  flex: 1; min-width: 0; color: var(--dcdr-text-1);
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.td-chev { width: 12px; height: 12px; flex: none; color: var(--dcdr-text-3); transition: transform .15s ease; }
.td-chev.flipped { transform: rotate(180deg); }

.td-list { border-top: 1px solid var(--dcdr-border); padding: 4px 10px 7px; max-height: 168px; overflow: auto; }
.td-item { display: flex; gap: 7px; padding: 2px 0; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); line-height: 1.6; }
.td-item.done .td-text { color: var(--dcdr-text-3); text-decoration: line-through; }
.td-item.in_progress .td-text { color: var(--dcdr-text-1); }
.td-mark { flex: none; width: 10px; color: var(--dcdr-text-3); }
.td-item.done .td-mark { color: var(--dcdr-success); }
.td-item.in_progress .td-mark { color: var(--dcdr-accent); }
.td-text { min-width: 0; word-break: break-word; }
</style>
