<template>
  <div class="st-col">
    <div class="st-col-head">
      <span>目录</span>
      <button class="st-refresh" type="button" @click="reload">刷新</button>
    </div>
    <div class="st-body">
      <div v-if="loading" class="st-hint">读取中…</div>
      <div
        v-for="row in rows"
        :key="row.path"
        class="st-row"
        :class="{ dir: row.dir }"
        :style="{ paddingLeft: 8 + row.depth * 14 + 'px' }"
        @click="onRowClick(row)"
      >
        <span class="st-caret">{{ row.dir ? (expanded.has(row.path) ? '▾' : '▸') : '' }}</span>
        <span class="st-name" :title="row.path">{{ row.name }}</span>
        <span v-if="!row.dir" class="st-size">{{ fmtBytes(row.size) }}</span>
      </div>
      <div v-if="!loading && !rows.length" class="st-hint">空目录</div>
      <div v-if="truncated" class="st-hint">条目过多，只显示前 500 项</div>
    </div>
  </div>
</template>

<script setup>
import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getWorkspaceTree } from '@/api/workspaces'
import { fmtBytes } from '@/utils/format'

/**
 * 空间首页的目录树。
 *
 * <p>从 SpaceHomePanel 拆出来的：那个文件已经贴着 4.1 的组件行数上限，而树的展开状态、
 * 逐层懒加载、摊平渲染是一整套自洽的逻辑，放在页面里只是让页面更长。
 *
 * <p>为什么摊平而不是递归组件：树只有两层状态（展开集合 + 子项缓存），摊平后模板里没有递归，
 * 也不会有"递归组件里请求失败不知道挂在哪一层"的问题。
 */
const props = defineProps({
  workspaceId: { type: String, default: '' }
})

const emit = defineEmits(['open-file'])

const expanded = ref(new Set())
/** path -> Node[]，懒加载：展开一层查一层 */
const children = ref({})
const truncated = ref(false)
const loading = ref(false)
const rows = ref([])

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
  rows.value = out
}

async function fetchDir(path) {
  const res = await getWorkspaceTree(props.workspaceId, path)
  children.value = { ...children.value, [path]: res?.entries || [] }
  if (path === '' && res?.truncated) truncated.value = true
}

async function reload() {
  if (!props.workspaceId) return
  loading.value = true
  try {
    children.value = {}
    expanded.value = new Set()
    truncated.value = false
    rows.value = []
    await fetchDir('')
    rebuildRows()
  } catch (e) {
    ElMessage.error(e?.message || '读取目录失败')
  } finally {
    loading.value = false
  }
}

async function onRowClick(row) {
  if (!row.dir) {
    emit('open-file', row.path)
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

// 换空间才重拉；同一空间重复打开复用已有缓存（目录可能已变，用户有「刷新」）
watch(() => props.workspaceId, (id) => { if (id) reload() }, { immediate: true })

defineExpose({ reload })
</script>

<style scoped>
.st-col {
  flex: 1.1;
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-right: 1px solid var(--dcdr-border);
}

.st-col-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border);
}

.st-refresh {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-2xs);
  font-family: inherit;
  cursor: pointer;
  padding: 0;
}

.st-body { flex: 1; overflow: auto; padding: 6px 0; min-height: 0; }

.st-row {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 24px;
  padding-right: 10px;
  cursor: pointer;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}

.st-row:hover { background: var(--dcdr-hover); }
.st-row.dir .st-name { color: var(--dcdr-text-1); }
.st-caret { flex: none; width: 10px; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-2xs); }
.st-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.st-size { margin-left: auto; flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.st-hint { padding: 8px 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
</style>
