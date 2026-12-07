<template>
  <div class="sal">
    <div class="sal-head">
      <label class="sal-check" :title="items.length ? '全选 / 全不选' : '没有产物可选'">
        <input type="checkbox" :checked="allSelected" :disabled="!items.length"
               @change="$emit('toggle-all')" />
        全选
      </label>
      <span class="sal-count">{{ items.length }}</span>
      <!-- 无产物时禁用: 否则会点出一个空 zip, 用户以为导出成功了 -->
      <button class="sal-btn" type="button"
              :disabled="!selectedPaths.length || exporting"
              :title="selectedPaths.length ? '打包下载所选产物' : '先勾选要导出的产物'"
              @click="$emit('export')">{{ exporting ? '打包中…' : '导出所选' }}</button>
    </div>

    <div class="sal-body">
      <div v-if="!items.length" class="sal-hint">这个空间还没有产物。产物 = 会话里新建且未撤回的文件。</div>
      <div v-for="(a, i) in items" :key="a.sessionId + '_' + a.path + '_' + i"
           class="sal-row" :class="{ focus: a.path === focusPath }">
        <!-- label 包住勾选框与文件名: 整行可点, 不会出现"点文件名没反应"的死区 -->
        <label class="sal-path" :title="a.path">
          <input type="checkbox" :checked="selectedPaths.includes(a.path)"
                 @change="$emit('toggle-one', a.path)" />
          <span class="sal-path-text">{{ a.path }}</span>
        </label>
        <div class="sal-meta">
          <span class="sal-kind">{{ kindLabel(a.path) }}</span>
          <span class="sal-session" :title="a.sessionTitle">{{ a.sessionTitle }}</span>
          <span class="mono sal-time">{{ fmtDateTime(a.createdAt) }}</span>
          <span class="sal-spacer"></span>
          <span class="sal-actions">
            <button class="sal-link" type="button" title="预览文件" @click="$emit('preview', a.path)">预览</button>
            <button class="sal-link" type="button" title="下载原文件" @click="$emit('download', a.path)">下载</button>
            <button class="sal-link" type="button" title="在系统文件管理器中打开所在文件夹"
                    @click="$emit('reveal', a.path)">打开文件夹</button>
            <button class="sal-link" type="button" title="打开来源会话"
                    @click="$emit('open-session', a.sessionId)">会话</button>
          </span>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { kindOf, metaOf } from '@/utils/artifact'
import { fmtDateTime } from '@/utils/format'

/**
 * 空间主页右栏的产物清单（勾选导出 / 预览 / 下载 / 打开所在文件夹 / 回会话）。
 * <p>
 * 从空间主页拆出来: 页面本身已经同时承载文件树、最近改动与预览, 再塞下面这一大坨模板和样式
 * 会越过 400 行上限。动作一律上行(parent 持有 workspaceId 与 ElMessage), 这里只管画。
 */
const props = defineProps({
  items: { type: Array, default: () => [] },
  /** 已勾选的路径（导出用） */
  selectedPaths: { type: Array, default: () => [] },
  /** 从产物卡「在空间中查看」跳进来时要高亮的那一行 */
  focusPath: { type: String, default: '' },
  exporting: { type: Boolean, default: false }
})

defineEmits(['toggle-one', 'toggle-all', 'export', 'preview', 'download', 'reveal', 'open-session'])

const allSelected = computed(
  () => props.items.length > 0 && props.selectedPaths.length === props.items.length
)

/** 文件类型标签：与对话里的产物卡同一个扩展名表，不另写一份 */
function kindLabel(path) {
  return metaOf(kindOf(path)).label
}
</script>

<style scoped>
/* 外层撑满右栏并自己滚: 勾选栏固定, 只有清单滚动 */
.sal { flex: 1; display: flex; flex-direction: column; min-height: 0; }

.sal-head {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 1px;
  color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
}
.sal-count { margin-left: auto; }
/* 清单自己滚到底时不把滚动传给背后的页面(面板是 fixed 浮层) */
.sal-body { flex: 1; overflow: auto; overscroll-behavior: contain; padding: 6px 0; min-height: 0; }
.sal-hint { padding: 8px 12px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.sal-check { display: flex; align-items: center; gap: 4px; cursor: pointer; }
.sal-btn {
  border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-2xs); padding: 2px 8px; cursor: pointer;
}
.sal-btn:disabled { opacity: 0.5; cursor: not-allowed; }

.sal-row { padding: 8px 12px; border-bottom: 1px solid var(--dcdr-border); }
/* 从产物卡「在空间中查看」跳进来时，靠底色把那一行指出来（滚动定位需要树/列表联动，暂不做） */
.sal-row.focus { background: var(--dcdr-accent-wash); }

.sal-path {
  display: flex; align-items: center; gap: 6px;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); min-width: 0;
  cursor: pointer;
}
.sal-path input { flex: none; }
.sal-path-text { flex: 1 1 auto; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* nowrap 是这里的命门: 动作与时间逐字换行会把一行撑成三行("预览/下/载")。
   宽度不够时让会话名先缩, 动作永远保持一行 */
.sal-meta {
  display: flex; align-items: center; gap: 8px; margin-top: 3px;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
  white-space: nowrap;
}
/* 会话名是唯一允许被压窄的元素: 缩不下就省略号, 不挤走动作与时间 */
.sal-session {
  flex: 0 1 auto; min-width: 0; max-width: 220px;
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
}
.sal-time { flex: none; }
.sal-spacer { flex: 1; }
.sal-actions { flex: none; display: flex; align-items: center; gap: 2px; }

.sal-kind {
  flex: none;
  padding: 0 6px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  font-size: var(--dcdr-fs-2xs);
  line-height: 15px;
  color: var(--dcdr-text-3);
}

.sal-link {
  flex: none; white-space: nowrap;
  border: none; border-radius: 4px; background: transparent; cursor: pointer;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent);
  padding: 2px 5px;
}
.sal-link:hover { background: var(--dcdr-accent-wash); }

/* 键盘可达: 只看 focus-visible, 鼠标点击不出焦点圈 */
.sal-link:focus-visible,
.sal-btn:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
</style>
