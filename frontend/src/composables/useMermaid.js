/**
 * Mermaid 图表渲染（懒加载）。
 *
 * 三个约束决定了这里的写法：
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
 * 安全性：图的内容来自模型输出，属于不可信输入，`securityLevel` 固定为 `strict`
 * （禁用图内 HTML 标签、click 绑定与内联脚本），不要为了「图更好看」改成 loose。
 */

let mermaidPromise = null
/** 渲染实例序号：mermaid 用 id 在内部建临时 DOM，id 撞车会拿到上一张图的残留 */
let renderSeq = 0

function loadMermaid() {
  if (!mermaidPromise) {
    mermaidPromise = import('mermaid')
      .then((mod) => {
        const mermaid = mod.default || mod
        mermaid.initialize({
          startOnLoad: false,
          securityLevel: 'strict',
          theme: 'default',
          themeVariables: { fontFamily: 'inherit' },
          // useMaxWidth: 让图按容器宽度自适应，否则宽图会把气泡撑出横向滚动条
          flowchart: { useMaxWidth: true },
          sequence: { useMaxWidth: true },
          gantt: { useMaxWidth: true },
          class: { useMaxWidth: true },
          state: { useMaxWidth: true },
          er: { useMaxWidth: true },
          journey: { useMaxWidth: true }
        })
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

function renderFallback(el, message) {
  el.dataset.mermaidRendered = 'error'
  el.innerHTML = errorHtml(safeDecode(el.dataset.mermaidSrc), message)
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
    return
  }
  let mermaid
  try {
    mermaid = await loadMermaid()
  } catch (e) {
    el.innerHTML = errorHtml(src, '图表组件加载失败（' + (e && e.message ? e.message : e) + '）')
    return
  }
  try {
    await mermaid.parse(src)
    const { svg } = await mermaid.render('mmd-' + (++renderSeq), src)
    el.innerHTML = svg
  } catch (e) {
    el.innerHTML = errorHtml(src, e && e.message ? e.message : String(e))
  }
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

  for (const el of nodes) {
    // 异步加载期间节点可能已被父组件替换掉（消息删除/会话切换），跳过僵尸节点
    if (!el.isConnected) continue
    const code = safeDecode(el.dataset.mermaidSrc)
    if (!code.trim()) {
      el.remove()
      continue
    }
    try {
      // 先 parse 再 render：render 抛错时 mermaid 会往 document.body 里留一个错误图，
      // parse 能把语法错误挡在前面，不污染页面
      await mermaid.parse(code)
      const { svg } = await mermaid.render('mmd-' + (++renderSeq), code)
      el.innerHTML = svg
      el.dataset.mermaidRendered = 'ok'
    } catch (e) {
      renderFallback(el, e && e.message ? e.message : String(e))
    }
  }
}
