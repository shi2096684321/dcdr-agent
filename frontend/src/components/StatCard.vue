<template>
  <div class="sc" :class="[`is-${tone}`, { 'is-dense': dense }]">
    <span class="sc__label">
      <slot name="label">{{ label }}</slot>
      <!-- 迷你分布条：传入的必须是真实数据的构成值，不要在调用方编造趋势 -->
      <span v-if="spark.length" class="sc__spark" aria-hidden="true">
        <i v-for="(n, i) in spark" :key="i" :style="{ height: sparkHeight(n) + '%' }" />
      </span>
    </span>
    <span class="sc__value">
      <!-- 数值优先用插槽：需要拼单位、加千分位或包一层 el-tooltip 时由调用方决定 -->
      <slot>{{ value }}</slot>
      <em v-if="unit" class="sc__unit">{{ unit }}</em>
    </span>
    <span v-if="hint" class="sc__hint" :title="hint">{{ hint }}</span>
  </div>
</template>

<script setup>
/**
 * 统计卡：一个标签 + 一个大数字（+ 可选单位、脚注）。
 *
 * <p>抽出来的原因：监控、管理后台、检索健康度、调用链四处的统计卡数值字号分别是
 * 23 / 24 / 24 / 21px（已统一到 20 与 24 两档），标签间距与底色也各不相同。
 * 这里固定两种尺寸：
 * <ul>
 *   <li>默认（24px）：独立一排的统计卡；</li>
 *   <li>{@code dense}（20px）：夹在表格上方的紧凑指标条。</li>
 * </ul>
 */
import { computed } from 'vue'

const props = defineProps({
  /** 指标名，显示在数值上方 */
  label: { type: String, required: true },
  /** 数值（也支持默认插槽传入任意内容） */
  value: { type: [String, Number], default: '' },
  /** 单位，跟在数值后面小一号显示 */
  unit: { type: String, default: '' },
  /** 脚注：口径说明（如「本页平均」），一行小字 */
  hint: { type: String, default: '' },
  /** 语义色：数值本身的颜色 */
  tone: {
    type: String,
    default: 'default',
    validator: (v) => ['default', 'accent', 'success', 'warning', 'danger'].includes(v)
  },
  /** 紧凑尺寸：数值 20px，用于表格上方的指标条 */
  dense: { type: Boolean, default: false },
  /** 迷你分布条的数据：调用方传真实构成值，不要传编造的时间序列 */
  spark: { type: Array, default: () => [] }
})

const sparkMax = computed(() => Math.max(1, ...props.spark))
function sparkHeight(n) {
  return Math.max(10, Math.round((n / sparkMax.value) * 100))
}
</script>

<style scoped>
.sc {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 15px 16px;
  background: var(--dcdr-surface-faint);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  min-width: 0;
}

.sc__label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: var(--dcdr-fs-2xs);
  font-weight: 400;
  letter-spacing: 0.02em;
  color: var(--dcdr-text-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sc__spark {
  display: inline-flex;
  align-items: flex-end;
  gap: 2px;
  width: 44px;
  height: 16px;
  flex: none;
}
.sc__spark i {
  flex: 1;
  min-height: 2px;
  border-radius: 1px;
  background: var(--dcdr-accent-line);
}

.sc__value {
  display: flex;
  align-items: baseline;
  gap: 3px;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-4xl);
  font-weight: 700;
  line-height: 1.1;
  letter-spacing: -0.5px;
  color: var(--dcdr-text-1);
  /* 数字用等宽 + 表格数字：翻页/刷新时宽度不跳 */
  font-variant-numeric: tabular-nums;
}

.sc__unit {
  font-size: var(--dcdr-fs-xs);
  font-weight: 500;
  font-style: normal;
  letter-spacing: 0;
  color: var(--dcdr-text-3);
}

.sc__hint {
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.sc.is-dense {
  padding: 10px 13px;
  gap: 4px;
}

.sc.is-dense .sc__value {
  font-size: var(--dcdr-fs-3xl);
  font-weight: 600;
  letter-spacing: 0;
}

.sc.is-accent .sc__value { color: var(--dcdr-accent); }
.sc.is-success .sc__value { color: var(--dcdr-success); }
.sc.is-warning .sc__value { color: var(--dcdr-warning); }
.sc.is-danger .sc__value { color: var(--dcdr-danger); }
</style>
