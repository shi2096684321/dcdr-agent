import { ref } from 'vue'
import MarkdownIt from 'markdown-it'
import hljs from 'highlight.js/lib/core'
import 'highlight.js/styles/atom-one-dark.css'
import bash from 'highlight.js/lib/languages/bash'
import css from 'highlight.js/lib/languages/css'
import java from 'highlight.js/lib/languages/java'
import javascript from 'highlight.js/lib/languages/javascript'
import json from 'highlight.js/lib/languages/json'
import markdown from 'highlight.js/lib/languages/markdown'
import python from 'highlight.js/lib/languages/python'
import shell from 'highlight.js/lib/languages/shell'
import sql from 'highlight.js/lib/languages/sql'
import typescript from 'highlight.js/lib/languages/typescript'
import xml from 'highlight.js/lib/languages/xml'
import yaml from 'highlight.js/lib/languages/yaml'
import { canPreviewCode, isDiagramLang, langLabel } from './useCodeBlock'
import { markMath } from './useMath'
import { unlinkFileNames } from '../utils/markdownLink'

/**
 * 静态注册: 模型最常输出的语言, 随主包加载, 首次渲染即可高亮。
 * <p>不引 `highlight.js/lib/common`(36 种语言全进主包)。别名(js / ts / sh / yml / html ...)
 * 由 highlight.js 的语言定义自带, 不用手工登记。
 */
const HLJS_LANGS = {
  bash, css, java, javascript, json, markdown, python, shell, sql,
  typescript, xml, yaml
}
Object.keys(HLJS_LANGS).forEach((name) => hljs.registerLanguage(name, HLJS_LANGS[name]))

/**
 * 按需注册: 出现频率较低的语言拆成独立 chunk, 第一次遇到时才下载
 * (见 docs/frontend-optimization.md 第 13 项)。
 * <p>键是代码块里可能写的名字(含常见别名), 值是语言定义的 loader。
 * 未注册前 highlight.js 不认识别名, 所以别名必须在这里显式登记。
 */
const loadC = () => import('highlight.js/lib/languages/c')
const loadCpp = () => import('highlight.js/lib/languages/cpp')
const loadCsharp = () => import('highlight.js/lib/languages/csharp')
const loadDiff = () => import('highlight.js/lib/languages/diff')
const loadDocker = () => import('highlight.js/lib/languages/dockerfile')
const loadGo = () => import('highlight.js/lib/languages/go')
const loadIni = () => import('highlight.js/lib/languages/ini')
const loadKotlin = () => import('highlight.js/lib/languages/kotlin')
const loadNginx = () => import('highlight.js/lib/languages/nginx')
const loadPhp = () => import('highlight.js/lib/languages/php')
const loadRuby = () => import('highlight.js/lib/languages/ruby')
const loadRust = () => import('highlight.js/lib/languages/rust')
const LAZY_LANGS = {
  c: ['c', loadC], h: ['c', loadC],
  cpp: ['cpp', loadCpp], 'c++': ['cpp', loadCpp], cc: ['cpp', loadCpp], cxx: ['cpp', loadCpp], hpp: ['cpp', loadCpp],
  csharp: ['csharp', loadCsharp], cs: ['csharp', loadCsharp], 'c#': ['csharp', loadCsharp],
  diff: ['diff', loadDiff], patch: ['diff', loadDiff],
  dockerfile: ['dockerfile', loadDocker], docker: ['dockerfile', loadDocker],
  go: ['go', loadGo], golang: ['go', loadGo],
  ini: ['ini', loadIni], toml: ['ini', loadIni], properties: ['ini', loadIni],
  kotlin: ['kotlin', loadKotlin], kt: ['kotlin', loadKotlin], kts: ['kotlin', loadKotlin],
  nginx: ['nginx', loadNginx], nginxconf: ['nginx', loadNginx],
  php: ['php', loadPhp],
  ruby: ['ruby', loadRuby], rb: ['ruby', loadRuby],
  rust: ['rust', loadRust], rs: ['rust', loadRust]
}

/**
 * 按需语言加载完成后自增。
 * <p>highlightCode 里读取它, 于是调用 renderBubbleHtml 的 computed / 模板会自动依赖它:
 * 语言包下载完 → 版本号 +1 → 用到该语言的气泡重新渲染出高亮版本, 无需调用方关心。
 */
const langVersion = ref(0)
const langLoading = new Map()
// 已经失败过的语言: 动态 import 的失败结果会被模块系统缓存, 再调一次只会拿到同一个 rejected
// promise。若不记住失败, 每个含该语言的气泡每次重渲染都会再 import 一遍、再 warn 一遍。
// 断网/发版后 chunk 404 这类问题重试也好不了, 交给刷新页面重新加载。
const langFailed = new Set()
function ensureLang(name) {
  const entry = LAZY_LANGS[name]
  if (!entry) return
  const [canonical, loader] = entry
  if (hljs.getLanguage(canonical) || langLoading.has(canonical) || langFailed.has(canonical)) return
  const p = loader()
    .then((mod) => {
      hljs.registerLanguage(canonical, mod.default)
      // 本身就叫 canonical 的写法已可识别; 其余别名补登记, 下次直接命中
      const aliases = Object.keys(LAZY_LANGS).filter((k) => LAZY_LANGS[k][0] === canonical && k !== canonical)
      if (aliases.length) hljs.registerAliases(aliases, { languageName: canonical })
      langVersion.value++
    })
    .catch((e) => {
      // 下载失败(断网 / 发版后旧 chunk 404): 记下来, 本页生命周期内不再重试, 保持纯文本
      langLoading.delete(canonical)
      langFailed.add(canonical)
      console.warn('[useMarkdown] 加载高亮语言失败, 本次会话降级为纯文本:', canonical, e)
    })
  langLoading.set(canonical, p)
}

/**
 * 同步高亮(markdown-it 的 highlight 回调必须是同步的)。
 * 按需语言第一次出现时先返回 ''(纯文本转义), 同时触发下载, 下载完由 langVersion 驱动重渲染。
 */
function highlightCode(code, lang) {
  // 读一下 langVersion 完成依赖收集(见上), 否则按需语言到货后气泡不会重渲染。
  // 单独一行是刻意的: 计算属性只要读到它就会登记依赖。
  langVersion.value
  const name = String(lang || '').trim().split(/\s+/)[0].toLowerCase()
  if (!name) return ''
  if (!hljs.getLanguage(name)) {
    ensureLang(name)
    return ''
  }
  try {
    return hljs.highlight(code, { language: name, ignoreIllegals: true }).value
  } catch (e) {
    return ''
  }
}

// 全局共享一个 markdown-it 实例, 避免每个组件重复构造
const md = new MarkdownIt({
  // 模型经常直接贴裸链接(不写成 [text](url)), 默认 linkify=false 会把它们当纯文本
  linkify: true,
  // 模型常用单换行分行(说明性多行文本), 默认会全部挤成一行
  breaks: true,
  highlight: highlightCode
})

// 站外链接开新标签: 正文是 v-html 注入的, 同标签跳走会把整个对话页顶掉
const defaultLinkOpen = md.renderer.rules.link_open
  || ((tokens, idx, options, env, self) => self.renderToken(tokens, idx, options))
md.renderer.rules.link_open = function (tokens, idx, options, env, self) {
  const href = tokens[idx].attrGet('href') || ''
  if (/^https?:\/\//i.test(href)) {
    tokens[idx].attrSet('target', '_blank')
    tokens[idx].attrSet('rel', 'noopener noreferrer')
  }
  return defaultLinkOpen(tokens, idx, options, env, self)
}

// 宽表格会把气泡布局挤坏(单元格被压成竖条): 包一层横向滚动容器, 窄表格仍然铺满
md.renderer.rules.table_open = () => '<div class="table-wrap"><table>\n'
md.renderer.rules.table_close = () => '</table></div>\n'

// 正文图片懒加载 + 异步解码: 长对话里模型输出的图片(![alt](url))滚到附近才下载,
// 解码不阻塞主线程; 第三方图床不带 Referer(见 docs/frontend-optimization.md 第 18 项)
const defaultImage = md.renderer.rules.image
md.renderer.rules.image = function (tokens, idx, options, env, self) {
  const token = tokens[idx]
  if (!token.attrGet('loading')) token.attrSet('loading', 'lazy')
  if (!token.attrGet('decoding')) token.attrSet('decoding', 'async')
  if (!token.attrGet('referrerpolicy')) token.attrSet('referrerpolicy', 'no-referrer')
  return defaultImage(tokens, idx, options, env, self)
}

// 开启「复制 / 运行预览」按钮的渲染环境标记。
// 只对对话正文、思考开启: 工作流预览等场景直接输出 HTML, 不需要(也不该有)按钮。
const CODE_ACTIONS_ENV = { codeActions: true }

/**
 * 在「代码块按钮」之上再开启 mermaid 图表与数学公式。
 * <p>只给静态消息(落库后的历史消息)用: 那里文本已完整, fence 一定闭合。
 * 流式路径继续用 {@link CODE_ACTIONS_ENV}, 避免把没写完的图/公式当成完整内容去解析。
 */
const RICH_ENV = { codeActions: true, mermaid: true, math: true }

/**
 * 把 markdown-it 生成的 <pre><code> 包一层, 加上语言标签与「复制 / 运行预览」按钮。
 * 按钮不带内联事件(正文由 v-html 注入), 由容器上的事件委托统一处理 —— 见 useCodeBlock。
 */
function wrapCodeBlock(preHtml, lang, code) {
  const label = langLabel(lang)
  const preview = canPreviewCode(lang, code)
  // 图表和"运行代码"是两回事: 前者画成 SVG, 后者丢进沙箱 iframe 执行 —— 按钮文案必须跟着变,
  // 否则用户点"运行预览"看到一张图会觉得功能没生效
  const previewLabel = isDiagramLang(lang) ? '查看图表' : '运行预览'
  return '<div class="code-block" data-lang="' + label + '">'
    + '<div class="code-block-bar">'
    + '<span class="code-lang">' + label + '</span>'
    + '<span class="code-actions">'
    + '<button type="button" class="code-action code-copy">复制</button>'
    + (preview ? '<button type="button" class="code-action code-preview">' + previewLabel + '</button>' : '')
    + '</span>'
    + '</div>'
    + preHtml
    + '</div>'
}

// 覆写 fence 规则: 未开启标记时保持原有输出, 保证其它调用方行为不变
const defaultFence = md.renderer.rules.fence
md.renderer.rules.fence = function (tokens, idx, options, env, self) {
  const token = tokens[idx]
  const lang = (token.info || '').trim().split(/\s+/)[0].toLowerCase()

  // mermaid 图表: 换成占位节点, 由 useMermaid 在 DOM 就绪后异步画成 SVG。
  // 流式路径刻意不开 env.mermaid —— 那时 fence 可能还没闭合, 提前渲染会出半张图或直接报错。
  // 结构对齐 DeepSeek 的图表块: 工具条(图表/代码 + 复制/下载/全屏) + 图区 + 源码区。
  // 源码只放 data-mermaid-src(encodeURIComponent), 源码区在用户首次切到「代码」时再由 JS 填入,
  // 避免同一份内容在 DOM 里存两遍, 也顺带避开引用角标正则改写源码里的 [1]。
  if (lang === 'mermaid' && env && env.mermaid) {
    return '<div class="mermaid-block" data-mermaid-src="'
      + encodeURIComponent(token.content) + '">'
      + '<div class="mmd-bar">'
      + '<div class="mmd-tabs" role="tablist">'
      + '<button type="button" class="mmd-tab is-active" data-mmd-tab="chart" role="tab" aria-selected="true">图表</button>'
      + '<button type="button" class="mmd-tab" data-mmd-tab="code" role="tab" aria-selected="false">代码</button>'
      + '</div>'
      + '<div class="mmd-actions">'
      + '<button type="button" class="mmd-btn mmd-copy">复制</button>'
      + '<button type="button" class="mmd-btn mmd-download">下载</button>'
      + '<button type="button" class="mmd-btn mmd-fullscreen">全屏</button>'
      + '</div>'
      + '</div>'
      + '<div class="mmd-chart"><div class="mermaid-loading">图表渲染中…</div></div>'
      + '<pre class="mmd-code"><code></code></pre>'
      + '</div>'
  }

  const html = defaultFence(tokens, idx, options, env, self)
  if (!env || !env.codeActions) return html
  return wrapCodeBlock(html, token.info, token.content)
}

/**
 * 渲染 Markdown 正文, 并把模型返回的引用标记 [[n]] / 行内 [n]
 * 转换为圆形数字角标(点击跳转到 sources[idx])。
 * 流式输出与最终落库共用此函数, 保证"生成中看到的内容"与"最终内容"完全一致。
 *
 * @param text    原始 Markdown 文本
 * @param sources 引用来源列表(可为空, 为空时不渲染角标跳转)
 * @param opts    { mermaid: true } 时把 ```mermaid 画成图、$...$ 数学公式换成占位节点;
 *                调用方需在渲染后分别调 renderMermaidBlocks / renderMathBlocks。
 *                流式路径不要开 —— 未闭合的 fence / 公式会被当成完整内容解析。
 * @return 可直接 v-html 的 HTML 字符串
 */
function renderBubbleHtml(text, sources, opts) {
  if (!text) return ''
  const src = sources || []
  const env = opts && opts.mermaid ? RICH_ENV : CODE_ACTIONS_ENV
  // linkify 会把 README.md / run.sh 这类文件名当域名补成 http:// 死链(见 utils/markdownLink),
  // 必须在「保护已渲染链接」那一步之前还原成纯文本
  let html = unlinkFileNames(md.render(text, env))
  // stash: 先摘出不应被角标/公式正则改写的片段, 处理完再原样放回
  const stash = []
  const hold = (m) => {
    stash.push(m)
    return ' ZCITE' + (stash.length - 1) + 'Z '
  }
  // 0. 保护已渲染的链接(linkify 自动生成的 <a>): href 里出现 [1] 之类的片段不能被角标正则改写
  html = html.replace(/<a\b[^>]*>[\s\S]*?<\/a>/g, hold)
  // 1. 保护代码块: 代码里的 [1] / list[0] / arr[2] 不能被当成引用角标改写,
  //    否则界面上显示错乱, 复制/预览拿到的代码也是错的
  html = html.replace(/<div class="code-block"[\s\S]*?<\/pre>\s*<\/div>/g, hold)
  // 2. 保护行内代码(代码块已摘走, 此处剩下的都是行内 <code>)
  html = html.replace(/<code>[\s\S]*?<\/code>/g, hold)
  // 3. 保护 markdown 链接 [text](url) 与图片 ![alt](url)
  const mdLink = /!?\[[^\]]*\]\([^)]*\)/g
  html = html.replace(mdLink, hold)
  // 4. 数学公式换成占位节点(KaTeX 体积不小, 由 useMath 在 DOM 就绪后懒加载渲染)
  if (env.math) html = markMath(html)
  // 构建角标 HTML: 圆形数字, data-cite 带序号, data-url 带对应来源链接(供点击跳转)
  const buildCite = (n) => {
    const idx = Number(n) - 1
    const url = (src[idx] && src[idx].url) ? src[idx].url : ''
    return `<a class="cite" data-cite="${n}" href="${url}" target="_blank" rel="noopener noreferrer"><span class="cite-num">${n}</span></a>`
  }
  const doubleBracket = /\[\[(\d+)\]\]/g
  html = html.replace(doubleBracket, (_, n) => buildCite(n))
  const singleBracket = /([\s\S]?)\[(\d+)\](?!\()/g
  html = html.replace(singleBracket, (_, pre, n) => (pre || '') + buildCite(n))
  const restore = / ZCITE(\d+)Z /g
  html = html.replace(restore, (_, i) => stash[Number(i)])
  return html
}

export function useMarkdown() {
  /**
   * @param text 原始 Markdown 文本
   * @param opts { codeActions: true } 时, 代码块会带上「复制 / 运行预览」按钮
   */
  const renderMarkdown = (text, opts) => unlinkFileNames(
    md.render(text || '', opts && opts.codeActions ? CODE_ACTIONS_ENV : {})
  )
  return { md, renderMarkdown, renderBubbleHtml }
}
