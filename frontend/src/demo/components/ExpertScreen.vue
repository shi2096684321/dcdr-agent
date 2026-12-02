<script setup>
import { computed, ref } from 'vue'
import { agents } from '../data.js'

const tab = ref('agents')
const keyword = ref('')
const toast = ref('')
let toastTimer = null

const tabs = [
  { value: 'agents', label: '专家' },
  { value: 'skills', label: '技能' },
  { value: 'market', label: '市场' }
]

const skills = ref([
  { id: 's1', name: 'coding-manual', desc: '动手前先讲思路、选型顺序与影响面评估', enabled: true, calls: '1,204' },
  { id: 's2', name: 'aireview', desc: '按团队评审口径输出分级问题清单', enabled: true, calls: '986' },
  { id: 's3', name: 'release-notes', desc: '按统一格式生成发布说明', enabled: false, calls: '318' },
  { id: 's4', name: 'java-agent-navigator', desc: '先读代码地图定位类与调用链', enabled: true, calls: '2,410' }
])

const market = [
  { id: 'm1', name: '代码评审官', desc: '逐文件检查改动，输出阻塞项与建议项，附最小改法。', installs: '4.2k', tag: '工程' },
  { id: 'm2', name: '发布助手', desc: '汇总本次改动、生成发布说明并归档到 docs/。', installs: '1.8k', tag: '发布' },
  { id: 'm3', name: '数据整理员', desc: '把表格与接口返回整理成结构化 JSON，字段缺失时先追问。', installs: '2.6k', tag: '数据' }
]

const filteredAgents = computed(() => {
  const word = keyword.value.trim().toLowerCase()
  if (!word) return agents
  return agents.filter((agent) => `${agent.name} ${agent.desc} ${agent.tags.join(' ')}`.toLowerCase().includes(word))
})

function notify(text) {
  toast.value = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = '' }, 2000)
}

function toggleSkill(skill) {
  skill.enabled = !skill.enabled
  notify(`${skill.name} 已${skill.enabled ? '启用' : '停用'}（demo）`)
}
</script>

<template>
  <section class="escreen">
    <header class="head">
      <div class="head__text">
        <h2>专家</h2>
        <p>专家、技能与市场共用一套入口；每个专家有自己的提示词、工具与版本。</p>
      </div>
      <div class="head__acts">
        <button class="u-btn" type="button" @click="notify('导入专家配置（demo）')">导入配置</button>
        <button class="u-btn u-btn--primary" type="button" @click="notify('新建专家（demo）')">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path d="M12 5v14M5 12h14" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" />
          </svg>
          新建专家
        </button>
      </div>
    </header>

    <div class="tabsbar">
      <div class="seg" role="tablist" aria-label="专家相关页面">
        <button
          v-for="item in tabs"
          :key="item.value"
          class="seg__item"
          :class="{ 'is-active': tab === item.value }"
          type="button"
          role="tab"
          :aria-selected="tab === item.value"
          @click="tab = item.value"
        >
          {{ item.label }}
        </button>
      </div>
      <label v-if="tab === 'agents'" class="search">
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
          <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
        <input v-model="keyword" class="search__input" type="search" placeholder="搜索专家、能力或标签" aria-label="搜索专家" />
      </label>
    </div>

    <div v-if="tab === 'agents'" class="grid">
      <article v-for="agent in filteredAgents" :key="agent.id" class="acard">
        <div class="acard__top">
          <span class="acard__avatar" :class="`tone-${agent.tone}`" aria-hidden="true">{{ agent.initial }}</span>
          <span class="u-tag">{{ agent.version }}</span>
        </div>
        <h3>{{ agent.name }}</h3>
        <p class="acard__desc">{{ agent.desc }}</p>
        <div class="acard__tags">
          <span v-for="tag in agent.tags" :key="tag" class="u-tag u-tag--accent">{{ tag }}</span>
        </div>
        <footer class="acard__foot">
          <span class="acard__meta mono">{{ agent.model }}</span>
          <span class="acard__calls">{{ agent.calls }} 次调用</span>
          <button class="u-btn u-btn--sm" type="button" @click="notify(`打开专家：${agent.name}（demo）`)">去对话</button>
        </footer>
      </article>

      <button class="acard acard--new" type="button" @click="notify('新建专家（demo）')">
        <span class="acard__plus" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none"><path d="M12 5v14M5 12h14" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" /></svg>
        </span>
        <strong>新建专家</strong>
        <small>选择提示词、工具与默认模型</small>
      </button>
    </div>

    <div v-else-if="tab === 'skills'" class="list">
      <div v-for="skill in skills" :key="skill.id" class="srow">
        <span class="srow__icon" aria-hidden="true">
          <svg viewBox="0 0 24 24" fill="none">
            <path d="M4.6 7.4L12 3.6l7.4 3.8L12 11.2 4.6 7.4z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
            <path d="M4.6 12L12 15.8l7.4-3.8M4.6 16.4L12 20.2l7.4-3.8" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
          </svg>
        </span>
        <div class="srow__body">
          <strong class="mono">{{ skill.name }}</strong>
          <small>{{ skill.desc }}</small>
        </div>
        <span class="srow__calls">{{ skill.calls }} 次</span>
        <button
          class="switch"
          :class="{ 'is-on': skill.enabled }"
          type="button"
          role="switch"
          :aria-checked="skill.enabled"
          :aria-label="`${skill.enabled ? '停用' : '启用'} ${skill.name}`"
          @click="toggleSkill(skill)"
        >
          <span />
        </button>
      </div>
    </div>

    <div v-else class="grid grid--market">
      <article v-for="item in market" :key="item.id" class="acard mcard">
        <div class="mcard__head">
          <span class="u-tag u-tag--accent">{{ item.tag }}</span>
          <span class="acard__calls">{{ item.installs }} 次安装</span>
        </div>
        <h3>{{ item.name }}</h3>
        <p class="acard__desc">{{ item.desc }}</p>
        <footer class="acard__foot">
          <span class="acard__meta">团队共享模板</span>
          <button class="u-btn u-btn--sm u-btn--primary" type="button" @click="notify(`安装 ${item.name}（demo）`)">安装</button>
        </footer>
      </article>
    </div>

    <Transition name="toast">
      <p v-if="toast" class="toast" role="status">{{ toast }}</p>
    </Transition>
  </section>
</template>

<style scoped>
.escreen {
  position: relative;
  flex: 1;
  min-width: 0;
  overflow-y: auto;
  padding: 22px 24px 28px;
}

.head {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 16px;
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
  max-width: 60ch;
}

.head__acts {
  margin-left: auto;
  display: flex;
  gap: 8px;
  flex: none;
}

/* ---------- 标签条 ---------- */
.tabsbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 14px;
}

.seg {
  display: inline-flex;
  gap: 2px;
  padding: 3px;
  border: 1px solid var(--dcdr-border);
  border-radius: 10px;
  background: var(--dcdr-surface-faint);
}

.seg__item {
  height: 26px;
  padding: 0 14px;
  border-radius: 7px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  transition:
    background-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.seg__item:hover {
  color: var(--dcdr-text-1);
}

.seg__item.is-active {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
  font-weight: 500;
}

.search {
  position: relative;
  display: flex;
  align-items: center;
  width: min(320px, 42vw);
  margin-left: auto;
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
}

.search__input::placeholder {
  color: var(--dcdr-text-3);
}

.search__input:focus {
  border-color: var(--dcdr-accent-line);
  box-shadow: 0 0 0 3px var(--dcdr-accent-wash);
}

/* ---------- 卡片 ---------- */
.grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.acard {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  text-align: left;
  transition:
    transform var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.acard:hover {
  transform: translateY(-2px);
  border-color: var(--dcdr-border-strong);
  box-shadow: var(--dcdr-shadow-sm);
}

.acard__top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
}

.acard__avatar {
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border-radius: 11px;
  color: #fff;
  font-size: var(--dcdr-fs-md);
  font-weight: 600;
  background: var(--dcdr-accent);
}

.tone-mint {
  background: linear-gradient(135deg, #13ddc4, #0e9d94);
}

.tone-violet {
  background: linear-gradient(135deg, #9381ff, #5b45cf);
}

.tone-amber {
  background: linear-gradient(135deg, #fbbf24, #d97706);
}

.tone-blue {
  background: linear-gradient(135deg, #2ea7ff, #0864bd);
}

.acard h3 {
  font-size: var(--dcdr-fs-md);
  font-weight: 600;
}

.acard__desc {
  flex: 1;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.7;
}

.acard__tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.acard__foot {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px solid var(--dcdr-border);
}

.acard__meta {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.acard__calls {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.acard--new {
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: 196px;
  border-style: dashed;
  background: transparent;
  color: var(--dcdr-text-3);
}

.acard--new:hover {
  color: var(--dcdr-accent-soft);
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.acard--new strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
  color: var(--dcdr-text-1);
}

.acard--new small {
  font-size: var(--dcdr-fs-2xs);
}

.acard__plus {
  width: 34px;
  height: 34px;
  display: grid;
  place-items: center;
  border-radius: 50%;
  border: 1px solid var(--dcdr-border-strong);
  margin-bottom: 4px;
}

.acard__plus svg {
  width: 17px;
  height: 17px;
}

/* ---------- 技能列表 ---------- */
.list {
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  overflow: hidden;
}

.srow {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 12px 14px;
  transition: background-color var(--dcdr-dur) var(--dcdr-ease);
}

.srow + .srow {
  border-top: 1px solid var(--dcdr-border);
}

.srow:hover {
  background: var(--dcdr-hover);
}

.srow__icon {
  flex: none;
  width: 30px;
  height: 30px;
  display: grid;
  place-items: center;
  border-radius: 8px;
  border: 1px solid var(--dcdr-border);
  color: var(--dcdr-accent-soft);
  background: var(--dcdr-surface-2);
}

.srow__icon svg {
  width: 17px;
  height: 17px;
}

.srow__body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.srow__body strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
}

.srow__body small,
.srow__calls {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.srow__calls {
  flex: none;
}

.switch {
  width: 34px;
  height: 20px;
  padding: 2px;
  border-radius: 999px;
  border: 1px solid var(--dcdr-border-strong);
  background: var(--dcdr-surface-2);
  transition: background-color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease);
}

.switch span {
  display: block;
  width: 14px;
  height: 14px;
  border-radius: 50%;
  background: var(--dcdr-text-3);
  transition: transform var(--dcdr-dur) var(--dcdr-ease), background-color var(--dcdr-dur) var(--dcdr-ease);
}

.switch.is-on {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.switch.is-on span {
  transform: translateX(14px);
  background: var(--dcdr-accent);
}

/* ---------- 市场 ---------- */
.mcard__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.mcard .acard__calls {
  margin-left: 0;
}

.mcard .acard__foot .acard__meta {
  flex: 1;
}

.grid--market {
  grid-template-columns: repeat(3, minmax(0, 1fr));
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
  .grid,
  .grid--market {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 860px) {
  .escreen {
    padding: 18px 14px 24px;
  }

  .head {
    flex-direction: column;
    gap: 12px;
  }

  .head__acts {
    margin-left: 0;
  }

  .tabsbar {
    flex-wrap: wrap;
  }

  .search {
    width: 100%;
    margin-left: 0;
  }

  .grid,
  .grid--market {
    grid-template-columns: minmax(0, 1fr);
  }

  .srow__calls {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .acard:hover {
    transform: none;
  }
}
</style>
