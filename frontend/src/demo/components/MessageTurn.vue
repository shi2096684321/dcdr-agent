<script setup>
import { computed, ref } from 'vue'

const props = defineProps({
  message: { type: Object, required: true }
})

defineEmits(['decide', 'notify'])

const open = ref(false)

const isUser = computed(() => props.message.role === 'user')
const paragraphs = computed(() => (props.message.text || '').split('\n').filter((line) => line.trim()))
const approvalState = computed(() => props.message.approval?.state || '')
const isRunning = computed(() => props.message.streaming)
</script>

<template>
  <article class="turn" :class="{ 'turn--user': isUser }">
    <span v-if="!isUser" class="turn__avatar" aria-hidden="true">D</span>

    <div class="turn__main">
      <header v-if="!isUser" class="turn__head">
        <span class="turn__name">DCDR</span>
        <span class="turn__time">{{ message.time }}</span>
        <span v-if="message.meta" class="turn__meta mono">{{ message.meta }}</span>
      </header>

      <p v-if="isUser" class="bubble">{{ message.text }}</p>

      <template v-else>
        <div v-if="message.reasoning" class="reason">
          <button class="reason__head" type="button" :aria-expanded="open" @click="open = !open">
            <svg class="reason__chev" :class="{ 'is-open': open }" viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <path d="M9 6l6 6-6 6" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" />
            </svg>
            <span>思考 {{ message.reasoning.duration }}</span>
            <span class="reason__count">{{ message.reasoning.steps.length }} 步</span>
          </button>
          <ol v-if="open" class="reason__list">
            <li v-for="(step, index) in message.reasoning.steps" :key="index">{{ step }}</li>
          </ol>
        </div>

        <ol v-if="message.tools?.length" class="tools">
          <li v-for="tool in message.tools" :key="tool.name" class="tools__row">
            <span class="tools__dot" :class="tool.state" aria-hidden="true" />
            <span class="tools__name">{{ tool.name }}</span>
            <span class="tools__detail">{{ tool.detail }}</span>
            <span class="tools__time">{{ tool.state === 'running' ? '运行中' : tool.duration }}</span>
          </li>
        </ol>

        <div class="text">
          <p v-for="(line, index) in paragraphs" :key="index">{{ line }}</p>
          <span v-if="isRunning" class="caret" aria-hidden="true" />
        </div>

        <div v-if="message.sources?.length" class="sources">
          <span class="sources__label">来源</span>
          <button
            v-for="source in message.sources"
            :key="source.label"
            class="source"
            type="button"
            @click="$emit('notify', `打开来源：${source.label}（demo）`)"
          >
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <path d="M5 5.6C5 4.5 5.9 3.6 7 3.6h10.4v14.6H7c-1.1 0-2 .9-2 2V5.6z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
              <path d="M17.4 14.4v3.8H7" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
            </svg>
            <span class="source__name">{{ source.label }}</span>
            <span class="source__kind">{{ source.kind }}</span>
          </button>
        </div>

        <div v-if="message.artifact" class="artifact" :class="`artifact--${message.artifact.tone}`">
          <span class="artifact__thumb" aria-hidden="true">
            <svg v-if="message.artifact.tone === 'doc'" viewBox="0 0 24 24" fill="none">
              <path d="M6 3.6h7.4L18 8.2v12.2H6z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
              <path d="M13 3.8V8.6h4.6M8.8 12.4h6.4M8.8 15.6h6.4" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
            </svg>
            <svg v-else viewBox="0 0 24 24" fill="none">
              <rect x="3.6" y="5" width="16.8" height="14" rx="2.4" stroke="currentColor" stroke-width="1.6" />
              <path d="M4.4 16.2l4.6-4.8 3.2 3.2 2.4-2.4 5 4.6" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" />
              <circle cx="9" cy="9.4" r="1.2" fill="currentColor" />
            </svg>
          </span>
          <span class="artifact__body">
            <strong>{{ message.artifact.name }}</strong>
            <small>{{ message.artifact.meta }}</small>
          </span>
          <button class="u-btn u-btn--sm" type="button" @click="$emit('notify', `预览产物：${message.artifact.name}（demo）`)">打开</button>
        </div>

        <div v-if="message.approval" class="approval" :class="`is-${approvalState}`">
          <span class="approval__mark" aria-hidden="true">
            <svg viewBox="0 0 24 24" fill="none">
              <path d="M12 3.8L20 18.2H4L12 3.8z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round" />
              <path d="M12 9.4v3.4M12 15.8h.01" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" />
            </svg>
          </span>
          <span class="approval__body">
            <strong>{{ message.approval.title }}</strong>
            <small>{{ message.approval.detail }}</small>
          </span>
          <span v-if="approvalState === 'pending'" class="approval__acts">
            <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="$emit('decide', false)">拒绝</button>
            <button class="u-btn u-btn--sm u-btn--primary" type="button" @click="$emit('decide', true)">批准</button>
          </span>
          <span v-else class="u-tag" :class="approvalState === 'approved' ? 'u-tag--accent' : 'u-tag--danger'">
            {{ approvalState === 'approved' ? '已批准' : '已拒绝' }}
          </span>
        </div>

        <footer class="acts">
          <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="$emit('notify', '已复制到剪贴板（demo）')">复制</button>
          <button class="u-btn u-btn--sm u-btn--ghost" type="button" @click="$emit('notify', '重新生成（demo）')">重新生成</button>
        </footer>
      </template>
    </div>
  </article>
</template>

<style scoped>
.turn {
  display: flex;
  gap: 12px;
  max-width: 760px;
  animation: turn-in 200ms var(--dcdr-ease) both;
}

@keyframes turn-in {
  from {
    opacity: 0;
    transform: translateY(4px);
  }
}

.turn--user {
  align-self: flex-end;
  justify-content: flex-end;
  max-width: 620px;
}

.turn__avatar {
  flex: none;
  width: 28px;
  height: 28px;
  margin-top: 2px;
  display: grid;
  place-items: center;
  border-radius: 9px;
  background: var(--dcdr-accent-grad);
  color: #fff;
  font-size: var(--dcdr-fs-xs);
  font-weight: 600;
  box-shadow: var(--dcdr-glow-accent);
}

.turn__main {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.turn__head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.turn__name {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
}

.turn__time,
.turn__meta {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.turn__meta {
  margin-left: auto;
}

.bubble {
  padding: 10px 14px;
  border: 1px solid var(--dcdr-accent-line);
  border-radius: 16px 16px 4px 16px;
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-md);
  line-height: 1.7;
  white-space: pre-wrap;
}

/* ---------- 思考 ---------- */
.reason {
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}

.reason__head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 11px;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  text-align: left;
}

.reason__head:hover {
  color: var(--dcdr-text-1);
}

.reason__chev {
  width: 13px;
  height: 13px;
  color: var(--dcdr-text-3);
  transition: transform var(--dcdr-dur) var(--dcdr-ease);
}

.reason__chev.is-open {
  transform: rotate(90deg);
}

.reason__count {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.reason__list {
  margin: 0;
  padding: 0 14px 10px 26px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.8;
}

.reason__list li::marker {
  color: var(--dcdr-accent);
}

/* ---------- 工具步骤 ---------- */
.tools {
  margin: 0;
  padding: 0;
  list-style: none;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
  overflow: hidden;
}

.tools__row {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 12px;
  font-size: var(--dcdr-fs-xs);
}

.tools__row + .tools__row {
  border-top: 1px solid var(--dcdr-border);
}

.tools__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  flex: none;
  background: var(--dcdr-success);
  box-shadow: 0 0 8px var(--dcdr-success);
}

.tools__dot.running {
  background: var(--dcdr-warning);
  box-shadow: 0 0 8px var(--dcdr-warning);
  animation: pulse 1.1s var(--dcdr-ease) infinite;
}

@keyframes pulse {
  50% {
    opacity: 0.35;
  }
}

.tools__name {
  color: var(--dcdr-text-1);
  font-weight: 500;
}

.tools__detail {
  color: var(--dcdr-text-3);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.tools__time {
  margin-left: auto;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  flex: none;
}

/* ---------- 正文 ---------- */
.text {
  color: var(--dcdr-text-1);
  font-size: var(--dcdr-fs-md);
  line-height: 1.75;
}

.text p + p {
  margin-top: 8px;
}

.caret {
  display: inline-block;
  width: 7px;
  height: 15px;
  margin-left: 3px;
  vertical-align: -2px;
  background: var(--dcdr-accent);
  animation: blink 1s steps(1) infinite;
}

@keyframes blink {
  50% {
    opacity: 0;
  }
}

/* ---------- 来源 ---------- */
.sources {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.sources__label {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  letter-spacing: 0.02em;
}

.source {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 26px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: 7px;
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  transition:
    border-color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.source:hover {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-text-1);
}

.source svg {
  width: 13px;
  height: 13px;
  flex: none;
  color: var(--dcdr-accent);
}

.source__kind {
  color: var(--dcdr-text-3);
}

/* ---------- 产物 ---------- */
.artifact {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-glass);
  transition:
    transform var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease);
}

.artifact:hover {
  transform: translateY(-1px);
  border-color: var(--dcdr-border-strong);
}

.artifact__thumb {
  flex: none;
  width: 38px;
  height: 38px;
  display: grid;
  place-items: center;
  border-radius: 9px;
  border: 1px solid var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
}

.artifact--image .artifact__thumb {
  border-color: rgba(19, 221, 196, 0.32);
  background: rgba(19, 221, 196, 0.1);
  color: var(--dcdr-success);
}

.artifact__thumb svg {
  width: 19px;
  height: 19px;
}

.artifact__body {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.artifact__body strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.artifact__body small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.artifact .u-btn {
  margin-left: auto;
  flex: none;
}

/* ---------- 审批 ---------- */
.approval {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 12px;
  border: 1px solid rgba(251, 191, 36, 0.3);
  border-radius: var(--dcdr-radius-inner);
  background: rgba(251, 191, 36, 0.07);
}

.approval.is-approved {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}

.approval.is-rejected {
  border-color: rgba(255, 143, 163, 0.3);
  background: rgba(255, 143, 163, 0.07);
}

.approval__mark {
  flex: none;
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border-radius: 8px;
  background: rgba(251, 191, 36, 0.14);
  color: var(--dcdr-warning);
}

.approval.is-approved .approval__mark {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent-soft);
}

.approval.is-rejected .approval__mark {
  background: rgba(255, 143, 163, 0.12);
  color: var(--dcdr-danger);
}

.approval__mark svg {
  width: 16px;
  height: 16px;
}

.approval__body {
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.approval__body strong {
  font-size: var(--dcdr-fs-sm);
  font-weight: 500;
}

.approval__body small {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.approval__acts {
  margin-left: auto;
  display: flex;
  gap: 6px;
  flex: none;
}

/* ---------- 操作 ---------- */
.acts {
  display: flex;
  gap: 4px;
  margin-left: -6px;
  opacity: 0.65;
  transition: opacity var(--dcdr-dur) var(--dcdr-ease);
}

.turn:hover .acts,
.turn:focus-within .acts {
  opacity: 1;
}

@media (max-width: 700px) {
  .turn,
  .turn--user {
    max-width: 100%;
  }

  .turn__meta {
    display: none;
  }

  .tools__detail {
    display: none;
  }

  .approval {
    flex-wrap: wrap;
  }

  .approval__acts {
    margin-left: 38px;
  }
}

@media (prefers-reduced-motion: reduce) {
  .turn,
  .tools__dot.running,
  .caret {
    animation: none;
  }
}
</style>
