/**
 * Mermaid 图表渲染（懒加载）。
 *
 * 四个约束决定了这里的写法：
 *
 * 1. **体积**：mermaid 打包后接近 3MB，绝不能进主包。用动态 `import()`，第一次真的遇到图表才下载，
 *    没用过图表的会话一个字节都不多花。
 *
 * 2. **注入方式**：正文是 markdown-it 渲染后经 `v-html` 注入的静态 DOM，里面没有 Vue 组件实例，
 *    所以只能「渲染时留占位 + DOM 就绪后扫一遍」，思路与 useCodeBlock 的事件委托一致。
 *    占位节点用 `data-mermaid-src`（encodeURIComponent 编码）携带源码 —— 源码里可能含引号、
 *    反引号、尖括号，直接塞进属性会破坏 HTML。
 *
 * 3. **流式**：文本收到一半时 ` ```mermaid ` 这个 fence 还没闭合，提前渲染会画出半张图或直接报错。
 *    因此 `useMarkdown` 只在 `env.mermaid` 为真时才输出占位节点，流式路径不开启它 ——
 *    流式期间显示为普通代码块，落库后的静态消息才变成图。
 *
 * 4. **主题**：mermaid 的配色在 `initialize()` 时定死、渲染进 SVG 的内联样式，没有运行时跟随能力。
 *    所以主题切换必须「重新 initialize + 重画已渲染的图」，见 {@link watchTheme} ——
 *    只改容器底色而不重画，深色主题下 #333 的连线会直接消失。
 *
 * 安全性：图的内容来自模型输出，属于不可信输入，`securityLevel` 固定为 `strict`
 * （禁用图内 HTML 标签、click 绑定与内联脚本），不要为了「图更好看」改成 loose。
 */

import { copyText } from './useCodeBlock'

let mermaidPromise = null
/** 渲染实例序号：mermaid 用 id 在内部建临时 DOM，id 撞车会拿到上一张图的残留 */
let renderSeq = 0
/** 上一次 initialize 用的主题：主题切换后必须重新初始化，否则新画的图仍是旧配色 */
let appliedTheme = null
/** 主题监听只注册一次（懒加载完成时注册） */
let themeObserver = null

/** 当前生效主题：以 <html data-theme> 为准（theme store 是唯一写入方），不依赖 Pinia 实例 */
function currentTheme() {
  if (typeof document === 'undefined') return 'light'
  return document.documentElement.getAttribute('data-theme') === 'dark' ? 'dark' : 'light'
}

/**
 * mermaid 初始化配置：配色跟着应用主题走。
 * <p>图块底色与气泡一致（深色主题下不再是一块刺眼的白），因此图内文字/连线也必须换成暗色主题——
 * 只改容器底色会让 #333 的连线与深色文字在深底上直接消失。
 * <p>节点描边仍要显式指定：mermaid 11 会按填充色现算一个更浅的边框（浅色主题约 #cfcff5），
 * 落在同色系填充上几乎不可见。
 */
function configOf(theme) {
  const dark = theme === 'dark'
  return {
    startOnLoad: false,
    securityLevel: 'strict',
    theme: dark ? 'dark' : 'default',
    themeVariables: {
      fontFamily: 'inherit',
      primaryBorderColor: dark ? '#b9a4ff' : '#9370DB',
      secondaryBorderColor: dark ? '#d8c96e' : '#aaaa33',
      tertiaryBorderColor: dark ? '#b9a4ff' : '#9370DB'
    },
    // useMaxWidth: 让图按容器宽度自适应，否则宽图会把气泡撑出横向滚动条
    flowchart: { useMaxWidth: true },
    sequence: { useMaxWidth: true },
    gantt: { useMaxWidth: true },
    class: { useMaxWidth: true },
    state: { useMaxWidth: true },
    er: { useMaxWidth: true },
    journey: { useMaxWidth: true }
  }
}

/** 主题变了就重新 initialize；返回是否真的换了 */
function applyTheme(mermaid) {
  const theme = currentTheme()
  if (appliedTheme === theme) return false
  mermaid.initialize(configOf(theme))
  appliedTheme = theme
  return true
}

/**
 * 主题切换后重画已经画好的图。
 * <p>SVG 的颜色是渲染时写进内部 &lt;style&gt; 的，不重画就会一直停在旧主题。
 * 只挑渲染成功的节点（失败节点显示的是源码与提示，没有配色可换），清掉标记让渲染流程重跑。
 */
function rerenderAll() {
  const nodes = document.querySelectorAll('[data-mermaid-src][data-mermaid-rendered="ok"]')
  if (!nodes.length) return
  nodes.forEach((el) => { delete el.dataset.mermaidRendered })
  renderMermaidBlocks(document)
}

/** 监听 <html data-theme>：主题切换器只改这一个属性，观察它比每个组件各自订阅更省 */
function watchTheme(mermaid) {
  if (themeObserver || typeof MutationObserver === 'undefined') return
  themeObserver = new MutationObserver(() => {
    if (!applyTheme(mermaid)) return
    rerenderAll()
  })
  themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
}

function loadMermaid() {
  if (!mermaidPromise) {
    mermaidPromise = import('mermaid')
      .then((mod) => {
        const mermaid = mod.default || mod
        mermaid.initialize(configOf(currentTheme()))
        appliedTheme = currentTheme()
        watchTheme(mermaid)
        return mermaid
      })
      .catch((e) => {
        // 失败态不缓存：网络抖动导致的加载失败，下一次有图表时应该再试，而不是永久降级
        mermaidPromise = null
        throw e
      })
  }
  return mermaidPromise
}

function safeDecode(value) {
  if (!value) return ''
  try {
    return decodeURIComponent(value)
  } catch (e) {
    // 属性被外部改写/截断时 decode 会抛 URIError，原样返回比整块消失好
    return value
  }
}

function escapeHtml(s) {
  return String(s == null ? '' : s)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

/** 渲染失败时的降级 HTML：宁可给用户可以自己读的原文，也不要留一片空白 */
function errorHtml(code, message) {
  return '<div class="mermaid-error">'
    + '<div class="mermaid-error-tip">图表渲染失败：' + escapeHtml(message) + '</div>'
    + '<pre class="mermaid-source"><code>' + escapeHtml(code) + '</code></pre>'
    + '</div>'
}

/**
 * 图表块内真正的绘制容器。
 * <p>占位节点外层现在还有工具条与源码页, SVG 只能画进 `.mmd-chart` ——
 * 若整个块 innerHTML 被覆盖, 「图表/代码」切换与下载按钮会一起消失。
 */
function chartOf(el) {
  return el.querySelector('.mmd-chart') || el
}

function renderFallback(el, message) {
  el.dataset.mermaidRendered = 'error'
  chartOf(el).innerHTML = errorHtml(safeDecode(el.dataset.mermaidSrc), message)
}

/**
 * 清掉平移/缩放态。
 * <p>交互态是挂在容器上的类: 一旦渲染失败、SVG 没了, `overflow:hidden` 与 grab 光标还留着,
 * 错误原文就没法横向滚动阅读了(弹窗里尤其明显)。
 */
function clearPanZoom(el) {
  if (!el || el.nodeType !== 1) return
  el.classList.remove('is-panzoom', 'is-panning')
  el.removeAttribute('title')
  el.__panZoom = null
}

/**
 * 把一段 mermaid 源码直接渲染进指定容器（用于弹窗预览，不经过 `data-mermaid-src` 占位节点）。
 * <p>与 {@link renderMermaidBlocks} 共用同一个懒加载实例，所以从正文点开预览不会二次下载。
 */
export async function renderMermaidTo(el, code) {
  if (!el) return
  const src = String(code == null ? '' : code)
  if (!src.trim()) {
    el.innerHTML = ''
    delete el.dataset.mermaidSrc
    delete el.dataset.mermaidRendered
    clearPanZoom(el)
    return
  }
  let mermaid
  try {
    mermaid = await loadMermaid()
  } catch (e) {
    el.innerHTML = errorHtml(src, '图表组件加载失败（' + (e && e.message ? e.message : e) + '）')
    clearPanZoom(el)
    return
  }
  try {
    // 弹窗可能在主题切换之后才打开: 先按当前主题重新初始化, 否则会画出上一套配色
    applyTheme(mermaid)
    await mermaid.parse(src)
    const { svg } = await mermaid.render('mmd-' + (++renderSeq), src)
    el.innerHTML = svg
    // 打上占位标记: 主题再切换时, 全屏预览里的图也能被 rerenderAll 一起重画
    el.dataset.mermaidSrc = encodeURIComponent(src)
    el.dataset.mermaidRendered = 'ok'
    attachPanZoom(el)
  } catch (e) {
    el.innerHTML = errorHtml(src, e && e.message ? e.message : String(e))
    el.dataset.mermaidRendered = 'error'
    clearPanZoom(el)
  }
}

/**
 * 下载指定容器里的图表 SVG(供弹窗工具条复用)。
 * @param {Element|null} container 图区容器或其内的 svg 元素
 * @returns {boolean} 是否成功发起下载
 */
export function downloadMermaidSvg(container) {
  if (!container) return false
  const svg = container.tagName && container.tagName.toLowerCase() === 'svg'
    ? container
    : (container.querySelector ? container.querySelector('svg') : null)
  return downloadSvg(svg)
}

/**
 * 渲染容器内所有尚未处理的 mermaid 占位节点。
 *
 * @param {Element|null} root 承载 `v-html` 的容器；为 null 时直接返回（组件卸载/隐藏时常见）
 */
export async function renderMermaidBlocks(root) {
  if (!root || typeof root.querySelectorAll !== 'function') return
  const nodes = Array.from(root.querySelectorAll('[data-mermaid-src]:not([data-mermaid-rendered])'))
  if (!nodes.length) return

  let mermaid
  try {
    mermaid = await loadMermaid()
  } catch (e) {
    nodes.forEach((el) => renderFallback(el, '图表组件加载失败（' + (e && e.message ? e.message : e) + '）'))
    return
  }
  // 懒加载完成前可能已经切过主题: 按当前主题兜一次, 保证新画的图与页面一致
  applyTheme(mermaid)

  for (const el of nodes) {
    // 异步加载期间节点可能已被父组件替换掉（消息删除/会话切换），跳过僵尸节点
    if (!el.isConnected) continue
    // 同一节点可能被两次触发（onMounted 与内容变化）同时选中: 打标跳过, 避免重复 render
    if (el.dataset.mermaidRendering === '1') continue
    const code = safeDecode(el.dataset.mermaidSrc)
    if (!code.trim()) {
      el.remove()
      continue
    }
    el.dataset.mermaidRendering = '1'
    try {
      // 先 parse 再 render：render 抛错时 mermaid 会往 document.body 里留一个错误图，
      // parse 能把语法错误挡在前面，不污染页面
      await mermaid.parse(code)
      const { svg } = await mermaid.render('mmd-' + (++renderSeq), code)
      const chart = chartOf(el)
      chart.innerHTML = svg
      attachPanZoom(chart)
      el.dataset.mermaidRendered = 'ok'
    } catch (e) {
      renderFallback(el, e && e.message ? e.message : String(e))
    } finally {
      delete el.dataset.mermaidRendering
    }
  }
}

// ===== 工具条交互(图表 / 代码 / 复制 / 下载 / 全屏) =====
// 与 useCodeBlock 同一思路: 按钮在 v-html 注入的静态 DOM 里, 只能走容器事件委托。

/** 按钮文案临时反馈 */
function flash(btn, text) {
  if (!btn.dataset.originLabel) btn.dataset.originLabel = btn.textContent
  btn.textContent = text
  btn.classList.add('is-done')
  clearTimeout(btn.__flashTimer)
  btn.__flashTimer = setTimeout(() => {
    btn.textContent = btn.dataset.originLabel
    btn.classList.remove('is-done')
  }, 1500)
}

/**
 * 下载图表 SVG。
 * <p>mermaid 的 `useMaxWidth` 会把 svg 写成 width/height=100%, 直接存下来在图片查看器里
 * 尺寸会塌成 0; 这里按 viewBox 还原真实像素尺寸再序列化。
 */
function downloadSvg(svgEl) {
  if (!svgEl) return false
  const clone = svgEl.cloneNode(true)
  const vb = String(clone.getAttribute('viewBox') || '').split(/[\s,]+/).map(Number)
  if (vb.length === 4 && vb[2] > 0 && vb[3] > 0) {
    clone.setAttribute('width', String(Math.ceil(vb[2])))
    clone.setAttribute('height', String(Math.ceil(vb[3])))
  }
  clone.removeAttribute('style')
  if (!clone.getAttribute('xmlns')) clone.setAttribute('xmlns', 'http://www.w3.org/2000/svg')

  const xml = new XMLSerializer().serializeToString(clone)
  const blob = new Blob(['<?xml version="1.0" encoding="UTF-8"?>\n' + xml], {
    type: 'image/svg+xml;charset=utf-8'
  })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'mermaid-' + Date.now() + '.svg'
  document.body.appendChild(a)
  a.click()
  a.remove()
  // 立刻 revoke 会让部分浏览器来不及读取 blob
  setTimeout(() => URL.revokeObjectURL(url), 1000)
  return true
}

// ===== 图区交互: 拖拽平移 / 滚轮缩放 / 双指捏合 / 双击重置 =====
// 与 DeepSeek 图表块的手感对齐。状态挂在容器上而不是 SVG 上: 重新渲染只换 SVG,
// 监听器与状态都留在容器上, 不会因为换图而失效。
const PZ_MIN_SCALE = 0.4
const PZ_MAX_SCALE = 6

function pinchDistance(pointers) {
  const [a, b] = Array.from(pointers.values())
  return Math.hypot(a.x - b.x, a.y - b.y)
}

function pinchCenter(pointers) {
  const [a, b] = Array.from(pointers.values())
  return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }
}

function applyView(chart) {
  const st = chart.__panZoom
  const svg = chart.querySelector('svg')
  if (!st || !svg) return
  svg.style.transformOrigin = '0 0'
  svg.style.transform = 'translate(' + st.x + 'px, ' + st.y + 'px) scale(' + st.scale + ')'
}

/** 以光标位置为锚做缩放: 光标下的内容保持不动, 才符合直觉 */
function zoomAt(chart, factor, clientX, clientY) {
  const st = chart.__panZoom
  const svg = chart.querySelector('svg')
  if (!st || !svg || !(factor > 0)) return
  const next = Math.min(PZ_MAX_SCALE, Math.max(PZ_MIN_SCALE, st.scale * factor))
  if (next === st.scale) return
  // 注意: SVG 元素没有 offsetLeft/offsetTop(那是 HTMLElement 的属性), 只能用
  // getBoundingClientRect。它已包含当前 transform, 所以"光标相对当前视觉左上角的偏移"
  // 乘以 (1 - k) 就是位移补偿量, 不需要再推导未变换时的基准点。
  const rect = svg.getBoundingClientRect()
  const k = next / st.scale
  st.x += (clientX - rect.left) * (1 - k)
  st.y += (clientY - rect.top) * (1 - k)
  st.scale = next
  applyView(chart)
}

function resetView(chart) {
  chart.__panZoom = { scale: 1, x: 0, y: 0 }
  applyView(chart)
}

/**
 * 给图表容器挂上平移/缩放交互。幂等: 同一容器重复调用只重置视图, 不会重复绑事件。
 * <p>容器里没有 SVG(渲染中/渲染失败)时直接返回, 失败提示仍可正常阅读。
 */
function attachPanZoom(chart) {
  if (!chart || chart.nodeType !== 1 || !chart.querySelector('svg')) return
  chart.classList.add('is-panzoom')
  chart.setAttribute('title', '滚轮缩放 · 拖拽平移 · 双击重置')
  if (chart.__panZoomBound) {
    resetView(chart)
    return
  }
  chart.__panZoomBound = true
  resetView(chart)

  const pointers = new Map()
  let pinchDist = 0
  let lastX = 0
  let lastY = 0

  chart.addEventListener('pointerdown', (e) => {
    if (e.button != null && e.button !== 0) return
    pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
    if (pointers.size === 1) {
      lastX = e.clientX
      lastY = e.clientY
      chart.classList.add('is-panning')
      // 合成事件/已释放的 pointer 调 setPointerCapture 会抛 NotFoundError,
      // 捕获只是"拖出容器不断线"的优化, 失败不影响拖拽本身
      try {
        if (chart.setPointerCapture) chart.setPointerCapture(e.pointerId)
      } catch (err) { /* 忽略 */ }
    } else if (pointers.size === 2) {
      pinchDist = pinchDistance(pointers)
      chart.classList.remove('is-panning')
    }
  })

  chart.addEventListener('pointermove', (e) => {
    const p = pointers.get(e.pointerId)
    if (!p) return
    p.x = e.clientX
    p.y = e.clientY
    if (pointers.size >= 2) {
      const d = pinchDistance(pointers)
      if (pinchDist > 0 && d > 0) {
        const c = pinchCenter(pointers)
        zoomAt(chart, d / pinchDist, c.x, c.y)
        pinchDist = d
      }
      return
    }
    const st = chart.__panZoom
    if (!st) return
    st.x += e.clientX - lastX
    st.y += e.clientY - lastY
    lastX = e.clientX
    lastY = e.clientY
    applyView(chart)
  })

  const endPointer = (e) => {
    pointers.delete(e.pointerId)
    if (pointers.size < 2) pinchDist = 0
    if (!pointers.size) chart.classList.remove('is-panning')
  }
  chart.addEventListener('pointerup', endPointer)
  chart.addEventListener('pointercancel', endPointer)
  // 拖出容器后松手: 带捕获时 move 仍会派发过来, 只有按键全松开才收尾
  chart.addEventListener('pointerleave', (e) => {
    if (e.buttons === 0) endPointer(e)
  })

  chart.addEventListener('wheel', (e) => {
    // 图区内滚轮用于缩放, 必须拦掉页面滚动
    e.preventDefault()
    // deltaMode=1(按行)时数值量级远小于像素, 先统一换算成像素
    const px = e.deltaMode === 1 ? e.deltaY * 16 : e.deltaY
    zoomAt(chart, Math.exp(-px * 0.0015), e.clientX, e.clientY)
  }, { passive: false })

  chart.addEventListener('dblclick', () => resetView(chart))
}

/** 切换「图表 / 代码」页; 源码首次展示时才写入, 不在 DOM 里存两份 */
function switchTab(block, btn) {
  const toCode = btn.dataset.mmdTab === 'code'
  block.querySelectorAll('.mmd-tab').forEach((b) => {
    b.classList.toggle('is-active', b === btn)
    // role="tab" 的选中态必须同步, 读屏软件只看 aria-selected
    b.setAttribute('aria-selected', b === btn ? 'true' : 'false')
  })
  block.classList.toggle('is-code', toCode)
  if (!toCode) return
  const codeEl = block.querySelector('.mmd-code code')
  if (codeEl && !codeEl.textContent) codeEl.textContent = safeDecode(block.dataset.mermaidSrc)
}

/**
 * 图表工具条的事件委托处理器, 挂在渲染正文的容器上(与 `handleCodeClick` 并列)。
 *
 * @param {Event} e
 * @param {(payload: {code: string, lang: string}) => void} [onFullscreen]
 *        点击「全屏」时回调, 由宿主复用已有的代码/图表预览弹窗
 * @returns {Promise<boolean>} 是否命中了图表工具条(供调用方决定是否继续处理同一次点击)
 */
export async function handleMermaidClick(e, onFullscreen) {
  const target = e.target instanceof Element ? e.target : null
  if (!target) return false
  const btn = target.closest('.mmd-tab, .mmd-copy, .mmd-download, .mmd-fullscreen')
  if (!btn) return false
  const block = btn.closest('.mermaid-block')
  if (!block) return false
  e.stopPropagation()
  e.preventDefault()

  const code = safeDecode(block.dataset.mermaidSrc)

  if (btn.classList.contains('mmd-tab')) {
    switchTab(block, btn)
  } else if (btn.classList.contains('mmd-copy')) {
    const ok = await copyText(code)
    flash(btn, ok ? '✓ 已复制' : '复制失败')
  } else if (btn.classList.contains('mmd-download')) {
    const ok = downloadSvg(block.querySelector('.mmd-chart svg'))
    if (!ok) flash(btn, '暂无可下载图表')
  } else if (btn.classList.contains('mmd-fullscreen')) {
    if (typeof onFullscreen === 'function') onFullscreen({ code, lang: 'mermaid' })
  }
  return true
}
