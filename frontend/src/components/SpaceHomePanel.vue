<template>
  <div v-if="visible" class="sh-mask" @click.self="close">
    <div class="sh-panel">
      <div class="sh-head">
        <div class="sh-title">
          <b>空间主页</b>
          <span class="sh-sub">只读：看目录与产物，不在这里改文件</span>
        </div>
        <select v-model="workspaceId" class="sh-ws" @change="onWorkspaceChange">
          <option value="">选择空间</option>
          <option v-for="w in workspaces" :key="w.id" :value="w.id">{{ w.name }}</option>
        </select>
        <button class="sh-close" type="button" title="关闭" @click="close" aria-label="关闭">×</button>
      </div>

      <div v-if="!workspaceId" class="sh-empty">先选一个空间。空间主页不绑定会话 —— 不打开对话也能看目录。</div>

      <div v-else class="sh-body">
        <!-- 文件树：展开一层查一层（递归全量遍历在真实仓库里是几万次 syscall）。整块在 SpaceTree 里 -->
        <SpaceTree :workspace-id="workspaceId" @open-file="openPreview" />

        <!-- 右侧两栏: 产物（可导出）+ 最近改动（只读，不含撤回入口） -->
        <div class="sh-col sh-artifacts">
          <div class="sh-tabs">
            <button class="sh-tab" :class="{ active: tab === 'artifacts' }" type="button"
                    @click="tab = 'artifacts'">产物（最近 {{ days }} 天）</button>
            <button class="sh-tab" :class="{ active: tab === 'activity' }" type="button"
                    @click="switchToActivity">最近改动</button>
          </div>

          <template v-if="tab === 'artifacts'">
            <div class="sh-col-head">
              <label class="sh-check" :title="artifacts.length ? '全选 / 全不选' : '没有产物可选'">
                <input type="checkbox" :checked="allSelected" :disabled="!artifacts.length"
                       @change="toggleAll" />
                全选
              </label>
              <span class="sh-count">{{ artifacts.length }}</span>
              <!-- 无产物时禁用: 否则会点出一个空 zip, 用户以为导出成功了 -->
              <button class="sh-btn" type="button"
                      :disabled="!selectedPaths.length || exporting"
                      :title="selectedPaths.length ? '打包下载所选产物' : '先勾选要导出的产物'"
                      @click="exportSelected">{{ exporting ? '打包中…' : '导出所选' }}</button>
            </div>
            <div class="sh-art-body">
              <div v-if="!artifacts.length" class="sh-hint">这个空间还没有产物。产物 = 会话里新建且未撤回的文件。</div>
              <div v-for="(a, i) in artifacts" :key="a.sessionId + '_' + a.path + '_' + i"
                   class="sh-art" :class="{ focus: a.path === focusPath }">
                <div class="sh-art-path" :title="a.path">
                  <input type="checkbox" :checked="selectedPaths.includes(a.path)" @change="toggleOne(a.path)" />
                  <span class="sh-path-text">{{ a.path }}</span>
                </div>
                <div class="sh-art-meta">
                  <span class="sh-kind">{{ kindLabel(a.path) }}</span>
                  <span class="sh-art-session" :title="a.sessionTitle">{{ a.sessionTitle }}</span>
                  <span class="mono">{{ fmtDateTime(a.createdAt) }}</span>
                  <span class="sh-spacer"></span>
                  <button class="sh-link" type="button" @click="openPreview(a.path)">预览</button>
                  <button class="sh-link" type="button" @click="download(a.path)">下载</button>
                  <button class="sh-link" type="button" @click="$emit('open-session', a.sessionId)">打开会话</button>
                </div>
              </div>
            </div>
          </template>

          <template v-else>
            <SpaceActivityTab
              :activities="activities"
              :loading="activityLoading"
              :days="activityDays"
              @open-session="$emit('open-session', $event)"
            />
          </template>
        </div>
      </div>

      <!-- 预览：与对话里的产物面板共用同一个 ArtifactPreview —— 同一个文件在两处不能长得不一样，
           更不能这边是渲染好的 Markdown、那边是一屏原文 -->
      <div v-if="previewPath" class="sh-preview">
        <div class="sh-preview-head">
          <span class="mono">{{ previewPath }}</span>
          <span class="sh-spacer"></span>
          <button class="sh-link" type="button" @click="closePreview">关闭</button>
        </div>
        <div class="sh-preview-body">
          <ArtifactPreview
            v-if="previewItem"
            :item="previewItem"
            :session-id="previewSessionId"
            @download="download(previewPath)"
          />
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  listWorkspaces,
  getWorkspaceArtifacts,
  downloadWorkspaceFile,
  exportWorkspaceArtifacts,
  getWorkspaceActivity
} from '@/api/workspaces'
import ArtifactPreview from '@/components/ArtifactPreview.vue'
import SpaceTree from '@/components/SpaceTree.vue'
import SpaceActivityTab from '@/components/SpaceActivityTab.vue'
import { kindOf, metaOf } from '@/utils/artifact'
import { extractMessage } from '@/api/http'
import { downloadBlob } from '@/utils/zip'
import { fmtDateTime } from '@/utils/format'

const props = defineProps({
  visible: { type: Boolean, default: false },
  /** 从空间视图打开时带上当前会话的空间：少一次手动选择 */
  initialWorkspaceId: { type: String, default: '' },
  /** 从产物卡「在空间中查看」进来时要高亮的文件路径；其它入口传空 */
  initialPath: { type: String, default: '' }
})
const emit = defineEmits(['update:visible', 'open-session'])

const workspaces = ref([])
const workspaceId = ref('')
const days = 30
/** 「最近改动」的窗口：7 天是"扫一眼最近做了什么"，与产物默认 30 天不同 */
const activityDays = 7
/** 右侧栏当前 tab */
const tab = ref('artifacts')

const artifacts = ref([])
/** 导出勾选的路径。用数组而不是 Set：模板里的 v-model/contains 判断更直白，条数本来就不多 */
const selectedPaths = ref([])
const exporting = ref(false)
const allSelected = computed(
  () => artifacts.value.length > 0 && selectedPaths.value.length === artifacts.value.length
)

/** 「最近改动」按会话分组；只读，不含撤回入口 */
const activities = ref([])
const activityLoading = ref(false)

const previewPath = ref('')
/** 打开时要高亮的产物行（只在这次打开有效，关掉再开不会残留） */
const focusPath = ref('')

/** 空间主页只有"看文件"一个动作，没有 diff 入口；changeType 给 added 让预览默认走全文 */
const previewItem = computed(() => {
  if (!previewPath.value) return null
  const hit = artifacts.value.find((a) => a.path === previewPath.value)
  return {
    id: `${workspaceId.value}::${previewPath.value}`,
    path: previewPath.value,
    name: previewPath.value.split('/').pop(),
    bytes: hit?.bytes || 0,
    changeType: 'added',
    active: true,
    added: 0,
    removed: 0,
    binary: false,
    snapshotMissing: false
  }
})

/** 产物条目带着来源会话；从目录树点进来的文件没有，传空即可（不需要 diff） */
const previewSessionId = computed(
  () => artifacts.value.find((a) => a.path === previewPath.value)?.sessionId || ''
)

function close() {
  emit('update:visible', false)
}



async function loadArtifacts() {
  if (!workspaceId.value) return
  try {
    artifacts.value = await getWorkspaceArtifacts(workspaceId.value, days) || []
  } catch (e) {
    artifacts.value = []
  }
  // 勾选跟着列表走: 重载后留着旧路径, 会让"导出所选"带上已经不存在的文件
  selectedPaths.value = []
}

function toggleOne(path) {
  const i = selectedPaths.value.indexOf(path)
  if (i >= 0) selectedPaths.value.splice(i, 1)
  else selectedPaths.value.push(path)
}

function toggleAll() {
  selectedPaths.value = allSelected.value ? [] : artifacts.value.map((a) => a.path)
}

/** 单文件下载: 与预览同一条路径、同一份字节(后端同一个解析器 + 同一个文件) */
async function download(path) {
  try {
    const { blob, filename } = await downloadWorkspaceFile(workspaceId.value, path)
    downloadBlob(blob, filename || path.split('/').pop())
  } catch (e) {
    ElMessage.error(extractMessage(e) || '下载失败')
  }
}

/**
 * 导出所选（服务端打 zip）。
 * 用 POST 而不是把路径拼进 URL：产物一多 URL 就被代理截断，表现是「压缩包缺文件」。
 */
async function exportSelected() {
  if (!selectedPaths.value.length) return
  exporting.value = true
  try {
    const paths = [...selectedPaths.value]
    const { blob, filename } = await exportWorkspaceArtifacts(workspaceId.value, paths, days)
    downloadBlob(blob, filename || 'artifacts.zip')
  } catch (e) {
    ElMessage.error(extractMessage(e) || '导出失败')
  } finally {
    exporting.value = false
  }
}

function switchToActivity() {
  tab.value = 'activity'
  loadActivity()
}

async function loadActivity() {
  if (!workspaceId.value) return
  activityLoading.value = true
  try {
    activities.value = await getWorkspaceActivity(workspaceId.value, activityDays) || []
  } catch (e) {
    activities.value = []
  } finally {
    activityLoading.value = false
  }
}

function openPreview(path) {
  // 内容交给 ArtifactPreview 自己取：它认得二进制、超大、快照缺失这几种情况，
  // 这里再取一遍只会多一套"取不到内容时该说什么"的分支
  previewPath.value = path
}

function closePreview() {
  previewPath.value = ''
}

/** 文件类型标签：与对话里的产物卡同一个扩展名表，不另写一份 */
function kindLabel(path) {
  return metaOf(kindOf(path)).label
}

async function onWorkspaceChange() {
  closePreview()
  artifacts.value = []
  activities.value = []
  // 目录树自己 watch workspaceId 会重拉；这里只负责右栏
  await loadArtifacts()
  if (tab.value === 'activity') await loadActivity()
}

watch(() => props.visible, async (v) => {
  if (!v) return
  // 高亮只在这次打开有效：props 在会话页是常驻的，不重置会让下次从别处打开也亮着
  focusPath.value = props.initialPath || ''
  if (focusPath.value) tab.value = 'artifacts'
  if (!workspaces.value.length) {
    try { workspaces.value = await listWorkspaces() || [] } catch (e) { workspaces.value = [] }
  }
  // 每次打开都以入口给的空间为准：从 A 空间组头打开、关掉、再从 B 空间组头打开时，
  // 沿用"只在没选过时才赋值"会让第二次仍停在 A。面板内的下拉仍可临时改选。
  if (props.initialWorkspaceId) {
    workspaceId.value = props.initialWorkspaceId
  }
  if (workspaceId.value) await onWorkspaceChange()
})
</script>

<style scoped>
.sh-mask {
  position: fixed; inset: 0; z-index: 80; display: flex; align-items: center; justify-content: center;
  background: rgba(0, 0, 0, 0.32);
}
.sh-panel {
  width: min(980px, 92vw); height: min(680px, 88vh); display: flex; flex-direction: column;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); overflow: hidden;
}
.sh-head { display: flex; align-items: center; gap: 10px; padding: 12px 14px; border-bottom: 1px solid var(--dcdr-border); }
.sh-title { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.sh-title b { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.sh-sub { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.sh-ws {
  margin-left: auto; height: 26px; max-width: 220px; padding: 0 8px; border-radius: 6px;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs);
}
.sh-close {
  flex: none; width: 24px; height: 24px; border: none; border-radius: 6px; cursor: pointer;
  background: transparent; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-lg); line-height: 1;
}
.sh-close:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.sh-empty { padding: 40px; text-align: center; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }

.sh-body { flex: 1; display: flex; min-height: 0; }
.sh-col { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.sh-artifacts { flex: 1; }
.sh-col-head {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 1px; color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
}
.sh-count { margin-left: auto; }
.sh-art-body { flex: 1; overflow: auto; padding: 6px 0; min-height: 0; }
.sh-link {
  border: none; background: transparent; cursor: pointer; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent);
  padding: 0 4px;
}
.sh-hint { padding: 8px 12px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }

.sh-art { padding: 8px 12px; border-bottom: 1px solid var(--dcdr-border); }
/* 从产物卡「在空间中查看」跳进来时，靠底色把那一行指出来（滚动定位需要树/列表联动，暂不做） */
.sh-art.focus { background: var(--dcdr-accent-wash); }
.sh-art-path {
  display: flex; align-items: center; gap: 6px;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); min-width: 0;
}
.sh-path-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-art-meta { display: flex; align-items: center; gap: 8px; margin-top: 3px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.sh-art-session { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-spacer { flex: 1; }

/* tab: 产物（可导出）/ 最近改动（只读） */
.sh-tabs { display: flex; gap: 2px; padding: 4px 8px 0; border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint); }
.sh-tab {
  border: none; background: transparent; cursor: pointer; padding: 5px 8px; font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3); border-bottom: 2px solid transparent;
}
.sh-tab.active { color: var(--dcdr-text-1); border-bottom-color: var(--dcdr-accent); }
.sh-check { display: flex; align-items: center; gap: 4px; cursor: pointer; }
.sh-btn {
  border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-2xs); padding: 2px 8px; cursor: pointer;
}
.sh-btn:disabled { opacity: 0.5; cursor: not-allowed; }

/* 最近改动: 按会话分组, 条目点击回到对应会话 */
.sh-preview {
  flex: none; max-height: 45%; display: flex; flex-direction: column;
  border-top: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
}
.sh-preview-head { display: flex; align-items: center; gap: 8px; padding: 6px 12px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.sh-preview-body { flex: 1; overflow: auto; min-height: 0; display: flex; flex-direction: column; }
/* 预览器自己撑满：代码块要贴边，留内边距会出现"白框里的黑块" */
.sh-preview-body > * { flex: 1 0 auto; }

.sh-kind {
  flex: none;
  padding: 0 6px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  font-size: var(--dcdr-fs-2xs);
  line-height: 15px;
  color: var(--dcdr-text-3);
}
</style>
