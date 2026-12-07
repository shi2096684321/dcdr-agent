import { api, unwrap } from './http'

/** 会话内某文件的版本链; version 非空时后端同时返回该版相对上一版的 diff */
export const getFileVersions = (sessionId, path, version) =>
  unwrap(
    api.get(`/api/sessions/${sessionId}/files/versions`, {
      params: version ? { path, version } : { path }
    })
  )
