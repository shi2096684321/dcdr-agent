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
        <button class="sh-close" type="button" title="关闭" @click="close">×</button>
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

        <!-- 产物：跨会话聚合 added && 未撤回。没有撤回入口 —— 跨会话撤回会遇到"谁撤谁" -->
        <div class="sh-col sh-artifacts">
          <div class="sh-col-head">
            <span>产物（最近 {{ days }} 天）</span>
            <span class="sh-count">{{ artifacts.length }}</span>
          </div>
          <div class="sh-art-body">
            <div v-if="!artifacts.length" class="sh-hint">这个空间还没有产物。产物 = 会话里新建且未撤回的文件。</div>
            <div v-for="(a, i) in artifacts" :key="a.sessionId + '_' + a.path + '_' + i" class="sh-art">
              <div class="sh-art-path" :title="a.path">{{ a.path }}</div>
              <div class="sh-art-meta">
                <span class="sh-art-session" :title="a.sessionTitle">{{ a.sessionTitle }}</span>
                <span class="mono">{{ formatTime(a.createdAt) }}</span>
                <span class="sh-spacer"></span>
                <button class="sh-link" type="button" @click="openPreview(a.path)">预览</button>
                <button class="sh-link" type="button" @click="$emit('open-session', a.sessionId)">打开会话</button>
              </div>
            </div>
          </div>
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
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  listWorkspaces,
  getWorkspaceTree,
  getWorkspaceArtifacts,
  readWorkspaceFile
} from '@/api/workspaces'

const props = defineProps({
  visible: { type: Boolean, default: false },
  /** 从空间视图打开时带上当前会话的空间：少一次手动选择 */
  initialWorkspaceId: { type: String, default: '' }
})
const emit = defineEmits(['update:visible', 'open-session'])

const workspaces = ref([])
const workspaceId = ref('')
const days = 30

/** 已展开的目录 + 每个目录的子项缓存（懒加载：展开一层查一层） */
const expanded = ref(new Set())
const children = ref({})       // path -> Node[]
const treeTruncated = ref(false)
const treeLoading = ref(false)

const artifacts = ref([])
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
  await Promise.all([loadRoot(), loadArtifacts()])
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
.sh-art-path { font-size: 12px; color: var(--dcdr-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-art-meta { display: flex; align-items: center; gap: 8px; margin-top: 3px; font-size: 10.5px; color: var(--dcdr-text-3); }
.sh-art-session { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sh-spacer { flex: 1; }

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
