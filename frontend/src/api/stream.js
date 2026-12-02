import { api, refreshAccessToken, clearAuthAndNotify } from './http'

// 流式空闲超时(ms): 超过该时长仍无任何数据(既不增量也不结束), 视为连接异常,
// 主动中止并复位发送按钮, 防止后端因 DB 锁/异常导致 SSE 连接无法关闭、按钮卡在"取消"。
//
// 为什么是 180s 而不是跟后端读超时一样取 120s: 后端 Provider 的 HTTP 读超时同样按
// "多久没有字节"计算(见 LangChain4jChatProvider 的 TIMEOUT)。两边都设 120s 时会同时到期,
// 而前端在本地先 abort —— 后端只能记成「客户端断开 SSE(下游取消订阅)」, 真正的上游超时
// 原因就丢了。错开 60s, 让后端先以「模型调用失败 + 原因」收尾, 这条只作"连接真的断了 /
// 标签页被冻结"的最后兜底。
// 另有服务端每 15s 一个 SSE 注释帧保活(agent.stream.sse-heartbeat-seconds): 它既重置本计时器,
// 也让反代不把"模型长时间思考"当成空闲连接切掉。
const STREAM_IDLE_TIMEOUT_MS = 180000

// 按 sessionId 记录进行中的 fetch 读取控制器, 供中断时本地中止
const chatControllers = {}

/**
 * 通用 SSE 读取: POST JSON 到 endpoint, 按 "data:" 行解析 JSON chunk 回调。
 * 内置空闲超时与 AbortController, abort 走 onDone 而非 onError 以复位按钮。
 * @param {string} endpoint  请求地址
 * @param {object} request   请求体(含 sessionId 等)
 * @param {(chunk)=>void} onChunk
 * @param {()=>void} onDone
 * @param {(e)=>void} onError
 * @param {()=>void} [onIdleTimeout] 因空闲被本地中止时先通知(随后仍走 onDone, 已生成内容保留)
 */
export async function readSseStream(endpoint, request, onChunk, onDone, onError, onIdleTimeout) {
  const controller = new AbortController()
  if (request.sessionId) chatControllers[request.sessionId] = controller
  let idleTimer = null
  // 本地 abort 有两种来源: 用户点停止(stopChat) 与下面的看门狗。两者都走 onDone 复位按钮,
  // 但只有后者需要告诉用户"不是你自己停的" —— 否则界面上的表现就是"它自己没了"。
  // 后端那句「客户端断开 SSE」帮不上忙: 它只知道连接断了, 说不出是哪种。
  let idleTimedOut = false
  const resetIdle = () => {
    if (idleTimer) clearTimeout(idleTimer)
    idleTimer = setTimeout(() => { idleTimedOut = true; controller.abort() }, STREAM_IDLE_TIMEOUT_MS)
  }
  resetIdle()
  try {
    // V2.2: SSE 请求同样需注入 Authorization 头(后端 JwtAuthenticationFilter 会校验)
    const token = localStorage.getItem('dcdr_access_token')
    const headers = { 'Content-Type': 'application/json' }
    if (token) headers.Authorization = `Bearer ${token}`
    const doFetch = (authToken) => fetch(endpoint, {
      method: 'POST',
      headers: authToken ? { ...headers, Authorization: `Bearer ${authToken}` } : headers,
      body: JSON.stringify(request),
      signal: controller.signal
    })
    let resp = await doFetch()
    // SSE 走原生 fetch, 不经过 api/http.js 的拦截器: access token 过期时不能像普通接口那样
    // 自动续签重放, 而 401 的响应体又不是 data: 行, 结果就是"静默结束、一个字都没有"。
    // 这里补一次续签 + 重放; 续签失败才清登录态并报错。
    if (resp.status === 401) {
      let renewed = null
      try {
        renewed = await doFetch(await refreshAccessToken())
      } catch (e) { /* 续签失败(过期 / 被改密 / 断网), 下面统一处理 */ }
      if (!renewed || renewed.status === 401) {
        clearAuthAndNotify()
        throw new Error('登录已过期，请重新登录')
      }
      resp = renewed
    }
    if (!resp.ok) throw new Error(`请求失败（HTTP ${resp.status}）`)
    const reader = resp.body.getReader()
    const decoder = new TextDecoder()
    let buffer = ''
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      resetIdle()
      buffer += decoder.decode(value, { stream: true })
      const lines = buffer.split('\n')
      buffer = lines.pop()
      for (const line of lines) {
        if (line.startsWith('data:')) {
          try { const chunk = JSON.parse(line.slice(5).trim()); onChunk(chunk) } catch (e) { /* 忽略无法解析的行 */ }
        }
      }
    }
    if (buffer.startsWith('data:')) {
      try { onChunk(JSON.parse(buffer.slice(5).trim())) } catch (e) { /* 忽略尾部残行 */ }
    }
    onDone()
  } catch (e) {
    // 用户主动中断(abort)或空闲超时自动中止, 均不走错误, 走正常结束复位按钮
    // (已生成的部分照常落成一条 interrupted 消息, 不丢内容)
    if (e && e.name === 'AbortError') {
      if (idleTimedOut && onIdleTimeout) onIdleTimeout()
      onDone()
      return
    }
    onError(e)
  } finally {
    if (idleTimer) clearTimeout(idleTimer)
    if (request.sessionId) delete chatControllers[request.sessionId]
  }
}

/**
 * 中断会话(停止生成)
 * 1. 本地立即中止 SSE 读取(关闭连接, 后端 onDispose 会自动取消上游模型调用)
 * 2. 通知后端主动取消模型调用并下发 interrupted 信号(即使连接已异常也能兜底)
 */
export async function stopChat(sessionId) {
  if (!sessionId) return
  if (chatControllers[sessionId]) {
    chatControllers[sessionId].abort()
    delete chatControllers[sessionId]
  }
  try {
    await api.post(`/api/chat/stop?sessionId=${encodeURIComponent(sessionId)}`)
  } catch (e) { /* 忽略: 后端可能已随连接关闭自动取消 */ }
}
