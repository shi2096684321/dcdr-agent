import { computed, ref } from 'vue'

/**
 * 空间主页（只读）的开关状态（V4.0 批 3）。
 *
 * <p>主页不绑会话：它的意义就是"不打开某个对话也能看这个目录产出了什么"。
 * 从当前会话打开只是省一步（预填空间 ID），所以 `open-session` 之后要把自己收起来 ——
 * 用户已经到目的地了，主页盖在上面只会挡路。
 *
 * @param {(sessionId: string) => void} switchSession 跳到某个会话（由视图提供）
 * @param {import('vue').Ref<Array>} sessions 会话列表（用来找当前会话绑定的空间）
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 */
export function useSpaceHome(switchSession, sessions, currentSessionId) {
  /** 主页是否展开 */
  const spaceHomeVisible = ref(false)

  /** 当前会话绑定的空间：打开主页时预填，用户可改选 */
  const currentWorkspaceId = computed(
    () => sessions.value.find((s) => s.id === currentSessionId.value)?.workspaceId || ''
  )

  function openSpaceHome() {
    spaceHomeVisible.value = true
  }

  function onOpenSessionFromHome(sessionId) {
    spaceHomeVisible.value = false
    if (sessionId && sessionId !== currentSessionId.value) switchSession(sessionId)
  }

  return { spaceHomeVisible, currentWorkspaceId, openSpaceHome, onOpenSessionFromHome }
}
