/**
 * 命令审批卡片的数据推导（V4.0 批 2）。
 *
 * <p>为什么要在前端再解析一次工具结果：后端把「待确认」写在工具结果里（它同时是给模型读的说明），
 * 刷新后消息只剩 toolInvocations，没有独立的"待审批"字段。前端据同一段文本判断是否还有卡片要显示 ——
 * 不这么做的话，刷新一次审批卡片就消失，用户再也点不到"允许"。
 *
 * <p>标记与后端 {@code ExecApprovalGate.NEEDED_MARKER} 必须一致；解析失败一律当作"没有待审批"，
 * 宁可少显示一张卡片，也不要把一条已执行的结果误认成待审批（那会引出一次无意义的授权）。
 */

const NEEDED_MARKER = '[[EXEC-APPROVAL-NEEDED]]'

function parsePayload(text) {
  if (typeof text !== 'string' || !text.startsWith(NEEDED_MARKER)) return null
  const rest = text.slice(NEEDED_MARKER.length)
  const line = rest.split('\n', 1)[0]
  try {
    const parsed = JSON.parse(line)
    return parsed && parsed.hash ? parsed : null
  } catch {
    return null
  }
}

/**
 * 从一条消息里取出待审批的命令。
 *
 * @param {object} msg 后端返回/本地拼装的消息（含 toolInvocations）
 * @returns {Array<{command:string, hash:string, cwd:string, timeoutSeconds:number}>}
 */
export function pendingApprovalsOf(msg) {
  const list = msg?.toolInvocations
  if (!Array.isArray(list) || !list.length) return []
  const out = []
  for (const item of list) {
    // 工具名以真实调用为准; 老数据里可能只有 result
    if (item?.name && item.name !== 'workspace_exec') continue
    const payload = parsePayload(item?.result)
    if (payload) out.push(payload)
  }
  return out
}
