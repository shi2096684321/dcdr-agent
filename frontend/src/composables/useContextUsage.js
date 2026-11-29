import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getContextLimit, getContextUsage, updateContextLimit } from '@/api'

/**
 * 上下文占用与总长度设置（从 ChatView 抽出，第 2 批）。
 *
 * <p>两笔账在这里合流：
 * <ul>
 *   <li><b>已用</b>（{@code contextUsage}）：按会话取，后端算的分段快照，下一轮要重发的量；</li>
 *   <li><b>容量</b>（{@code contextLimitView}）：按模型解析（模型声明 → 用户设置 → 部署默认），
 *       换模型就该换分母，所以这里自己 watch 模型，父组件不必记得去重算。</li>
 * </ul>
 *
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 * @param {() => string} currentModel 当前模型名（getter：换模型要触发重算分母）
 */
export function useContextUsage(currentSessionId, currentModel) {
  /** 最近一轮的分段占用(后端算, 结构见 dto.ContextUsage) */
  const contextUsage = ref(null)
  /** 总上下文设置: 生效值 / 个人值 / 部署默认 / 允许范围 / 是否可改 */
  const contextLimitView = ref(null)
  const contextLimitSaving = ref(false)

  /**
   * 读某个会话的占用快照。
   * <p>
   * 切会话必须重读: 圆环展示的是"这个会话上一轮用了多少", 不重读就会把上一个会话的数字带过来,
   * 用户会以为"我刚开的新会话就已经用了 60%"。
   * <p>回填前校验归属: 快速连点两个会话时, 先发的请求可能后到, 把 A 的数字写到 B 的圆环上。
   */
  async function loadContextUsage(sessionId) {
    if (!sessionId) { contextUsage.value = null; return }
    try {
      const usage = await getContextUsage(sessionId)
      if (currentSessionId.value !== sessionId) return
      contextUsage.value = usage
    } catch (e) {
      console.error('加载上下文占用失败', e)
      if (currentSessionId.value === sessionId) contextUsage.value = null
    }
  }

  /**
   * 拉取上下文长度的生效值。
   * <p>带上当前模型: 后端按"模型声明 → 用户设置 → 部署默认"解析, 模型声明了窗口时它就是唯一真值。
   * 拿到后立刻重算百分比 —— 换模型/改设置都只影响分母, 等下一轮对话才更新会让人以为没生效。
   */
  async function loadContextLimit() {
    try {
      contextLimitView.value = await getContextLimit(currentModel())
      applyLimitToUsage()
    } catch (e) {
      console.error('加载总上下文设置失败', e)
    }
  }

  /** 换模型 = 换窗口: 上下文长度是模型层级, 分母必须跟着变 */
  watch(currentModel, () => { loadContextLimit() })

  /**
   * 修改总上下文(分母)。null = 恢复默认。
   * <p>
   * 返回的视图带新的生效值, 直接替换; 圈上的百分比必须<b>就地按新分母重算</b> ——
   * 否则用户改完设置要等下一轮对话才看到变化, 会以为"没生效"。
   */
  async function onUpdateContextLimit(limit) {
    if (contextLimitSaving.value) return
    contextLimitSaving.value = true
    try {
      contextLimitView.value = await updateContextLimit(limit, currentModel())
      applyLimitToUsage()
      // 提示语带上具体档位(与 WorkBuddy 的「上下文长度已切换至 {value}」同一口径):
      // 只回一句"已更新"的话, 用户仍要自己回头去确认到底切到了哪一档
      const label = contextLimitView.value?.options?.find((o) => (o.value ?? '') === (limit ?? ''))?.label
      ElMessage.success(label ? `上下文长度已切换至 ${label}` : '上下文长度已更新')
    } catch (e) {
      ElMessage.error(e?.message || '设置失败')
    } finally {
      contextLimitSaving.value = false
    }
  }

  /** 分母变了 → 重算总百分比; 各分段的占比以"已用总量"为分母, 不受影响 */
  function applyLimitToUsage() {
    const u = contextUsage.value
    const limit = contextLimitView.value?.limit
    if (!u || !limit) return
    u.limitTokens = limit
    u.percent = Math.round((u.totalTokens * 100 / limit) * 10) / 10
  }

  return {
    contextUsage, contextLimitView, contextLimitSaving,
    loadContextUsage, loadContextLimit, onUpdateContextLimit
  }
}
