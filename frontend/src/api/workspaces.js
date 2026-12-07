import { api, unwrap } from './http'

// ===== V3.3 F-49 工作区 =====
// 说明: 绑定在「会话」而不是「用户」上 —— 同一用户不同会话可以操作不同目录,
// 避免"选过一次之后所有会话都能读写"的权限隐式扩散。

export const listWorkspaces = () => unwrap(api.get('/api/workspaces'))

export const createWorkspace = (data) => unwrap(api.post('/api/workspaces', data))

export const updateWorkspace = (id, data) => unwrap(api.patch(`/api/workspaces/${id}`, data))

// 只删记录, 不动磁盘文件 —— 前端文案必须写清楚, 否则用户不敢点
export const deleteWorkspace = (id) => api.delete(`/api/workspaces/${id}`).then((r) => r.data)

// 目录枚举: 默认关闭, 仅管理员; 参数 path 为空时从用户主目录开始
export const browseDirs = (path) =>
  unwrap(api.get('/api/workspaces/browse', { params: path ? { path } : {} }))

export const bindWorkspace = (sessionId, workspaceId) =>
  unwrap(api.put(`/api/sessions/${sessionId}/workspace`, { workspaceId }))

export const unbindWorkspace = (sessionId) =>
  api.delete(`/api/sessions/${sessionId}/workspace`).then((r) => r.data)

// ===== V4.0 批 2 命令输出留存 =====
// 回灌给模型的输出只有 8000 字符；这里取的是给用户事后查的留存（默认 64K）。
export const getExecOutputs = (sessionId, q) =>
  unwrap(api.get(`/api/sessions/${sessionId}/exec-outputs`, { params: q ? { q } : {} }))

export const getExecOutput = (sessionId, outputId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/exec-outputs/${outputId}`))

// 可撤回点: 会话内的用户消息列表
export const getCheckpoints = (sessionId) => unwrap(api.get(`/api/sessions/${sessionId}/checkpoints`))

// 撤回: scope=FILES 只回滚文件; ALL 同时删除该消息及其之后的消息。
// seq 是会话内序号: 消息列表的 id 是 sessionId_seq 合成值, 不能当数据库主键传给后端
export const rewindSession = (sessionId, messageId, scope = 'ALL', seq = null) =>
  unwrap(api.post(`/api/sessions/${sessionId}/rewind`, { messageId: String(messageId), scope, seq }))

// L1 单操作撤销: 只回滚某一次工具调用造成的文件改动, 不动对话与其它操作。
// opId 由工具结果携带, 后端在消息接口里回填到 toolInvocations[i].opId
export const undoOperation = (sessionId, opId) =>
  unwrap(api.post(`/api/sessions/${sessionId}/journal/${opId}/undo`))

// ===== 变更面板(后端把 journal 聚合成「文件 + 结构化 diff 行」) =====
// 改前内容来自回收区快照, 改后内容直接读磁盘 —— 因此用户在编辑器里又改过的痕迹也能看到。
// opts: { path?, context? } —— path 只看单个文件; context=full 展开整个文件(默认只给 3 行上下文)
export const getSessionChanges = (sessionId, opts = {}) =>
  unwrap(api.get(`/api/sessions/${sessionId}/changes`, { params: opts }))

// 按文件撤销: 把这个文件在本会话里的所有未撤销改动退回它最早被改动之前
export const undoSessionPath = (sessionId, path) =>
  unwrap(api.post(`/api/sessions/${sessionId}/changes/undo`, { path }))

// L3 清空本会话改动: scope=FILES 只回滚文件保留对话(默认); ALL 连消息一起清空
export const rewindAll = (sessionId, scope = 'FILES') =>
  unwrap(api.post(`/api/sessions/${sessionId}/rewind-all`, { scope }))

// ===== 产物卡 =====
// 与 /changes 同一判据、同一套增删行数, 但不带 diff 正文 —— 卡片一次要渲染十几张,
// 每条都捎上 diff 会让首屏多背几百 KB。diff 在点开某个文件时按 path 单独取。
/** 会话产物: 响应是 {items, truncated}(V4.0 产物落盘), 调用方只关心条目 */
export const getSessionArtifacts = (sessionId, days) =>
  unwrap(api.get(`/api/sessions/${sessionId}/artifacts`, { params: days ? { days } : {} }))
    .then((d) => (Array.isArray(d) ? { items: d, truncated: false } : d))

/** 撤回产物声明(幂等): 只改声明状态, 不动文件 */
export const withdrawSessionArtifacts = (sessionId, paths) =>
  unwrap(api.post(`/api/sessions/${sessionId}/artifacts/withdraw`, { paths }))

// ===== V4.0 批 3 空间主页（只读）=====
// 注意三个接口都不带 sessionId：空间主页回答的是"这个目录里有什么"，
// 不属于任何一次对话 —— 不绑会话也能看，这是它与改动面板的根本区别。

/** 一层目录（不递归）：path 空表示空间根 */
export const getWorkspaceTree = (workspaceId, path) =>
  unwrap(api.get(`/api/workspaces/${workspaceId}/tree`, { params: path ? { path } : {} }))

/** 跨会话产物聚合（口径 = 改动面板的「产物」分组） */
export const getWorkspaceArtifacts = (workspaceId, days) =>
  unwrap(api.get(`/api/workspaces/${workspaceId}/artifacts`, { params: days ? { days } : {} }))

/** 整文件预览（超过上限 / 二进制后端会明确标注，不会给半截乱码） */
export const readWorkspaceFile = (workspaceId, path) =>
  unwrap(api.get(`/api/workspaces/${workspaceId}/file`, { params: { path } }))

/**
 * 在系统文件管理器中打开该文件所在目录。
 * 后端只开目录、不打开文件本身（产物可能是 .exe/.bat）；服务器/容器部署或开关关闭时会拒绝，
 * 由调用方把原因提示出来。
 */
export const revealWorkspacePath = (workspaceId, path) =>
  unwrap(api.post(`/api/workspaces/${workspaceId}/reveal`, { path }))

// ===== V4.0 批 5 产物导出 + 跨会话改动汇总（只读）=====

/**
 * 从 Content-Disposition 里取文件名。
 * 后端优先给 RFC 5987 的 `filename*=UTF-8''...`（中文/空格只有这种写法才不丢），
 * `filename="..."` 只是老客户端的兜底。
 */
function filenameFromDisposition(header) {
  if (!header) return ''
  const star = /filename\*=UTF-8''([^;]+)/i.exec(header)
  if (star) {
    try {
      return decodeURIComponent(star[1])
    } catch (e) {
      // 编码坏了就退回兜底名，不能让一个文件名把整次下载变成异常
    }
  }
  const plain = /filename="?([^";]+)"?/i.exec(header)
  return plain ? plain[1] : ''
}

/**
 * 二进制响应统一收口。
 * <p>业务失败时后端返回的仍是 JSON（HTTP 200 + code!=200，全项目口径），
 * 所以这里必须按 content-type 分流 —— 否则用户会下载到一个内容是
 * `{"code":400,"message":"文件过大"}` 的 .txt。
 */
async function asFile(res, fallbackName) {
  const type = res?.headers?.['content-type'] || ''
  if (type.includes('application/json')) {
    let payload = null
    try {
      payload = JSON.parse(await res.data.text())
    } catch (e) {
      payload = null
    }
    throw new Error(payload?.message || '导出失败')
  }
  return {
    blob: res.data,
    filename: filenameFromDisposition(res?.headers?.['content-disposition']) || fallbackName
  }
}

/** 单个文件下载（二进制也放行：用户要的就是原文件） */
export const downloadWorkspaceFile = (workspaceId, path) =>
  api
    .get(`/api/workspaces/${workspaceId}/download`, { params: { path }, responseType: 'blob' })
    .then((r) => asFile(r, path.split('/').pop()))

/**
 * 打包导出（zip）。
 * 用 POST 而不是 GET 带一长串 path：URL 长度在代理层只有 2KB 级，
 * 产物一多就被截断，表现为「导出的压缩包缺文件」。
 * paths 为空表示按 days 导全部产物 —— 但界面上按钮在无产物时是禁用的，不会点出空 zip。
 */
export const exportWorkspaceArtifacts = (workspaceId, paths, days) =>
  api
    .post(`/api/workspaces/${workspaceId}/artifacts/export`, { paths, days }, { responseType: 'blob' })
    .then((r) => asFile(r, 'artifacts.zip'))

/** 跨会话改动汇总：按会话分组，时间倒序；只读，不含任何撤回入口 */
export const getWorkspaceActivity = (workspaceId, days) =>
  unwrap(api.get(`/api/workspaces/${workspaceId}/activity`, { params: days ? { days } : {} }))
