import axios from 'axios'

// 全局 axios 实例: baseURL 走 vite proxy 转发到后端 8080。
// 30s 是"普通接口"的上限: 后端卡住 / 网络半死时, 按钮不该无限转圈。
// 长耗时接口(同步跑工作流、LLM 生成、文档解析、上传)由下面的 LONG_URL_PATTERNS 单独放宽。
const DEFAULT_TIMEOUT_MS = 30000
export const api = axios.create({ baseURL: '/', timeout: DEFAULT_TIMEOUT_MS })

/**
 * 长耗时接口: 10 分钟。
 * <p>
 * 这些接口在后端是同步阻塞执行的(同步 DAG 跑 LLM、文档切分+embedding 入库、文件落地),
 * 30s 会把正常的慢操作直接判失败。按 URL 在这里统一放宽, 而不是让每个调用点各传一个
 * timeout —— 调用点散在十几个 api/*.js 里, 漏一个就是一个"偶尔超时"的疑难杂症。
 * <p>
 * 不含 SSE(`api/stream.js` 走原生 fetch + 自己的空闲超时), 也不含登录/刷新。
 */
const LONG_TIMEOUT_MS = 600000
const LONG_URL_PATTERNS = [
  /\/api\/agents\/generate/,                              // 自然语言生成 Agent(LLM)
  /\/api\/workflows\/execute/,                            // 同步执行 DAG(逐步调 LLM)
  /\/api\/workflows\/executions\/[^/]+\/resume/,           // 断点续跑, 同样是同步的
  /\/api\/knowledge-bases\/[^/]+\/documents/,              // 上传 + 解析 + 入库
  /\/api\/knowledge-bases\/split-preview/,                 // 试切分(要读文件)
  /\/api\/knowledge-bases(\/[^/]+)?\/search/,              // embedding + 向量检索
  /\/api\/scheduled-tasks\/[^/]+\/(trigger|notify-test)/,  // 立即执行 / 试推送
  /\/api\/notify-config\/test/,                            // 外部渠道推送
  /\/api\/files\/upload/,                                  // 文件上传
  /\/api\/skills\/import/,                                 // 技能包落地
  /\/api\/skill-market\/install/,                          // 市场安装(下载 + 落地)
  /\/api\/sessions\/[^/]+\/rewind/                         // 回滚工作区文件
]

const TOKEN_KEY = 'dcdr_access_token'
const REFRESH_KEY = 'dcdr_refresh_token'
const USER_KEY = 'dcdr_user_info'

// V2.2 请求拦截器: 自动注入 Authorization 头 + 按 URL 决定超时
api.interceptors.request.use((config) => {
  // 避免循环依赖: 直接读 localStorage 而非 import store
  const token = localStorage.getItem(TOKEN_KEY)
  if (token && !config.headers.Authorization) {
    config.headers.Authorization = `Bearer ${token}`
  }
  // 调用点显式传了 timeout 就尊重它, 只放宽不收紧
  if (LONG_URL_PATTERNS.some((re) => re.test(config.url || ''))) {
    config.timeout = Math.max(config.timeout || 0, LONG_TIMEOUT_MS)
  }
  return config
})

/** 认证类接口自身 401 不该触发"刷新再重放", 否则刷新失败会自己绕自己 */
const isAuthUrl = (url = '') => url.includes('/api/auth/')

/** 清空本地登录态并通知 App.vue 跳登录页(避免在此处 import router / store) */
export function clearAuthAndNotify() {
  // 并发多请求同时 401 时只弹一次、只跳一次: 第一次调用后 token 已空, 后续直接返回
  const hadToken = localStorage.getItem(TOKEN_KEY) || localStorage.getItem(REFRESH_KEY)
  localStorage.removeItem(TOKEN_KEY)
  localStorage.removeItem(REFRESH_KEY)
  localStorage.removeItem(USER_KEY)
  if (hadToken) window.dispatchEvent(new CustomEvent('auth:unauthorized'))
}

/**
 * 静默续签。
 * <p>
 * 并发请求共用同一次刷新(refreshing 单飞): 一次页面加载可能同时打十几个接口,
 * 全部 401 时若各刷一次, 会拿到十几个新 token 并互相覆盖。
 * <p>
 * 用裸 axios 而不是本实例: 走实例会再次进入本文件的两个拦截器, 失败时递归触发跳登录。
 * <p>
 * 刷新成功只写 localStorage —— 这里有意识不 import auth store(pinia 在模块初始化期拿不到,
 * 且 http.js 被 store 反向依赖, 引 store 会成环)。store 里的 token 仅用于 isLoggedIn 判定,
 * 请求头一律以 localStorage 为准, 所以不会拿到旧 token。
 */
let refreshing = null
export function refreshAccessToken() {
  if (!refreshing) {
    const rt = localStorage.getItem(REFRESH_KEY)
    if (!rt) return Promise.reject(new Error('无可用的 refresh token'))
    refreshing = axios
      .post('/api/auth/refresh', { refreshToken: rt }, { timeout: DEFAULT_TIMEOUT_MS })
      .then((r) => {
        const body = r.data
        const data = body?.code === 200 ? body.data : null
        if (!data?.accessToken) throw new Error(body?.message || '续签失败')
        localStorage.setItem(TOKEN_KEY, data.accessToken)
        if (data.refreshToken) localStorage.setItem(REFRESH_KEY, data.refreshToken)
        if (data.user) localStorage.setItem(USER_KEY, JSON.stringify(data.user))
        return data.accessToken
      })
      // 无论成败都要清掉单飞标记, 否则一次失败会把后续所有刷新都锁在同一个 rejected promise 上
      .finally(() => { refreshing = null })
  }
  return refreshing
}

// V2.2 响应拦截器: 401/419 先尝试静默续签并重放一次, 失败才清理本地 Token 并跳登录页
api.interceptors.response.use(
  (response) => response,
  async (error) => {
    const { config, response } = error
    const status = response?.status
    const code = response?.data?.code
    const unauthorized = status === 401 || code === 401 || code === 419
    if (!unauthorized) return Promise.reject(error)

    // 每个请求只重放一次(_retry), 避免续签成功但后端仍回 401 时无限循环
    if (config && !config._retry && !isAuthUrl(config.url) && localStorage.getItem(REFRESH_KEY)) {
      config._retry = true
      try {
        const token = await refreshAccessToken()
        // 重放时要显式换上新 token: 请求拦截器只在没有 Authorization 时才注入。
        // 用 AxiosHeaders.set 而不是直接赋值 —— 直接写 config.headers.Authorization 会和
        // 已存在的 authorization(小写归一化) 并存, 服务端可能取到旧的那个。
        if (typeof config.headers?.set === 'function') {
          config.headers.set('Authorization', `Bearer ${token}`)
        } else {
          config.headers = { ...(config.headers || {}), Authorization: `Bearer ${token}` }
        }
        return api(config)
      } catch (e) {
        // 续签失败(过期 / 被改密 / 网络), 落到下面统一清理
      }
    }
    clearAuthAndNotify()
    return Promise.reject(error)
  }
)

// 统一提取后端响应 data 字段。
// 注意: 后端业务异常(如 409 邮箱已被注册)通过 @ResponseStatus(OK) 以 HTTP 200 返回,
// 仅 code 非 200, 故此处需判断 code, 非成功时主动 reject, 让调用方 catch 能弹出 message。
class ApiError extends Error {
  constructor(payload) {
    super(payload?.message || '请求失败')
    this.name = 'ApiError'
    this.payload = payload // 完整后端响应 { code, message, data, error }
    this.code = payload?.code
  }
}

export const unwrap = (p) =>
  p.then((r) => {
    const body = r.data
    if (body && body.code !== undefined && body.code !== 200) {
      return Promise.reject(new ApiError(body))
    }
    return body?.data
  })

// 取后端响应的完整 data(含 code/message/data, 用于需要判断错误码的场景)
export const raw = (p) =>
  p.then((r) => {
    const body = r.data
    if (body && body.code !== undefined && body.code !== 200) {
      return Promise.reject(new ApiError(body))
    }
    return body
  })

// 从任意错误中提取可展示给用户的提示信息
export const extractMessage = (e) => {
  if (e instanceof ApiError) return e.message
  // 超时/断网没有 response, 不能把 axios 的英文 message 直接丢给用户
  if (e?.code === 'ECONNABORTED') return '请求超时，请稍后重试'
  if (e?.code === 'ERR_NETWORK') return '网络连接失败，请检查网络后重试'
  // 网络/HTTP 层错误(axios): 尝试读取 response.data.message
  if (e?.response?.data?.message) return e.response.data.message
  return e?.message || '操作失败'
}
