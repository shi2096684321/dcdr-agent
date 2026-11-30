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

    <div v-if="store.open" class="ap-mask" @click.self="store.open = false">
      <aside class="ap-panel">
        <header class="ap-head">
          <div>
            <h3>{{ store.mode === 'list' ? '本会话的产出' : '产物预览' }}</h3>
            <p class="ap-sub">{{ headSub }}</p>
          </div>
          <button class="ap-x" title="关闭" aria-label="关闭" @click="store.open = false">×</button>
        </header>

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
          <div v-if="store.tabs.length" class="ap-tabs">
            <div
              v-for="id in store.tabs"
              :key="id"
              class="ap-tab"
              :class="{ on: id === store.activeId }"
              role="button"
              tabindex="0"
              @click="store.activeId = id"
              @keydown.enter="store.activeId = id"
            >
              <span class="ap-tab-name">{{ nameOfId(id) }}</span>
              <button class="ap-tab-x" type="button" aria-label="关闭标签" @click.stop="store.closeTab(id)">×</button>
            </div>
            <button class="ap-link ap-close-all" type="button" @click="store.closeAll()">全部关闭</button>
          </div>

          <div v-if="store.activeItem" class="ap-toolbar">
            <span class="ap-path" :title="store.activeItem.path">{{ store.activeItem.path }}</span>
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
            <button class="ap-icon" type="button" title="下载原文件" aria-label="下载" @click="download">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
                   stroke-linecap="round" stroke-linejoin="round">
                <path d="M12 4v11" /><path d="M8 11l4 4 4-4" /><path d="M5 19h14" />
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
              @download="downloadItem"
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
import { computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import ArtifactList from '@/components/ArtifactList.vue'
import ArtifactPreview from '@/components/ArtifactPreview.vue'
import { useArtifactStore } from '@/stores/artifacts'
import { extractMessage } from '@/api/http'

const props = defineProps({
  sessionId: { type: String, default: '' }
})

const store = useArtifactStore()

const activeCount = computed(() => store.currentItems.filter((a) => a.active).length)

const headSub = computed(() => {
  const all = store.currentItems
  // 读失败时要说失败：此时清单是空的，说"还没有产出物"是撒谎
  if (store.error) return `读取失败：${store.error}`
  if (store.loading) return '读取中…'
  if (!all.length) return '还没有产出物。模型新建或改动文件后会出现在这里。'
  const c = { added: 0, modified: 0, deleted: 0 }
  for (const a of all) c[a.changeType] = (c[a.changeType] || 0) + 1
  return [c.added && `${c.added} 新增`, c.modified && `${c.modified} 改动`, c.deleted && `${c.deleted} 删除`]
    .filter(Boolean)
    .join(' · ')
})

const canDiff = computed(
  () => !!store.activeItem && store.activeItem.changeType !== 'added' && !store.activeItem.binary
)

function toggle() {
  if (store.open) {
    store.open = false
  } else {
    store.showPanel()
    if (!store.tabs.length) store.showList()
  }
}

function nameOfId(id) {
  const hit = store.currentItems.find((a) => a.id === id)
  return hit ? hit.name : id.split('::').pop()
}

async function downloadItem(item) {
  try {
    await store.download(item)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '下载失败')
  }
}

function download() {
  if (store.activeItem) downloadItem(store.activeItem)
}

// 会话切换时对齐 store（面板常驻在输入框上方，切会话不会重新挂载）
watch(() => props.sessionId, (id) => store.setSession(id || ''), { immediate: true })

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

.ap-head {
  flex: 0 0 auto;
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 14px 16px 12px;
  border-bottom: 1px solid var(--dcdr-border);
}

.ap-head h3 { margin: 0; font-size: var(--dcdr-fs-md); font-weight: 500; }
.ap-sub { margin: 2px 0 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }

.ap-x {
  margin-left: auto;
  width: 26px;
  height: 26px;
  border: 0;
  border-radius: 7px;
  background: transparent;
  color: var(--dcdr-text-2);
  font-size: 18px;
  line-height: 1;
  cursor: pointer;
}

.ap-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.ap-tabs {
  flex: 0 0 auto;
  display: flex;
  align-items: stretch;
  height: 38px;
  border-bottom: 1px solid var(--dcdr-border);
  overflow-x: auto;
  scrollbar-width: none;
}

.ap-tabs::-webkit-scrollbar { display: none; }

.ap-tab {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 0 8px 0 12px;
  max-width: 200px;
  border-right: 1px solid var(--dcdr-border);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  cursor: pointer;
  white-space: nowrap;
  position: relative;
}

.ap-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.ap-tab.on { background: var(--dcdr-bg-subtle); color: var(--dcdr-text-1); }
.ap-tab.on::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: -1px;
  height: 2px;
  background: var(--dcdr-accent);
}

.ap-tab-name { overflow: hidden; text-overflow: ellipsis; max-width: 140px; }

.ap-tab-x {
  width: 17px;
  height: 17px;
  flex: 0 0 17px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--dcdr-text-3);
  cursor: pointer;
  line-height: 1;
}

.ap-tab-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.ap-close-all { margin-left: auto; padding: 0 10px; align-self: center; }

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
