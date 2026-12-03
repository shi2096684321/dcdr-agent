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
        :reverted="store.isReverted(item.id) || item.reverted"
        :missing="item.exists === false"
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
/* 盒子必须与 .msg-item 同源：那条是 max-width:900px 居中 + 头像 40px + gap 14px，
   正文左沿因此落在容器起点 +54px。这里若沿用 844px 居中 + 两侧 4px，卡片会比正文
   左偏 22px、右沿短 32px —— 产物卡看起来就"没挂在消息下面"。
   54px 与 ChatView 的 .msg-continuation 用同一个口径（头像 + 间距）。 */
.as-slot {
  /* 容器查询：对话列被挤窄时自己降成单列，不用等整页断点 */
  container-type: inline-size;
  /* width: 100% 不能省。.messages 是 flex column，子项横向的 auto margin 会取消交叉轴
     stretch，宽度退回 fit-content；而 container-type 带了 inline-size containment
     （内在宽度不再参考内容），两者叠加整块会塌成 0 宽 —— .as-head 里的中文只剩
     一个字的宽度，于是逐字换行，看起来就是"竖排"。.turn 同样是显式 width: 100%。
     给死宽度后 auto margin 才有剩余空间可吸收，max-width + 居中照常生效。 */
  width: 100%;
  max-width: 900px;
  margin: 4px auto 0;
  padding: 0 0 0 54px;
}

.as-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 9px;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}

/* 头部几项一律不换行、不参与收缩：这一行本来就只有几十像素的内容，
   一旦被压窄，中文会逐字折行（"本轮产出"变成一列单字），比截断更难读 */
.as-title {
  flex: 0 0 auto;
  color: var(--dcdr-text-2);
  white-space: nowrap;
}

.as-pill {
  flex: 0 0 auto;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  padding: 0 7px;
  line-height: 17px;
  white-space: nowrap;
}

.as-grow { flex: 1; }

.as-more {
  flex: 0 0 auto;
  white-space: nowrap;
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
