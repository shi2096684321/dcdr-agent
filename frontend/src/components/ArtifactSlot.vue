<template>
  <div v-if="shown.items.length" class="as-slot">
    <div class="as-head">
      <span class="as-title">{{ shown.exact ? '本轮产出' : '本会话产出' }}</span>
      <span v-if="counts.added" class="as-pill">{{ counts.added }} 新增</span>
      <span v-if="counts.modified" class="as-pill">{{ counts.modified }} 改动</span>
      <span v-if="counts.deleted" class="as-pill">{{ counts.deleted }} 删除</span>
      <span class="as-grow"></span>
      <button v-if="shown.total > shown.items.length" class="as-more" type="button" @click="store.showList()">
        查看全部 {{ shown.total }} 个 ›
      </button>
    </div>

    <div class="as-grid">
      <ArtifactCard
        v-for="item in shown.items"
        :key="item.id"
        :item="item"
        :active="store.activeId === item.id"
        :reverted="store.isReverted(item.id)"
        @select="onSelect"
        @undo="onUndo"
        @locate="onLocate"
        @download="onDownload"
      />
    </div>
  </div>
</template>

<script setup>
import { computed, watch } from 'vue'
import { ElMessage } from 'element-plus'
import ArtifactCard from '@/components/ArtifactCard.vue'
import { useArtifactStore } from '@/stores/artifacts'
import { opIdsOfMessages, splitTurnArtifacts } from '@/utils/artifact'
import { extractMessage } from '@/api/http'

const emit = defineEmits(['locate'])

const props = defineProps({
  sessionId: { type: String, default: '' },
  /**
   * 本轮的全部消息（最后一条用户提问之后的每一条）。
   * <p>不是"最后一条"：模型「写 → 看结果 → 再写」会落成两条 assistant，
   * opId 分别挂在上面，只取末条会漏掉前半轮写的文件。
   */
  turnMessages: { type: Array, default: () => [] },
  /** 最多摆几张，超出走「查看全部」 */
  limit: { type: Number, default: 6 }
})

const store = useArtifactStore()

// 会话切换 / 首次挂载都要对齐 store；load 内部有 loaded 标记，不会重复请求
watch(() => props.sessionId, (id) => store.setSession(id || ''), { immediate: true })

const turnOpIds = computed(() => opIdsOfMessages(props.turnMessages))
const shown = computed(() =>
  splitTurnArtifacts(store.currentItems, turnOpIds.value, props.limit)
)

// 计数基于 pool（筛完但没截断的全量）：只数可见的 6 张会与「查看全部 N 个」自相矛盾
const counts = computed(() => {
  const out = { added: 0, modified: 0, deleted: 0 }
  for (const a of shown.value.pool) out[a.changeType] = (out[a.changeType] || 0) + 1
  return out
})

function onSelect(item) {
  store.openArtifact(item)
}

/** 去空间里看：先把产物抽屉收起，否则两个浮层叠在一起，用户不知道先关哪个 */
function onLocate(item) {
  store.open = false
  emit('locate', item)
}

async function onUndo(item) {
  try {
    await store.undo(item)
    ElMessage.success(`已撤销 ${item.name}`)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '撤销失败')
  }
}

async function onDownload(item) {
  try {
    await store.download(item)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '下载失败')
  }
}
</script>

<style scoped>
.as-slot {
  /* 容器查询：对话列被挤窄时自己降成单列，不用等整页断点 */
  container-type: inline-size;
  margin: 4px auto 0;
  max-width: 844px;
  padding: 0 4px;
}

.as-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 9px;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}

.as-title { color: var(--dcdr-text-2); }

.as-pill {
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  padding: 0 7px;
  line-height: 17px;
}

.as-grow { flex: 1; }

.as-more {
  border: 0;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-sm);
  font-family: inherit;
  padding: 2px 4px;
  border-radius: 6px;
  cursor: pointer;
}

.as-more:hover { background: var(--dcdr-accent-wash); }

.as-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 9px;
}

@container (max-width: 470px) {
  .as-grid { grid-template-columns: 1fr; }
}
</style>
