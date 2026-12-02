<template>
  <div class="ea-card">
    <div class="ea-head">
      <span class="ea-icon">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 4.2l7.4 13.2H4.6L12 4.2z" />
          <path d="M12 9.6v3.6M12 16h.01" />
        </svg>
      </span>
      <div class="ea-head-text">
        <b>需要你确认 {{ items.length > 1 ? `这 ${items.length} 条命令` : '这条命令' }}</b>
        <span>模型要在这个目录里执行命令。命令能写任意文件、访问网络，<b>造成的改动不可撤回</b>。</span>
      </div>
    </div>

    <div class="ea-list">
      <div v-for="(it, i) in items" :key="it.hash || i" class="ea-item">
        <div class="ea-cmd-row">
          <code class="ea-cmd">{{ it.command }}</code>
          <button class="ea-copy tap-44" type="button" title="复制命令" aria-label="复制命令" @click="copy(it.command)">复制</button>
        </div>
        <div class="ea-meta mono">
          <span class="ea-cwd" :title="it.cwd">{{ it.cwd }}</span>
          <span v-if="it.timeoutSeconds" class="ea-timeout">超时 {{ it.timeoutSeconds }}s</span>
        </div>
      </div>
    </div>

    <div class="ea-foot">
      <span class="ea-hint">批准只对这一条命令有效（命令改一个字符就要重新确认）</span>
      <span class="ea-spacer"></span>
      <button class="ea-deny tap-44" type="button" :disabled="busy" @click="deny">拒绝</button>
      <button class="ea-allow tap-44" type="button" :disabled="busy" @click="allow">
        {{ busy ? '提交中…' : '允许执行' }}
      </button>
    </div>
  </div>
</template>

<script setup>
import { ElMessage } from 'element-plus'

const props = defineProps({
  /** 待审批项：{command, hash, cwd, timeoutSeconds}，由 SSE 块或历史 toolInvocations 推导 */
  items: { type: Array, default: () => [] },
  busy: { type: Boolean, default: false }
})

const emit = defineEmits(['allow', 'deny'])

/**
 * 回传整个条目而不是只有哈希（V4.0 批 3）。
 * <p>两种审批形态需要的凭证不同：inline 用 hash（A 形态），resume 用后端行主键 id（B 形态）。
 * 只回传哈希的话，B 形态的恢复接口无从知道"恢复哪一条" —— 同一轮可能有重复命令。
 * 决定用哪一种由父组件按后端下发的 mode 判断，卡片本身不关心。
 */
function itemsOrEmpty() {
  const list = props.items.filter((it) => it && (it.hash || it.id))
  return list.length ? list : null
}

function allow() {
  const list = itemsOrEmpty()
  if (!list) return
  emit('allow', list)
}

function deny() {
  const list = itemsOrEmpty()
  if (!list) return
  emit('deny', list)
}

async function copy(text) {
  try {
    await navigator.clipboard.writeText(text || '')
    ElMessage.success('命令已复制')
  } catch {
    ElMessage.warning('复制失败，请手动选中命令')
  }
}
</script>

<style scoped>
/* 配色一律走设计令牌: 审批卡片出现在消息流里, 与正文同一套明暗主题 */
.ea-card {
  max-width: 720px; margin: 10px 0; padding: 12px 14px;
  border: 1px solid var(--dcdr-border); border-left: 2px solid var(--dcdr-warning);
  border-radius: var(--dcdr-radius-card); background: var(--dcdr-surface-faint);
}
.ea-head { display: flex; gap: 10px; align-items: flex-start; }
.ea-icon { flex: none; color: var(--dcdr-warning); padding-top: 1px; }
.ea-icon svg { width: 16px; height: 16px; }
.ea-head-text { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.ea-head-text b { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.ea-head-text span { font-size: var(--dcdr-fs-2xs); line-height: 1.6; color: var(--dcdr-text-2); }
.ea-head-text span b { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-warning); font-weight: 600; }

.ea-list { margin: 10px 0 8px; display: flex; flex-direction: column; gap: 8px; }
.ea-item {
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); padding: 8px 10px;
}
.ea-cmd-row { display: flex; align-items: flex-start; gap: 8px; }
.ea-cmd {
  flex: 1; min-width: 0; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-1); white-space: pre-wrap; word-break: break-all;
}
.ea-copy {
  flex: none; padding: 1px 7px; border-radius: 4px; cursor: pointer;
  border: 1px solid var(--dcdr-border); background: transparent;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
}
.ea-copy:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); }
.ea-meta { margin-top: 5px; display: flex; gap: 10px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.ea-cwd { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 460px; }
.ea-timeout { flex: none; }

.ea-foot { display: flex; align-items: center; gap: 8px; }
.ea-hint { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.ea-spacer { flex: 1; }
.ea-deny, .ea-allow {
  height: 26px; padding: 0 12px; border-radius: 6px; font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.ea-deny {
  border: 1px solid var(--dcdr-border); background: transparent; color: var(--dcdr-text-2);
}
.ea-deny:hover:not(:disabled) { color: var(--dcdr-danger); border-color: var(--dcdr-danger); }
.ea-allow {
  border: none; background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse); font-weight: 600;
}
.ea-deny:disabled, .ea-allow:disabled { opacity: .55; cursor: default; }
</style>
