<template>
  <!--
    空间设置（V4.0 交互重构）。
    与旧 WorkspaceSelector 的区别：这里只作用于「一个已存在的空间」，不负责选择、也不负责新建 ——
    空间是对话的容器，设置属于容器本身，因此入口从「会话输入框」移到了「侧栏空间组头」。
  -->
  <div v-if="visible && workspace" class="ws-mask" @click.self="close">
    <div class="ws-dialog" role="dialog" aria-label="空间设置">
      <div class="ws-dialog-head">
        <h3>空间设置</h3>
        <button class="ws-close" type="button" @click="close" aria-label="关闭">×</button>
      </div>

      <div class="ws-head">
        <span class="ws-head-name">{{ workspace.name }}</span>
        <span class="ws-level" :class="'lv-' + workspace.accessLevel">{{ levelLabel(workspace.accessLevel) }}</span>
        <span v-if="execActive" class="ws-exec">可执行</span>
      </div>
      <div class="ws-head-path mono" :title="workspace.rootPath">{{ workspace.rootPath }}</div>

      <p class="ws-tip">
        这里的设置作用于<b>整个空间</b>：该空间下的所有对话共用这个目录与这份授权。
      </p>

      <div class="ws-row">
        <span class="ws-row-label">文件权限</span>
        <select class="ws-select" :value="workspace.accessLevel" :disabled="busy" @change="changeLevel($event.target.value)">
          <option value="READ">只读（list / read / search）</option>
          <option value="WRITE">可写（+ write / edit）</option>
          <option value="FULL">可写可删（+ delete）</option>
        </select>
      </div>

      <!-- 部署方未提供命令能力时整行不渲染：一个永远开不了的开关只会让用户反复尝试 -->
      <div v-if="workspace.execAvailable" class="ws-row">
        <span class="ws-row-label">允许执行命令</span>
        <label class="ws-toggle" :class="{ off: workspace.accessLevel === 'READ' }"
               :title="workspace.accessLevel === 'READ' ? '命令执行要求至少可写档；请先把权限提到可写' : '允许模型在该目录执行命令（不可撤回）'">
          <input type="checkbox" :checked="!!workspace.execEnabled && workspace.accessLevel !== 'READ'"
                 :disabled="workspace.accessLevel === 'READ' || busy" @change="toggleExec($event)" />
          <span>{{ workspace.execEnabled ? '已开启' : '已关闭' }}</span>
        </label>
      </div>

      <!-- 审批开关只在"命令已开"时出现：命令没开时它没有意义，摆出来只会让人以为哪里没配对 -->
      <div v-if="workspace.execAvailable && workspace.execEnabled && workspace.accessLevel !== 'READ'" class="ws-row">
        <span class="ws-row-label">执行前确认</span>
        <label class="ws-toggle" title="执行命令前先请你确认；关闭后命令直接执行（仍受黑名单、超时与审计约束）">
          <input type="checkbox" :checked="workspace.execRequireApproval !== false" :disabled="busy"
                 @change="toggleApproval($event)" />
          <span>{{ workspace.execRequireApproval !== false ? '需确认' : '直接执行' }}</span>
        </label>
      </div>

      <p v-if="!workspace.execAvailable" class="ws-hint">
        部署方未启用命令执行（<span class="mono">agent.workspace.exec.enabled=false</span>），
        本部署的任何空间都不能运行命令。
      </p>

      <div class="ws-actions">
        <button class="ws-ghost" type="button" @click="emit('open-home', workspace.id)">打开空间主页</button>
        <button class="ws-danger" type="button" :disabled="busy" @click="remove">移除空间</button>
      </div>

      <p class="ws-hint">
        移除空间只解除关联，<b>不会删除磁盘上的任何文件</b>。
        <template v-if="sessionCount > 0">该空间下的 <b>{{ sessionCount }}</b> 个对话会变成「未选空间」，仍可继续聊天，只是没有文件能力。</template>
      </p>
    </div>
  </div>
</template>

<script setup>
/**
 * 空间设置弹窗：档位 / 命令 / 审批 / 移除。
 *
 * <p>所有改动<b>即时生效</b>（直接 PATCH 后端），沿用旧选择器的交互口径 ——
 * 这里没有"保存"按钮：档位与命令开关本来就是下一轮对话才读取的状态，
 * 多一个保存步骤只会让用户以为改了没生效。
 */
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { updateWorkspace, deleteWorkspace } from '@/api'

const props = defineProps({
  visible: { type: Boolean, default: false },
  /** 当前正在设置的空间（DTO） */
  workspace: { type: Object, default: null },
  /** 该空间下还有多少个对话：移除前用来把影响说清楚 */
  sessionCount: { type: Number, default: 0 }
})

const emit = defineEmits(['update:visible', 'updated', 'removed', 'open-home'])

const busy = ref(false)

const levelLabel = (lv) => ({ READ: '只读', WRITE: '可写', FULL: '可写可删' }[lv] || lv)

/** 命令能力是否真的生效：空间开了开关 **且** 档位至少可写（READ + 命令是假的只读） */
const execActive = computed(() =>
  !!props.workspace && !!props.workspace.execEnabled && props.workspace.accessLevel !== 'READ'
)

function close() {
  emit('update:visible', false)
}

async function changeLevel(level) {
  const w = props.workspace
  if (!w || level === w.accessLevel) return
  if (level === 'FULL') {
    try {
      await ElMessageBox.confirm(
        '该空间的模型将可以删除此目录下的文件（删除会先移入回收区，可撤销）。确定升到此档位吗？',
        '授予删除权限', { type: 'warning' }
      )
    } catch (e) {
      return
    }
  }
  const payload = { accessLevel: level }
  if (level === 'READ' && w.execEnabled) {
    // 后端对"开着命令降只读"会 400（命令等效于写权限）；先问清楚再一起改，别让用户点了没反应
    try {
      await ElMessageBox.confirm(
        '降为只读会同时关闭「允许执行命令」—— 命令能在目录里写任意文件，与只读档冲突。继续吗？',
        '降为只读', { type: 'warning' }
      )
    } catch (e) {
      return
    }
    payload.execEnabled = false
  }
  busy.value = true
  try {
    const updated = await updateWorkspace(w.id, payload)
    emit('updated', updated)
    ElMessage.success('权限已更新，下一轮对话生效')
  } catch (e) {
    ElMessage.error(e?.message || '更新失败')
  } finally {
    busy.value = false
  }
}

/** 打开命令执行：必须当面确认「不可撤回」，这句话放在点开关的这一刻才有用 */
async function toggleExec(event) {
  const w = props.workspace
  if (!w) return
  const next = !!event.target.checked
  if (next) {
    try {
      await ElMessageBox.confirm(
        '模型将可以在该目录里运行命令（构建、测试、git 等）。'
        + '命令能写任意文件、访问网络，且造成的改动不进回收区、无法撤回 —— 这与文件修改不同。确定允许吗？',
        '允许执行命令', { type: 'warning', confirmButtonText: '允许执行' }
      )
    } catch (e) {
      event.target.checked = !!w.execEnabled
      return
    }
  }
  busy.value = true
  try {
    const updated = await updateWorkspace(w.id, { execEnabled: next })
    emit('updated', updated)
    ElMessage.success(next ? '已允许执行命令，下一轮对话生效' : '已关闭命令执行')
  } catch (e) {
    event.target.checked = !!w.execEnabled
    ElMessage.error(e?.message || '更新失败')
  } finally {
    busy.value = false
  }
}

/** 关闭「执行前确认」是降低安全等级的方向，必须确认一次 */
async function toggleApproval(event) {
  const w = props.workspace
  if (!w) return
  const next = !!event.target.checked
  if (!next) {
    try {
      await ElMessageBox.confirm(
        '关闭后命令将直接执行，不再逐条询问（仍受黑名单、超时与审计约束）。'
        + '只建议在完全信任、且命令可重跑的目录里关闭。确定关闭吗？',
        '关闭执行前确认', { type: 'warning', confirmButtonText: '关闭确认' }
      )
    } catch (e) {
      event.target.checked = w.execRequireApproval !== false
      return
    }
  }
  busy.value = true
  try {
    const updated = await updateWorkspace(w.id, { execRequireApproval: next })
    emit('updated', updated)
    ElMessage.success(next ? '已开启执行前确认' : '已关闭执行前确认，命令将直接执行')
  } catch (e) {
    event.target.checked = w.execRequireApproval !== false
    ElMessage.error(e?.message || '更新失败')
  } finally {
    busy.value = false
  }
}

async function remove() {
  const w = props.workspace
  if (!w) return
  try {
    await ElMessageBox.confirm(
      `移除空间「${w.name}」只会解除关联，不会删除磁盘上的任何文件。`
      + (props.sessionCount > 0 ? `该空间下的 ${props.sessionCount} 个对话会变成「未选空间」。` : '')
      + '继续吗？',
      '移除空间', { type: 'warning' }
    )
  } catch (e) {
    return
  }
  busy.value = true
  try {
    await deleteWorkspace(w.id)
    emit('removed', w.id)
    close()
    ElMessage.success('已移除空间（磁盘文件未改动）')
  } catch (e) {
    ElMessage.error(e?.message || '移除失败')
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
/* 配色一律走 theme.css 的设计令牌，不写 hex、不写 fallback */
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

.ws-head { display: flex; align-items: center; gap: 8px; margin-top: 12px; }
.ws-head-name { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); font-weight: 600; }
.ws-head-path { margin-top: 4px; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-text-3); word-break: break-all; }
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

.ws-tip { margin: 12px 0 14px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); line-height: 1.6; }
.ws-tip b { color: var(--dcdr-text-1); }

.ws-row {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 8px 0; border-top: 1px solid var(--dcdr-border);
}
.ws-row-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); white-space: nowrap; }
.ws-select {
  border: 1px solid var(--dcdr-border); border-radius: 6px; padding: 4px 6px; font-size: var(--dcdr-fs-xs);
  background: var(--dcdr-surface-2); color: var(--dcdr-text-1); max-width: 260px;
}
.ws-select:focus { border-color: var(--dcdr-accent-line); outline: none; }
.ws-toggle {
  display: inline-flex; align-items: center; gap: 6px; font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2); cursor: pointer; white-space: nowrap; user-select: none;
}
.ws-toggle input { cursor: pointer; accent-color: var(--dcdr-accent); }
.ws-toggle.off { color: var(--dcdr-text-3); cursor: not-allowed; }
.ws-toggle.off input { cursor: not-allowed; }

.ws-actions { display: flex; gap: 8px; margin-top: 16px; }
.ws-ghost, .ws-danger {
  height: 30px; padding: 0 12px; border-radius: 6px; font-size: var(--dcdr-fs-xs); cursor: pointer;
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2); color: var(--dcdr-text-2);
}
.ws-ghost:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); }
.ws-danger { margin-left: auto; color: var(--dcdr-danger); border-color: var(--dcdr-border); }
.ws-danger:hover { border-color: var(--dcdr-danger); }
.ws-danger:disabled, .ws-ghost:disabled { opacity: .6; cursor: default; }

.ws-hint { margin: 10px 0 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); line-height: 1.6; }
.ws-hint b { color: var(--dcdr-text-2); }
</style>
