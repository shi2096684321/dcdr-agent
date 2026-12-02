<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { NAV_ITEMS } from '@/constants/nav'
import logoUrl from '@/assets/dcdr-logo.png'
import ChatScreen from './components/ChatScreen.vue'
import KnowledgeScreen from './components/KnowledgeScreen.vue'
import ExpertScreen from './components/ExpertScreen.vue'
import DesignSystemScreen from './components/DesignSystemScreen.vue'
import EmptyScreen from './components/EmptyScreen.vue'
import CommandPalette from './components/CommandPalette.vue'

/**
 * UI Demo 外壳。
 * 只做三件事：一级入口切换、主题切换、命令面板。
 * 不引入路由、Pinia 或接口层 —— demo 与正式应用完全隔离。
 */

const DESIGN_ITEM = {
  value: 'design',
  label: '设计系统',
  hint: '令牌与组件样例',
  icon: `<svg viewBox="0 0 24 24" width="19" height="19" fill="none"><circle cx="12" cy="12" r="8.4" stroke="currentColor" stroke-width="1.7"/><path d="M12 3.8v16.4M3.8 12h16.4" stroke="currentColor" stroke-width="1.7"/><circle cx="12" cy="12" r="3" stroke="currentColor" stroke-width="1.7"/></svg>`
}

const SCREENS = {
  chat: { sub: '会话与工具过程', component: ChatScreen },
  knowledge: { sub: '文档与检索', component: KnowledgeScreen },
  expert: { sub: '专家 / 技能 / 市场', component: ExpertScreen },
  design: { sub: '颜色、字号与组件', component: DesignSystemScreen }
}

const navItems = [...NAV_ITEMS, DESIGN_ITEM]
// 支持 ?screen=knowledge&theme=light 直接落到某一页与主题，方便分享与截图；非法值回落默认。
const params = new URLSearchParams(window.location.search)
const screen = ref(SCREENS[params.get('screen')] ? params.get('screen') : 'chat')
const paletteOpen = ref(false)
const theme = ref('dark')

/* 左侧菜单：默认展开显示文字，收起后回到 64px 图标轨。
   分组只是视觉分段，不改变任何跳转逻辑。 */
const RAIL_GROUPS = [
  { label: '工作台', values: ['chat', 'space', 'creative'] },
  { label: '知识与专家', values: ['knowledge', 'expert', 'memory'] },
  { label: '自动化与运维', values: ['auto', 'ops'] },
  { label: '设计', values: ['design'] }
]

const railGroups = RAIL_GROUPS.map((group) => ({
  label: group.label,
  items: group.values.map((value) => {
    const item = navItems.find((entry) => entry.value === value)
    const index = NAV_ITEMS.findIndex((entry) => entry.value === value)
    return { ...item, shortcut: index >= 0 ? String(index + 1) : '' }
  })
}))

function readRailPref() {
  try {
    return localStorage.getItem('dcdr-demo-rail') !== 'collapsed'
  } catch {
    return true
  }
}

const railExpanded = ref(readRailPref())

function toggleRail() {
  railExpanded.value = !railExpanded.value
  try {
    localStorage.setItem('dcdr-demo-rail', railExpanded.value ? 'expanded' : 'collapsed')
  } catch {
    /* 隐私模式下忽略 */
  }
}

const currentNav = computed(() => navItems.find((item) => item.value === screen.value) || DESIGN_ITEM)
const currentScreen = computed(() => SCREENS[screen.value] || { sub: 'Demo 未包含此页', component: EmptyScreen })
const screenProps = computed(() => (SCREENS[screen.value] ? {} : { label: currentNav.value.label }))
const modKey = computed(() => (/mac|iphone|ipad/i.test(navigator.platform || navigator.userAgent) ? '⌘' : 'Ctrl'))

const commands = computed(() => [
  ...navItems.map((item) => ({
    id: `page-${item.value}`,
    group: '页面',
    label: item.label,
    hint: item.hint,
    value: { type: 'page', page: item.value }
  })),
  {
    id: 'action-theme',
    group: '动作',
    label: '切换深色 / 浅色主题',
    hint: theme.value === 'dark' ? '当前：深色' : '当前：浅色',
    value: { type: 'theme' }
  }
])

function applyTheme(next) {
  theme.value = next
  document.documentElement.dataset.theme = next
  document.documentElement.classList.add('theme-switching')
  window.setTimeout(() => document.documentElement.classList.remove('theme-switching'), 220)
  try {
    localStorage.setItem('dcdr-demo-theme', next)
  } catch {
    /* 隐私模式下忽略 */
  }
}

function toggleTheme() {
  applyTheme(theme.value === 'dark' ? 'light' : 'dark')
}

function runCommand(command) {
  paletteOpen.value = false
  if (command.type === 'page') {
    screen.value = command.page
    return
  }
  if (command.type === 'theme') toggleTheme()
}

function onKeydown(event) {
  if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    paletteOpen.value = !paletteOpen.value
  }
}

onMounted(() => {
  const saved = localStorage.getItem('dcdr-demo-theme')
  const forced = params.get('theme')
  applyTheme(forced === 'light' || forced === 'dark' ? forced : saved === 'light' ? 'light' : 'dark')
  window.addEventListener('keydown', onKeydown)
})

onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="demo-app">
    <div class="demo-bg" aria-hidden="true" />
    <a class="skip-link" href="#demo-main">跳到主内容</a>

    <header class="topbar">
      <div class="brand">
        <img class="brand__mark" :src="logoUrl" alt="" />
        <span class="brand__name">DCDR<span class="brand__thin"> Agent</span></span>
        <span class="u-tag brand__tag">UI Demo</span>
      </div>

      <div class="crumb">
        <span class="crumb__page">{{ currentNav.label }}</span>
        <span class="crumb__sep">/</span>
        <span class="crumb__sub">{{ currentScreen.sub }}</span>
      </div>

      <button class="cmd" type="button" :aria-label="`打开命令面板（${modKey}+K）`" @click="paletteOpen = true">
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
          <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
        <span class="cmd__text">搜索命令、页面与动作</span>
        <span class="cmd__keys"><span class="u-kbd">{{ modKey }}</span><span class="u-kbd">K</span></span>
      </button>

      <div class="topbar__right">
        <span class="mock"><span class="dcdr-dot" />本地 Mock</span>
        <button class="u-icon-btn" type="button" :aria-label="theme === 'dark' ? '切换到浅色主题' : '切换到深色主题'" @click="toggleTheme">
          <svg v-if="theme === 'dark'" viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <circle cx="12" cy="12" r="4.2" stroke="currentColor" stroke-width="1.7" />
            <path d="M12 2.6v2.2M12 19.2v2.2M2.6 12h2.2M19.2 12h2.2M5.4 5.4l1.6 1.6M17 17l1.6 1.6M18.6 5.4L17 7M7 17l-1.6 1.6" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path d="M20 14.4A8.4 8.4 0 019.6 4a8.4 8.4 0 1010.4 10.4z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
          </svg>
        </button>
        <button class="avatar" type="button" aria-label="账户菜单">石</button>
      </div>
    </header>

    <div class="body">
      <nav class="rail" :class="{ 'is-expanded': railExpanded }" aria-label="主导航">
        <button
          class="rail__toggle"
          type="button"
          :aria-expanded="railExpanded"
          aria-controls="demo-rail"
          :title="railExpanded ? '收起侧栏' : '展开侧栏'"
          @click="toggleRail"
        >
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <rect x="3.6" y="4.4" width="16.8" height="15.2" rx="2.4" stroke="currentColor" stroke-width="1.7" />
            <path d="M9.6 4.6v14.8" stroke="currentColor" stroke-width="1.7" />
            <path d="M5.6 8.4h1.6M5.6 12h1.6M5.6 15.6h1.6" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
          </svg>
          <span v-if="railExpanded" class="rail__toggle-label">收起侧栏</span>
        </button>

        <div id="demo-rail" class="rail__scroll">
          <div v-for="(group, groupIndex) in railGroups" :key="group.label" class="rail__group">
            <p v-if="railExpanded" class="rail__group-label">{{ group.label }}</p>
            <span v-else-if="groupIndex > 0" class="rail__group-sep" aria-hidden="true" />
            <button
              v-for="item in group.items"
              :key="item.value"
              class="rail__item"
              :class="{ 'is-active': screen === item.value }"
              type="button"
              :title="railExpanded ? undefined : item.label"
              :aria-label="item.label"
              :aria-current="screen === item.value ? 'page' : undefined"
              @click="screen = item.value"
            >
              <span class="rail__icon" v-html="item.icon" />
              <template v-if="railExpanded">
                <span class="rail__label">{{ item.label }}</span>
                <span v-if="item.shortcut" class="rail__shortcut">{{ modKey }} {{ item.shortcut }}</span>
              </template>
            </button>
          </div>
        </div>

        <button class="rail__item rail__item--cmd" type="button" aria-label="打开命令面板" @click="paletteOpen = true">
          <span class="rail__icon" aria-hidden="true">
            <svg viewBox="0 0 24 24" width="19" height="19" fill="none">
              <path d="M9 9h6v6H9z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
              <path d="M9 5.4A2.4 2.4 0 106.6 8H9V5.4zM15 5.4A2.4 2.4 0 1117.4 8H15V5.4zM9 18.6A2.4 2.4 0 116.6 16H9v2.6zM15 18.6a2.4 2.4 0 102.4-2.6H15v2.6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
            </svg>
          </span>
          <template v-if="railExpanded">
            <span class="rail__label">命令面板</span>
            <span class="rail__shortcut">{{ modKey }} K</span>
          </template>
        </button>
      </nav>

      <main id="demo-main" class="main">
        <KeepAlive>
          <component
            :is="currentScreen.component"
            :key="screen"
            v-bind="screenProps"
            @open-palette="paletteOpen = true"
            @navigate="screen = $event"
          />
        </KeepAlive>
      </main>
    </div>

    <CommandPalette v-model="paletteOpen" :commands="commands" @select="runCommand" />
  </div>
</template>

<style scoped>
.demo-app {
  position: relative;
  display: flex;
  flex-direction: column;
  height: 100vh;
  height: 100dvh;
  overflow: hidden;
  background: var(--dcdr-bg);
  color: var(--dcdr-text-1);
}

.demo-bg {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    radial-gradient(760px 340px at 82% -6%, rgba(46, 167, 255, 0.16), transparent 70%),
    radial-gradient(620px 320px at 4% 106%, rgba(19, 221, 196, 0.08), transparent 72%);
  opacity: var(--dcdr-glow-opacity);
}

.skip-link {
  position: absolute;
  top: -60px;
  left: 16px;
  z-index: var(--dcdr-z-palette);
  padding: 8px 14px;
  border-radius: 8px;
  background: var(--dcdr-accent);
  color: #fff;
  font-size: var(--dcdr-fs-sm);
}

.skip-link:focus {
  top: 12px;
}

/* ---------- 顶栏 ---------- */
.topbar {
  position: relative;
  z-index: 5;
  flex: none;
  height: var(--dcdr-header-h);
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 0 20px;
  border-bottom: 1px solid var(--dcdr-border);
  background: var(--dcdr-header-bg);
  backdrop-filter: blur(14px);
}

.brand {
  display: flex;
  align-items: center;
  gap: 9px;
  flex: none;
}

.brand__mark {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  object-fit: cover;
}

.brand__name {
  font-size: var(--dcdr-fs-lg);
  font-weight: 600;
  letter-spacing: 0.01em;
}

.brand__thin {
  color: var(--dcdr-text-2);
  font-weight: 500;
}

.brand__tag {
  height: 22px;
  padding: 0 8px;
  color: var(--dcdr-accent-soft);
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.crumb {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  padding-left: 18px;
  border-left: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-xs);
}

.crumb__page {
  color: var(--dcdr-text-1);
  font-weight: 500;
}

.crumb__sep,
.crumb__sub {
  color: var(--dcdr-text-3);
}

.crumb__sub {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.cmd {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 8px;
  width: min(330px, 28vw);
  height: 34px;
  padding: 0 8px 0 12px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  transition:
    border-color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.cmd:hover {
  border-color: var(--dcdr-border-strong);
  background: var(--dcdr-hover);
  color: var(--dcdr-text-2);
}

.cmd:focus-visible {
  border-color: var(--dcdr-accent-line);
  box-shadow: 0 0 0 3px var(--dcdr-accent-wash);
}

.cmd svg {
  width: 15px;
  height: 15px;
  flex: none;
}

.cmd__text {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.cmd__keys {
  margin-left: auto;
  display: flex;
  gap: 3px;
  flex: none;
}

.topbar__right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

.mock {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 24px;
  padding: 0 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.avatar {
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  border: 1px solid var(--dcdr-border-strong);
  background: var(--dcdr-accent-grad);
  color: #fff;
  font-size: var(--dcdr-fs-xs);
  font-weight: 600;
}

/* ---------- 主体 ---------- */
.body {
  position: relative;
  z-index: 1;
  flex: 1;
  display: flex;
  min-height: 0;
  overflow: hidden;
}

.rail {
  flex: none;
  width: var(--dcdr-rail-w);
  display: flex;
  flex-direction: column;
  padding: 10px 0 12px;
  border-right: 1px solid var(--dcdr-border);
  background: var(--dcdr-rail-bg);
}

.rail.is-expanded {
  width: 232px;
}

/* ---------- 展开 / 收起 ---------- */
.rail__toggle {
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
    background-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.rail__toggle:hover {
  background: var(--dcdr-hover);
  color: var(--dcdr-text-1);
}

.rail__toggle svg {
  width: 18px;
  height: 18px;
}

.rail.is-expanded .rail__toggle {
  width: auto;
  margin: 0 8px 10px;
  padding: 0 10px;
  display: flex;
  align-items: center;
  gap: 10px;
}

.rail__toggle-label {
  font-size: var(--dcdr-fs-xs);
}

/* ---------- 分组 ---------- */
.rail__scroll {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 0 8px;
  overflow-y: auto;
  scrollbar-width: none;
}

.rail__scroll::-webkit-scrollbar {
  width: 0;
}

.rail__group {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rail__group + .rail__group {
  margin-top: 10px;
}

.rail__group-label {
  padding: 6px 8px 2px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  letter-spacing: 0.02em;
}

.rail__group-sep {
  display: block;
  width: 24px;
  height: 1px;
  margin: 9px auto;
  background: var(--dcdr-border);
}

/* ---------- 菜单项 ---------- */
.rail__item {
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
    background-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.rail.is-expanded .rail__item {
  width: 100%;
  height: 38px;
  margin-inline: 0;
  padding: 0 10px;
  justify-content: flex-start;
  border-radius: 10px;
}

.rail__item:hover {
  background: var(--dcdr-hover);
  color: var(--dcdr-text-1);
}

.rail__item.is-active {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
  box-shadow: var(--dcdr-glow-accent);
}

.rail.is-expanded .rail__item.is-active {
  box-shadow: none;
}

.rail.is-expanded .rail__item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 9px;
  bottom: 9px;
  width: 2px;
  border-radius: 2px;
  background: var(--dcdr-accent);
}

.rail__icon {
  display: flex;
  width: 19px;
  height: 19px;
  flex: none;
}

.rail__label {
  min-width: 0;
  font-size: var(--dcdr-fs-sm);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.rail.is-expanded .rail__item.is-active .rail__label {
  color: var(--dcdr-text-1);
  font-weight: 500;
}

.rail__shortcut {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  opacity: 0;
  transition: opacity var(--dcdr-dur) var(--dcdr-ease);
}

.rail__item:hover .rail__shortcut,
.rail__item:focus-visible .rail__shortcut {
  opacity: 1;
}

.rail__item--cmd {
  color: var(--dcdr-text-3);
  margin-top: 8px;
}

.rail.is-expanded .rail__item--cmd {
  width: auto;
  margin: 8px 8px 0;
}

.main {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  overflow: hidden;
}

@media (max-width: 1100px) {
  .crumb {
    display: none;
  }
}

@media (max-width: 860px) {
  .topbar {
    gap: 10px;
    padding: 0 12px;
  }

  .brand__tag,
  .mock {
    display: none;
  }

  .cmd {
    width: auto;
    flex: 1;
    min-width: 0;
  }

  .cmd__keys,
  .cmd__text {
    display: none;
  }

  .body {
    flex-direction: column;
  }

  .rail,
  .rail.is-expanded {
    order: 2;
    width: 100%;
    height: 54px;
    flex-direction: row;
    align-items: center;
    gap: 6px;
    padding: 0 8px;
    border-top: 1px solid var(--dcdr-border);
    border-right: 0;
    overflow-x: auto;
  }

  .rail__toggle,
  .rail__group-label,
  .rail__group-sep,
  .rail__label,
  .rail__shortcut {
    display: none;
  }

  .rail__scroll {
    flex: none;
    flex-direction: row;
    align-items: center;
    gap: 4px;
    padding: 0;
    overflow: visible;
  }

  .rail__group {
    display: contents;
  }

  .rail__item,
  .rail.is-expanded .rail__item {
    width: 40px;
    height: 40px;
    margin: 0;
    padding: 0;
    justify-content: center;
    flex: none;
  }

  .rail__item--cmd,
  .rail.is-expanded .rail__item--cmd {
    width: 40px;
    margin: 0;
  }

  .main {
    order: 1;
  }
}

@media (max-width: 520px) {
  .brand__name {
    font-size: var(--dcdr-fs-md);
  }

  .avatar {
    display: none;
  }
}
</style>
