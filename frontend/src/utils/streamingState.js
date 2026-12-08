/**
 * 流式回答期间的阶段文案。
 *
 * 后端没有 thinking 开始/结束事件，只有 reasoningContent 与若干准备类 status；
 * 这里从前端已有的状态派生一个持续可见的阶段提示，避免"正文出现后动画就消失"。
 * 纯函数，便于用 node --test 锁定各阶段的优先级。
 *
 * @param {{hint?: string, hasTrace?: boolean, hasContent?: boolean, seconds?: number}} state
 * @returns {string} 展示文案
 */
export function describeStreamingState({ hint = '', hasTrace = false, hasContent = false, seconds = 0 } = {}) {
  const suffix = Number.isFinite(seconds) && seconds > 0 ? `（${seconds}s）` : ''
  if (hint && hint.trim()) return `${hint}${suffix}`
  if (hasContent) return `正在生成回答${suffix}`
  if (hasTrace) return `正在深度思考${suffix}`
  return `思考中${suffix}`
}
