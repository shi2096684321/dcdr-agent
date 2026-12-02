<template>
  <nav class="rail" :class="{ 'is-expanded': expanded }" aria-label="主导航">
    <button
      class="rail-toggle"
      type="button"
      :aria-expanded="expanded"
      aria-controls="app-rail"
      :title="expanded ? '收起侧栏' : '展开侧栏'"
      @click="toggleExpanded"
    >
      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <rect x="3.6" y="4.4" width="16.8" height="15.2" rx="2.4" stroke="currentColor" stroke-width="1.7" />
        <path d="M9.6 4.6v14.8" stroke="currentColor" stroke-width="1.7" />
        <path d="M5.6 8.4h1.6M5.6 12h1.6M5.6 15.6h1.6" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
      </svg>
      <span v-if="expanded" class="rail-toggle-label">收起侧栏</span>
    </button>

    <div id="app-rail" class="rail-scroll">
      <div v-for="(group, index) in groups" :key="group.label" class="rail-group">
        <p v-if="expanded" class="rail-group-label">{{ group.label }}</p>
        <span v-else-if="index > 0" class="rail-group-sep" aria-hidden="true" />
        <button
          v-for="item in group.items"
          :key="item.value"
          type="button"
          class="rail-item"
          :class="{ 'is-active': modelValue === item.value }"
          :title="expanded ? undefined : item.hint"
          :aria-label="item.label"
          :aria-current="modelValue === item.value ? 'page' : undefined"
          @click="emit('update:modelValue', item.value)"
        >
          <span class="rail-icon" v-html="item.icon" />
          <template v-if="expanded">
            <span class="rail-label">{{ item.label }}</span>
            <span class="rail-shortcut">{{ shortcutOf(item.value) }}</span>
          </template>
        </button>
      </div>
    </div>
  </nav>
</template>

<script setup>
import { computed, ref } from 'vue'
import { NAV_GROUPS, NAV_ITEMS } from '@/constants/nav'
import { modHint } from '@/utils/platform'

const props = defineProps({
  /** 当前一级入口（与 App.vue 的 mode 同值） */
  modelValue: { type: String, default: 'chat' },
  /** [{ value, label, hint, icon }]，默认取 nav.js 里的全套 */
  items: { type: Array, required: true }
})

const emit = defineEmits(['update:modelValue'])

/**
 * 展开 / 收起：默认展开显示文字，收起后回到 64px 图标轨。
 * 选择写 localStorage，刷新后保持；解析失败按展开处理。
 */
function readExpandedPref() {
  try {
    const saved = localStorage.getItem('dcdr-rail-expanded')
    if (saved !== null) return saved !== '0'
  } catch {
    /* 隐私模式下按默认值走 */
  }
  // 首次访问：桌面宽度下默认展开显示文字（UI Demo 的口径），窄屏保持图标轨
  return window.innerWidth >= 1000
}

const expanded = ref(readExpandedPref())

function toggleExpanded() {
  expanded.value = !expanded.value
  try {
    localStorage.setItem('dcdr-rail-expanded', expanded.value ? '1' : '0')
  } catch {
    /* 隐私模式下忽略 */
  }
}

/** 按 NAV_GROUPS 分组；未列出的入口落到「其他」，以后新增页面不会被隐藏 */
const groups = computed(() => {
  const known = new Set(NAV_GROUPS.flatMap((group) => group.values))
  const list = NAV_GROUPS.map((group) => ({
    label: group.label,
    items: group.values
      .map((value) => props.items.find((item) => item.value === value))
      .filter(Boolean)
  })).filter((group) => group.items.length)

  const rest = props.items.filter((item) => !known.has(item.value))
  if (rest.length) list.push({ label: '其他', items: rest })
  return list
})

/** 快捷键只在展开态显示，避免收起后还有一块看不见的文本占位 */
function shortcutOf(value) {
  const index = NAV_ITEMS.findIndex((item) => item.value === value)
  return index >= 0 ? modHint(index + 1) : ''
}
</script>

<style scoped>
.rail {
  flex: none;
  width: var(--dcdr-rail-w);
  display: flex;
  flex-direction: column;
  padding: 10px 0 12px;
  background: var(--dcdr-rail-bg);
  border-right: 1px solid var(--dcdr-border);
  z-index: 3;
}

.rail.is-expanded {
  width: 232px;
}

/* ---------- 展开 / 收起 ---------- */
.rail-toggle {
  flex: none;
  width: 40px;
  height: 36px;
  margin: 0 auto 8px;
  display: grid;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 10px;
  color: var(--dcdr-text-3);
  transition:
    background var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.rail-toggle:hover {
  background: var(--dcdr-hover);
  color: var(--dcdr-text-1);
}

.rail-toggle svg {
  width: 18px;
  height: 18px;
}

.rail.is-expanded .rail-toggle {
  width: auto;
  margin: 0 8px 10px;
  padding: 0 10px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.rail-toggle-label {
  font-size: var(--dcdr-fs-xs);
}

/* ---------- 分组 ---------- */
.rail-scroll {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 0 8px;
  overflow-y: auto;
  scrollbar-width: none;
}

.rail-scroll::-webkit-scrollbar {
  width: 0;
}

.rail-group {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rail-group + .rail-group {
  margin-top: 10px;
}

.rail-group-label {
  padding: 6px 8px 2px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  font-weight: 400;
  letter-spacing: 0.02em;
}

.rail-group-sep {
  display: block;
  width: 24px;
  height: 1px;
  margin: 9px auto;
  background: var(--dcdr-border);
}

/* ---------- 菜单项 ---------- */
.rail-item {
  position: relative;
  width: 40px;
  height: 40px;
  margin-inline: auto;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  border: 1px solid transparent;
  border-radius: 12px;
  color: var(--dcdr-text-2);
  background: transparent;
  transition:
    background var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.rail.is-expanded .rail-item {
  width: 100%;
  height: 38px;
  margin-inline: 0;
  padding: 0 10px;
  justify-content: flex-start;
  border-radius: 10px;
}

.rail-item:hover {
  background: var(--dcdr-hover);
  color: var(--dcdr-text-1);
}

.rail-item.is-active {
  background: var(--dcdr-accent-wash);
  border-color: var(--dcdr-accent-line);
  color: var(--dcdr-accent-soft);
  box-shadow: var(--dcdr-glow-accent);
}

.rail.is-expanded .rail-item.is-active {
  box-shadow: none;
}

.rail.is-expanded .rail-item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 9px;
  bottom: 9px;
  width: 2px;
  border-radius: 2px;
  background: var(--dcdr-accent);
}

.rail-icon {
  display: flex;
  width: 19px;
  height: 19px;
  flex: none;
}

.rail-label {
  min-width: 0;
  font-size: var(--dcdr-fs-sm);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.rail.is-expanded .rail-item.is-active .rail-label {
  color: var(--dcdr-text-1);
  font-weight: 500;
}

.rail-shortcut {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  opacity: 0;
  transition: opacity var(--dcdr-dur) var(--dcdr-ease);
}

.rail-item:hover .rail-shortcut,
.rail-item:focus-visible .rail-shortcut {
  opacity: 1;
}

/* 窄屏强制图标轨，避免展开后把主内容挤没 */
@media (max-width: 900px) {
  .rail,
  .rail.is-expanded {
    width: var(--dcdr-rail-w);
  }

  .rail-toggle,
  .rail-group-label,
  .rail-label,
  .rail-shortcut {
    display: none;
  }

  .rail-item,
  .rail.is-expanded .rail-item {
    width: 40px;
    height: 40px;
    margin-inline: auto;
    padding: 0;
    justify-content: center;
  }

  .rail-group-sep {
    display: block;
  }
}
</style>
