<template>
  <div v-if="sessionId" class="ap-bar">
    <button
      class="ap-trigger"
      :class="{ active: store.open, idle: !activeCount }"
      :title="activeCount ? `本会话有 ${activeCount} 个产出物` : '本会话还没有产出物'"
      @click="toggle"
    >
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
           stroke-linecap="round" stroke-linejoin="round">
        <rect x="3" y="4" width="18" height="16" rx="2" /><path d="M3 9h18" /><path d="M9 4v16" />
      </svg>
      <span>产物</span>
      <span v-if="activeCount" class="ap-trigger-count">{{ activeCount }}</span>
    </button>

    <div v-if="store.open" class="ap-mask" :class="{ docked: dockOpen }" @click.self="store.open = false">
      <ArtifactDockResizer
        v-if="dockOpen"
        :width="dockWidth"
        :min="dockMin"
        :max="dockMax"
        @resize="setDockWidth"
      />
      <aside ref="panelEl" class="ap-panel" tabindex="-1">
        <!-- 完整清单 -->
        <ArtifactList
          v-if="store.mode === 'list'"
          :items="store.currentItems"
          :active-id="store.activeId || ''"
          :reverted="store.reverted"
          :can-back="store.tabs.length > 0"
          @select="store.openArtifact($event)"
          @back="store.mode = 'preview'"
        />

        <!-- 预览 -->
        <template v-else>
          <ArtifactTabs
            :ids="store.tabs"
            :active-id="store.activeId || ''"
            :items="store.currentItems"
            @select="store.activeId = $event"
            @close="store.closeTab($event)"
            @close-all="store.closeAll()"
          />

          <div v-if="store.activeItem" class="ap-toolbar">
            <span v-if="showActivePath" class="ap-path" :title="store.activeItem.path">{{ store.activeItem.path }}</span>
            <div v-if="canDiff" class="ap-seg">
              <button type="button" :class="{ on: store.contentView === 'diff' }" @click="store.contentView = 'diff'">改动</button>
              <button
                type="button"
                :class="{ on: store.contentView === 'full' }"
                :disabled="store.activeItem.changeType === 'deleted'"
                @click="store.contentView = 'full'"
              >全文</button>
            </div>
            <span v-if="store.isReverted(store.activeItem.id)" class="ap-reverted">这次改动已撤销</span>
            <span class="ap-grow"></span>
            <!-- 已删除的文件既没有字节也没有目录，两个动作都置灰 -->
            <button
              class="ap-icon"
              type="button"
              :title="openHint"
              aria-label="在新窗口打开"
              :disabled="store.activeItem.changeType === 'deleted'"
              @click="openInNewWindow"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
                   stroke-linecap="round" stroke-linejoin="round">
                <path d="M14 4h6v6" /><path d="M20 4l-9 9" /><path d="M18 13v6H5V6h6" />
              </svg>
            </button>
            <button
              class="ap-icon"
              type="button"
              :title="store.activeItem.changeType === 'deleted' ? '文件已删除，没有所在文件夹' : '打开文件所在文件夹'"
              aria-label="打开文件所在文件夹"
              :disabled="store.activeItem.changeType === 'deleted'"
              @click="revealInFolder"
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
                   stroke-linecap="round" stroke-linejoin="round">
                <path d="M3.6 7.4C3.6 6.2 4.6 5.2 5.8 5.2H9.4L11.2 7.2H18.2C19.4 7.2 20.4 8.2 20.4 9.4V17.4C20.4 18.6 19.4 19.6 18.2 19.6H5.8C4.6 19.6 3.6 18.6 3.6 17.4V7.4Z" />
              </svg>
            </button>
          </div>

          <div class="ap-body">
            <ArtifactPreview
              v-if="store.activeItem"
              :item="store.activeItem"
              :session-id="sessionId"
              :content-view="store.contentView"
              :diff-mode="store.diffMode"
              @update:content-view="store.contentView = $event"
              @update:diff-mode="store.diffMode = $event"
            />
            <div v-else class="ap-empty">
              <p>还没有打开任何产物。</p>
              <button type="button" class="ap-link" @click="store.showList()">从列表里挑一个</button>
            </div>
          </div>
        </template>
      </aside>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import ArtifactList from '@/components/ArtifactList.vue'
import ArtifactPreview from '@/components/ArtifactPreview.vue'
import ArtifactTabs from '@/components/ArtifactTabs.vue'
import ArtifactDockResizer from '@/components/ArtifactDockResizer.vue'
import { useArtifactStore } from '@/stores/artifacts'
import { useArtifactDock } from '@/composables/useArtifactDock'
import { useArtifactFileActions } from '@/composables/useArtifactFileActions'
import { kindOf, mimeOf } from '@/utils/artifact'

const props = defineProps({
  sessionId: { type: String, default: '' }
})

const store = useArtifactStore()
const panelEl = ref(null)
const {
  dockOpen,
  width: dockWidth,
  minWidth: dockMin,
  maxWidth: dockMax,
  setWidth: setDockWidth
} = useArtifactDock(computed(() => store.open))

const activeCount = computed(() => store.currentItems.filter((a) => a.active).length)

const canDiff = computed(
  () => !!store.activeItem && store.activeItem.changeType !== 'added' && !store.activeItem.binary
)

/** tab 已经显示文件名；路径没有目录信息时不再重复一遍 */
const showActivePath = computed(() => {
  const path = store.activeItem?.path || ''
  return path.includes('/') || path.includes('\\')
})

/**
 * 没有可渲染 MIME 的类型（Office / 压缩包 / 音视频）点了不会开窗口，而是直接下载，
 * tooltip 先说清楚，免得用户以为按钮坏了。
 */
const openHint = computed(() => {
  const item = store.activeItem
  if (!item) return '在新窗口打开'
  if (item.changeType === 'deleted') return '文件已删除，无法打开'
  if (kindOf(item.path) === 'html' || mimeOf(item.path)) return '在新窗口打开'
  return '浏览器无法预览该格式，将直接下载'
})

function toggle() {
  if (store.open) {
    store.open = false
  } else {
    store.showPanel()
    if (!store.tabs.length) store.showList()
  }
}

/**
 * Esc 关闭。
 * <p>监听挂在 document 上而不是面板元素上：抽屉打开时焦点还在输入框里，
 * 只绑在 aside 上按 Esc 根本不会冒泡过来 —— 而那正是用户会按 Esc 的时刻。
 */
function onKeydown(e) {
  if (e.key === 'Escape' && store.open) {
    e.stopPropagation()
    store.open = false
  }
}

const { openInNewWindow, revealInFolder } = useArtifactFileActions(() => {
  const item = store.activeItem
  if (!item || item.changeType === 'deleted') return null
  const { workspaceId, path } = store.locate(item.id)
  return workspaceId ? { item, workspaceId, path } : null
})

// 会话切换时对齐 store（面板常驻在输入框上方，切会话不会重新挂载）
watch(() => props.sessionId, (id) => store.setSession(id || ''), { immediate: true })

watch(
  () => store.open,
  async (v) => {
    if (!v) {
      document.removeEventListener('keydown', onKeydown)
      return
    }
    document.addEventListener('keydown', onKeydown)
    // 停靠模式下不抢焦点：用户还要接着在对话里输入；遮罩模式才把焦点移进抽屉
    if (dockOpen.value) return
    await nextTick()
    panelEl.value?.focus()
  }
)

onBeforeUnmount(() => document.removeEventListener('keydown', onKeydown))

defineExpose({
  /** 流式结束后由 ChatInputBox 调用：这一轮可能刚产出/改动过文件 */
  refresh() {
    if (props.sessionId) store.load(props.sessionId, { force: true })
  }
})
</script>

<style scoped>
.ap-bar { display: inline-flex; }

.ap-trigger {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: 7px;
  background: transparent;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
}

.ap-trigger:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); background: var(--dcdr-hover); }
.ap-trigger.active { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.ap-trigger.idle { color: var(--dcdr-text-3); }
.ap-trigger svg { width: 14px; height: 14px; }

.ap-trigger-count {
  min-width: 16px;
  height: 16px;
  line-height: 16px;
  padding: 0 4px;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-2xs);
  text-align: center;
}

.ap-mask {
  position: fixed;
  inset: 0;
  z-index: var(--dcdr-z-modal);
  background: var(--dcdr-mask);
  display: flex;
  justify-content: flex-end;
}

.ap-panel {
  width: min(760px, 92vw);
  height: 100%;
  display: flex;
  flex-direction: column;
  background: var(--dcdr-bg-subtle);
  border-left: 1px solid var(--dcdr-border-strong);
  box-shadow: var(--dcdr-shadow-pop);
}

/* 打开时把焦点移进抽屉（键盘可达性），但这圈 outline 只会在面板边缘画一整圈，
   对"我进来了"没有提示作用，等于噪音 */
.ap-panel:focus { outline: none; }

.ap-toolbar {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 8px;
  height: 38px;
  padding: 0 12px;
  border-bottom: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
}

.ap-path {
  font-family: var(--dcdr-font-mono);
  color: var(--dcdr-text-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 46%;
}

.ap-grow { flex: 1; }
.ap-reverted { color: var(--dcdr-text-3); }

.ap-seg {
  display: inline-flex;
  border: 1px solid var(--dcdr-border);
  border-radius: 7px;
  overflow: hidden;
  height: 24px;
}

.ap-seg button {
  border: 0;
  background: transparent;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  padding: 0 9px;
  cursor: pointer;
}

.ap-seg button.on { background: var(--dcdr-active); color: var(--dcdr-accent); }
.ap-seg button:disabled { opacity: 0.45; cursor: default; }

.ap-icon {
  width: 26px;
  height: 26px;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--dcdr-text-2);
  display: grid;
  place-items: center;
  cursor: pointer;
}

.ap-icon:hover { background: var(--dcdr-hover); border-color: var(--dcdr-border); color: var(--dcdr-text-1); }
.ap-icon:disabled { opacity: 0.4; cursor: default; }
.ap-icon:disabled:hover { background: transparent; border-color: transparent; color: var(--dcdr-text-2); }
.ap-icon svg { width: 14px; height: 14px; }

.ap-body { flex: 1; min-height: 0; overflow: auto; display: flex; flex-direction: column; }
.ap-body > * { flex: 1 0 auto; }

.ap-empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-sm);
}

.ap-link {
  border: 0;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
  padding: 2px 4px;
  border-radius: 6px;
}

.ap-link:hover { background: var(--dcdr-accent-wash); }
</style>
