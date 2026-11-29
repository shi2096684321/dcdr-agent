import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'

/** 距底部多少像素以内算"在底部": 留一点余量, 轻微滚动不算离开 */
const BOTTOM_THRESHOLD = 120

/**
 * 消息区的滚动与右侧问题导航（从 ChatView 抽出，第 2 批）。
 *
 * <p>这两件事必须放在一起：导航要贴消息区的垂直中线、要按"哪一条已经滚过视口上沿"算当前项，
 * 而"贴着底部才跟随"也要用同一个滚动容器。拆成两个 composable 只会来回传 msgBox。
 *
 * <p>DOM 归属仍在父组件（模板里的 ref="msgBox" / ref="msgWrap"），这里只接管读写与度量：
 * 定时器、ResizeObserver、requestAnimationFrame 的清理也都在本模块的 onUnmounted 里，
 * 父组件不必再记得它们。
 *
 * @param {object} ctx
 * @param {import('vue').ComputedRef<Array<{key: string, text: string}>>} ctx.navItems 导航条目（用户问过的问题）
 * @param {import('vue').ComputedRef<Array<{key: string}>>} ctx.rows 回合列表（用于定位"最新一轮"）
 * @param {import('vue').Ref<Array>} ctx.messages 当前会话消息
 * @param {import('vue').Ref<boolean>} ctx.streaming 是否正在流式生成
 */
export function useMessageScroll({ navItems, rows, messages, streaming }) {
  const msgBox = ref(null)
  /** 消息区外层(含右侧导航带), 用来判断"还有没有地方放导航" */
  const msgWrap = ref(null)
  /**
   * 消息区纵向滚动条的实际占位宽度(实测, 不猜值)。
   * 消息区有滚动条、底部输入区没有: 不把这个宽度补给输入区, 输入框右边缘就会比气泡多出这一条,
   * 左侧却仍对齐 —— 看上去就是"输入框和对话没对齐"。写到 --chat-scrollbar-w 交给 CSS。
   */
  const scrollbarW = ref(0)
  function measureScrollbar() {
    const el = msgBox.value
    if (!el) return
    scrollbarW.value = Math.max(0, el.offsetWidth - el.clientWidth)
  }
  /** 是否贴在底部: 只决定流式新内容要不要自动跟随(按钮的显示条件另算, 见 latestTurnBelow) */
  const nearBottom = ref(true)

  // ===== 右侧问题导航 =====
  /** 回合 key → DOM 元素, 供导航跳转与"当前在哪一条"的判断 */
  const rowEls = new Map()
  function setRowEl(key, el) {
    if (el) rowEls.set(key, el)
    else rowEls.delete(key)
  }

  /** 当前所处的问题下标（按"哪一条已经滚过视口上沿"算） */
  const navActive = ref(0)
  /** 消息区宽度：窄了就不显示导航 —— 宁可少一个便利功能，也不能压住正文 */
  const navRoom = ref(0)
  /** 是否被"钉住"（用户点了图标）。悬浮展开是临时态，由组件自己管理，不落在这里 */
  const navPinned = ref(false)
  /** 有没有条件放这个导航（问题够多 + 宽度够） */
  const navVisible = computed(() => navItems.value.length > 1 && navRoom.value >= 760)

  // 窗口变窄 / 切到短会话时取消钉住, 避免"钉着一个已不存在的面板"这种状态残留
  watch(navVisible, (v) => { if (!v) navPinned.value = false })

  let navScrollRaf = 0
  function onMessagesScroll() {
    if (navScrollRaf) return
    navScrollRaf = requestAnimationFrame(() => {
      navScrollRaf = 0
      nearBottom.value = isNearBottom()
      syncLatestTurnBelow()
      syncNavActive()
    })
  }

  function syncNavActive() {
    const box = msgBox.value
    if (!box) return
    // 视口上沿往下 80px: 刚滚过去的那条就算"当前", 而不是要求它正好在最顶上
    const line = box.getBoundingClientRect().top + 80
    let idx = 0
    navItems.value.forEach((item, i) => {
      const el = rowEls.get(item.key)
      if (el && el.getBoundingClientRect().top <= line) idx = i
    })
    navActive.value = idx
  }

  function jumpTo(item) {
    const el = rowEls.get(item.key)
    if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }

  let navObserver = null
  onMounted(() => {
    // 消息区的 scrollbar-gutter 保证滚动条始终占位, 挂载后量一次就是稳定值
    nextTick(measureScrollbar)
    // 观察外层而不是消息区本身: 导航一出现就会改消息区的 padding-right,
    // 拿被改的那个元素的宽度做判断会形成"显示→变窄→隐藏→变宽"的抖动
    const el = msgWrap.value
    if (!el) return
    navRoom.value = el.clientWidth
    if (typeof ResizeObserver === 'undefined') return
    // 侧栏折叠/窗口缩放都会改变这块区域的宽度, 用观察者而不是只监听 window resize:
    // 侧栏宽度是过渡动画, window 不会触发事件
    navObserver = new ResizeObserver((entries) => {
      navRoom.value = entries[0]?.contentRect?.width || 0
    })
    navObserver.observe(el)
  })
  onUnmounted(() => { navObserver?.disconnect() })

  // 消息增减(加载历史 / 新的一轮)后重算"当前问题"与"最新一轮是否在视口内"
  watch(() => navItems.value.length, () => nextTick(syncNavActive))
  watch(() => rows.value.length, () => nextTick(syncLatestTurnBelow))

  // ===== 滚动 =====
  /** 距底部是否在阈值内(轻微滚动不算离开) */
  function isNearBottom() {
    const box = msgBox.value
    if (!box) return true
    return box.scrollHeight - box.scrollTop - box.clientHeight <= BOTTOM_THRESHOLD
  }

  /** 强制滚到底: 发送消息、切会话这类"用户明确要看最新内容"的场景用, 不受上滚影响 */
  function forceScrollBottom() {
    nextTick(() => {
      const box = msgBox.value
      if (!box) return
      box.scrollTop = box.scrollHeight
      nearBottom.value = true
    })
  }

  /**
   * 流式跟随: 只在用户本来就贴着底部时才滚动。
   * <p>不能无条件滚: 用户上滚查看历史时, 每个 chunk 都把视口拽回底部, 等于永远看不完 ——
   * 那样"回到最新对话"按钮也几乎不会出现。
   */
  function scrollBottom() {
    if (nearBottom.value) forceScrollBottom()
  }

  /** 最后一轮对话的 DOM 节点(与右侧问题导航共用同一份 rowEls) */
  function latestTurnEl() {
    const last = rows.value[rows.value.length - 1]
    return last ? rowEls.get(last.key) : null
  }

  /** 最新一轮是否还整个在视口下方(用户正在看更早的消息) */
  const latestTurnBelow = ref(false)

  function syncLatestTurnBelow() {
    const box = msgBox.value
    const el = latestTurnEl()
    if (!box || !el) {
      latestTurnBelow.value = false
      return
    }
    const boxRect = box.getBoundingClientRect()
    const rect = el.getBoundingClientRect()
    // 只认"这一轮还没进入视口": 只要它的顶部已经出现在视口里, 用户就算"在最新对话处"——
    // 哪怕正在读这轮回答的后半段(开头被滚过去), 也不该弹"回到最新对话"。
    latestTurnBelow.value = rect.top > boxRect.bottom - 40
  }

  /** 有内容、且最新一轮还整个在视口下方时才显示按钮 */
  const showScrollToBottom = computed(() =>
    latestTurnBelow.value && (messages.value.length > 0 || streaming.value))

  /**
   * 回到最新一次对话: 滚到最后一轮的<b>顶部</b>, 不是回答结尾。
   * <p>滚动到底部只能看到最新回答的最后几行, 用户还得自己往回找这轮的提问与开头。
   */
  function jumpToLatest() {
    const box = msgBox.value
    const el = latestTurnEl()
    if (!box || !el) { jumpToBottom(); return }
    // 先离开"贴底"状态: 否则紧接着到达的流式 chunk 会立刻把视口拽回底部, 这次跳转等于没做
    nearBottom.value = false
    const delta = el.getBoundingClientRect().top - box.getBoundingClientRect().top + box.scrollTop - 8
    box.scrollTo({ top: Math.max(0, delta), behavior: 'smooth' })
  }

  /** 兜底: 没有任何回合 DOM 时退回滚到底 */
  function jumpToBottom() {
    const box = msgBox.value
    if (!box) return
    nearBottom.value = true
    box.scrollTo({ top: box.scrollHeight, behavior: 'smooth' })
  }

  return {
    msgBox, msgWrap, scrollbarW, nearBottom,
    rowEls, setRowEl,
    navActive, navRoom, navPinned, navVisible, onMessagesScroll, jumpTo,
    isNearBottom, forceScrollBottom, scrollBottom, showScrollToBottom, jumpToLatest
  }
}
