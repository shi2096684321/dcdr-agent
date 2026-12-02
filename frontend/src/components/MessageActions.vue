<template>
  <!-- 操作: 复制 / 编辑历史消息 / 重新生成助手回答 -->
  <div v-if="!streaming && !hideBody" class="msg-actions">
    <button v-if="msg.role === 'user' && !readonly" class="btn btn-small" @click="$emit('start-edit', msg)" title="编辑并重新生成">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h4l9.5-9.5a2.1 2.1 0 0 0-3-3L5 17v3z"/></svg>
      编辑
    </button>
    <!-- V3.3 F-49 撤回: 连同该轮的本地文件改动一起回滚 -->
    <button v-if="msg.role === 'user' && !readonly" class="btn btn-small" @click="$emit('rewind', msg)" title="撤回此轮（含该轮的文件改动，可恢复）">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 14L4 9l5-5"/><path d="M4 9h9.5a5.5 5.5 0 0 1 0 11H8"/></svg>
      撤回
    </button>
    <button v-if="msg.role === 'assistant' && !readonly && retryable" class="btn btn-small" @click="$emit('retry', msg)" title="重新生成此回答">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M19.5 12a7.5 7.5 0 1 1-2.2-5.3"/><path d="M19.8 4v4.2h-4.2"/></svg>
      重新生成
    </button>
    <!-- 复制: 只读回看(自动化 → 任务对话)也要能复制, 因此不受 readonly 限制。
         复制的是原始正文(markdown 源码), 不是渲染后的 HTML —— 粘到编辑器里代码块才不会散架 -->
    <button v-if="content" class="btn btn-small" :class="{ 'btn-copied': copied }" @click="copyMessage"
            :title="copied ? '已复制' : '复制这条消息的正文'">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="11" height="11" rx="2.2"/><path d="M15.6 6.2A2.2 2.2 0 0 0 13.4 4H6.2A2.2 2.2 0 0 0 4 6.2v7.2c0 1 .7 1.8 1.7 2.1"/></svg>
      {{ copied ? '已复制' : '复制' }}
    </button>
  </div>

  <!-- V3.1 F-48 回答反馈(收集): 点赞 / 点踩; 点踩可多选原因 -->
  <div v-if="canFeedback" class="msg-feedback">
    <button class="fb-btn" :class="{ active: feedback === 'up' }" :disabled="fbSubmitting"
            @click="quickUp" :title="feedback === 'up' ? '已点赞，点击取消' : '这个回答有帮助'" :aria-label="feedback === 'up' ? '已点赞，点击取消' : '这个回答有帮助'">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M7 10.5v9H4.4c-.8 0-1.4-.6-1.4-1.4v-6.2c0-.8.6-1.4 1.4-1.4H7z"/><path d="M7 10.5l4-6.3c1.3.2 2 1 2 2.3v2.6h5.1c1.3 0 2.3 1.2 2 2.5l-1.3 6c-.2.9-1 1.6-2 1.6H7"/></svg>
    </button>
    <button class="fb-btn" :class="{ active: feedback === 'down' }" :disabled="fbSubmitting"
            @click="openDownPicker" :title="feedback === 'down' ? '已点踩，点击修改' : '这个回答没帮助'" :aria-label="feedback === 'down' ? '已点踩，点击修改' : '这个回答没帮助'">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M17 13.5v-9h2.6c.8 0 1.4.6 1.4 1.4v6.2c0 .8-.6 1.4-1.4 1.4H17z"/><path d="M17 13.5l-4 6.3c-1.3-.2-2-1-2-2.3v-2.6H5.9c-1.3 0-2.3-1.2-2-2.5l1.3-6c.2-.9 1-1.6 2-1.6H17"/></svg>
    </button>
    <span v-if="feedback" class="fb-state">
      {{ feedback === 'up' ? '已点赞' : '已点踩' }}
      <button class="fb-undo" @click="withdraw" :disabled="fbSubmitting">撤销</button>
    </span>
  </div>

  <!-- 点踩原因面板: 采集"为什么不好"的结构化标签, 这是反馈能被归因的前提 -->
  <div v-if="pickerOpen" class="fb-picker">
    <div class="fb-picker-head">
      <span class="fb-picker-title">{{ feedback === 'down' ? '修改反馈内容' : '哪里不满意？' }}</span>
      <span class="fb-picker-tip">可多选（最多 5 个）</span>
    </div>
    <div class="fb-tags">
      <button v-for="t in reasonTags" :key="t.code" class="fb-tag"
              :class="{ on: picked.includes(t.code) }" @click="toggleTag(t.code)">{{ t.label }}</button>
    </div>
    <textarea v-model="fbComment" class="fb-comment" rows="2" maxlength="1000"
              placeholder="补充说明（可选）：例如回答缺少出处、步骤跳太快、格式不便阅读…"></textarea>
    <div class="fb-picker-actions">
      <button class="btn btn-small" @click="closePicker" :disabled="fbSubmitting">取消</button>
      <button class="btn btn-small btn-primary" @click="submitDown" :disabled="fbSubmitting">提交</button>
    </div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { copyText } from '@/composables/useCodeBlock'
import { extractMessage, getFeedbackReasonTags, submitFeedback, withdrawFeedback } from '@/api'

/**
 * 消息底部的操作区（从 MessageBubble 拆出，第 4 批）：编辑 / 撤回 / 重新生成 / 复制 + 点赞点踩。
 *
 * <p>它和正文渲染没有耦合 —— 唯一的输入是这条消息本身和"能不能操作"，唯一的输出是事件。
 * 拆出去之后，反馈面板的开关、原因标签的加载都不再触发整条消息的 markdown 重算。
 */
const props = defineProps({
  msg: { type: Object, required: true },
  /** 正在流式生成时不显示操作条（回答还没定型, 复制/重来都没意义） */
  streaming: { type: Boolean, default: false },
  /** 只保留思考流时不显示（提问卡片那条的正文是占位文案） */
  hideBody: { type: Boolean, default: false },
  /** 只读回看（自动化 → 任务对话）: 隐藏编辑/撤回/重生成与反馈 */
  readonly: { type: Boolean, default: false },
  /** 只有最后一条回答可以重新生成 */
  retryable: { type: Boolean, default: true },
  /** 用于复制与"是否有内容"判断的展示正文（已剥掉插话标记 / 工具转储） */
  content: { type: String, default: '' }
})

const emit = defineEmits(['start-edit', 'rewind', 'retry', 'feedback'])

// ===== 复制整条消息 =====
// 复制 content(==展示出来的正文) 而不是渲染后的 HTML: 后者粘出去会带标签。
// 复用 useCodeBlock 里的 copyText: 非安全上下文(局域网 http)下 Clipboard API 不可用, 那里有 execCommand 兜底。
const copied = ref(false)
let copyTimer = null
async function copyMessage() {
  const ok = await copyText(props.content || '')
  if (!ok) {
    ElMessage.error('复制失败，请手动选中文本复制')
    return
  }
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copied.value = false }, 1500)
}
onBeforeUnmount(() => clearTimeout(copyTimer))

// ===== V3.1 F-48 回答反馈(点赞/点踩收集) =====
// 反馈以 (sessionId, seq) 定位回答: seq 是后端 messages 表的会话内序号, 刷新后依然稳定。
// 因此流式刚结束时 (seq 尚未回写) 不展示反馈按钮, 避免提交到错误的回答上。
// 注: 不跟随 streaming 隐藏 —— 评价的是已完成的回答, 与正在生成的回答无关
const canFeedback = computed(() => !props.readonly
  && !props.hideBody   // 提问轮的正文是占位文案, 评价它没有意义
  && props.msg?.role === 'assistant'
  && props.msg?.seq != null
  && !props.msg?.error)
// 反馈状态以父级传入的 msg.feedback 为准 (父级在提交成功后回写), 保证与后端一致
const feedback = computed(() => props.msg?.feedback || null)

const fbSubmitting = ref(false)
const pickerOpen = ref(false)
const picked = ref([])
const fbComment = ref('')
const reasonTags = ref([])

// 后端不可用时的兜底标签; 正常情况下以后端 /api/feedback/reason-tags 为准
const FALLBACK_TAGS = [
  { code: 'INACCURATE', label: '内容不准确' },
  { code: 'IRRELEVANT', label: '答非所问' },
  { code: 'INCOMPLETE', label: '回答不完整' },
  { code: 'OUTDATED', label: '信息过时' },
  { code: 'FORMAT', label: '排版/格式差' },
  { code: 'VERBOSE', label: '太啰嗦' },
  { code: 'UNSAFE', label: '内容不安全' },
  { code: 'OTHER', label: '其他' }
]

async function loadReasonTags() {
  if (reasonTags.value.length) return
  try {
    const list = await getFeedbackReasonTags()
    reasonTags.value = (list && list.length) ? list : FALLBACK_TAGS
  } catch (e) {
    reasonTags.value = FALLBACK_TAGS
  }
}

/** 点赞: 再次点击则取消 */
async function quickUp() {
  if (feedback.value === 'up') return withdraw()
  await submit('up', [], null)
}

/** 点踩: 先选原因再提交; 已点踩时点击用于修改 */
async function openDownPicker() {
  await loadReasonTags()
  picked.value = []
  fbComment.value = ''
  pickerOpen.value = true
}

function closePicker() {
  pickerOpen.value = false
}

function toggleTag(code) {
  const i = picked.value.indexOf(code)
  if (i >= 0) picked.value.splice(i, 1)
  else if (picked.value.length < 5) picked.value.push(code)
  else ElMessage.warning('最多选择 5 个原因')
}

async function submitDown() {
  const ok = await submit('down', picked.value.slice(), fbComment.value.trim() || null)
  if (ok) pickerOpen.value = false
}

/**
 * 提交反馈。
 * @param {'up'|'down'} rating
 * @param {string[]} tags 原因标签 code
 * @param {string|null} comment 补充说明
 * @returns {Promise<boolean>} 是否成功
 */
async function submit(rating, tags, comment) {
  const seq = props.msg?.seq
  const sessionId = props.msg?.sessionId
  if (seq == null || !sessionId) return false
  fbSubmitting.value = true
  try {
    await submitFeedback({
      sessionId,
      messageSeq: seq,
      rating,
      reasonTags: tags && tags.length ? tags : undefined,
      comment: comment || undefined
    })
    emit('feedback', { seq, rating })
    return true
  } catch (e) {
    ElMessage.error('反馈提交失败：' + extractMessage(e))
    return false
  } finally {
    fbSubmitting.value = false
  }
}

/** 撤销反馈 (幂等) */
async function withdraw() {
  const seq = props.msg?.seq
  const sessionId = props.msg?.sessionId
  if (seq == null || !sessionId) return
  fbSubmitting.value = true
  try {
    await withdrawFeedback(sessionId, seq)
    pickerOpen.value = false
    emit('feedback', { seq, rating: null })
  } catch (e) {
    ElMessage.error('撤销失败：' + extractMessage(e))
  } finally {
    fbSubmitting.value = false
  }
}
</script>

<!-- .msg-actions / .btn* 是消息气泡内共用的按钮样式(与编辑态的保存/取消同一套), 放在 bubble.css -->
<style scoped src="@/styles/bubble.css"></style>

<style scoped>
/* ===== V3.1 F-48 回答反馈: 点赞/点踩 + 原因选择 ===== */
.msg-feedback { margin-top: 8px; display: flex; align-items: center; gap: 8px; }
.fb-btn { display: inline-flex; align-items: center; justify-content: center; width: 34px; height: 28px; border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); border-radius: 8px; cursor: pointer; color: var(--dcdr-text-3); line-height: 1; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.fb-btn svg { width: 15px; height: 15px; }
.fb-btn:hover:not(:disabled) { border-color: var(--dcdr-accent); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.fb-btn.active { border-color: transparent; color: var(--dcdr-accent-soft); background: var(--dcdr-accent-wash); box-shadow: inset 0 0 0 1px var(--dcdr-accent-line); }
.fb-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.fb-state { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.fb-undo { border: none; background: none; color: var(--dcdr-accent); cursor: pointer; font-size: var(--dcdr-fs-xs); padding: 0 2px; }
.fb-undo:hover { text-decoration: underline; }
.fb-picker { margin-top: 8px; padding: 12px 14px; border: 1px solid var(--dcdr-border); border-radius: 12px; background: var(--dcdr-bg-subtle); box-shadow: var(--dcdr-shadow-xs); animation: fadeInUp 0.2s ease; }
.fb-picker-head { display: flex; align-items: baseline; gap: 8px; margin-bottom: 10px; }
.fb-picker-title { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-1); }
.fb-picker-tip { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.fb-tags { display: flex; flex-wrap: wrap; gap: 8px; }
.fb-tag { border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); padding: 5px 12px; border-radius: 16px; cursor: pointer; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.fb-tag:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); }
.fb-tag.on { border-color: transparent; background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); color: #fff; }
.fb-comment { width: 100%; margin-top: 10px; resize: vertical; border: 1px solid var(--dcdr-border); border-radius: 8px; background: var(--dcdr-surface); color: var(--dcdr-text-1); padding: 8px 10px; font-size: var(--dcdr-fs-sm); line-height: 1.6; outline: none; font-family: inherit; box-sizing: border-box; }
.fb-comment:focus { border-color: var(--dcdr-accent); }
.fb-picker-actions { margin-top: 10px; display: flex; justify-content: flex-end; gap: 8px; }
/* fadeInUp 在 bubble.css 的同名 keyframes 之外再声明一次: scoped 组件的动画名不会被改写, 但
   不能依赖另一个组件的 keyframes 一定存在, 这里自带一份 */
@keyframes fadeInUp { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: translateY(0); } }
</style>
