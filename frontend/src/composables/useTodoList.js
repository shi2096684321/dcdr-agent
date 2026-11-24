import { ref } from 'vue'
import { getTodos } from '@/api/chat'

/**
 * 会话任务清单（V4.0 批 2）。
 *
 * <p>它落库在 `todo_items`，本模块只读：刷新、切会话、隔天回来都还在。
 * 进度条只在空间模式显示 —— 对话页输入区已有知识库/技能 chips，再加一条会让它更挤。
 *
 * @param {import('vue').ComputedRef<boolean>} isAgent 是否空间模式
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 */
export function useTodoList(isAgent, currentSessionId) {
  const EMPTY = { items: [], done: 0, total: 0 }

  const todos = ref({ ...EMPTY })

  /**
   * 读取当前会话的任务清单。
   * <p>非空间模式、未选会话、接口失败一律按"没有清单"处理：进度条是辅助信息，
   * 它出问题不该影响对话本身（这里不弹错误提示）。
   */
  async function loadTodos() {
    if (!isAgent.value || !currentSessionId.value) {
      todos.value = { ...EMPTY }
      return
    }
    try {
      const s = await getTodos(currentSessionId.value)
      todos.value = {
        items: Array.isArray(s?.items) ? s.items : [],
        done: s?.done || 0,
        total: s?.total || 0
      }
    } catch (e) {
      todos.value = { ...EMPTY }
    }
  }

  /** 新建 / 切会话：不重置的话会短暂显示上一个会话的进度 */
  function resetTodos() {
    todos.value = { ...EMPTY }
  }

  return { todos, loadTodos, resetTodos }
}
