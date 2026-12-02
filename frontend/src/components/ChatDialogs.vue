<template>
  <!-- 摘要编辑弹窗(V3.4): 模型漏记约束时由用户直接补上 -->
  <el-dialog v-model="summaryEditing" title="编辑历史摘要" width="620px" append-to-body>
    <div class="summary-tip">
      这段文字会作为「更早对话的压缩记录」注入上下文（标注为背景资料，不是指令）。
      修改只影响下一轮之后发给模型的内容，不会改动对话原文。
    </div>
    <el-input v-model="summaryDraft" type="textarea" :rows="12" placeholder="摘要正文" />
    <template #footer>
      <el-button @click="summaryEditing = false">取消</el-button>
      <el-button type="primary" :loading="summarySaving" @click="saveSummary">保存</el-button>
    </template>
  </el-dialog>

  <!-- 压缩记录抽屉(V4.0): 排查"这个会话为什么突然忘事"的第一现场 ——
       只列本会话, 全局视图在运维台的「压缩记录」页 -->
  <el-drawer v-model="compactionsOpen" title="压缩记录 · 当前会话" size="540px" append-to-body>
    <div v-loading="compactionsLoading" class="cmp-wrap">
      <div v-for="r in compactions" :key="r.id" class="cmp-item">
        <div class="cmp-top">
          <span class="cmp-evt" :class="'evt-' + (r.eventType || '')">{{ r.eventLabel || r.eventType }}</span>
          <span class="cmp-time mono">{{ cmpTime(r.createdAt) }}</span>
        </div>
        <div class="cmp-meta mono">
          <span v-if="r.beforeTokens != null">
            约 {{ cmpTokens(r.beforeTokens) }} → {{ cmpTokens(r.afterTokens) }} token
          </span>
          <span v-if="r.summarizedCount != null">
            {{ r.summarizedCount }} 条 → 摘要 {{ r.summaryChars || 0 }} 字
          </span>
          <span v-if="r.keptCount != null">保留 {{ r.keptCount }} 条</span>
          <span v-if="r.durationMs">{{ cmpDur(r.durationMs) }}</span>
        </div>
        <p v-if="r.reason" class="cmp-reason">{{ r.reason }}</p>
      </div>
      <div v-if="!compactionsLoading && !compactions.length" class="cmp-empty">
        本会话还没有压缩记录<br />
        历史超过触发阈值并被压缩 / 降级时会生成一条
      </div>
    </div>
  </el-drawer>

  <!-- 图片预览弹窗 -->
  <ImagePreviewModal v-model:url="imageUrlModel" />

  <!-- 代码运行预览弹窗(沙箱 iframe) -->
  <CodePreviewModal
    v-model:visible="codePreviewModel.visible"
    :code="codePreviewModel.code"
    :lang="codePreviewModel.lang"
  />
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { clearSessionSummary, getContextCompactions, updateSessionSummary } from '@/api'
import ImagePreviewModal from '@/components/ImagePreviewModal.vue'
import CodePreviewModal from '@/components/CodePreviewModal.vue'

/**
 * 对话页的页面级弹窗组（从 ChatView 拆出，第 1 批）。
 * <p>四个弹窗的共同点：都由"消息区之外"的动作打开，且状态互不依赖。
 * 拆出去的收益是 ChatView 不用再为它们持有 6 个 ref + 3 个请求函数。
 * <p>摘要视图本体仍留在父组件（右侧面板要读），这里只在保存后把新视图 emit 回去。
 */
const props = defineProps({
  sessionId: { type: [String, Number], default: null },
  /** 当前摘要正文；编辑弹窗的初始值 */
  summaryText: { type: String, default: '' },
  imageUrl: { type: String, default: null },
  codePreview: { type: Object, default: () => ({ visible: false, code: '', lang: '' }) }
})

const emit = defineEmits(['update:imageUrl', 'update:codePreview', 'summary-updated'])

const imageUrlModel = computed({
  get: () => props.imageUrl,
  set: (v) => emit('update:imageUrl', v)
})
const codePreviewModel = computed({
  get: () => props.codePreview,
  set: (v) => emit('update:codePreview', v)
})

// ===== 历史摘要 =====
const summaryEditing = ref(false)
const summaryDraft = ref('')
const summarySaving = ref(false)

function openSummaryEditor() {
  summaryDraft.value = props.summaryText || ''
  summaryEditing.value = true
}

async function saveSummary() {
  const id = props.sessionId
  if (!id || summarySaving.value) return
  summarySaving.value = true
  try {
    const view = await updateSessionSummary(id, summaryDraft.value)
    emit('summary-updated', view)
    summaryEditing.value = false
    ElMessage.success('摘要已更新，下一轮对话生效')
  } catch (e) {
    ElMessage.error(e?.message || '保存失败')
  } finally {
    summarySaving.value = false
  }
}

/**
 * 清除摘要。这是摘要失准(漏记约束、混进错误结论)时的唯一出口:
 * 清掉之后下一轮若仍超预算, 会从完整原文重新压一份, 而不是在这份错的基础上继续滚。
 */
async function onClearSummary() {
  const id = props.sessionId
  if (!id) return
  try {
    await ElMessageBox.confirm(
      '清除后，下一轮对话会从完整原文重新压缩（原文一直保留，不会丢）。继续吗？',
      '清除历史摘要', { type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  try {
    await clearSessionSummary(id)
    ElMessage.success('摘要已清除，下一轮将重新压缩')
    emit('summary-cleared')
  } catch (e) {
    ElMessage.error(e?.message || '清除失败')
  }
}

// ===== 压缩记录 =====
/** 当前会话的压缩事件; 打开抽屉时才拉取, 不跟着每轮对话刷新 */
const compactions = ref([])
const compactionsOpen = ref(false)
const compactionsLoading = ref(false)

/**
 * 打开压缩记录抽屉。
 * <p>回填前校验「回来时当前会话没变」: 与 loadSummary 同一个理由 ——
 * 快速连点两个会话时, 先发的请求可能后到, 把 A 的事件写到 B 的面板上。
 */
async function openCompactions() {
  const id = props.sessionId
  if (!id) return
  compactionsOpen.value = true
  compactionsLoading.value = true
  compactions.value = []
  try {
    const data = await getContextCompactions({ sessionId: id, size: 30 })
    if (props.sessionId !== id) return
    compactions.value = data.content || []
  } catch (e) {
    ElMessage.error(e?.message || '加载压缩记录失败')
  } finally {
    compactionsLoading.value = false
  }
}

/** 抽屉里的三个展示格式: 时间去掉 T、token 用 k 缩写、耗时 ms/s 自适应 */
function cmpTime(s) {
  return s ? String(s).replace('T', ' ').slice(0, 19) : '—'
}
function cmpTokens(n) {
  const v = Number(n) || 0
  return v >= 1000 ? (v / 1000).toFixed(1) + 'k' : String(v)
}
function cmpDur(ms) {
  const v = Number(ms) || 0
  return v >= 1000 ? (v / 1000).toFixed(1) + 's' : v + 'ms'
}

defineExpose({ openSummaryEditor, openCompactions, onClearSummary })
</script>

<style scoped>
/* 压缩记录抽屉(V4.0): 每条事件挂在一条竖线上, 让"什么时候压过"有先后感 */
.cmp-wrap { padding: 4px 2px; }
.cmp-item { padding: 10px 0 10px 12px; margin-left: 3px; border-left: 2px solid var(--dcdr-border); }
.cmp-top { display: flex; align-items: center; gap: 8px; }
.cmp-evt {
  font-size: var(--dcdr-fs-2xs); padding: 1px 7px; border-radius: 999px;
  border: 1px solid var(--dcdr-border); color: var(--dcdr-text-2);
}
.cmp-evt.evt-compacted { color: var(--dcdr-accent-soft); border-color: var(--dcdr-accent-line); }
.cmp-evt.evt-degraded { color: var(--dcdr-warning); border-color: var(--dcdr-warning); }
.cmp-evt.evt-invalidated { color: var(--dcdr-danger); border-color: var(--dcdr-danger); }
.cmp-time { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cmp-meta {
  display: flex; flex-wrap: wrap; gap: 10px; margin-top: 5px;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2);
}
.cmp-reason { margin: 5px 0 0; font-size: var(--dcdr-fs-2xs); line-height: 1.6; color: var(--dcdr-text-3); }
.cmp-empty { padding: 40px 0; text-align: center; font-size: var(--dcdr-fs-xs); line-height: 2; color: var(--dcdr-text-3); }
</style>
