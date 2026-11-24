import { ref } from 'vue'
import { getExecApprovals } from '@/api/execApprovals'

/**
 * 命令审批的状态与加载（V4.0 批 2 / 批 3）。
 *
 * <p><b>为什么单独抽出来</b>：审批在 `ChatView` 里横跨三种形态（inline 发消息、resume 调恢复接口、
 * 续跑里再挂起），状态却只有四个。留在 2000 行的视图里，改一个审批细节要在流式代码之间来回找；
 * 抽出来之后"审批有哪些状态、谁在改它们"在一个文件里就能看完。
 *
 * <p><b>边界</b>：这里只管状态与只读拉取。真正"决定走哪条通道"（发消息 / 调 resume）仍在 ChatView ——
 * 它要拿 `send`、`messages`、`streaming`，那些是对话管线，不属于审批。
 *
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 */
export function useExecApproval(currentSessionId) {
  /**
   * 审批形态（inline / resume）。
   * <p>由后端下发，前端不猜 —— 猜错的后果是"该发消息却调了恢复"，用户只看到一次失败。
   */
  const approvalMode = ref('inline')

  /** 挂起中的命令（resume 形态，来自后端表；刷新 / 重启后靠它把卡片画回来） */
  const pendingApprovals = ref([])

  /** 本轮待审批的命令（SSE 下发的 exec_approval_request） */
  const approvalRound = ref(null)

  /** 审批提交中：防止连点导致同一份凭证被提交两次 */
  const approvalBusy = ref(false)

  /**
   * 拉取挂起中的命令。
   * <p>为什么必须从后端拉而不是从消息里推导：挂起那一轮落库的是「未执行」工具结果 +
   * 隐藏的 assistant(tool_calls)，前端拿不到判定所需的一切；而"用户 10 分钟后才点允许"
   * 意味着卡片必须能脱离这次 SSE 存在。
   */
  async function loadPendingApprovals(sid = currentSessionId.value) {
    if (!sid) {
      pendingApprovals.value = []
      return
    }
    try {
      const res = await getExecApprovals(sid)
      approvalMode.value = res?.mode || 'inline'
      pendingApprovals.value = Array.isArray(res?.items) ? res.items : []
    } catch (e) {
      // 辅助信息：拉不到就不显示卡片，不要因此打断用户正在看的对话
      pendingApprovals.value = []
    }
  }

  /** 这一轮的卡片已经处理完 / 新一轮开始：收起来 */
  function clearRound() {
    approvalRound.value = null
  }

  /** 切会话 / 新建会话：连挂起列表一起清掉，避免把上一个会话的卡片留在界面上 */
  function reset() {
    pendingApprovals.value = []
    approvalRound.value = null
    approvalBusy.value = false
  }

  return {
    approvalMode,
    pendingApprovals,
    approvalRound,
    approvalBusy,
    loadPendingApprovals,
    clearRound,
    reset
  }
}
