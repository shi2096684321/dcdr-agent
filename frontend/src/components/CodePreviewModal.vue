<template>
  <div v-if="visible" class="code-preview-modal" @click.self="close" @keydown.esc="close">
    <div class="cp-panel">
      <div class="cp-head">
        <span class="cp-icon">{{ isDiagram ? '▦' : '▶' }}</span>
        <span class="cp-title">{{ isDiagram ? '图表预览' : '运行预览' }}</span>
        <span class="cp-lang">{{ langLabel(lang) }}</span>
        <div class="cp-actions">
          <button class="cp-btn" @click="copy"><template v-if="copied"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12.5l4.5 4.5L19 7"/></svg>已复制</template><template v-else>复制代码</template></button>
          <button v-if="isDiagram" class="cp-btn" @click="downloadDiagram">下载 SVG</button>
          <button v-if="!isDiagram" class="cp-btn" @click="openInNewTab">新窗口打开</button>
          <button class="cp-btn cp-close" @click="close">关闭</button>
        </div>
      </div>
      <!-- mermaid: 直接渲染成 SVG。输出是静态图(securityLevel=strict 禁掉了图内脚本),
           放在宿主页面里没有沙箱需求; 走 iframe 反而拿不到应用内的 mermaid 实例 -->
      <div v-if="isDiagram" ref="diagramEl" class="cp-diagram"></div>
      <!-- 沙箱 iframe: 只给脚本/表单/弹窗权限, 不给 allow-same-origin,
           生成的代码无法访问宿主页面的 localStorage / Cookie / DOM -->
      <iframe
        v-else
        :key="frameKey"
        class="cp-frame"
        :srcdoc="doc"
        sandbox="allow-scripts allow-modals allow-forms allow-popups"
        referrerpolicy="no-referrer"
        title="代码运行预览"
      ></iframe>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue'
import { buildPreviewDoc, isDiagramLang, langLabel, copyText } from '@/composables/useCodeBlock'
import { renderMermaidTo, downloadMermaidSvg } from '@/composables/useMermaid'

const props = defineProps({
  visible: { type: Boolean, default: false },
  code: { type: String, default: '' },
  lang: { type: String, default: '' }
})
const emit = defineEmits(['update:visible'])

const copied = ref(false)
// 每次打开都换 key, 强制重建 iframe(避免上一次运行的定时器/状态残留)
const frameKey = ref(0)
const doc = computed(() => buildPreviewDoc(props.code, props.lang))

// ===== mermaid 图表模式 =====
// 与"运行预览"共用同一个弹窗: 交互(关闭/复制)一致, 差异只在内容区是 SVG 还是沙箱 iframe
const isDiagram = computed(() => isDiagramLang(props.lang))
const diagramEl = ref(null)

async function paintDiagram() {
  if (!isDiagram.value) return
  // visible 为 true 时本组件刚挂载, DOM 还没出来
  await nextTick()
  renderMermaidTo(diagramEl.value, props.code)
}

// immediate: 挂载时就已经 visible 的调用方(测试页/将来别的入口)不会触发普通 watch,
// 图表会一直停在空白区 —— iframe 那条路靠 srcdoc 自动生效, 图表这条路必须自己补一次。
// code/lang 也要监听: 弹窗已打开时切到另一段图表/代码, visible 没变化, 只监听 visible 会一直显示上一张图。
watch(() => [props.visible, props.code, props.lang], ([v]) => {
  if (v) {
    frameKey.value += 1
    copied.value = false
    paintDiagram()
  }
}, { immediate: true })

function downloadDiagram() {
  downloadMermaidSvg(diagramEl.value)
}

function close() {
  emit('update:visible', false)
}

async function copy() {
  const ok = await copyText(props.code)
  if (!ok) return
  copied.value = true
  setTimeout(() => { copied.value = false }, 1500)
}

// 新窗口打开: 用 Blob URL, 带 noopener 切断 opener, 源码页无法反向操作本应用
function openInNewTab() {
  const blob = new Blob([doc.value], { type: 'text/html;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  window.open(url, '_blank', 'noopener,noreferrer')
  setTimeout(() => URL.revokeObjectURL(url), 60000)
}

function onKeydown(e) {
  if (e.key === 'Escape' && props.visible) close()
}
onMounted(() => window.addEventListener('keydown', onKeydown))
onUnmounted(() => window.removeEventListener('keydown', onKeydown))
</script>

<style scoped>
.code-preview-modal { position: fixed; inset: 0; background: rgba(15, 23, 42, 0.72); z-index: var(--dcdr-z-preview); display: flex; align-items: center; justify-content: center; padding: 32px; animation: cpFade 0.18s ease; }
@keyframes cpFade { from { opacity: 0; } to { opacity: 1; } }
.cp-panel { width: min(1100px, 100%); height: min(760px, 100%); background: var(--dcdr-surface); border-radius: 14px; display: flex; flex-direction: column; overflow: hidden; box-shadow: 0 24px 72px rgba(0, 0, 0, 0.4); }
.cp-head { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-surface); }
.cp-icon { color: var(--dcdr-success); font-size: var(--dcdr-fs-xs); }
.cp-title { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-1); }
.cp-lang { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); border-radius: 6px; padding: 2px 8px; font-family: monospace; }
.cp-actions { margin-left: auto; display: flex; gap: 8px; }
.cp-btn { display: inline-flex; align-items: center; gap: 5px; border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); padding: 5px 12px; border-radius: 8px; cursor: pointer; transition: 0.15s ease; transition-property: var(--dcdr-transition-props); }
.cp-btn svg { width: 12px; height: 12px; }
.cp-btn:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); }
.cp-close:hover { border-color: var(--dcdr-danger); color: var(--dcdr-danger); }
.cp-frame { flex: 1; width: 100%; border: none; background: var(--dcdr-surface); }
/* 图表区底色跟着主题: 图的配色由 useMermaid 按当前主题初始化(default / dark),
   两边必须是同一套 —— 浅色图配深色底(或反之)连线和文字都会看不清。 */
.cp-diagram { flex: 1; width: 100%; overflow: auto; padding: 24px; background: var(--dcdr-mermaid-bg); display: flex; align-items: center; justify-content: center; }
.cp-diagram :deep(svg) { max-width: 100%; height: auto; }
/* 与正文里的图表一致: 滚轮缩放 / 拖拽平移 / 双击重置 */
.cp-diagram.is-panzoom { position: relative; overflow: hidden; touch-action: none; cursor: grab; user-select: none; }
.cp-diagram.is-panzoom.is-panning { cursor: grabbing; }
</style>
