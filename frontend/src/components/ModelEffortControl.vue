<template>
  <!-- 思考强度控件(模型列表内): 三格柱状进度 + 悬停滑块。
       刻度**由模型声明决定**(models 里每项的 reasoningEfforts), 不是固定三档 ——
       Qwen3.8 是 low/medium/xhigh, OpenAI o 系是 low/medium/high;
       没有档位声明的模型明确置灰, 免得用户调完才发现没生效。 -->
  <span class="effort-cell" @click.stop>
    <span v-if="!efforts.length" class="effort-bars disabled" title="该模型不支持调整思考强度"
          aria-label="该模型不支持调整思考强度">
      <i v-for="n in 3" :key="n" />
    </span>
    <el-popover v-else trigger="hover" placement="right" :width="240" :show-after="120" :hide-after="80"
                :teleported="true" popper-class="effort-popper">
      <template #reference>
        <span class="effort-bars" :class="{ set: !!effort }"
              :title="`思考强度：${effortText}（悬停调整）`"
              :aria-label="`思考强度：${effortText}`">
          <i v-for="n in 3" :key="n" :class="{ on: filledBars >= n }" />
        </span>
      </template>
      <div class="effort-pop" @click.stop @mousedown.stop>
        <div class="effort-pop-head">
          <span class="effort-pop-title">思考强度</span>
          <span class="effort-pop-value">{{ effortText }}</span>
        </div>
        <el-slider :model-value="level" :min="0" :max="efforts.length" :step="1" show-stops
                   :marks="marks" @update:model-value="onSlide" />
        <div class="effort-pop-tip">档位由该模型支持的范围决定；未设置时跟随模型默认。</div>
      </div>
    </el-popover>
  </span>
</template>

<script setup>
import { computed } from 'vue'
import { useModelStore } from '@/stores/model'

const props = defineProps({
  /** 模型标识(name), 与下拉里 el-option 的 value 一致 */
  model: { type: String, required: true },
  /** 该模型可调的档位(后端 ModelInfo.reasoningEfforts); 空数组 = 不可调 */
  efforts: { type: Array, default: () => [] }
})

// 厂商档位 → 中文; 不认识的取值原样显示(新厂商加档位不需要改这里)
const EFFORT_TEXT = { low: '低', medium: '中', high: '高', xhigh: '极高', minimal: '极简', max: '最大' }

const labelOf = (v) => EFFORT_TEXT[v] || v

const modelStore = useModelStore()
const effort = computed(() => modelStore.thinkingEffortOf(props.model))

/**
 * 滑块位置: 0 = 跟随模型默认, 1..n = efforts 里的第 n 档。
 * <p>存的档位不属于当前模型(换过模型留下的旧值)时按 0 显示 —— 后端也会忽略这种值。
 */
const level = computed(() => {
  const i = props.efforts.indexOf(effort.value)
  return i < 0 ? 0 : i + 1
})

const effortText = computed(() => (level.value ? labelOf(props.efforts[level.value - 1]) : '跟随模型默认'))

/** 三格柱子只表达"强弱", 档位数超过三档时按比例折算 */
const filledBars = computed(() => (level.value ? Math.ceil((level.value / props.efforts.length) * 3) : 0))

const marks = computed(() => {
  const m = { 0: '默认' }
  props.efforts.forEach((e, i) => { m[i + 1] = labelOf(e) })
  return m
})

/** 滑块 0 档就是"不设置", 写回空串让请求里不带该字段 */
const onSlide = (v) => modelStore.setThinkingEffort(props.model, v > 0 ? props.efforts[v - 1] : '')
</script>

<style scoped>
.effort-cell {
  display: inline-flex;
  align-items: center;
  margin-left: auto;
  padding-left: 8px;
}

/* 三格柱状进度: 直观表达"想多深"; 未设置时整体淡显 = 跟随模型默认 */
.effort-bars {
  display: inline-flex;
  align-items: flex-end;
  gap: 2px;
  height: 14px;
  padding: 2px 4px;
  border-radius: 6px;
  cursor: pointer;
  opacity: 0.45;
  transition: opacity 0.15s ease, background 0.15s ease;
}

.effort-bars:hover {
  opacity: 1;
  background: var(--dcdr-accent-wash);
}

.effort-bars.set {
  opacity: 1;
}

/* 不可调: 保持可见但明确弱化 —— 藏起来的话用户会以为"所有模型都一样" */
.effort-bars.disabled {
  opacity: 0.25;
  cursor: not-allowed;
}

.effort-bars.disabled:hover {
  opacity: 0.25;
  background: transparent;
}

.effort-bars i {
  display: block;
  width: 3px;
  border-radius: 1px;
  background: var(--dcdr-text-3);
}

.effort-bars i:nth-child(1) { height: 5px; }
.effort-bars i:nth-child(2) { height: 9px; }
.effort-bars i:nth-child(3) { height: 13px; }

.effort-bars i.on {
  background: var(--dcdr-accent);
}

.effort-pop {
  padding: 2px 4px 4px;
}

.effort-pop-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 2px;
  font-size: 12px;
}

.effort-pop-title {
  color: var(--dcdr-text-2);
}

.effort-pop-value {
  color: var(--dcdr-accent);
  font-weight: 600;
}

.effort-pop :deep(.el-slider__marks-text) {
  font-size: 11px;
  color: var(--dcdr-text-3);
}

.effort-pop-tip {
  margin-top: 22px;
  font-size: 11px;
  line-height: 1.5;
  color: var(--dcdr-text-3);
}
</style>
