import { ref, onScopeDispose } from 'vue'
import { getFollowUps } from '@/api/chat'
import { normalizeSuggestions } from '@/utils/followUpSuggestions'

/**
 * 追问建议：一轮回答结束后的异步请求与状态。
 *
 * <p><b>为什么要序号</b>：一轮结束后请求发出，用户可能立刻又发了一轮、或切了会话。
 * 迟到的响应必须丢掉，否则会把上一轮的三个建议贴到新一轮上 —— 序号比"比对 sessionId"更严，
 * 因为同一个会话里连发两轮时 sessionId 是一样的。
 *
 * <p><b>为什么失败什么都不做</b>：建议是增强项。报错弹窗会让用户以为对话出了问题，
 * 而实际上他只是在看一个不存在的东西。
 */
export function useFollowUpSuggestions() {
  /** 当前可渲染的建议；空数组 = 不渲染、不占位 */
  const items = ref([])
  const loading = ref(false)

  let token = 0

  /** 清空建议，并让所有在途请求的结果作废（重发、切会话、中断都调用它） */
  function clear() {
    token += 1
    items.value = []
    loading.value = false
  }

  /**
   * 为指定会话取一次建议。
   * @param {string} sessionId
   * @returns {Promise<void>}
   */
  async function request(sessionId) {
    if (!sessionId) return
    const current = ++token
    loading.value = true
    try {
      const list = await getFollowUps(sessionId)
      if (current !== token) return
      items.value = normalizeSuggestions(list)
    } catch {
      // 静默：本轮不显示建议
      if (current === token) items.value = []
    } finally {
      if (current === token) loading.value = false
    }
  }

  // 组件销毁时让在途响应作废，避免往已卸载的组件上写状态
  onScopeDispose(clear)

  return { items, loading, request, clear }
}
