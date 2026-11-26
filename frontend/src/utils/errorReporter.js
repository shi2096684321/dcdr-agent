/**
 * 全局错误兜底(第 21 项)。
 * <p>
 * 职责只有两件:
 * 1. 把 Vue 渲染错误、未处理的 Promise 拒绝、window 运行时错误收敛到一个出口,
 *    统一打 console.error(带上下文), 避免"界面白了一块但控制台什么都没有";
 * 2. 留一个上报钩子 {@link setErrorReporter}。
 * <p>
 * **为什么不直接接 Sentry**: 上报通道(Sentry DSN 或自建接口)还没定, 现在硬接任何一个
 * 都会引入一个新的外部依赖 + 一把密钥。接入时只需在 main.js 建 app 之后加一行:
 * <pre>
 *   setErrorReporter((err, ctx) => Sentry.captureException(err, { extra: ctx }))
 * </pre>
 * 没有 reporter 时本模块只做 console 输出, 不会静默丢错。
 */

// 同一条错误在窗口期内只记一次: 流式渲染 / 轮询失败时同一个错误可能每秒抛好几遍
const DEDUPE_WINDOW_MS = 5000
const recent = new Map()

let reporter = null

/** 设置上报通道(传 null 取消)。上报通道自身抛错不会影响页面。 */
export function setErrorReporter(fn) {
  reporter = typeof fn === 'function' ? fn : null
}

/** 记录并(可选)上报一条错误。 */
export function reportError(error, context = {}) {
  // 用户主动中断(chart 请求 abort / 切页面取消)不是异常
  if (error?.name === 'AbortError') return
  const message = error?.message || String(error ?? '未知错误')
  const key = `${context.source || ''}|${message}`
  const now = Date.now()
  const last = recent.get(key) || 0
  if (now - last < DEDUPE_WINDOW_MS) return
  recent.set(key, now)
  // 长会话里 Map 会一直涨, 顺手清掉过期的
  if (recent.size > 50) {
    for (const [k, t] of recent) if (now - t > DEDUPE_WINDOW_MS) recent.delete(k)
  }

  console.error('[DCDR] 未捕获异常', { ...context, message }, error)
  if (!reporter) return
  try {
    reporter(error, { ...context, message })
  } catch (e) {
    // 上报通道坏了不能再抛, 否则递归进这里
    console.error('[DCDR] 错误上报通道抛出异常', e)
  }
}

/**
 * 装到 Vue 应用上。必须在 `app.mount()` 之前调用。
 * @param {import('vue').App} app
 */
export function installErrorHandlers(app) {
  // 组件渲染 / 生命周期 / watch 回调里抛出的错误
  app.config.errorHandler = (error, instance, info) => {
    const name = instance?.$options?.name || instance?.type?.__name || ''
    reportError(error, { source: 'vue', info, component: name })
  }
  // 没有被 catch 的 Promise(接口调用漏 catch 的高发区)
  window.addEventListener('unhandledrejection', (event) => {
    reportError(event?.reason, { source: 'promise' })
  })
  // 同步运行时错误。资源加载失败(img/script 404)也会走到这里, 但没有 error 对象, 跳过
  window.addEventListener('error', (event) => {
    if (event?.error) reportError(event.error, { source: 'window' })
  })
}
