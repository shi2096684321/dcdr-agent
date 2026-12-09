import { computed, onBeforeUnmount, ref, watch } from 'vue'

export const DOCK_MIN_WIDTH = 360
export const DOCK_MAX_WIDTH = 760
export const DOCK_DEFAULT_WIDTH = 520
const DOCK_STORAGE_KEY = 'dcdr-artifact-dock-w'
const DOCK_BREAKPOINT = 1200
// 左侧图标轨 + 会话侧栏 + 一段可读的对话宽度；面板再宽就会把对话挤没
const RESERVED_LEFT_WIDTH = 820

function readWidth() {
  try {
    const saved = Number(localStorage.getItem(DOCK_STORAGE_KEY))
    if (Number.isFinite(saved) && saved > 0) return saved
  } catch {
    // 隐私模式 / 禁用 localStorage：用默认宽度即可
  }
  return DOCK_DEFAULT_WIDTH
}

/**
 * 产物面板停靠状态。
 * <p>
 * 宽屏（≥1200px）且面板打开时，给 .chat-area 让出 --artifact-dock-w 的右边距，
 * 面板用 fixed 定位停在那块空间里；窄屏保持原来的全屏遮罩抽屉。
 */
export function useArtifactDock(isOpen) {
  const wide = ref(typeof window !== 'undefined' && window.matchMedia(`(min-width: ${DOCK_BREAKPOINT}px)`).matches)
  const width = ref(readWidth())
  const dockOpen = computed(() => wide.value && isOpen.value)
  const media = typeof window !== 'undefined'
    ? window.matchMedia(`(min-width: ${DOCK_BREAKPOINT}px)`)
    : null

  function maxWidth() {
    if (typeof window === 'undefined') return DOCK_MAX_WIDTH
    return Math.max(DOCK_MIN_WIDTH, Math.min(DOCK_MAX_WIDTH, window.innerWidth - RESERVED_LEFT_WIDTH))
  }

  function clamp(value) {
    return Math.round(Math.min(maxWidth(), Math.max(DOCK_MIN_WIDTH, value)))
  }

  // 存下来的宽度可能超过当前窗口允许的上限，先收敛再渲染，避免拖拽起点虚高
  width.value = clamp(width.value)

  function apply() {
    if (typeof document === 'undefined') return
    // 宽度变量是全局的；"是否停靠"由 :has(.ap-mask.docked) 按当前 ChatView 实例判断，
    // 否则空间模式开着面板切到对话模式时，对话区会残留一段右边距
    document.documentElement.style.setProperty('--artifact-dock-w', `${clamp(width.value)}px`)
  }

  function setWidth(value) {
    width.value = clamp(value)
    try {
      localStorage.setItem(DOCK_STORAGE_KEY, String(width.value))
    } catch {
      // 存不了不影响本次拖拽
    }
    apply()
  }

  function onWideChange(e) {
    wide.value = e.matches
    apply()
  }

  function onViewportResize() {
    apply()
  }

  if (media) media.addEventListener('change', onWideChange)
  if (typeof window !== 'undefined') window.addEventListener('resize', onViewportResize)
  watch(dockOpen, apply, { immediate: true })

  onBeforeUnmount(() => {
    if (media) media.removeEventListener('change', onWideChange)
    if (typeof window !== 'undefined') window.removeEventListener('resize', onViewportResize)
  })

  return { dockOpen, width, minWidth: DOCK_MIN_WIDTH, maxWidth: DOCK_MAX_WIDTH, setWidth }
}
