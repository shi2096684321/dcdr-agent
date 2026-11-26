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
        <!-- 文件树：展开一层查一层。递归全量遍历在真实仓库里是几万次 syscall，首屏会被拖死 -->
        <div class="sh-col sh-tree">
          <div class="sh-col-head">
            <span>目录</span>
            <button class="sh-refresh" type="button" @click="loadRoot">刷新</button>
          </div>
          <div class="sh-tree-body">
            <div v-if="treeLoading" class="sh-hint">读取中…</div>
            <div v-for="row in treeRows" :key="row.path" class="sh-row"
                 :class="{ dir: row.dir }" :style="{ paddingLeft: 8 + row.depth * 14 + 'px' }"
                 @click="onRowClick(row)">
              <span class="sh-caret">{{ row.dir ? (expanded.has(row.path) ? '▾' : '▸') : '' }}</span>
              <span class="sh-name" :title="row.path">{{ row.name }}</span>
              <span v-if="!row.dir" class="sh-size">{{ humanSize(row.size) }}</span>
            </div>
            <div v-if="!treeLoading && !treeRows.length" class="sh-hint">空目录</div>
            <div v-if="treeTruncated" class="sh-hint">条目过多，只显示前 500 项</div>
          </div>
        </div>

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
              <div v-for="(a, i) in artifacts" :key="a.sessionId + '_' + a.path + '_' + i" class="sh-art">
                <div class="sh-art-path" :title="a.path">
                  <input type="checkbox" :checked="selectedPaths.includes(a.path)" @change="toggleOne(a.path)" />
                  <span class="sh-path-text">{{ a.path }}</span>
                </div>
                <div class="sh-art-meta">
                  <span class="sh-art-session" :title="a.sessionTitle">{{ a.sessionTitle }}</span>
                  <span class="mono">{{ formatTime(a.createdAt) }}</span>
                  <span class="sh-spacer"></span>
                  <button class="sh-link" type="button" @click="openPreview(a.path)">预览</button>
                  <button class="sh-link" type="button" @click="download(a.path)">下载</button>
                  <button class="sh-link" type="button" @click="$emit('open-session', a.sessionId)">打开会话</button>
                </div>
              </div>
            </div>
          </template>

          <template v-else>
            <div class="sh-col-head">
              <span>最近 {{ activityDays }} 天</span>
              <span class="sh-count">{{ activities.length }} 个会话</span>
            </div>
            <div class="sh-art-body">
              <!-- 只读：撤回是会话粒度的操作, 跨会话会遇到"谁撤谁", 所以这里不提供任何撤回按钮 -->
              <div class="sh-hint">只读汇总。要撤回请回到对应会话 —— 这里不提供撤回。</div>
              <div v-if="activityLoading" class="sh-hint">读取中…</div>
              <div v-else-if="!activities.length" class="sh-hint">最近 {{ activityDays }} 天这个空间没有改动。</div>
              <div v-for="g in activities" :key="g.sessionId" class="sh-act-group">
                <div class="sh-act-head">
                  <span class="sh-art-session" :title="g.sessionTitle">{{ g.sessionTitle }}</span>
                  <span class="mono">{{ formatTime(g.at) }}</span>
                  <span class="sh-spacer"></span>
                  <button class="sh-link" type="button" @click="$emit('open-session', g.sessionId)">打开会话</button>
                </div>
                <div v-for="(it, i) in g.items" :key="g.sessionId + '_' + i" class="sh-act-item"
                     :title="'跳到这次改动的会话'" @click="$emit('open-session', g.sessionId)">
                  <span class="sh-act-type" :class="it.changeType">{{ changeLabel(it.changeType) }}</span>
                  <span class="sh-act-path" :title="it.path">{{ it.path }}</span>
                  <!-- opId 常驻: 条目跳不过去时(会话被删/日志来自别处)靠它排查 -->
                  <span class="sh-opid mono" :title="'opId: ' + it.opId">{{ it.opId }}</span>
                </div>
              </div>
            </div>
          </template>
        </div>
      </div>

      <!-- 预览：复用只读文件接口。二进制/超大会如实告知，不显示半截乱码 -->
      <div v-if="previewPath" class="sh-preview">
        <div class="sh-preview-head">
          <span class="mono">{{ previewPath }}</span>
          <span class="sh-spacer"></span>
          <button class="sh-link" type="button" @click="closePreview">关闭</button>
        </div>
        <div v-if="previewLoading" class="sh-hint">读取中…</div>
        <div v-else-if="preview?.binary" class="sh-hint">这是二进制文件，不提供预览。</div>
        <div v-else class="sh-preview-body">
          <div v-if="preview?.truncated" class="sh-hint">文件较长，只显示前 200000 字符</div>
          <pre class="mono">{{ preview?.text }}</pre>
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
  getWorkspaceTree,
  getWorkspaceArtifacts,
  readWorkspaceFile,
  downloadWorkspaceFile,
  exportWorkspaceArtifacts,
  getWorkspaceActivity
} from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import { downloadBlob } from '@/utils/zip'

const props = defineProps({
  visible: { type: Boolean, default: false },
  /** 从空间视图打开时带上当前会话的空间：少一次手动选择 */
  initialWorkspaceId: { type: String, default: '' }
})
const emit = defineEmits(['update:visible', 'open-session'])

const workspaces = ref([])
const workspaceId = ref('')
const days = 30
/** 「最近改动」的窗口：7 天是"扫一眼最近做了什么"，与产物默认 30 天不同 */
const activityDays = 7
/** 右侧栏当前 tab */
const tab = ref('artifacts')

/** 已展开的目录 + 每个目录的子项缓存（懒加载：展开一层查一层） */
const expanded = ref(new Set())
const children = ref({})       // path -> Node[]
const treeTruncated = ref(false)
const treeLoading = ref(false)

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
const preview = ref(null)
const previewLoading = ref(false)

function close() {
  emit('update:visible', false)
}

function humanSize(n) {
  if (!n) return ''
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(1) + ' MB'
}

function formatTime(iso) {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return iso
  const pad = (v) => String(v).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`
}

/**
 * 把「已展开的目录」摊平成可渲染的行。
 * <p>用摊平而不是递归组件：树只有两层状态（展开集合 + 子项缓存），摊平后模板里没有递归，
 * 也不会有"递归组件里请求失败不知道挂在哪一层"的问题。
 */
const treeRows = ref([])
function rebuildRows() {
  const out = []
  const walk = (path, depth) => {
    const list = children.value[path] || []
    for (const node of list) {
      out.push({ ...node, depth })
      if (node.dir && expanded.value.has(node.path)) walk(node.path, depth + 1)
    }
  }
  walk('', 0)
  treeRows.value = out
}

async function fetchDir(path) {
  const res = await getWorkspaceTree(workspaceId.value, path)
  children.value = { ...children.value, [path]: res?.entries || [] }
  if (path === '' && res?.truncated) treeTruncated.value = true
  return res
}

async function loadRoot() {
  if (!workspaceId.value) return
  treeLoading.value = true
  try {
    children.value = {}
    expanded.value = new Set()
    treeTruncated.value = false
    await fetchDir('')
    rebuildRows()
  } catch (e) {
    ElMessage.error(e?.message || '读取目录失败')
  } finally {
    treeLoading.value = false
  }
}

async function onRowClick(row) {
  if (!row.dir) {
    openPreview(row.path)
    return
  }
  const set = new Set(expanded.value)
  if (set.has(row.path)) {
    set.delete(row.path)
  } else {
    set.add(row.path)
    if (!children.value[row.path]) {
      try {
        await fetchDir(row.path)
      } catch (e) {
        ElMessage.error(e?.message || '读取目录失败')
        set.delete(row.path)
      }
    }
  }
  expanded.value = set
  rebuildRows()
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

function changeLabel(type) {
  if (type === 'added') return '新建'
  if (type === 'deleted') return '删除'
  return '修改'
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

async function openPreview(path) {
  previewPath.value = path
  preview.value = null
  previewLoading.value = true
  try {
    preview.value = await readWorkspaceFile(workspaceId.value, path)
  } catch (e) {
    ElMessage.error(e?.message || '读取文件失败')
    previewPath.value = ''
  } finally {
    previewLoading.value = false
  }
}

function closePreview() {
  previewPath.value = ''
  preview.value = null
}

async function onWorkspaceChange() {
  closePreview()
  artifacts.value = []
  activities.value = []
  await Promise.all([loadRoot(), loadArtifacts()])
  if (tab.value === 'activity') await loadActivity()
}

watch(() => props.visible, async (v) => {
  if (!v) return
  if (!workspaces.value.length) {
    try { workspaces.value = await listWorkspaces() || [] } catch (e) { workspaces.value = [] }
  }
  if (props.initialWorkspaceId && !workspaceId.value) {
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
.sh-title b { font-size: 13px; color: var(--dcdr-text-1); }
.sh-sub { font-size: 11px; color: var(--dcdr-text-3); }
.sh-ws {
  margin-left: auto; height: 26px; max-width: 220px; padding: 0 8px; border-radius: 6px;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: 12px;
}
.sh-close {
  flex: none; width: 24px; height: 24px; border: none; border-radius: 6px; cursor: pointer;
  background: transparent; color: var(--dcdr-text-3); font-size: 16px; line-height: 1;
}
.sh-close:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.sh-empty { padding: 40px; text-align: center; font-size: 12px; color: var(--dcdr-text-3); }

.sh-body { flex: 1; display: flex; min-height: 0; }
.sh-col { display: flex; flex-direction: column; min-width: 0; min-height: 0; }
.sh-tree { flex: 1.1; border-right: 1px solid var(--dcdr-border); }
.sh-artifacts { flex: 1; }
.sh-col-head {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px;
  font-family: var(--dcdr-font-mono); font-size: 10px; letter-spacing: 1px; color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
}
.sh-count { margin-left: auto; }
.sh-tree-body, .sh-art-body { flex: 1; overflow: auto; padding: 6px 0; min-height: 0; }
.sh-refresh, .sh-link {
  border: none; background: transparent; cursor: pointer; font-size: 11px; color: var(--dcdr-accent);
  padding: 0 4px;
}
.sh-row { display: flex; align-items: center; gap: 6px; height: 24px; padding-right: 10px; cursor: pointer; font-size: 12px; color: var(--dcdr-text-2); }
.sh-row:hover { background: var(--dcdr-hover); }
.sh-row.dir .sh-name { color: var(--dcdr-text-1); }
.sh-caret { flex: none; width: 10px; color: var(--dcdr-text-3); font-size: 9px; }
.sh-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-size { margin-left: auto; flex: none; font-size: 10px; color: var(--dcdr-text-3); }
.sh-hint { padding: 8px 12px; font-size: 11px; color: var(--dcdr-text-3); }

.sh-art { padding: 8px 12px; border-bottom: 1px solid var(--dcdr-border); }
.sh-art-path {
  display: flex; align-items: center; gap: 6px;
  font-size: 12px; color: var(--dcdr-text-1); min-width: 0;
}
.sh-path-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-art-meta { display: flex; align-items: center; gap: 8px; margin-top: 3px; font-size: 10.5px; color: var(--dcdr-text-3); }
.sh-art-session { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-spacer { flex: 1; }

/* tab: 产物（可导出）/ 最近改动（只读） */
.sh-tabs { display: flex; gap: 2px; padding: 4px 8px 0; border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint); }
.sh-tab {
  border: none; background: transparent; cursor: pointer; padding: 5px 8px; font-size: 11px;
  color: var(--dcdr-text-3); border-bottom: 2px solid transparent;
}
.sh-tab.active { color: var(--dcdr-text-1); border-bottom-color: var(--dcdr-accent); }
.sh-check { display: flex; align-items: center; gap: 4px; cursor: pointer; }
.sh-btn {
  border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: 10.5px; padding: 2px 8px; cursor: pointer;
}
.sh-btn:disabled { opacity: 0.5; cursor: not-allowed; }

/* 最近改动: 按会话分组, 条目点击回到对应会话 */
.sh-act-group { padding: 6px 12px 2px; }
.sh-act-head {
  display: flex; align-items: center; gap: 8px; font-size: 11px; color: var(--dcdr-text-2);
  padding-bottom: 3px;
}
.sh-act-item {
  display: flex; align-items: center; gap: 6px; padding: 2px 0 2px 8px; cursor: pointer;
  font-size: 11.5px; color: var(--dcdr-text-2); border-left: 2px solid var(--dcdr-border);
}
.sh-act-item:hover { background: var(--dcdr-hover); }
.sh-act-type { flex: none; font-size: 10px; padding: 0 4px; border-radius: 4px; background: var(--dcdr-surface-2); color: var(--dcdr-text-3); }
.sh-act-type.added { color: #2e7d32; }
.sh-act-type.deleted { color: #c62828; }
.sh-act-path { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-opid {
  margin-left: auto; flex: none; font-size: 9.5px; color: var(--dcdr-text-3);
  max-width: 96px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}

.sh-preview {
  flex: none; max-height: 45%; display: flex; flex-direction: column;
  border-top: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
}
.sh-preview-head { display: flex; align-items: center; gap: 8px; padding: 6px 12px; font-size: 11px; color: var(--dcdr-text-3); }
.sh-preview-body { overflow: auto; padding: 0 12px 12px; min-height: 0; }
.sh-preview-body pre {
  margin: 0; font-size: 11.5px; line-height: 1.55; color: var(--dcdr-text-1);
  white-space: pre-wrap; word-break: break-all;
}
</style>
