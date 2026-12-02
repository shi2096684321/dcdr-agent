<template>
  <div v-if="sessionId" class="eo-bar">
    <button class="eo-btn" :class="{ active: open }" :title="'本会话执行过的命令（可查完整输出）'" @click="toggle">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <rect x="3.2" y="4.6" width="17.6" height="14.8" rx="2.4" />
        <path d="M7 9.6L9.6 11.8L7 14" />
        <path d="M11.6 14H16" />
      </svg>
      <span>命令</span>
      <span v-if="count" class="eo-count">{{ count }}</span>
    </button>

    <div v-if="open" class="eo-mask" @click.self="close">
      <aside class="eo-panel">
        <header class="eo-head">
          <div class="eo-head-text">
            <h3>本会话的命令</h3>
            <p class="eo-sub">{{ loading ? '读取中…' : total ? `共 ${total} 条 · 点一条看完整输出` : '还没有执行过命令' }}</p>
          </div>
          <button class="eo-close" title="关闭" @click="close" aria-label="关闭">×</button>
        </header>

        <div class="eo-actions">
          <label class="eo-search">
            <input v-model="q" type="text" placeholder="搜命令或输出内容" @keyup.enter="load" @keydown.esc="clearQuery" />
            <button v-if="q" type="button" class="eo-clear" @click="clearQuery">×</button>
          </label>
          <button class="eo-ghost" :disabled="loading" @click="load">搜索</button>
        </div>

        <!-- 详情：返回列表，不动关闭按钮 -->
        <div v-if="detail" class="eo-detail">
          <button class="eo-back" @click="detail = null">← 返回列表</button>
          <div class="eo-detail-cmd mono">{{ detail.summary.command }}</div>
          <div class="eo-detail-meta mono">
            <span :class="exitClass(detail.summary.exitCode, detail.summary.timedOut)">{{ exitText(detail.summary) }}</span>
            <span>{{ detail.summary.durationMs }} ms</span>
            <span>{{ fmtDateTime(detail.summary.createdAt) }}</span>
          </div>
          <p v-if="detail.truncated" class="eo-trunc">输出过长，已按头 20% + 尾 80% 截断</p>
          <pre class="eo-pre">{{ detail.outputText || '(无输出)' }}</pre>
        </div>

        <div v-else class="eo-list">
          <button v-for="it in items" :key="it.id" class="eo-item" @click="openDetail(it)">
            <div class="eo-item-top">
              <span class="eo-exit mono" :class="exitClass(it.exitCode, it.timedOut)">{{ exitText(it) }}</span>
              <span class="eo-cmd mono" :title="it.command">{{ it.command }}</span>
              <span class="eo-time mono">{{ fmtDateTime(it.createdAt) }}</span>
            </div>
            <div v-if="it.preview" class="eo-preview mono">{{ it.preview }}</div>
          </button>
          <div v-if="!loading && !items.length" class="eo-empty">
            {{ q ? `没有匹配「${q}」的命令` : '让模型跑一条命令，这里会留下可回查的输出' }}
          </div>
        </div>

        <footer class="eo-foot">
          这里存的是给用户查的完整输出（比模型看到的长）；默认保留 30 天，由后台清理任务删除。
        </footer>
      </aside>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getExecOutputs, getExecOutput } from '@/api/workspaces'
import { fmtDateTime } from '@/utils/format'

const props = defineProps({
  sessionId: { type: String, default: '' }
})

const open = ref(false)
const loading = ref(false)
const items = ref([])
const total = ref(0)
const q = ref('')
const detail = ref(null)

/** 按钮上的数字：只表示"有多少条可查"，不是待办 */
const count = computed(() => total.value)


const exitText = (it) => (it.timedOut ? '超时' : `exit ${it.exitCode}`)
const exitClass = (code, timedOut) => (timedOut || code !== 0 ? 'bad' : 'ok')

async function load() {
  if (!props.sessionId) {
    items.value = []
    total.value = 0
    return
  }
  loading.value = true
  try {
    const list = await getExecOutputs(props.sessionId, q.value.trim() || undefined)
    items.value = Array.isArray(list) ? list : []
    total.value = items.value.length
  } catch (e) {
    // 打开时给提示（用户正等着看），收起时静默：辅助信息不该打断对话
    if (open.value) ElMessage.error(e?.message || '读取命令输出失败')
    items.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function toggle() {
  open.value = !open.value
  if (open.value) {
    detail.value = null
    load()
  }
}

function close() {
  open.value = false
  detail.value = null
}

function clearQuery() {
  q.value = ''
  load()
}

async function openDetail(it) {
  try {
    detail.value = await getExecOutput(props.sessionId, it.id)
  } catch (e) {
    ElMessage.error(e?.message || '读取输出详情失败')
  }
}

// 切会话时重置：上一个会话的命令不该留在面板里
watch(() => props.sessionId, () => {
  detail.value = null
  q.value = ''
  total.value = 0
  items.value = []
  if (open.value) load()
})

onMounted(load)

// 供父组件在流式结束后刷新（模型刚跑过命令时，计数要跟着变）
defineExpose({ refresh: load })
</script>

<style scoped>
/* 配色走设计令牌, 与「改动」面板同一套语言 */
.eo-bar { display: inline-flex; align-items: center; }
.eo-btn {
  display: inline-flex; align-items: center; gap: 5px; height: 28px; padding: 0 10px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint); color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.eo-btn:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); background: var(--dcdr-hover); }
.eo-btn.active { color: var(--dcdr-text-1); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.eo-btn svg { width: 14px; height: 14px; }
.eo-count {
  min-width: 16px; padding: 0 4px; border-radius: 8px; text-align: center;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-1); background: var(--dcdr-hover);
}

.eo-mask { position: fixed; inset: 0; background: var(--dcdr-mask-strong); display: flex; justify-content: flex-end; z-index: var(--dcdr-z-modal); }
.eo-panel {
  width: 560px; max-width: 92vw; height: 100%; display: flex; flex-direction: column;
  background: var(--dcdr-surface); border-left: 1px solid var(--dcdr-border);
  box-shadow: var(--dcdr-shadow-pop);
}
.eo-head { display: flex; align-items: flex-start; justify-content: space-between; padding: 16px 18px 10px; }
.eo-head-text h3 { margin: 0 0 4px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.eo-sub { margin: 0; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.eo-close { border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer; color: var(--dcdr-text-3); line-height: 1; }
.eo-close:hover { color: var(--dcdr-text-1); }

.eo-actions { display: flex; gap: 8px; padding: 0 18px 10px; }
.eo-search {
  flex: 1; display: flex; align-items: center; gap: 6px; height: 28px; padding: 0 8px;
  border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface-2);
}
.eo-search input { flex: 1; min-width: 0; border: none; background: transparent; outline: none; color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); }
.eo-clear { border: none; background: transparent; cursor: pointer; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); }
.eo-ghost { height: 28px; padding: 0 12px; border-radius: 6px; font-size: var(--dcdr-fs-xs); cursor: pointer; border: 1px solid var(--dcdr-border); background: transparent; color: var(--dcdr-text-2); }
.eo-ghost:hover:not(:disabled) { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); }

.eo-list { flex: 1; overflow: auto; padding: 0 12px 12px; }
.eo-item {
  display: block; width: 100%; text-align: left; padding: 8px 10px; margin-bottom: 6px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); cursor: pointer;
}
.eo-item:hover { border-color: var(--dcdr-border-strong); background: var(--dcdr-hover); }
.eo-item-top { display: flex; align-items: center; gap: 8px; }
.eo-exit { flex: none; font-size: var(--dcdr-fs-2xs); padding: 0 5px; border-radius: 4px; background: var(--dcdr-bg-subtle); }
.eo-exit.ok { color: var(--dcdr-success); }
.eo-exit.bad { color: var(--dcdr-danger); }
.eo-cmd { flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.eo-time { flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.eo-preview {
  margin-top: 5px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); line-height: 1.5;
  max-height: 32px; overflow: hidden; white-space: pre-wrap; word-break: break-all;
}
.eo-empty { padding: 28px 10px; text-align: center; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }

.eo-detail { flex: 1; overflow: auto; padding: 0 18px 12px; }
.eo-back { border: none; background: transparent; color: var(--dcdr-accent); font-size: var(--dcdr-fs-xs); cursor: pointer; padding: 0 0 8px; }
.eo-detail-cmd { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); word-break: break-all; }
.eo-detail-meta { display: flex; gap: 10px; margin: 6px 0 8px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.eo-detail-meta .bad { color: var(--dcdr-danger); }
.eo-detail-meta .ok { color: var(--dcdr-success); }
.eo-trunc { margin: 0 0 8px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-warning); }
.eo-pre {
  margin: 0; padding: 10px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); line-height: 1.6;
  color: var(--dcdr-text-2); white-space: pre-wrap; word-break: break-all;
}
.eo-foot { padding: 10px 18px 14px; border-top: 1px solid var(--dcdr-border); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); line-height: 1.6; }
</style>
