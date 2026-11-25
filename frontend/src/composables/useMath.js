/**
 * 数学公式渲染（KaTeX，懒加载）。
 *
 * 模型回答里的 $...$ / $$...$$ 之前一直按纯文本显示（`\frac{a}{b}` 原样堆在正文里）。
 * 这里沿用 mermaid 的两段式做法：
 *
 * 1. `useMarkdown` 在渲染 HTML 时把公式换成带 `data-tex` 的占位节点（{@link markMath}），
 *    源码 encodeURIComponent 编码 —— TeX 里有引号、反斜杠、尖括号，直接塞属性会破坏 HTML。
 * 2. DOM 就绪后由 {@link renderMathBlocks} 扫占位节点，懒加载 KaTeX 画出来。
 *
 * 为什么懒加载：KaTeX 的 JS + CSS + 字体约 300KB，会话里没用过公式就不该下载；
 * 这也和 mermaid 的处理保持一致。
 *
 * 刻意不做流式渲染：`$` 还没收尾时提前解析会把 "价格 $5" 当成公式开头。静态消息的文本一定完整。
 */

let katexPromise = null

function loadKatex() {
  if (!katexPromise) {
    // CSS 也走动态导入: 主包不背 KaTeX 的样式与字体
    katexPromise = Promise.all([import('katex'), import('katex/dist/katex.min.css')])
      .then(([mod]) => mod.default || mod)
      .catch((e) => {
        // 失败不缓存: 网络抖动后下一次应该再试
        katexPromise = null
        throw e
      })
  }
  return katexPromise
}

/** markdown-it 已经把 < > & 转义成实体, 交给 KaTeX 前要还原成 TeX 需要的字符 */
const ENTITIES = { '&lt;': '<', '&gt;': '>', '&amp;': '&', '&quot;': '"', '&#39;': "'", '&nbsp;': ' ' }

function decodeEntities(s) {
  return String(s).replace(/&(?:lt|gt|amp|quot|#39|nbsp);/g, (m) => ENTITIES[m] || m)
}

function safeDecode(value) {
  try {
    return decodeURIComponent(value || '')
  } catch (e) {
    return value || ''
  }
}

/** 转成占位节点属性值; 返回空串表示内容为空, 调用方应保留原文 */
function encodeTex(raw) {
  const tex = decodeEntities(raw).trim()
  return tex ? encodeURIComponent(tex) : ''
}

/**
 * 把 HTML 里的数学公式换成占位节点。
 *
 * <p>识别规则刻意保守：`$` 后紧跟空白、或 `$` 前是空白都不算公式 —— 否则
 * "价格 $5 到 $10" 这种正文会被误判成公式。$$...$$ 先处理，避免块级公式被行内规则拆碎。
 *
 * @param {string} html markdown-it 渲染后的 HTML(代码块 / 链接 / 行内代码已由调用方摘走)
 * @returns {string} 换好占位节点、可直接 v-html 的 HTML
 */
export function markMath(html) {
  if (!html || html.indexOf('$') === -1) return html

  let out = html.replace(/\$\$([\s\S]+?)\$\$/g, (m, tex) => {
    const enc = encodeTex(tex)
    return enc ? '<div class="math-block" data-tex="' + enc + '"></div>' : m
  })

  // 行内公式: 前一个字符不能是 $ 或反斜杠; 内容首尾不能是空白/$, 且不跨行
  out = out.replace(/(^|[^\\$])\$([^\s$][^$\n]*?[^\s$]|[^\s$])\$(?!\$)/g, (m, pre, tex) => {
    const enc = encodeTex(tex)
    return enc ? pre + '<span class="math-inline" data-tex="' + enc + '"></span>' : m
  })

  return out
}

/**
 * 渲染容器内所有尚未处理的公式占位节点。
 *
 * @param {Element|null} root 承载 `v-html` 的容器
 */
export async function renderMathBlocks(root) {
  if (!root || typeof root.querySelectorAll !== 'function') return
  const nodes = Array.from(root.querySelectorAll('[data-tex]:not([data-math-rendered])'))
  if (!nodes.length) return

  let katex
  try {
    katex = await loadKatex()
  } catch (e) {
    // 加载失败: 把 TeX 原文还给用户, 不能只留一个空节点
    nodes.forEach((el) => {
      el.textContent = safeDecode(el.dataset.tex)
      el.classList.add('math-fallback')
    })
    return
  }

  for (const el of nodes) {
    if (!el.isConnected) continue
    const tex = safeDecode(el.dataset.tex)
    if (!tex) {
      el.remove()
      continue
    }
    const display = el.classList.contains('math-block')
    if (display) el.classList.add('is-rendered')
    try {
      katex.render(tex, el, {
        displayMode: display,
        throwOnError: false,
        strict: 'ignore',
        output: 'html'
      })
      el.dataset.mathRendered = 'ok'
    } catch (e) {
      el.textContent = tex
      el.classList.add('math-fallback')
    }
  }
}
