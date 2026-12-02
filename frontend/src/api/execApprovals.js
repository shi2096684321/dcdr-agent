import { api, unwrap } from './http'
import { readSseStream } from './stream'

/**
 * 命令审批 B 形态(V4.0 批 3)。
 *
 * <p>两种形态的答复通道不同，靠后端下发的 {@code mode} 决定，前端不自己猜：
 * <ul>
 *   <li>{@code inline}（默认，= 批 2）：允许/拒绝写成一条用户消息带哈希回传；本模块的列表恒为空。</li>
 *   <li>{@code resume}：挂起落库，允许/拒绝调 {@link resumeExecApproval} —— 服务端按落库的原始参数
 *       执行一次，再把结果补进历史继续生成。</li>
 * </ul>
 *
 * <p>为什么不把命令文本一起传回去：服务端只认落库的那条命令并用哈希复核。
 * 前端只决定"允许还是拒绝"，决定不了"执行什么"。
 */

/** 待确认列表 + 当前形态；inline 形态下 items 恒为空 */
export const getExecApprovals = (sessionId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/exec-approvals`))

/**
 * 确认/拒绝一条挂起的命令并接流。
 *
 * <p>返回的 SSE 与 {@code /api/chat/stream} 是同一种块协议，所以渲染可以复用；
 * 差别只是这一轮没有新的用户消息（历史里已有那条 tool 结果）。
 *
 * @param {string} sessionId
 * @param {number} approvalId 挂起请求主键（来自卡片项）
 * @param {'allow'|'deny'} decision
 */
export const resumeExecApproval = (sessionId, approvalId, decision, onChunk, onDone, onError, onIdleTimeout) =>
  readSseStream(
    `/api/sessions/${sessionId}/exec-approvals/${approvalId}/resume`,
    { sessionId, decision },
    onChunk,
    onDone,
    onError,
    onIdleTimeout
  )
