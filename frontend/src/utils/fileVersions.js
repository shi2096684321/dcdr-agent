/**
 * 文件版本列表的纯函数(版本-inspect)。
 * 后端只回事实(opId/ts/type/contentAvailable/isCurrent), 展示口径放这里, 与组件解耦。
 */

/** 操作类型 → 中文短标签 */
const TYPE_LABEL = {
  CREATE: '创建',
  MODIFY: '覆盖',
  EDIT: '编辑',
  DELETE: '删除',
  DELETE_LINK: '删链接',
  DELETE_DIR: '删目录',
  RESTORE: '恢复'
}

export function typeLabel(type) {
  return TYPE_LABEL[type] || type || '改动'
}

/** 时间显示: 只取 HH:mm:ss, 同日看时间就够; 解析不了就原样返回 */
export function shortTime(ts) {
  if (!ts) return ''
  const m = String(ts).match(/T(\d{2}:\d{2}:\d{2})/)
  return m ? m[1] : String(ts)
}

/** 当前版本项的序号(从 1 起); 找不到返回 -1 */
export function currentIndexOf(items) {
  const list = Array.isArray(items) ? items : []
  return list.findIndex((v) => v && v.isCurrent) + 1
}

/** 版本号文案: v1/v2/...; 当前版本额外标注 */
export function versionLabel(item, index) {
  const base = `v${index + 1}`
  return item?.isCurrent ? `${base} · 当前` : base
}

/** 轮次文案: 「第 N 轮 · 问题摘要」; 没关联到轮次返回空串(前端不显示) */
export function turnLabel(seq, preview) {
  if (!seq) return ''
  return `第 ${seq} 轮${preview ? ` · ${preview}` : ''}`
}
