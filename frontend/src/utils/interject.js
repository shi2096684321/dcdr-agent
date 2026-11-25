/**
 * 中途插话的标记解析（V4.0 批 5）。
 *
 * <p>插话在库里就是一条普通 user 消息，标记写在正文首行（见后端 `InterjectionQueue.MARKER`）。
 * 为什么不做成独立字段：一条 user 消息同时是落库单位与渲染单位，标记随内容走，
 * 本轮模型看到的和刷新后看到的才是同一份内容；另开字段就得处理"字段有、正文没有"这类不同步。
 *
 * <p>标记字面量必须与后端一致 —— 改一边不改另一边，界面上就会多出一行系统话术。
 */

/** 与 `InterjectionQueue.MARKER` 逐字一致 */
export const INTERJECT_MARKER =
  '[等待期间补充·任务仍在进行，请并入当前任务继续，不要重新开始]'

/** 首行标记（容忍用户后续编辑正文导致标记后没有换行） */
const MARKER_RE = /^\[等待期间补充[^\]]*\]\s*\n?/

/** 这条 user 消息是不是插话（刷新后据此显示「插话」标签） */
export function isInterjection(text) {
  return MARKER_RE.test(String(text || ''))
}

/** 去掉标记，只留用户自己写的话（渲染用；落库内容保持不变） */
export function stripInterjectMarker(text) {
  return String(text || '').replace(MARKER_RE, '')
}
