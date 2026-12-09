/**
 * 产物（artifact）的类型判定 —— 全前端唯一的扩展名表。
 *
 * <h2>为什么只有前端有这张表</h2>
 * 后端只返回事实（路径、大小、增删行数），不回 `kind`。一旦后端也判一次类型，两边迟早
 * 会对同一个文件给出不同结论（`.svg` 算图片还是文本？`.mjs` 算脚本还是文本？）。
 * 加一种新格式 = 只改这一个文件。
 *
 * <h2>kind 与 preview 的区别</h2>
 * kind 是"这是什么文件"（卡片图标、颜色、分类筛选都靠它）；
 * preview 是"用什么渲染器画它"。两者不是一一对应：`.csv` 的 kind 是 table，preview 是 text。
 */

/** 扩展名 → kind */
const KIND_BY_EXT = {
  md: 'markdown', markdown: 'markdown', mdx: 'markdown',

  png: 'image', jpg: 'image', jpeg: 'image', gif: 'image', webp: 'image',
  svg: 'image', bmp: 'image', ico: 'image', avif: 'image',

  pdf: 'pdf',
  html: 'html', htm: 'html',

  csv: 'table', tsv: 'table',
  xlsx: 'sheet', xls: 'sheet',

  docx: 'doc', doc: 'doc', rtf: 'doc',
  pptx: 'slides', ppt: 'slides', key: 'slides',

  py: 'code', js: 'code', mjs: 'code', cjs: 'code', ts: 'code', jsx: 'code', tsx: 'code',
  java: 'code', kt: 'code', go: 'code', rs: 'code', c: 'code', h: 'code', cpp: 'code',
  cs: 'code', rb: 'code', php: 'code', swift: 'code', sh: 'code', bash: 'code',
  sql: 'code', yml: 'code', yaml: 'code', json: 'code', xml: 'code', toml: 'code',
  ini: 'code', conf: 'code', css: 'code', scss: 'code', less: 'code', vue: 'code',
  gradle: 'code', properties: 'code',

  txt: 'text', log: 'text', out: 'text', diff: 'text', patch: 'text',

  zip: 'archive', gz: 'archive', tar: 'archive', jar: 'archive', rar: 'archive', '7z': 'archive',

  mp4: 'video', mov: 'video', webm: 'video', mkv: 'video',
  mp3: 'audio', wav: 'audio', m4a: 'audio', flac: 'audio'
}

/** kind 的展示元信息：标签、图标、语义色（对应 theme.css 的令牌名） */
export const KIND_META = {
  markdown: { label: 'Markdown', icon: 'md', tone: 'accent' },
  image: { label: '图片', icon: 'image', tone: 'success' },
  code: { label: '代码', icon: 'code', tone: 'accent2' },
  pdf: { label: 'PDF', icon: 'doc', tone: 'danger' },
  html: { label: 'HTML', icon: 'globe', tone: 'accent' },
  table: { label: '表格', icon: 'sheet', tone: 'warning' },
  sheet: { label: 'Excel', icon: 'sheet', tone: 'warning' },
  doc: { label: 'Word', icon: 'doc', tone: 'accent' },
  slides: { label: 'PPT', icon: 'slides', tone: 'danger' },
  archive: { label: '压缩包', icon: 'archive', tone: 'muted' },
  video: { label: '视频', icon: 'video', tone: 'accent2' },
  audio: { label: '音频', icon: 'audio', tone: 'accent2' },
  text: { label: '文本', icon: 'doc', tone: 'muted' },
  file: { label: '文件', icon: 'doc', tone: 'muted' }
}

/**
 * 图标路径。数组元素直接给 `<path :d>`，不用 v-html —— 模型能写文件内容，
 * 万一哪天图标串来自数据，v-html 就是一条注入路径。
 */
export const KIND_ICONS = {
  md: ['M6 3h7l5 5v13H6z', 'M13 3v5h5', 'M9 12v5M9 17l-2-2M9 17l2-2M13 17v-5l2 2 2-2v5'],
  image: ['M3 5h18v14H3z', 'M8.5 9.5a1.5 1.5 0 11-.01 0', 'M3 16l5-4.5 3.5 3L15 11l6 6'],
  code: ['M9 7l-4 5 4 5', 'M15 7l4 5-4 5'],
  doc: ['M6 3h7l5 5v13H6z', 'M13 3v5h5', 'M9 12h6M9 16h4'],
  sheet: ['M3 4h18v16H3z', 'M3 9h18M3 14h18M9 4v16M15 4v16'],
  globe: ['M12 3a9 9 0 100 18 9 9 0 000-18z', 'M3 12h18', 'M12 3a15 15 0 010 18 15 15 0 010-18'],
  slides: ['M3 4h18v12H3z', 'M12 16v4M8 20h8'],
  archive: ['M4 7h16v13H4z', 'M4 7l2-3h12l2 3', 'M10 11h4'],
  video: ['M3 6h13v12H3z', 'M16 10l5-3v10l-5-3z'],
  audio: ['M9 18V6l10-2v12', 'M9 18a2 2 0 11-4 0 2 2 0 014 0z', 'M19 16a2 2 0 11-4 0 2 2 0 014 0z']
}

/** 取扩展名（小写，不带点）；没有扩展名返回空串 */
export function extOf(path) {
  if (!path) return ''
  const base = path.slice(path.lastIndexOf('/') + 1)
  const dot = base.lastIndexOf('.')
  return dot <= 0 ? '' : base.slice(dot + 1).toLowerCase()
}

export function kindOf(path) {
  return KIND_BY_EXT[extOf(path)] || 'file'
}

/**
 * 浏览器能内联打开的格式 → 真实 MIME。其余类型不必列：它们没有渲染器，只能下载。
 * <p>文本/代码/表格不逐个列，统一由 mimeOf 兜底成 `text/plain;charset=utf-8` ——
 * `text/markdown`、`text/csv` 这类 MIME 浏览器会当下载处理，只有 text/plain 才当场显示原文。
 */
const MIME_BY_EXT = {
  png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif',
  webp: 'image/webp', svg: 'image/svg+xml', bmp: 'image/bmp',
  ico: 'image/x-icon', avif: 'image/avif',
  pdf: 'application/pdf'
}

/**
 * 可以当纯文本打开的 kind。
 * <p>按 kind 判而不是逐个扩展名列 MIME：代码类有 30+ 个扩展名，
 * 列两遍迟早漏一个 —— kind 表是唯一真值源。
 */
const TEXT_KINDS = new Set(['markdown', 'text', 'code', 'table'])
const TEXT_MIME = 'text/plain;charset=utf-8'

/**
 * 内联预览用的 MIME。
 *
 * <h2>为什么必须自己算一遍</h2>
 * 后端 `/download` 一律回 `application/octet-stream`（防存储型 XSS，这个决定是对的），
 * 但 `<iframe src=blobURL>` 拿到 octet-stream 会当成下载请求、**PDF 直接白屏** ——
 * 浏览器内置 PDF 阅读器只认 `application/pdf`。`<img>` 碰巧靠内容嗅探能显示，
 * 让人误以为"换了 blob URL 就够了"。
 *
 * <p>文本/代码/表格统一给 text/plain：它们没有专门的渲染器，但浏览器能当纯文本显示，
 * 比"点开变成下载"更符合预期。
 */
export function mimeOf(path) {
  const ext = extOf(path)
  const type = MIME_BY_EXT[ext]
  if (type) return type
  return TEXT_KINDS.has(KIND_BY_EXT[ext]) ? TEXT_MIME : ''
}

export function metaOf(kind) {
  return KIND_META[kind] || KIND_META.file
}

/**
 * 用哪个渲染器。刻意不做 docx/xlsx/pptx 的内联渲染：
 * 那要整套 Office 引擎进前端，换来的是一个"差不多能看"的预览 —— 不如给下载。
 */
export function previewOf(path) {
  const kind = kindOf(path)
  if (kind === 'markdown') return 'markdown'
  if (kind === 'image') return 'image'
  if (kind === 'pdf') return 'pdf'
  if (kind === 'html') return 'html'
  if (kind === 'code' || kind === 'text' || kind === 'table') return 'text'
  return 'fallback'
}

/** 只能按字节取、没有文本形态的文件 */
export function isBinaryKind(kind) {
  return ['image', 'pdf', 'video', 'audio', 'archive', 'sheet', 'doc', 'slides'].includes(kind)
}

/**
 * 文本预览一次渲染的最大行数。
 * <p>2MB 的文件可能几万行，全塞进 DOM 会直接卡死面板；超出部分只给统计，不渲染。
 * 放在这里而不是组件内：底栏要写"已显示 X 行 / 共 Y 行"，两个数字必须来自同一个上限，
 * 否则调上限时只改了渲染、没改提示。
 */
export const MAX_PREVIEW_LINES = 2000

/**
 * diff 已渲染片段的增删行数。
 * <p>与卡片上的全量数字（后端统计，先统计后截断）不是一回事：截断时两个数必须都摆出来，
 * 否则用户在卡片上看到 +12 −4、底栏看到 +3 −1，只会以为其中一处算错了。
 */
export function countDiffLines(lines) {
  const out = { added: 0, removed: 0 }
  for (const l of Array.isArray(lines) ? lines : []) {
    if (l && l.type === 'add') out.added++
    else if (l && l.type === 'del') out.removed++
  }
  return out
}

/** 从 `workspaceId::relPath` 拆出 workspaceId 与相对路径 */
export function splitArtifactId(id) {
  if (!id) return { workspaceId: '', path: '' }
  const at = id.indexOf('::')
  if (at < 0) return { workspaceId: '', path: id }
  return { workspaceId: id.slice(0, at), path: id.slice(at + 2) }
}

export function fileNameOf(path) {
  if (!path) return ''
  return path.slice(path.lastIndexOf('/') + 1)
}

/**
 * 一条消息里出现过的 workspace 操作 id。
 * <p>后端 {@code SessionManager.fillOpId} 会把工具结果里的 `[workspace-op:xxx]` 回填到
 * `toolInvocations[i].opId`，所以刷新页面后这些 id 仍在 —— 「本轮产出」不依赖内存状态。
 */
export function opIdsOfMessage(msg) {
  const list = msg?.toolInvocations
  if (!Array.isArray(list)) return []
  const out = []
  for (const inv of list) {
    if (inv && inv.opId && !out.includes(inv.opId)) out.push(inv.opId)
  }
  return out
}

/**
 * 一轮里所有消息的 opId 并集。
 * <p>一轮不等于一条消息：模型「写文件 → 看结果 → 再写文件」会落成两条 assistant 消息，
 * opId 分别挂在各自的 `toolInvocations` 上（后端把隐藏的工具消息攒到其后第一条可见消息）。
 * 只取最后一条 = 漏掉前半轮写的文件，而且 {@link splitTurnArtifacts} 还会理直气壮地
 * 标「本轮产出」—— 少几张卡比标错更难发现。
 */
export function opIdsOfMessages(list) {
  const out = []
  for (const msg of Array.isArray(list) ? list : []) {
    for (const id of opIdsOfMessage(msg)) {
      if (!out.includes(id)) out.push(id)
    }
  }
  return out
}

/**
 * 一轮的全部消息 = 最后一条用户提问之后的所有消息。
 *
 * <h2>为什么不是"最后一条消息"</h2>
 * 隐藏的工具消息被后端滤掉后，opId 只挂在它之后的第一条可见消息上。于是模型
 * 「写文件 → 看结果 → 再写文件」会落成<b>两条</b> assistant 消息，opId 分别挂在上面。
 * 只取末条会漏掉前半轮写的文件，而卡片区照样标「本轮产出」—— 少几张卡比标错更难发现。
 *
 * <h2>为什么要用原始消息列表而不是合并后的 row</h2>
 * row 会把提问轮合并、跳过若干条，取并集时以原始顺序为准更不容易漏。
 */
export function turnMessagesOf(list) {
  const all = Array.isArray(list) ? list : []
  let start = -1
  for (let i = all.length - 1; i >= 0; i--) {
    if (all[i]?.role === 'user') { start = i; break }
  }
  return all.slice(start + 1)
}

/**
 * 按「本轮操作」筛产物。
 * <p>筛不到（老会话没回填 opId、或产物来自 exec 命令）就退回全量 —— 展示多了比展示空了强，
 * 但调用方要把标题从「本轮产出」换成「本会话产出」，否则是在骗人。
 */
export function splitTurnArtifacts(items, opIds, limit = 6) {
  const list = Array.isArray(items) ? items : []
  const ids = Array.isArray(opIds) ? opIds : []
  const matched = ids.length ? list.filter((a) => ids.includes(a.opId)) : []
  const exact = matched.length > 0
  const pool = exact ? matched : list
  // pool 是"筛完但没截断"的全量：头部计数必须基于它，
  // 否则只数可见的 6 张，与右边「查看全部 10 个」自相矛盾
  return { exact, items: pool.slice(0, limit), pool, total: pool.length }
}
