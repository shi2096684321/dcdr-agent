<script setup>
import { computed, nextTick, onDeactivated, onUnmounted, reactive, ref } from 'vue'
import { artifactHistory, contextItems, contextUsage, sessions } from '../data.js'
import MessageTurn from './MessageTurn.vue'

const emit = defineEmits(['open-palette'])

const rooms = reactive(sessions.map((room) => ({ ...room, messages: [...room.messages] })))
const activeId = ref('kb')
const query = ref('')
const draft = ref('')
const streaming = ref(false)
const contextOpen = ref(true)
const contextDrawer = ref(false)
const sessionsOpen = ref(false)
const messagesEl = ref(null)
const toast = ref('')
let timer = null
let toastTimer = null

const active = computed(() => rooms.find((room) => room.id === activeId.value) || rooms[0])
const filtered = computed(() => {
  const keyword = query.value.trim().toLowerCase()
  if (!keyword) return rooms
  return rooms.filter((room) => `${room.title} ${room.snippet}`.toLowerCase().includes(keyword))
})
const groups = computed(() => {
  const order = ['置顶', '今天', '更早']
  return order
    .map((label) => ({ label, items: filtered.value.filter((room) => room.group === label) }))
    .filter((group) => group.items.length)
})
const usage = computed(() => contextUsage)

function notify(text) {
  toast.value = text
  clearTimeout(toastTimer)
  toastTimer = setTimeout(() => { toast.value = '' }, 2200)
}

function scrollToBottom() {
  nextTick(() => {
    if (messagesEl.value) messagesEl.value.scrollTop = messagesEl.value.scrollHeight
  })
}

function stopStream() {
  if (timer) clearInterval(timer)
  timer = null
  streaming.value = false
}

function selectRoom(id) {
  stopStream()
  activeId.value = id
  sessionsOpen.value = false
  scrollToBottom()
}

function newRoom() {
  const index = rooms.filter((room) => room.id.startsWith('new-')).length + 1
  rooms.unshift({
    id: `new-${index}`,
    title: `新对话 ${rooms.length + 1}`,
    snippet: '等待第一个问题',
    time: '刚刚',
    group: '今天',
    messages: []
  })
  selectRoom(`new-${index}`)
}

function sendMessage() {
  const text = draft.value.trim()
  if (!text || streaming.value) return

  const now = new Date()
  const stamp = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}`
  active.value.messages.push({ id: `u-${Date.now()}`, role: 'user', time: stamp, text })
  if (active.value.snippet === '等待第一个问题') active.value.snippet = text.slice(0, 24)
  draft.value = ''

  const reply = {
    id: `a-${Date.now()}`,
    role: 'assistant',
    time: stamp,
    streaming: true,
    text: '',
    sources: []
  }
  active.value.messages.push(reply)
  // push 进去的是原始对象，后续必须经由响应式数组的代理改写，流式文本才会重新渲染。
  const live = active.value.messages[active.value.messages.length - 1]
  streaming.value = true
  scrollToBottom()

  const full = '这是一个纯前端 UI Demo：消息、工具轨迹与审批结果都在本地模拟，不会请求后端。正式页面的流式输出、工具步骤和审批交互与这里一致，业务逻辑没有改动。'
  let cursor = 0
  timer = setInterval(() => {
    cursor = Math.min(cursor + 2, full.length)
    live.text = full.slice(0, cursor)
    if (cursor >= full.length) {
      live.streaming = false
      live.meta = '0.8s · 模拟输出'
      stopStream()
    }
  }, 26)
}

function decide(message, approved) {
  message.approval.state = approved ? 'approved' : 'rejected'
  notify(approved ? '已批准（demo，未写入工作区）' : '已拒绝（demo）')
}

onDeactivated(stopStream)
onUnmounted(() => {
  stopStream()
  clearTimeout(toastTimer)
})
</script>

<template>
  <section class="chat-screen" :class="{ 'no-ctx': !contextOpen }">
    <aside class="sside" :class="{ 'is-open': sessionsOpen }" aria-label="会话列表">
      <div class="sside__head">
        <h2>会话</h2>
        <button class="u-btn u-btn--sm u-btn--primary" type="button" @click="newRoom">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path d="M12 5v14M5 12h14" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" />
          </svg>
          新建
        </button>
      </div>

      <label class="search">
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <circle cx="11" cy="11" r="6.4" stroke="currentColor" stroke-width="1.7" />
          <path d="M19.6 19.6l-3.8-3.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
        </svg>
        <input v-model="query" class="search__input" type="search" placeholder="搜索会话" aria-label="搜索会话" />
      </label>

      <div class="sside__list">
        <template v-for="group in groups" :key="group.label">
          <p class="sside__group u-label">{{ group.label }}</p>
          <button
            v-for="room in group.items"
            :key="room.id"
            class="sitem"
            :class="{ 'is-active': room.id === activeId }"
            type="button"
            :aria-current="room.id === activeId ? 'true' : undefined"
            @click="selectRoom(room.id)"
          >
            <span class="sitem__title">{{ room.title }}</span>
            <span class="sitem__time">{{ room.time }}</span>
            <span class="sitem__snippet">{{ room.snippet }}</span>
          </button>
        </template>
        <p v-if="!filtered.length" class="sside__empty">没有匹配的会话</p>
      </div>

      <div class="sside__foot">
        <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="emit('open-palette')">
          <span class="u-kbd">Ctrl</span><span class="u-kbd">K</span> 命令面板
        </button>
        <span class="u-hint">{{ rooms.length }} 个会话 · 本地</span>
      </div>
    </aside>
    <div v-if="sessionsOpen" class="scrim" @click="sessionsOpen = false" />

    <div class="cwrap">
      <header class="chead">
        <button class="u-icon-btn chead__menu" type="button" aria-label="打开会话列表" @click="sessionsOpen = true">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
            <path d="M4 7h16M4 12h16M4 17h16" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" />
          </svg>
        </button>
        <div class="chead__main">
          <h2 class="chead__title">{{ active.title }}</h2>
          <span class="u-tag u-tag--accent">知识库问答</span>
          <span v-if="streaming" class="chead__live"><span class="dcdr-dot" />生成中</span>
        </div>
        <div class="chead__acts">
          <span class="model mono">qwen-max</span>
          <button class="u-icon-btn chead__ctx" type="button" :aria-label="contextOpen ? '收起上下文' : '展开上下文'" @click="contextOpen ? (contextOpen = false) : (contextDrawer = true)">
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <rect x="4" y="4.4" width="16" height="15.2" rx="2.4" stroke="currentColor" stroke-width="1.7" />
              <path d="M15 4.6v14.8" stroke="currentColor" stroke-width="1.7" />
            </svg>
          </button>
          <button class="u-icon-btn" type="button" aria-label="更多操作" @click="notify('更多操作（demo）')">
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <circle cx="6" cy="12" r="1.4" fill="currentColor" />
              <circle cx="12" cy="12" r="1.4" fill="currentColor" />
              <circle cx="18" cy="12" r="1.4" fill="currentColor" />
            </svg>
          </button>
        </div>
      </header>

      <div ref="messagesEl" class="stream" aria-live="polite">
        <div class="stream__inner">
          <template v-if="active.messages.length">
            <MessageTurn
              v-for="message in active.messages"
              :key="message.id"
              :message="message"
              @decide="decide(message, $event)"
              @notify="notify"
            />
          </template>
          <div v-else class="welcome">
            <span class="welcome__mark" aria-hidden="true">D</span>
            <h3>{{ active.title }}</h3>
            <p>会话已就绪，先问一句试试。这个页面里的输入、流式输出与审批都在本地模拟。</p>
            <div class="welcome__chips">
              <button
                v-for="chip in ['总结 V4.0 发布状态', '这份设计系统怎么用', '排查一个 DAG 节点']"
                :key="chip"
                class="chip"
                type="button"
                @click="draft = chip; sendMessage()"
              >
                {{ chip }}
              </button>
            </div>
          </div>
        </div>
      </div>

      <form class="composer" @submit.prevent="sendMessage">
        <div class="composer__box">
          <label class="sr-only" for="demo-input">输入消息</label>
          <textarea
            id="demo-input"
            v-model="draft"
            class="composer__input"
            rows="2"
            placeholder="输入问题，或按 / 选择专家与工具"
            @keydown.enter.exact.prevent="sendMessage"
          />
          <div class="composer__bar">
            <div class="chips">
              <button class="chip chip--model" type="button" @click="notify('模型选择器（demo）')">
                qwen-max
                <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M7 10l5 5 5-5" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" /></svg>
              </button>
              <button class="chip" type="button" @click="notify('联网搜索（demo）')">
                <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><circle cx="12" cy="12" r="8" stroke="currentColor" stroke-width="1.6" /><path d="M4 12h16M12 4c2.2 2.2 3.2 5 3.2 8s-1 5.8-3.2 8c-2.2-2.2-3.2-5-3.2-8s1-5.8 3.2-8z" stroke="currentColor" stroke-width="1.6" /></svg>
                联网
              </button>
              <button class="chip is-on" type="button" @click="notify('深度思考已开启（demo）')">
                <span class="dcdr-dot" />深度思考
              </button>
              <button class="chip" type="button" aria-label="添加附件" @click="notify('添加附件（demo）')">
                <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M8 12.6l6.2-6.2a3 3 0 014.2 4.2l-7.4 7.4a4.6 4.6 0 01-6.5-6.5l7-7" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" /></svg>
              </button>
            </div>
            <div class="composer__send">
              <span class="composer__hint">Enter 发送 · Shift+Enter 换行</span>
              <button class="send" type="submit" :disabled="!draft.trim()" aria-label="发送消息">
                <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
                  <path d="M4.6 11.4l14.8-6.8-3.2 14.8-3.4-5.4-8.2-2.6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
                </svg>
              </button>
            </div>
          </div>
        </div>
      </form>
    </div>

    <aside class="ctx" :class="{ 'is-open': contextDrawer }" aria-label="上下文与产物">
      <div class="ctx__head">
        <h3>上下文</h3>
        <button class="u-icon-btn" type="button" aria-label="关闭上下文" @click="contextDrawer = false; contextOpen = false">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M6 6l12 12M18 6L6 18" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" /></svg>
        </button>
      </div>

      <div class="usage">
        <span class="usage__ring" :style="{ '--pct': `${usage}%` }" aria-hidden="true" />
        <span class="usage__text">
          <strong class="mono">{{ usage }}%</strong>
          <small>上下文已使用 · 12.6k / 30k</small>
        </span>
      </div>

      <p class="ctx__label u-label">已加载</p>
      <div class="ctx__list">
        <div v-for="item in contextItems" :key="item.id" class="ctx__item">
          <span class="ctx__icon" :class="`is-${item.tone}`" aria-hidden="true">
            <svg v-if="item.tone === 'code'" viewBox="0 0 24 24" fill="none">
              <path d="M9 8l-4 4 4 4M15 8l4 4-4 4" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
            <svg v-else-if="item.tone === 'session'" viewBox="0 0 24 24" fill="none">
              <path d="M4.6 7.8C4.6 6.6 5.6 5.6 6.8 5.6h10.4c1.2 0 2.2 1 2.2 2.2v6c0 1.2-1 2.2-2.2 2.2h-6l-3.4 2.8V16h-1c-1.2 0-2.2-1-2.2-2.2v-6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none">
              <path d="M6 3.6h7.4L18 8.2v12.2H6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
              <path d="M13 3.8V8.6h4.6" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
            </svg>
          </span>
          <span class="ctx__body">
            <strong>{{ item.label }}</strong>
            <small>{{ item.kind }}</small>
          </span>
        </div>
      </div>

      <p class="ctx__label u-label">本会话产物</p>
      <div class="ctx__list">
        <button
          v-for="item in artifactHistory"
          :key="item.id"
          class="ctx__item ctx__item--btn"
          type="button"
          @click="notify(`预览产物：${item.name}（demo）`)"
        >
          <span class="ctx__icon" :class="`is-${item.tone}`" aria-hidden="true">
            <svg v-if="item.tone === 'image'" viewBox="0 0 24 24" fill="none">
              <rect x="4" y="5.4" width="16" height="13.2" rx="2.2" stroke="currentColor" stroke-width="1.7" />
              <path d="M5 16.2l4.4-4.6 3 3 2.2-2.2 4.6 4.2" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none">
              <path d="M6 3.6h7.4L18 8.2v12.2H6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
              <path d="M13 3.8V8.6h4.6" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
            </svg>
          </span>
          <span class="ctx__body">
            <strong>{{ item.name }}</strong>
            <small>{{ item.meta }}</small>
          </span>
        </button>
      </div>

      <button class="u-btn u-btn--sm u-btn--ghost ctx__clear" type="button" @click="notify('已清空上下文（demo）')">清理上下文</button>
    </aside>
    <div v-if="contextDrawer" class="scrim scrim--right" @click="contextDrawer = false" />

    <Transition name="toast">
      <p v-if="toast" class="toast" role="status">{{ toast }}</p>
    </Transition>
  </section>
</template>

<style scoped>
.chat-screen {
  position: relative;
  flex: 1;
  min-width: 0;
  display: grid;
  grid-template-columns: 272px minmax(0, 1fr) 292px;
  overflow: hidden;
}

.chat-screen.no-ctx {
  grid-template-columns: 272px minmax(0, 1fr);
}

/* ---------- 会话侧栏 ---------- */
.sside {
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-right: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
}

.sside__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16px 14px 10px;
}

.sside__head h2 {
  font-size: var(--dcdr-fs-md);
  font-weight: 600;
}

.search {
  position: relative;
  display: flex;
  align-items: center;
  margin: 0 12px 8px;
}

.search svg {
  position: absolute;
  left: 10px;
  width: 14px;
  height: 14px;
  color: var(--dcdr-text-3);
  pointer-events: none;
}

.search__input {
  width: 100%;
  height: 30px;
  padding: 0 10px 0 30px;
  border: 1px solid var(--dcdr-border);
  border-radius: 9px;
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

.sside__list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 2px 8px 12px;
}

.sside__group {
  padding: 12px 8px 6px;
}

.sitem {
  position: relative;
  width: 100%;
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  gap: 2px 8px;
  padding: 9px 10px;
  border: 1px solid transparent;
  border-radius: 10px;
  text-align: left;
  transition:
    background-color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease);
}

.sitem:hover {
  background: var(--dcdr-hover);
}

.sitem.is-active {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.sitem__title {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
  color: var(--dcdr-text-1);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.sitem.is-active .sitem__title {
  color: var(--dcdr-accent-soft);
}

.sitem__time {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
}

.sitem__snippet {
  grid-column: 1 / -1;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.sside__empty {
  padding: 24px 8px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  text-align: center;
}

.sside__foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  border-top: 1px solid var(--dcdr-border);
}

.sside__foot .u-btn {
  padding: 0 6px;
}

/* ---------- 对话主列 ---------- */
.cwrap {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
}

.chead {
  flex: none;
  height: 56px;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 0 18px;
  border-bottom: 1px solid var(--dcdr-border);
}

.chead__menu {
  display: none;
}

.chead__main {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.chead__title {
  font-size: var(--dcdr-fs-lg);
  /* 中文行高不能贴 1.25：overflow: hidden 的省略号容器会把上下笔画裁掉 */
  line-height: 1.5;
  padding-block: 2px;
  font-weight: 600;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.chead__live {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.chead__acts {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  flex: none;
}

.model {
  height: 24px;
  display: inline-flex;
  align-items: center;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
}

/* ---------- 消息流 ---------- */
.stream {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  scroll-behavior: smooth;
}

.stream__inner {
  width: min(100%, 860px);
  margin: 0 auto;
  padding: 22px 28px 8px;
  display: flex;
  flex-direction: column;
  gap: 22px;
}

.welcome {
  margin: 6vh auto 0;
  max-width: 460px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.welcome__mark {
  width: 48px;
  height: 48px;
  display: grid;
  place-items: center;
  border-radius: 14px;
  background: var(--dcdr-accent-grad);
  color: #fff;
  font-size: var(--dcdr-fs-2xl);
  font-weight: 600;
  box-shadow: var(--dcdr-glow-accent);
}

.welcome h3 {
  font-size: var(--dcdr-fs-xl);
  font-weight: 600;
}

.welcome p {
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
  line-height: 1.7;
}

.welcome__chips {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 8px;
}

/* ---------- 输入区 ---------- */
.composer {
  flex: none;
  padding: 8px 20px 16px;
}

.composer__box {
  border: 1px solid var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  box-shadow: var(--dcdr-shadow-xs);
  transition:
    border-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease);
}

.composer__box:focus-within {
  border-color: var(--dcdr-accent-line);
  box-shadow: 0 0 0 3px var(--dcdr-accent-wash);
}

.composer__input {
  display: block;
  width: 100%;
  min-height: 58px;
  max-height: 160px;
  padding: 12px 14px 4px;
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-md);
  line-height: 1.6;
  resize: none;
}

.composer__input::placeholder {
  color: var(--dcdr-text-3);
}

.composer__bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 6px 10px 10px;
}

.chips {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
  min-width: 0;
}

.chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 25px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  transition:
    background-color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.chip:hover {
  border-color: var(--dcdr-border-strong);
  background: var(--dcdr-hover);
  color: var(--dcdr-text-1);
}

.chip.is-on {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
}

.chip svg {
  width: 12px;
  height: 12px;
}

.chip--model {
  color: var(--dcdr-text-1);
  font-family: var(--dcdr-font-mono);
}

.composer__send {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10px;
  flex: none;
}

.composer__hint {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.send {
  width: 32px;
  height: 32px;
  display: grid;
  place-items: center;
  border-radius: 10px;
  background: var(--dcdr-accent);
  color: #fff;
  box-shadow: var(--dcdr-glow-accent);
  transition:
    transform var(--dcdr-dur) var(--dcdr-ease),
    filter var(--dcdr-dur) var(--dcdr-ease),
    opacity var(--dcdr-dur) var(--dcdr-ease);
}

.send:hover:not(:disabled) {
  transform: translateY(-1px);
  filter: brightness(1.08);
}

.send:active:not(:disabled) {
  transform: translateY(0) scale(0.97);
}

.send:disabled {
  opacity: 0.4;
  box-shadow: none;
  cursor: not-allowed;
}

.send svg {
  width: 16px;
  height: 16px;
}

/* ---------- 上下文面板 ---------- */
.ctx {
  display: flex;
  flex-direction: column;
  min-height: 0;
  padding: 16px 14px;
  border-left: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
  overflow-y: auto;
}

.chat-screen.no-ctx .ctx {
  display: none;
}

.ctx__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ctx__head h3 {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
}

.ctx__head .u-icon-btn {
  display: none;
}

.usage {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 0 14px;
  border-bottom: 1px solid var(--dcdr-border);
  margin-bottom: 12px;
}

.usage__ring {
  width: 42px;
  height: 42px;
  flex: none;
  border-radius: 50%;
  background:
    radial-gradient(closest-side, var(--dcdr-bg) 74%, transparent 75% 100%),
    conic-gradient(var(--dcdr-accent) var(--pct), var(--dcdr-border) 0);
}

.usage__text {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.usage__text strong {
  font-size: var(--dcdr-fs-xl);
  font-weight: 600;
}

.usage__text small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.ctx__label {
  margin: 10px 0 8px;
}

.ctx__list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ctx__item {
  display: flex;
  align-items: center;
  gap: 9px;
  width: 100%;
  padding: 7px 8px;
  border-radius: 8px;
  text-align: left;
  color: var(--dcdr-text-1);
}

.ctx__item--btn {
  transition: background-color var(--dcdr-dur) var(--dcdr-ease);
}

.ctx__item--btn:hover {
  background: var(--dcdr-hover);
}

.ctx__icon {
  width: 24px;
  height: 24px;
  flex: none;
  display: grid;
  place-items: center;
  border-radius: 6px;
  border: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-2);
}

.ctx__icon svg {
  width: 13px;
  height: 13px;
  color: var(--dcdr-text-2);
}

.ctx__icon.is-doc {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.ctx__icon.is-code {
  border-color: rgba(19, 221, 196, 0.32);
  background: rgba(19, 221, 196, 0.1);
}

.ctx__icon.is-session {
  border-color: rgba(251, 191, 36, 0.3);
  background: rgba(251, 191, 36, 0.1);
}

.ctx__icon.is-image {
  background: var(--dcdr-accent-grad);
  border-color: transparent;
}

.ctx__body {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}

.ctx__body strong {
  font-size: var(--dcdr-fs-xs);
  font-weight: 500;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.ctx__body small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.ctx__clear {
  margin-top: auto;
  align-self: flex-start;
}

/* ---------- 浮层 ---------- */
.scrim {
  position: absolute;
  inset: 0;
  z-index: var(--dcdr-z-modal);
  background: var(--dcdr-mask);
}

.scrim--right {
  z-index: calc(var(--dcdr-z-modal) - 1);
}

.toast {
  position: absolute;
  left: 50%;
  bottom: 22px;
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

/* ---------- 响应式 ---------- */
@media (max-width: 1180px) {
  .chat-screen,
  .chat-screen.no-ctx {
    grid-template-columns: 252px minmax(0, 1fr);
  }

  .ctx {
    display: none;
  }

  .ctx.is-open {
    display: flex;
    position: absolute;
    top: 0;
    right: 0;
    bottom: 0;
    z-index: var(--dcdr-z-modal);
    width: 300px;
    background: var(--dcdr-surface);
    box-shadow: var(--dcdr-shadow-pop);
  }

  .ctx__head .u-icon-btn {
    display: inline-flex;
  }
}

@media (max-width: 960px) {
  .chat-screen,
  .chat-screen.no-ctx {
    grid-template-columns: minmax(0, 1fr);
  }

  .sside {
    display: none;
  }

  .sside.is-open {
    display: flex;
    position: absolute;
    top: 0;
    left: 0;
    bottom: 0;
    z-index: var(--dcdr-z-modal);
    width: 280px;
    background: var(--dcdr-surface);
    box-shadow: var(--dcdr-shadow-pop);
  }

  .chead__menu {
    display: inline-flex;
  }
}

@media (max-width: 700px) {
  .stream__inner {
    padding: 18px 16px 6px;
  }

  .composer {
    padding: 6px 12px 12px;
  }

  .composer__hint {
    display: none;
  }

  .chead {
    padding: 0 12px;
  }

  .chead__title {
    max-width: 30vw;
  }

  .model {
    display: none;
  }
}

@media (prefers-reduced-motion: reduce) {
  .stream {
    scroll-behavior: auto;
  }

  .toast-enter-active,
  .toast-leave-active {
    transition: none;
  }
}
</style>
