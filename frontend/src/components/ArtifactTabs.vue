<template>
  <div v-if="ids.length" class="at-bar">
    <div
      v-for="id in ids"
      :key="id"
      class="at-tab"
      :class="{ on: id === activeId }"
      role="button"
      tabindex="0"
      @click="$emit('select', id)"
      @keydown.enter.self="$emit('select', id)"
    >
      <span class="at-name">{{ nameOf(id) }}</span>
      <button class="at-x" type="button" aria-label="关闭标签" @click.stop="$emit('close', id)">×</button>
    </div>
    <button class="at-close-all" type="button" @click="$emit('close-all')">全部关闭</button>
  </div>
</template>

<script setup>
/**
 * 产物面板的标签条。
 * <p>单独拆出来是因为 ArtifactPanel 已经贴着 components ≤ 400 行的硬上限，
 * 而 tab 条是里面最独立的一块（只管"列出来 + 选中 + 关掉"）。
 */
const props = defineProps({
  /** 当前会话可见的 tab id 列表 */
  ids: { type: Array, default: () => [] },
  activeId: { type: String, default: '' },
  /** 当前会话的产物清单，用来把 id 还原成文件名 */
  items: { type: Array, default: () => [] }
})

defineEmits(['select', 'close', 'close-all'])

function nameOf(id) {
  const hit = props.items.find((a) => a.id === id)
  return hit ? hit.name : (id.split('::').pop() || id)
}
</script>

<style scoped>
.at-bar {
  flex: 0 0 auto;
  display: flex;
  align-items: stretch;
  height: 38px;
  border-bottom: 1px solid var(--dcdr-border);
  overflow-x: auto;
  scrollbar-width: none;
}

.at-bar::-webkit-scrollbar { display: none; }

.at-tab {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 8px 0 12px;
  max-width: 200px;
  border-right: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  cursor: pointer;
  white-space: nowrap;
  position: relative;
}

.at-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.at-tab.on { background: var(--dcdr-bg-subtle); color: var(--dcdr-text-1); }
.at-tab.on::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  background: var(--dcdr-accent);
}

.at-name { overflow: hidden; text-overflow: ellipsis; max-width: 140px; }

.at-x {
  width: 17px;
  height: 17px;
  flex: 0 0 17px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--dcdr-text-3);
  cursor: pointer;
  line-height: 1;
}

.at-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.at-close-all {
  margin-left: auto;
  align-self: center;
  padding: 2px 10px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
}

.at-close-all:hover { background: var(--dcdr-accent-wash); }
</style>
