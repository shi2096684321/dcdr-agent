<script setup>
import { computed, nextTick, ref, watch } from 'vue'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  commands: { type: Array, default: () => [] }
})

const emit = defineEmits(['update:modelValue', 'select'])

const query = ref('')
const active = ref(0)
const inputEl = ref(null)

const filtered = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) return props.commands
  return props.commands.filter((item) =>
    `${item.label} ${item.hint || ''} ${item.group}`.toLowerCase().includes(keyword)
  )
})

const groups = computed(() => {
  const map = new Map()
  filtered.value.forEach((item) => {
    if (!map.has(item.group)) map.set(item.group, [])
    map.get(item.group).push(item)
  })
  return [...map.entries()].map(([label, items]) => ({ label, items }))
})

function close() {
  emit('update:modelValue', false)
}

function choose(item) {
  emit('select', item.value)
  close()
}

function onKeydown(event) {
  if (event.key === 'Escape') {
    event.preventDefault()
    close()
    return
  }
  if (event.key === 'ArrowDown') {
    event.preventDefault()
    active.value = (active.value + 1) % Math.max(1, filtered.value.length)
    return
  }
  if (event.key === 'ArrowUp') {
    event.preventDefault()
    active.value = (active.value - 1 + filtered.value.length) % Math.max(1, filtered.value.length)
    return
  }
  if (event.key === 'Enter') {
    event.preventDefault()
    const item = filtered.value[active.value]
    if (item) choose(item)
  }
}

watch(
  () => props.modelValue,
  async (open) => {
    if (!open) return
    query.value = ''
    active.value = 0
    await nextTick()
    inputEl.value?.focus()
  }
)

watch(query, () => {
  active.value = 0
})
</script>

<template>
  <Teleport to="body">
    <Transition name="palette">
      <div v-if="modelValue" class="overlay" @mousedown.self="close">
        <div class="panel" role="dialog" aria-modal="true" aria-label="命令面板">
          <div class="panel__head">
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
              <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
            </svg>
            <input
              ref="inputEl"
              v-model="query"
              class="panel__input"
              type="text"
              placeholder="输入页面、动作或关键词"
              aria-label="搜索命令"
              @keydown="onKeydown"
            />
            <span class="u-kbd">Esc</span>
          </div>

          <div class="panel__body">
            <template v-for="group in groups" :key="group.label">
              <p class="panel__group u-label">{{ group.label }}</p>
              <button
                v-for="item in group.items"
                :key="item.id"
                type="button"
                class="row"
                :class="{ 'is-active': filtered[active]?.id === item.id }"
                @click="choose(item)"
                @mouseenter="active = filtered.indexOf(item)"
              >
                <span class="row__label">{{ item.label }}</span>
                <span class="row__hint">{{ item.hint }}</span>
              </button>
            </template>
            <p v-if="!filtered.length" class="panel__empty">没有匹配的命令</p>
          </div>

          <div class="panel__foot">
            <span><span class="u-kbd">↑</span><span class="u-kbd">↓</span> 选择</span>
            <span><span class="u-kbd">↵</span> 打开</span>
            <span><span class="u-kbd">Esc</span> 关闭</span>
          </div>
        </div>
      </div>
    </Transition>
  </Teleport>
</template>

<style scoped>
.overlay {
  position: fixed;
  inset: 0;
  z-index: var(--dcdr-z-palette);
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: 12vh 20px 20px;
  background: var(--dcdr-mask);
  backdrop-filter: blur(3px);
}

.panel {
  width: min(580px, 100%);
  overflow: hidden;
  border: 1px solid var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-2);
  box-shadow: var(--dcdr-shadow-pop);
}

.panel__head {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 16px;
  height: 54px;
  border-bottom: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-3);
}

.panel__head svg {
  width: 17px;
  height: 17px;
  flex: none;
}

.panel__input {
  flex: 1;
  min-width: 0;
  height: 100%;
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-md);
}

.panel__input::placeholder {
  color: var(--dcdr-text-3);
}

.panel__body {
  max-height: 46vh;
  overflow-y: auto;
  padding: 8px 8px 10px;
}

.panel__group {
  padding: 10px 10px 6px;
}

.row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 9px 10px;
  border-radius: 8px;
  text-align: left;
  color: var(--dcdr-text-1);
  transition: background-color var(--dcdr-dur) var(--dcdr-ease);
}

.row.is-active {
  background: var(--dcdr-accent-wash);
}

.row__label {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
  flex: none;
}

.row__hint {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.panel__empty {
  padding: 28px 10px;
  text-align: center;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
}

.panel__foot {
  display: flex;
  gap: 16px;
  padding: 10px 16px;
  border-top: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.panel__foot span {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.palette-enter-active,
.palette-leave-active {
  transition: opacity var(--dcdr-dur) var(--dcdr-ease);
}

.palette-enter-active .panel,
.palette-leave-active .panel {
  transition: transform var(--dcdr-dur) var(--dcdr-ease);
}

.palette-enter-from,
.palette-leave-to {
  opacity: 0;
}

.palette-enter-from .panel,
.palette-leave-to .panel {
  transform: translateY(-8px) scale(0.99);
}

@media (max-width: 600px) {
  .overlay {
    padding-top: 8vh;
  }

  .row__hint {
    display: none;
  }
}
</style>
