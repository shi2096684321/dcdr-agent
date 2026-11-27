<template>
  <div
    class="skeleton"
    :class="`skeleton--${variant}`"
    role="status"
    aria-busy="true"
    :aria-label="label"
  >
    <span class="sr-only">{{ label }}</span>

    <!-- 表格: 表头 + N 行 M 列。用于首屏替掉 el-table 的「No Data」 -->
    <template v-if="variant === 'table'">
      <div class="sk-thead" :style="rowStyle">
        <span v-for="c in columns" :key="'h' + c" class="sk-bar sk-bar--head" :style="{ width: headWidth(c) }" />
      </div>
      <div v-for="r in rows" :key="r" class="sk-trow" :style="rowStyle">
        <span v-for="c in columns" :key="c" class="sk-bar" :style="{ width: cellWidth(r, c) }" />
      </div>
    </template>

    <!-- 裸行: 容器里已经有表头(调用链/压缩记录/路由这类自己画的表) -->
    <template v-else-if="variant === 'rows'">
      <div v-for="r in rows" :key="r" class="sk-brow" :style="{ ...rowStyle, height: rowHeight + 'px' }">
        <span v-for="c in columns" :key="c" class="sk-bar" :style="{ width: cellWidth(r, c) }" />
      </div>
    </template>

    <!-- 列表: 左头像 + 两行文字。工作流/定时任务/知识库/记忆这类左列表 -->
    <template v-else-if="variant === 'list'">
      <div v-for="r in rows" :key="r" class="sk-item">
        <span v-if="avatar" class="sk-avatar" />
        <div class="sk-lines">
          <span class="sk-bar" :style="{ width: lineWidth(r) }" />
          <span class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r + 2) }" />
        </div>
      </div>
    </template>

    <!-- 卡片网格: 专家/技能市场/模板市场 -->
    <template v-else-if="variant === 'card'">
      <div v-for="r in rows" :key="r" class="sk-card">
        <span class="sk-avatar" />
        <div class="sk-lines">
          <span class="sk-bar" :style="{ width: lineWidth(r) }" />
          <span class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r + 1) }" />
        </div>
        <span class="sk-bar sk-bar--dim sk-card-foot" :style="{ width: lineWidth(r + 3) }" />
      </div>
    </template>

    <!-- 整块卡片: 记忆这类一条一张卡、卡内多行的列表 -->
    <template v-else-if="variant === 'blocks'">
      <div v-for="r in rows" :key="r" class="sk-block">
        <span class="sk-bar sk-bar--tag" />
        <span class="sk-bar" :style="{ width: lineWidth(r) }" />
        <span class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r + 2) }" />
      </div>
    </template>

    <!-- 图表卡: 标题条 + 绘图区。监控/健康度这类页面首屏用 -->
    <template v-else-if="variant === 'chart'">
      <div class="sk-chart">
        <span class="sk-bar sk-bar--head sk-chart-title" />
        <span class="sk-plot" :style="{ height: plotHeight + 'px' }" />
      </div>
    </template>

    <!-- 整块: 画布/预览区这类没有内部结构的大面积占位 -->
    <template v-else-if="variant === 'media'">
      <span class="sk-media" />
    </template>

    <!-- 统计卡: 数值在上、标签在下 -->
    <template v-else-if="variant === 'stats'">
      <div v-for="r in rows" :key="r" class="sk-stat">
        <span class="sk-bar sk-bar--value" />
        <span class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r) }" />
      </div>
    </template>

    <!-- 对话: 左右交替的气泡块, 首屏等历史消息时用 -->
    <template v-else-if="variant === 'chat'">
      <div v-for="r in rows" :key="r" class="sk-turn" :class="{ 'sk-turn--mine': r % 2 === 0 }">
        <span class="sk-bar" :style="{ width: lineWidth(r) }" />
        <span class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r + 1) }" />
        <span v-if="r % 3 === 0" class="sk-bar sk-bar--dim" :style="{ width: lineWidth(r + 2) }" />
      </div>
    </template>

    <!-- 段落: 详情面板/长文本块 -->
    <template v-else>
      <span v-for="r in rows" :key="r" class="sk-bar sk-bar--para" :style="{ width: lineWidth(r) }" />
    </template>
  </div>
</template>

<script setup>
import { computed } from 'vue'

/**
 * 加载占位（骨架屏）。
 * <p>
 * 原来全站是 v-loading 的转圈遮罩：遮罩下面要么是空表格的「No Data」，要么是「暂无专家」，
 * 加载完内容一出现就整体跳一下。这里用灰条按真实内容的形状占位，加载完只换内容不换布局。
 * <p>
 * 使用口径：只在**首屏没有数据**时显示（`v-if="loading && !list.length"`）。
 * 已有数据时刷新不要换成骨架屏 —— 那会闪一下，反而不如让旧数据留着。
 */
const props = defineProps({
  /** table 表格 / rows 裸行 / list 左列表 / card 卡片网格 / blocks 整块卡片 / stats 统计卡 / chart 图表卡 / media 画布 / chat 对话 / text 段落 */
  variant: { type: String, default: 'rows' },
  /** 占位行数（stats 是卡片个数） */
  rows: { type: [Number, String], default: 5 },
  /** table / rows 的列数 */
  columns: { type: [Number, String], default: 5 },
  /** 单行高度(px), 只对 rows 生效 */
  rowHeight: { type: [Number, String], default: 44 },
  /** 绘图区高度(px), 只对 chart 生效 */
  plotHeight: { type: [Number, String], default: 180 },
  /** list 左侧是否留头像位 */
  avatar: { type: Boolean, default: true },
  /** 无障碍读屏文案 */
  label: { type: String, default: '加载中' }
})

// 宽度写死成一组循环值: 每次渲染都一样, 不会因为随机数导致骨架屏自己抖动
const LINE_WIDTHS = ['88%', '62%', '76%', '48%', '70%', '56%', '82%', '44%']
const lineWidth = (i) => LINE_WIDTHS[Math.abs(i) % LINE_WIDTHS.length]

// 表格按列数等分栅格; 格子里再留一点宽度差, 看起来像真数据而不是一堵墙
const CELL_WIDTHS = ['82%', '60%', '74%', '46%', '68%', '52%']
const cellWidth = (row, col) => CELL_WIDTHS[(Number(row) * 2 + Number(col)) % CELL_WIDTHS.length]
const headWidth = (col) => (col % 3 === 1 ? '52%' : '68%')
const rowStyle = computed(() => ({
  gridTemplateColumns: `repeat(${Math.max(1, Number(props.columns) || 1)}, minmax(0, 1fr))`
}))
</script>

<style scoped>
.skeleton {
  /* text-1 在浅色下是深墨、深色下是近白 → 同一个 mix 比例在两种主题里都是"比背景深/亮一档" */
  --sk-base: color-mix(in srgb, var(--dcdr-text-1) 7%, transparent);
  --sk-hi: color-mix(in srgb, var(--dcdr-text-1) 13%, transparent);
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 4px 0;
  animation: sk-fade-in 120ms var(--dcdr-ease);
}
@keyframes sk-fade-in {
  from { opacity: 0; }
  to { opacity: 1; }
}

.sk-bar,
.sk-avatar {
  display: block;
  flex: none;
  height: 10px;
  border-radius: 6px;
  background: linear-gradient(90deg, var(--sk-base) 25%, var(--sk-hi) 37%, var(--sk-base) 63%);
  background-size: 200% 100%;
  animation: sk-shimmer 1.4s ease-in-out infinite;
}
.sk-bar--dim { opacity: 0.6; }
.sk-avatar { width: 32px; height: 32px; border-radius: 10px; }

@keyframes sk-shimmer {
  from { background-position: 100% 50%; }
  to { background-position: 0 50%; }
}
/* 系统开了"减少动态效果"就只留静态灰条 */
@media (prefers-reduced-motion: reduce) {
  .sk-bar,
  .sk-avatar { animation: none; background: var(--sk-base); }
  .skeleton { animation: none; }
}

/* ---- 表格 ---- */
.skeleton--table { gap: 0; padding: 0; }
.sk-thead {
  display: grid;
  gap: 16px;
  align-items: center;
  height: 40px;
  padding: 0 12px;
  border-bottom: 1px solid var(--dcdr-border);
}
.sk-bar--head { height: 8px; opacity: 0.75; }
.sk-trow {
  display: grid;
  gap: 16px;
  align-items: center;
  height: 46px;
  padding: 0 12px;
  border-bottom: 1px solid var(--dcdr-border);
}

/* ---- 裸行: 与调用链/压缩记录的行高对齐 ---- */
.skeleton--rows { gap: 0; padding: 0; }
.sk-brow {
  display: grid;
  gap: 16px;
  align-items: center;
  padding: 0 12px;
  border-bottom: 1px solid var(--dcdr-border);
}
.sk-brow:last-child { border-bottom: 0; }

/* ---- 列表 ---- */
.skeleton--list { gap: 2px; }
.sk-item {
  display: flex;
  gap: 10px;
  align-items: center;
  padding: 10px 12px;
  border-radius: var(--dcdr-radius-inner);
}
.sk-lines { display: flex; flex-direction: column; gap: 8px; flex: 1; min-width: 0; }
.sk-lines .sk-bar { height: 9px; }

/* ---- 卡片网格 ---- */
.skeleton--card {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(240px, 1fr));
  gap: 12px;
}
.sk-card {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
  padding: 14px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface);
}
.sk-card .sk-lines { flex: 1 1 auto; }
.sk-card-foot { flex: 0 0 auto; margin-left: 42px; height: 8px; }

/* ---- 整块卡片(记忆) ---- */
.skeleton--blocks { gap: 10px; }
.sk-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface);
}
.sk-bar--tag { width: 72px; height: 16px; border-radius: var(--dcdr-radius-pill); }

/* ---- 图表卡 ---- */
.skeleton--chart { padding: 0; }
.sk-chart {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface);
}
.sk-chart-title { width: 96px !important; height: 9px; }
.sk-plot {
  display: block;
  border-radius: var(--dcdr-radius-inner);
  background: linear-gradient(90deg, var(--sk-base) 25%, var(--sk-hi) 37%, var(--sk-base) 63%);
  background-size: 200% 100%;
  animation: sk-shimmer 1.4s ease-in-out infinite;
}
@media (prefers-reduced-motion: reduce) {
  .sk-plot { animation: none; background: var(--sk-base); }
}

/* ---- 整块(画布/预览) ---- */
.skeleton--media { flex: 1; min-height: 200px; padding: 0; }
.sk-media {
  display: block;
  flex: 1;
  border-radius: var(--dcdr-radius-card);
  background: linear-gradient(90deg, var(--sk-base) 25%, var(--sk-hi) 37%, var(--sk-base) 63%);
  background-size: 200% 100%;
  animation: sk-shimmer 1.4s ease-in-out infinite;
}
@media (prefers-reduced-motion: reduce) {
  .sk-media { animation: none; background: var(--sk-base); }
}

/* ---- 统计卡 ---- */
.skeleton--stats {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
  gap: 12px;
}
.sk-stat {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 16px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface);
}
.sk-bar--value { width: 56%; height: 18px; }

/* ---- 对话 ---- */
.skeleton--chat { gap: 18px; padding: 8px 0; }
.sk-turn {
  display: flex;
  flex-direction: column;
  gap: 9px;
  align-items: flex-start;
  max-width: 76%;
  padding: 12px 14px;
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
}
.sk-turn--mine { align-self: flex-end; align-items: flex-end; background: var(--dcdr-accent-soft); border-color: transparent; }
.sk-turn .sk-bar { height: 10px; }
.sk-turn--mine .sk-bar { background: linear-gradient(90deg, var(--sk-base) 25%, var(--sk-hi) 37%, var(--sk-base) 63%); background-size: 200% 100%; }

/* ---- 段落 ---- */
.skeleton--text { gap: 10px; }
.sk-bar--para { height: 11px; }
</style>
