<template>
  <div
    class="ad-resizer"
    :class="{ dragging }"
    role="separator"
    aria-orientation="vertical"
    aria-label="拖动调整产物面板宽度，双击恢复默认"
    :aria-valuemin="min"
    :aria-valuemax="max"
    :aria-valuenow="width"
    tabindex="0"
    title="拖动调整产物面板宽度，双击恢复默认"
    @pointerdown="start"
    @keydown="onKeydown"
    @dblclick="reset"
  ></div>
</template>

<script setup>
import { onBeforeUnmount, ref } from 'vue'

const props = defineProps({
  width: { type: Number, required: true },
  min: { type: Number, default: 360 },
  max: { type: Number, default: 760 }
})

const emit = defineEmits(['resize'])
const dragging = ref(false)
let stopDrag = null

function clamp(value) {
  return Math.round(Math.min(props.max, Math.max(props.min, value)))
}

function start(e) {
  if (e.button !== 0) return
  e.preventDefault()
  const startX = e.clientX
  const startWidth = props.width
  dragging.value = true

  const move = (ev) => emit('resize', clamp(startWidth - (ev.clientX - startX)))
  const up = () => {
    dragging.value = false
    window.removeEventListener('pointermove', move)
    window.removeEventListener('pointerup', up)
    document.body.style.userSelect = ''
    stopDrag = null
  }

  document.body.style.userSelect = 'none'
  window.addEventListener('pointermove', move)
  window.addEventListener('pointerup', up)
  stopDrag = up
}

function onKeydown(e) {
  // 面板在右侧：向左拖是变宽，方向键按视觉方向给
  if (e.key === 'ArrowLeft') emit('resize', clamp(props.width + 24))
  else if (e.key === 'ArrowRight') emit('resize', clamp(props.width - 24))
  else if (e.key === 'Home') emit('resize', props.min)
  else if (e.key === 'End') emit('resize', props.max)
  else return
  e.preventDefault()
}

function reset() {
  emit('resize', 520)
}

onBeforeUnmount(() => {
  if (stopDrag) stopDrag()
})
</script>

<style scoped>
.ad-resizer {
  position: absolute;
  left: -3px;
  top: 0;
  bottom: 0;
  width: 6px;
  z-index: 1;
  cursor: col-resize;
  touch-action: none;
  pointer-events: auto;
}

.ad-resizer::after {
  content: '';
  position: absolute;
  left: 2px;
  top: 0;
  bottom: 0;
  width: 1px;
  background: transparent;
  transition: background-color var(--dcdr-dur) var(--dcdr-ease);
}

/* 小抓手：三个点始终露一点，悬浮/拖拽时变强调色 */
.ad-resizer::before {
  content: '';
  position: absolute;
  left: 50%;
  top: 50%;
  width: 4px;
  height: 4px;
  border-radius: 50%;
  background: var(--dcdr-text-3);
  box-shadow: 0 -10px 0 var(--dcdr-text-3), 0 10px 0 var(--dcdr-text-3);
  transform: translate(-50%, -50%);
  opacity: 0.65;
  pointer-events: none;
  transition: background-color var(--dcdr-dur) var(--dcdr-ease),
    box-shadow var(--dcdr-dur) var(--dcdr-ease),
    opacity var(--dcdr-dur) var(--dcdr-ease);
}

.ad-resizer:hover::after,
.ad-resizer.dragging::after { background: var(--dcdr-accent); }

.ad-resizer:hover::before,
.ad-resizer.dragging::before {
  background: var(--dcdr-accent);
  box-shadow: 0 -10px 0 var(--dcdr-accent), 0 10px 0 var(--dcdr-accent);
  opacity: 1;
}

/*
 * 停靠模式：遮罩只剩右侧一条固定宽度，不压暗、不拦截对话点击；
 * .chat-area 同步让出相同右边距，两栏真正并排。
 */
/* 提权到 .ap-mask.ap-mask.docked：基础 .ap-mask 是 scoped 规则，
   同权重时样式注入顺序可能把它排到后面，导致 inset:0 又盖回来 */
:global(.ap-mask.ap-mask.docked) {
  position: fixed;
  top: var(--dcdr-header-h);
  right: 0;
  bottom: 0;
  left: auto;
  width: var(--artifact-dock-w, 520px);
  display: flex;
  justify-content: flex-end;
  background: transparent;
  pointer-events: none;
}

:global(.ap-mask.docked .ap-panel) {
  width: 100%;
  height: 100%;
  margin-left: auto;
  pointer-events: auto;
  box-shadow: -16px 0 44px #00000066;
}

:global(.chat-mode:has(.ap-mask.docked) .chat-area) {
  margin-right: var(--artifact-dock-w, 520px);
  transition: margin-right var(--dcdr-dur) var(--dcdr-ease);
}
</style>
