<template>
  <!--
    会话内的空间状态（V4.0 交互重构）。
    <p><b>已绑定 = 只读徽标</b>：空间是对话的容器，绑哪个目录在创建对话时就定了，
    进入对话后再看到"设置/解绑"会让人以为能在这里改；要换目录就新建一个对话。
    <p><b>未绑定 = 唯一的例外</b>：存量工作会话（升级前建的、或空间被移除的）需要一个落点，
    否则它们永远没有文件能力。这里只提供"选一个已有空间"，不提供档位/命令等设置。
  -->
  <div v-if="sessionId" class="ws-bar">
    <span v-if="current" class="ws-badge" :title="current.rootPath">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
        <path d="M3.5 7.2c0-.9.7-1.6 1.6-1.6h4l2 2.2h7.8c.9 0 1.6.7 1.6 1.6v9c0 .9-.7 1.6-1.6 1.6H5.1c-.9 0-1.6-.7-1.6-1.6V7.2z"/>
      </svg>
      <span class="ws-name">{{ current.name }}</span>
      <span class="ws-level" :class="'lv-' + current.accessLevel">{{ levelLabel(current.accessLevel) }}</span>
      <!-- 命令状态必须常驻可见："改动 N" 能撤回、"命令"撤不回 -->
      <span v-if="execActive" class="ws-exec" title="本空间允许模型执行命令（不可撤回）">可执行</span>
    </span>

    <button v-else-if="!loaded" class="ws-badge" type="button" disabled>加载空间…</button>
    <button v-else class="ws-badge ws-badge-action" type="button" @click="pickerOpen = true"
            title="本会话还没有空间：选择一个目录后才能读写文件">
      {{ orphan ? '空间已移除 · 重新选择' : '未选空间 · 选择空间' }}
    </button>

    <!-- 选择弹窗：只选，不设置 -->
    <div v-if="pickerOpen" class="ws-mask" @click.self="pickerOpen = false">
      <div class="ws-dialog" role="dialog" aria-label="选择空间">
        <div class="ws-dialog-head">
          <h3>选择空间</h3>
          <button class="ws-close" type="button" @click="pickerOpen = false" aria-label="关闭">×</button>
        </div>
        <p class="ws-tip">
          选定后本对话就在这个目录里干活。空间由侧栏管理：档位、命令开关在空间组头的「⋯」里设置。
        </p>
        <div class="ws-list">
          <button v-for="w in workspaces" :key="w.id" class="ws-item" type="button" @click="bind(w)">
            <span class="ws-item-main">
              <span class="ws-item-name">{{ w.name }}</span>
              <span class="ws-item-path mono">{{ w.rootPath }}</span>
            </span>
            <span class="ws-level" :class="'lv-' + w.accessLevel">{{ levelLabel(w.accessLevel) }}</span>
          </button>
          <div v-if="!workspaces.length" class="ws-empty">还没有空间。先新建一个空间，再来这里选择。</div>
        </div>
        <div class="ws-actions">
          <button class="ws-primary" type="button" @click="openCreate">新建空间</button>
        </div>
      </div>
    </div>

    <WorkspaceCreateDialog v-model:visible="createOpen" @created="onCreated" />
  </div>
</template>

<script setup>
/**
 * 会话内的空间徽标（只读）+ 未绑定时的选择入口。
 *
 * <p>workspaceId 只从会话读、绝不来自模型参数；选择动作走现有的
 * `PUT /api/sessions/{id}/workspace`，没有新增契约。
 */
import { computed, defineAsyncComponent, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { bindWorkspace, getSession, listWorkspaces } from '@/api'

/** 新建空间面板按需加载：多数会话已有空间，这段代码首屏用不到 */
const WorkspaceCreateDialog = defineAsyncComponent(() => import('@/components/WorkspaceCreateDialog.vue'))

const props = defineProps({
  sessionId: { type: String, default: '' },
  /** 空间容器改动版本号：组头改档位/命令开关后父组件 +1，徽标据此重拉（否则要切会话才更新） */
  refreshKey: { type: Number, default: 0 }
})

/**
 * bound:   绑定成功，父组件据此更新会话列表里的 workspaceId（侧栏分组依赖它）
 * created: 在"选择空间"弹窗里新建了空间，父组件要把新空间插进侧栏列表 ——
 *          否则侧栏不会出现这个新组，要刷新页面才看得到
 */
const emit = defineEmits(['bound', 'created'])

const workspaces = ref([])
const boundId = ref('')
const loaded = ref(false)
const pickerOpen = ref(false)
const createOpen = ref(false)

const current = computed(() => workspaces.value.find((w) => w.id === boundId.value) || null)
/** 绑着一个列表里不存在的空间：说明空间被移除了，文案不能还说"未选空间" */
const orphan = computed(() => !!boundId.value && !current.value)

const levelLabel = (lv) => ({ READ: '只读', WRITE: '可写', FULL: '可写可删' }[lv] || lv)

const execActive = computed(() =>
  !!current.value && !!current.value.execEnabled && current.value.accessLevel !== 'READ'
)

async function load() {
  if (!props.sessionId) {
    workspaces.value = []
    boundId.value = ''
    loaded.value = true
    return
  }
  try {
    const [list, session] = await Promise.all([listWorkspaces(), getSession(props.sessionId)])
    workspaces.value = list || []
    boundId.value = session?.workspaceId || ''
  } catch (e) {
    workspaces.value = []
    boundId.value = ''
  } finally {
    loaded.value = true
  }
}

/** 空间列表变化时（例如刚在组头改了档位），重新拉一次以反映到徽标 */
async function refreshWorkspaces() {
  try {
    workspaces.value = (await listWorkspaces()) || []
  } catch (e) {
    // 拉不到就保留旧值：徽标短暂过期好过整块消失
  }
}

async function bind(w) {
  if (!props.sessionId || !w) return
  try {
    await bindWorkspace(props.sessionId, w.id)
    boundId.value = w.id
    pickerOpen.value = false
    emit('bound', { sessionId: props.sessionId, workspaceId: w.id })
    ElMessage.success(`已绑定到「${w.name}」`)
  } catch (e) {
    ElMessage.error(e?.message || '绑定失败')
  }
}

function openCreate() {
  createOpen.value = true
}

/** 新建成功后直接绑到当前会话：用户的意图是"我要在这个新目录里干活" */
async function onCreated(w) {
  pickerOpen.value = false
  emit('created', w)
  await refreshWorkspaces()
  await bind(w)
}

onMounted(load)
watch(() => props.sessionId, load)
watch(() => props.refreshKey, refreshWorkspaces)
</script>

<style scoped>
/* 与输入框同列缩进：旧选择器也是这个 padding，删掉会让徽标贴到框边 */
.ws-bar { display: flex; align-items: center; gap: 4px; padding: 0 28px 8px; }
.ws-badge {
  display: inline-flex; align-items: center; gap: 6px; height: 28px; padding: 0 10px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); font-weight: 500;
}
.ws-badge svg { width: 14px; height: 14px; }
.ws-badge[disabled] { opacity: .6; }
/* 只有"未绑定"这一种状态可点，视觉上也要与只读徽标区分开 */
.ws-badge-action { cursor: pointer; border-style: dashed; }
.ws-badge-action:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.ws-name { max-width: 180px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.ws-level {
  padding: 1px 7px; border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-2xs);
  background: var(--dcdr-hover); color: var(--dcdr-text-2);
}
.ws-level.lv-WRITE { color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.ws-level.lv-FULL { color: var(--dcdr-warning); background: var(--dcdr-hover); }
.ws-exec {
  padding: 1px 7px; border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-warning); background: var(--dcdr-hover);
}

.ws-mask {
  position: fixed; inset: 0; background: rgba(3, 5, 12, .6);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.ws-dialog {
  width: 520px; max-height: 80vh; overflow: auto;
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  box-shadow: var(--dcdr-shadow-pop);
  padding: 20px;
}
.ws-dialog-head { display: flex; align-items: center; justify-content: space-between; }
.ws-dialog-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.ws-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.ws-close:hover { color: var(--dcdr-text-1); }
.ws-tip { margin: 8px 0 14px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); line-height: 1.6; }

.ws-list { display: flex; flex-direction: column; gap: 8px; }
.ws-item {
  display: flex; align-items: center; justify-content: space-between; gap: 8px;
  padding: 8px 10px; border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-2);
  cursor: pointer; text-align: left;
}
.ws-item:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.ws-item-main { display: flex; flex-direction: column; gap: 2px; min-width: 0; flex: 1; }
.ws-item-name { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.ws-item-path { font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ws-empty { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); padding: 6px 2px; }

.ws-actions { display: flex; justify-content: flex-end; margin-top: 14px; }
.ws-primary {
  height: 30px; padding: 0 14px; border-radius: 6px; border: none;
  background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse);
  font-size: var(--dcdr-fs-xs); font-weight: 600; cursor: pointer;
}
</style>
