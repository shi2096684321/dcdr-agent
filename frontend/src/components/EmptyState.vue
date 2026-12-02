<template>
  <div class="empty-state" :class="[`is-${size}`, { 'is-bordered': bordered }]">
    <div v-if="icon !== 'none'" class="es-icon" aria-hidden="true">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5"
           stroke-linecap="round" stroke-linejoin="round">
        <path v-for="(d, i) in paths" :key="i" :d="d" />
      </svg>
    </div>
    <div class="es-title">{{ title }}</div>
    <p v-if="hint" class="es-hint">{{ hint }}</p>
    <slot />
    <div v-if="$slots.actions" class="es-actions">
      <slot name="actions" />
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'

/**
 * 空状态：没数据时告诉用户「为什么空」和「下一步做什么」。
 *
 * <p>它和 {@code ErrorState} 分工明确：这里是「没有数据」，那里是「取数据失败了」——
 * 两者样式刻意不同（中性色 vs 危险色 + 重试），避免用户把故障当成空库。
 *
 * <p>抽出来的原因：全站 20 多处空态各写各的，有的只有一句「暂无」，有的用 emoji 当图标，
 * 字号从 12 到 24px 不等，还有的与加载中状态共用一句话。现在统一为
 * 图标 + 标题 + 一句提示，标题说「没有什么」，提示说「怎么才会有」。
 */
const props = defineProps({
  /** 标题：这一块现在没有什么 */
  title: { type: String, default: '暂无数据' },
  /** 提示：为什么空 / 怎么才会有，可选 */
  hint: { type: String, default: '' },
  /** 图标：inbox 收件箱 / search 没搜到 / list 列表 / chart 图表 / file 文件 / clock 时间线 / none 不显示 */
  icon: {
    type: String,
    default: 'inbox',
    validator: (v) => ['inbox', 'search', 'list', 'chart', 'file', 'clock', 'none'].includes(v)
  },
  /** 尺寸：sm 表格内嵌 / md 内容区默认 / lg 整页引导（标题与图标放大，用于「还没有任何 XX，从这里开始」） */
  size: { type: String, default: 'md', validator: (v) => ['sm', 'md', 'lg'].includes(v) },
  /** 虚线边框：整块主内容区为空时用，让空态有个明确的边界 */
  bordered: { type: Boolean, default: false }
})

const ICONS = {
  inbox: [
    'M3.5 12.5h4l1.5 2.5h6l1.5-2.5h4',
    'M3.5 12.5 6 5.2A1.6 1.6 0 0 1 7.5 4h9a1.6 1.6 0 0 1 1.5 1.2l2.5 7.3v4.3A1.7 1.7 0 0 1 18.8 18.5H5.2A1.7 1.7 0 0 1 3.5 16.8z'
  ],
  search: ['M10.5 17a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13Z', 'M15.5 15.5 20 20'],
  list: ['M8 7h11', 'M8 12h11', 'M8 17h11', 'M4 7h.01', 'M4 12h.01', 'M4 17h.01'],
  chart: ['M4 20V10', 'M10 20V4', 'M16 20v-7', 'M22 20H2'],
  file: ['M13 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V9z', 'M13 3v6h6'],
  clock: ['M12 20.5a8.5 8.5 0 1 0 0-17 8.5 8.5 0 0 0 0 17Z', 'M12 7.5V12l3 2']
}

const paths = computed(() => ICONS[props.icon] || ICONS.inbox)
</script>

<style scoped>
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 48px 20px;
  text-align: center;
  color: var(--dcdr-text-3);
}

.empty-state.is-sm {
  padding: 24px 16px;
  gap: 4px;
}

.empty-state.is-lg {
  padding: 64px 24px;
  gap: 8px;
}

.empty-state.is-bordered {
  border: 1px dashed var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
}

.es-icon {
  display: grid;
  place-items: center;
  width: 38px;
  height: 38px;
  margin-bottom: 4px;
  border-radius: 50%;
  color: var(--dcdr-text-3);
  /* 底色跟着图标色走: --surface-faint 在深色下几乎看不见, 圆底会消失 */
  background: color-mix(in srgb, var(--dcdr-text-3) 9%, transparent);
}

.is-sm .es-icon {
  width: 30px;
  height: 30px;
}

.is-lg .es-icon {
  width: 48px;
  height: 48px;
  margin-bottom: 8px;
}

.es-icon svg {
  width: 20px;
  height: 20px;
}

.is-sm .es-icon svg {
  width: 16px;
  height: 16px;
}

.is-lg .es-icon svg {
  width: 26px;
  height: 26px;
}

.es-title {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
  color: var(--dcdr-text-2);
}

.is-sm .es-title {
  font-size: var(--dcdr-fs-xs);
  font-weight: 500;
}

.is-lg .es-title {
  font-size: var(--dcdr-fs-xl);
  font-weight: 600;
  color: var(--dcdr-text-1);
}

/* 提示文案常带操作指引，允许两行居中，别在词中间断 */
.es-hint {
  margin: 0;
  max-width: 420px;
  font-size: var(--dcdr-fs-xs);
  line-height: 1.7;
  color: var(--dcdr-text-3);
}

.is-sm .es-hint {
  font-size: var(--dcdr-fs-2xs);
}

.is-lg .es-hint {
  font-size: var(--dcdr-fs-sm);
  max-width: 460px;
}

.es-actions {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 8px;
}
</style>
