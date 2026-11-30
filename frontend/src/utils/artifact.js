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
  return { exact, items: pool.slice(0, limit), total: pool.length }
}
