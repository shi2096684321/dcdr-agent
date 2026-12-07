<template>
  <div class="fv-host">
    <div class="fv-head">
      <span class="fv-title">版本历史</span>
      <span v-if="loading" class="fv-sub">读取中…</span>
      <span v-else-if="items.length" class="fv-sub">{{ items.length }} 版 · 点一版看当时的改动</span>
      <span v-else class="fv-sub">本会话没有该文件的版本记录</span>
    </div>

    <div v-if="error" class="fv-error">{{ error }}</div>

    <template v-else-if="items.length">
      <div class="fv-list">
        <div v-for="(v, i) in items" :key="v.opId" class="fv-row"
             :class="{ on: selected === v.opId }">
          <button
            type="button"
            class="fv-item"
            :class="{ current: v.isCurrent }"
            :disabled="!v.contentAvailable"
            :title="v.contentAvailable ? '查看这一版相对上一版的改动' : '快照已被清理，看不到这一版的内容'"
            @click="select(v.opId)"
          >
            <span class="fv-ver">{{ versionLabel(v, i) }}</span>
            <span class="fv-time mono">{{ shortTime(v.ts) }}</span>
            <span class="fv-type">{{ typeLabel(v.type) }}</span>
            <span v-if="!v.contentAvailable" class="fv-na">内容不可用</span>
          </button>
          <div v-if="turnLabel(v.messageSeq, v.messagePreview)" class="fv-turn">
            <span class="fv-turn-label" :title="turnLabel(v.messageSeq, v.messagePreview)">{{ turnLabel(v.messageSeq, v.messagePreview) }}</span>
            <button
              v-if="v.messageId"
              type="button"
              class="fv-rewind"
              :disabled="rewinding"
              title="撤回这一轮：文件、对话与记忆一起退回，与该轮消息上的「撤回」效果一致"
              @click="rewindTurn(v)"
            >{{ rewinding === v.messageId ? '撤回中…' : '撤回这一轮' }}</button>
          </div>
        </div>
      </div>

      <div v-if="selected && diff" class="fv-diff">
        <div class="fv-diff-head">{{ selectedLabel }}相对上一版的改动</div>
        <ArtifactDiff :lines="diff.lines || []" mode="inline" />
      </div>
      <div v-else-if="selected && !diff" class="fv-nodiff">这一版没有可显示的 diff（内容不可用或解码失败）。</div>
    </template>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import ArtifactDiff from '@/components/ArtifactDiff.vue'
import { getFileVersions } from '@/api/fileVersions'
import { rewindSession } from '@/api'
import { shortTime, typeLabel, versionLabel, turnLabel } from '@/utils/fileVersions'

const props = defineProps({
  sessionId: { type: String, required: true },
  path: { type: String, required: true }
})
const emit = defineEmits(['changed'])

const items = ref([])
const diff = ref(null)
const selected = ref('')
const loading = ref(false)
const error = ref('')
const rewinding = ref('')
let serial = 0

const selectedLabel = computed(() => {
  const i = items.value.findIndex((v) => v.opId === selected.value)
  return i < 0 ? '' : versionLabel(items.value[i], i)
})

async function load() {
  const mine = ++serial
  loading.value = true
  error.value = ''
  try {
    const res = await getFileVersions(props.sessionId, props.path)
    if (mine !== serial) return
    items.value = res?.items || []
    const current = items.value.find((v) => v.isCurrent)
    if (current && current.contentAvailable) await select(current.opId)
    else selected.value = ''
  } catch (e) {
    if (mine !== serial) return
    error.value = e?.message || '读取版本历史失败'
    items.value = []
  } finally {
    if (mine === serial) loading.value = false
  }
}

async function select(opId) {
  if (!opId) return
  selected.value = opId
  const mine = serial
  try {
    const res = await getFileVersions(props.sessionId, props.path, opId)
    if (mine !== serial) return
    diff.value = res?.selectedDiff || null
  } catch (e) {
    if (mine !== serial) return
    diff.value = null
  }
}

/** 撤回这一轮: 复用消息气泡上的同一语义(文件+对话+记忆一起退), 不写任何新恢复逻辑 */
async function rewindTurn(v) {
  if (!v.messageId || rewinding.value) return
  try {
    await ElMessageBox.confirm(
      `将撤回「${turnLabel(v.messageSeq, v.messagePreview)}」及其之后的所有对话，并回滚该轮的文件改动（可恢复）。继续吗？`,
      '撤回这一轮', { type: 'warning', confirmButtonText: '撤回', cancelButtonText: '取消' }
    )
  } catch { return }
  rewinding.value = v.messageId
  try {
    await rewindSession(props.sessionId, v.messageId, 'ALL')
    selected.value = ''
    diff.value = null
    await load()
    emit('changed')
    ElMessage.success('已撤回这一轮')
  } catch (e) {
    ElMessage.error(e?.message || '撤回失败')
  } finally {
    rewinding.value = ''
  }
}

watch(() => [props.sessionId, props.path], load, { immediate: true })

defineExpose({ reload: load })
</script>

<style scoped>
.fv-host { margin: 8px 0 10px 30px; border: 1px solid var(--dcdr-border); border-radius: 9px; overflow: hidden; }
.fv-head { display: flex; align-items: center; gap: 8px; padding: 6px 10px; background: var(--dcdr-bg-subtle); border-bottom: 1px solid var(--dcdr-border); }
.fv-title { font-size: var(--dcdr-fs-xs); font-weight: 600; color: var(--dcdr-text-2); }
.fv-sub { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.fv-error { padding: 10px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-danger); }
.fv-list { display: flex; flex-direction: column; gap: 6px; padding: 8px 10px; }
.fv-row { display: flex; flex-direction: column; gap: 4px; align-items: flex-start; }
.fv-row.on .fv-item { background: var(--dcdr-accent-wash); border-color: var(--dcdr-accent-line); color: var(--dcdr-accent); }
.fv-item { display: inline-flex; align-items: center; gap: 6px; height: 26px; padding: 0 9px; border: 1px solid var(--dcdr-border); border-radius: 7px; background: transparent; color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs); font-family: inherit; cursor: pointer; }
.fv-item:hover:not(:disabled) { border-color: var(--dcdr-accent); color: var(--dcdr-accent); }
.fv-item:disabled { opacity: 0.5; cursor: default; }
.fv-turn { display: flex; align-items: center; gap: 8px; padding-left: 10px; }
.fv-turn-label { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); max-width: 260px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.fv-rewind { border: 0; background: transparent; color: var(--dcdr-accent); font-size: var(--dcdr-fs-2xs); font-family: inherit; cursor: pointer; padding: 2px 4px; border-radius: 5px; }
.fv-rewind:hover:not(:disabled) { background: var(--dcdr-accent-wash); }
.fv-rewind:disabled { opacity: 0.5; cursor: default; }
.fv-ver { font-weight: 600; }
.fv-time { color: var(--dcdr-text-3); }
.fv-type { color: var(--dcdr-text-3); }
.fv-na { color: var(--dcdr-warning); }
.fv-diff { border-top: 1px solid var(--dcdr-border); }
.fv-diff-head { padding: 5px 10px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.fv-nodiff { padding: 10px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
</style>
