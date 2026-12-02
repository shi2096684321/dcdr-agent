<template>
  <div class="sa-col">
    <div class="sa-head">
      <span>最近 {{ days }} 天</span>
      <span class="sa-count">{{ activities.length }} 个会话</span>
    </div>
    <div class="sa-body">
      <!-- 只读：撤回是会话粒度的操作，跨会话会遇到"谁撤谁"，所以这里不提供任何撤回按钮 -->
      <div class="sa-hint">只读汇总。要撤回请回到对应会话 —— 这里不提供撤回。</div>
      <div v-if="loading" class="sa-hint">读取中…</div>
      <div v-else-if="!activities.length" class="sa-hint">最近 {{ days }} 天这个空间没有改动。</div>
      <div v-for="g in activities" :key="g.sessionId" class="sa-group">
        <div class="sa-group-head">
          <span class="sa-session" :title="g.sessionTitle">{{ g.sessionTitle }}</span>
          <span class="mono">{{ fmtDateTime(g.at) }}</span>
          <span class="sa-spacer"></span>
          <button class="sa-link" type="button" @click="$emit('open-session', g.sessionId)">打开会话</button>
        </div>
        <div
          v-for="(it, i) in g.items"
          :key="g.sessionId + '_' + i"
          class="sa-item"
          title="跳到这次改动的会话"
          @click="$emit('open-session', g.sessionId)"
        >
          <span class="sa-type" :class="it.changeType">{{ changeLabel(it.changeType) }}</span>
          <span class="sa-path" :title="it.path">{{ it.path }}</span>
          <!-- opId 常驻：条目跳不过去时（会话被删 / 日志来自别处）靠它排查 -->
          <span class="sa-opid mono" :title="'opId: ' + it.opId">{{ it.opId }}</span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { fmtDateTime } from '@/utils/format'

/** 空间首页的「最近改动」列：跨会话只读汇总，从 SpaceHomePanel 拆出来控制行数 */
defineProps({
  activities: { type: Array, default: () => [] },
  loading: { type: Boolean, default: false },
  days: { type: Number, default: 7 }
})

defineEmits(['open-session'])

function changeLabel(type) {
  if (type === 'added') return '新建'
  if (type === 'deleted') return '删除'
  return '修改'
}
</script>

<style scoped>
.sa-col { display: flex; flex-direction: column; min-width: 0; min-height: 0; flex: 1.4; }

.sa-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  letter-spacing: 1px;
  color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
}

.sa-count { margin-left: auto; }
.sa-body { flex: 1; overflow: auto; padding: 6px 0; min-height: 0; }
.sa-hint { padding: 8px 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.sa-spacer { flex: 1; }

.sa-group { padding: 6px 12px 2px; }

.sa-group-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  padding-bottom: 3px;
}

.sa-session { max-width: 200px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.sa-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 2px 0 2px 8px;
  cursor: pointer;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  border-left: 2px solid var(--dcdr-border);
}

.sa-item:hover { background: var(--dcdr-hover); }

.sa-type {
  flex: none;
  font-size: var(--dcdr-fs-2xs);
  padding: 0 4px;
  border-radius: 4px;
  background: var(--dcdr-surface-2);
  color: var(--dcdr-text-3);
}

.sa-type.added { color: var(--dcdr-success); }
.sa-type.deleted { color: var(--dcdr-danger); }
.sa-path { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.sa-opid {
  margin-left: auto;
  flex: none;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  max-width: 96px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sa-link {
  border: none;
  background: transparent;
  cursor: pointer;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-accent);
  padding: 0 4px;
}
</style>
