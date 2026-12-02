<template>
  <!-- 模型详情（悬停模型名一行触发）。
       三格思考强度图标已下线：它只表达"强/弱"，而模型名一行本来就有位置放完整信息。
       卡片里两块设置都只落在本机（localStorage），不写账号设置、也不调后端接口 ——
       需求明确要求这两项"不需要入库"，所以没有保存按钮，滑动即生效。 -->
  <!-- show-after 300ms: 鼠标划过模型列表时不要一路弹卡片, 停一下才展开;
       hide-after 160ms 留一点容错, 从模型名移到卡片上时不会闪断。 -->
  <el-popover trigger="hover" placement="left" :width="272" :show-after="300" :hide-after="160"
              :disabled="disabled" :teleported="true" popper-class="model-detail-popper"
              :fallback-placements="['right', 'top', 'bottom']">
    <template #reference>
      <slot />
    </template>

    <!-- mousedown.stop: 滑块拖拽不能冒泡到 el-option 的选中逻辑；click.stop 同理，
         否则松开鼠标就会切模型、下拉直接收起，滑块等于没法用 -->
    <div class="md-pop" @click.stop @mousedown.stop>
      <div class="md-head">
        <span class="md-title">{{ model.label || model.name }}</span>
        <span class="md-id">{{ model.model || model.name }}</span>
      </div>

      <p class="md-intro">{{ intro }}</p>

      <div class="md-sec">
        <div class="md-sec-head">
          <span class="md-k">思考强度</span>
          <span class="md-v">{{ effortText }}</span>
        </div>
        <!-- show-tooltip=false: 滑块自带的数字气泡只有档位下标(0/1/2), 对用户没有意义;
             当前档位已经在标题右侧用中文/档位名显示 -->
        <el-slider v-if="efforts.length" :model-value="effortLevel" :min="0" :max="efforts.length"
                   :step="1" show-stops :show-tooltip="false" :marks="effortMarks"
                   @update:model-value="onEffortSlide" />
        <div v-else class="md-off">该模型不支持按档位调整思考强度</div>
      </div>

      <div class="md-sec">
        <div class="md-sec-head">
          <span class="md-k">上下文大小</span>
          <span class="md-v">{{ ctxText }}</span>
        </div>
        <el-slider v-if="ctxSteps.length > 1" :model-value="ctxIndex" :min="0" :max="ctxSteps.length - 1"
                   :step="1" show-stops :show-tooltip="false" :marks="ctxMarks"
                   @update:model-value="onCtxSlide" />
        <div v-else class="md-off">
          {{ ctxWindow > 0 ? `窗口仅 ${formatWindow(ctxWindow)}，没有更小的档位` : '该模型未声明上下文窗口，无法调整' }}
        </div>
        <div class="md-tip">
          <template v-if="ctxWindow > 0">
            模型默认窗口 {{ formatWindow(ctxWindow) }}，可选 300K / 600K 档调小；仅保存在本机，不写入账号设置。
          </template>
          <template v-else>
            窗口由模型配置决定；没声明时无法给出可信的进度条，避免标一个猜出来的数字。
          </template>
          <button v-if="ctxOverride" type="button" class="md-reset" @click.stop="resetCtx">
            恢复默认（{{ formatWindow(ctxWindow) }}）
          </button>
        </div>
      </div>
    </div>
  </el-popover>
</template>

<script setup>
import { computed } from 'vue'
import { useModelStore } from '@/stores/model'
import { contextLadder, formatWindow, modelIntro } from '@/utils/modelMeta'

const props = defineProps({
  /** /api/models 返回的单个模型项（含 reasoningEfforts / maxInputTokens / capabilities） */
  model: { type: Object, required: true },
  /**
   * 禁用悬浮卡片（= 立刻关闭，不只是不再响应悬停）。
   * <p>由 ModelPicker 在下拉收起时置 true：那时参照元素已被隐藏、尺寸归零，卡片若还开着
   * 会被定位到视口左上角并停到 hide-after 到点，看着就是"切换模型时左上角闪一下"。
   */
  disabled: { type: Boolean, default: false }
})

// 厂商档位 → 中文；不认识的取值原样显示（新厂商加档位不需要改这里）
const EFFORT_TEXT = { low: '低', medium: '中', high: '高', xhigh: '极高', minimal: '极简', max: '最大' }
const labelOf = (v) => EFFORT_TEXT[v] || v

const modelStore = useModelStore()

const intro = computed(() => modelIntro(props.model))

// ===== 思考强度（沿用原三格图标的语义：0 = 跟随模型默认） =====
const efforts = computed(() => props.model?.reasoningEfforts || [])
const effort = computed(() => modelStore.thinkingEffortOf(props.model?.name))
const effortLevel = computed(() => {
  const i = efforts.value.indexOf(effort.value)
  return i < 0 ? 0 : i + 1
})
const effortText = computed(() => (effortLevel.value ? labelOf(efforts.value[effortLevel.value - 1]) : '跟随模型默认'))
const effortMarks = computed(() => {
  const m = { 0: '默认' }
  efforts.value.forEach((e, i) => { m[i + 1] = labelOf(e) })
  return m
})
/** 滑块 0 档 = 不设置，写回空串让请求里不带 thinkingEffort */
const onEffortSlide = (v) => modelStore.setThinkingEffort(props.model?.name, v > 0 ? efforts.value[v - 1] : '')

// ===== 上下文大小（本机覆盖，最多调到模型声明的窗口） =====
const ctxWindow = computed(() => {
  const n = Number(props.model?.maxInputTokens)
  return Number.isFinite(n) && n > 0 ? n : 0
})
const ctxSteps = computed(() => contextLadder(ctxWindow.value))
const ctxOverride = computed(() => modelStore.contextWindowOf(props.model?.name))
/** 生效值：本机改过就用改后的，否则是模型声明的窗口；模型窗口被配置改小时按新窗口封顶 */
const ctxValue = computed(() => (ctxOverride.value > 0 ? Math.min(ctxOverride.value, ctxWindow.value) : ctxWindow.value))
const ctxText = computed(() => (ctxWindow.value > 0 ? formatWindow(ctxValue.value) : '未声明'))
const ctxIndex = computed(() => {
  const i = ctxSteps.value.indexOf(ctxValue.value)
  if (i >= 0) return i
  // 存量覆盖值落在梯子之外（模型窗口被配置改小过）：退到不超过它的最近一档
  let best = 0
  ctxSteps.value.forEach((v, idx) => { if (v <= ctxValue.value) best = idx })
  return best
})
// 每一档都标出来（300K / 600K / 模型窗口），与思考强度的刻度表达一致
const ctxMarks = computed(() => {
  const s = ctxSteps.value
  if (s.length < 2) return {}
  const m = {}
  s.forEach((v, i) => { m[i] = formatWindow(v) })
  return m
})
/**
 * 滑到最后一档（= 模型声明的窗口）等价于恢复默认，不落覆盖值 ——
 * 否则 localStorage 里会留一条"改了但看起来没改"的记录，换模型后自己也分不清。
 */
const onCtxSlide = (v) => {
  const idx = Math.max(0, Math.min(ctxSteps.value.length - 1, Number(v) || 0))
  const tokens = ctxSteps.value[idx]
  modelStore.setContextWindow(props.model?.name, tokens >= ctxWindow.value ? null : tokens)
}
const resetCtx = () => modelStore.setContextWindow(props.model?.name, null)
</script>

<style scoped>
.md-pop {
  padding: 2px 2px 4px;
  font-size: var(--dcdr-fs-xs);
  line-height: 1.5;
  color: var(--dcdr-text-1);
}

.md-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.md-title {
  font-size: var(--dcdr-fs-sm);
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.md-id {
  flex: none;
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
}

.md-intro {
  margin: 6px 0 10px;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
}

.md-sec {
  padding-top: 10px;
  border-top: 1px solid var(--dcdr-border);
}

.md-sec + .md-sec {
  margin-top: 10px;
}

.md-sec-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 2px;
}

.md-k {
  color: var(--dcdr-text-2);
}

.md-v {
  color: var(--dcdr-accent);
  font-weight: 600;
}

.md-off {
  padding: 4px 0;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
}

.md-tip {
  margin-top: 14px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
}

.md-reset {
  margin-top: 4px;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
}

.md-reset:hover {
  text-decoration: underline;
}

.md-pop :deep(.el-slider__marks-text) {
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
}
</style>
