/**
 * 全站格式化函数 —— 日期、时间、数字、字节、耗时的唯一实现。
 *
 * <p>为什么集中：这些函数原先在 15 个视图里各写了一份，同一列数据在不同页面
 * 长成 `2026/11/27 10:59:00`、`2026-11-27 10:59`、`11-27 10:59` 三种样子，
 * 而 `null` 有时显示 `-`、有时 `—`、有时空字符串。集中后，改口径只改这里。
 *
 * <p>约定：
 * <ul>
 *   <li>空值统一返回 {@code '-'}，不再区分 `—` / `''` / `'无'`；</li>
 *   <li>时间一律本地时区、24 小时制，默认不带秒（表格里秒没有信息量，审计类用 {@link fmtDateTimeSec}）；</li>
 *   <li>解析失败不抛异常，按空值处理 —— 后端字段偶尔是数组或空串，抛出去会把整页渲染搞挂。</li>
 * </ul>
 */

const EMPTY = '-'

const pad = (n) => String(n).padStart(2, '0')

/**
 * 宽容地把各种输入解析成 Date。
 * 后端 LocalDateTime 可能是 `2026-11-27T10:59:30`、`2026-11-27 10:59:30`、
 * 时间戳或 Jackson 的 `[2026,11,27,10,59,30]`，这里都接住。
 */
function toDate(value) {
  if (value === null || value === undefined || value === '') return null
  if (value instanceof Date) return Number.isNaN(value.getTime()) ? null : value
  if (Array.isArray(value)) {
    const [y, mo = 1, d = 1, h = 0, mi = 0, s = 0] = value
    const dt = new Date(y, mo - 1, d, h, mi, s)
    return Number.isNaN(dt.getTime()) ? null : dt
  }
  if (typeof value === 'number') {
    const dt = new Date(value)
    return Number.isNaN(dt.getTime()) ? null : dt
  }
  const text = String(value).trim()
  // "2026-11-27 10:59" 这种空格分隔的写法在部分浏览器里会被判为 Invalid Date，
  // 换成 ISO 的 T 分隔再解析；其他格式原样交给 Date。
  const iso = /^\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}/.test(text) ? text.replace(/\s+/, 'T') : text
  const dt = new Date(iso)
  return Number.isNaN(dt.getTime()) ? null : dt
}

/** 日期：2026-11-27 */
export function fmtDate(value) {
  const d = toDate(value)
  return d ? `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}` : EMPTY
}

/** 日期 + 分钟：2026-11-27 10:59（列表默认用这个） */
export function fmtDateTime(value) {
  const d = toDate(value)
  return d ? `${fmtDate(d)} ${pad(d.getHours())}:${pad(d.getMinutes())}` : EMPTY
}

/** 日期 + 秒：2026-11-27 10:59:30（审计、调用链这类需要精确到秒的地方） */
export function fmtDateTimeSec(value) {
  const d = toDate(value)
  if (!d) return EMPTY
  return `${fmtDateTime(d)}:${pad(d.getSeconds())}`
}

/** 相对时间：刚刚 / 12 分钟前 / 昨天 10:59 / 11-20 10:59 / 2025-11-20 */
export function fmtRelative(value) {
  const d = toDate(value)
  if (!d) return EMPTY
  const now = new Date()
  const diff = now.getTime() - d.getTime()
  if (diff < 0) return fmtDateTime(d)
  if (diff < 60_000) return '刚刚'
  if (diff < 3_600_000) return `${Math.floor(diff / 60_000)} 分钟前`

  const today = new Date(now.getFullYear(), now.getMonth(), now.getDate())
  const that = new Date(d.getFullYear(), d.getMonth(), d.getDate())
  const days = Math.round((today.getTime() - that.getTime()) / 86_400_000)
  const hhmm = `${pad(d.getHours())}:${pad(d.getMinutes())}`
  if (days === 0) return `今天 ${hhmm}`
  if (days === 1) return `昨天 ${hhmm}`
  if (d.getFullYear() === now.getFullYear()) return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${hhmm}`
  return fmtDate(d)
}

/** 千分位：1234567 → 1,234,567 */
export function fmtNumber(value) {
  if (value === null || value === undefined || value === '') return EMPTY
  const n = Number(value)
  if (Number.isNaN(n)) return EMPTY
  return n.toLocaleString('zh-CN')
}

/**
 * 量级缩写：1234 → 1.2k，1234567 → 1.2M。
 * 只用来"比大小"，精确值放 title 或展开区。
 */
export function fmtCompact(value) {
  if (value === null || value === undefined || value === '') return EMPTY
  const n = Number(value)
  if (Number.isNaN(n)) return EMPTY
  const abs = Math.abs(n)
  if (abs < 1000) return String(n)
  if (abs < 1_000_000) return `${(n / 1000).toFixed(1)}k`
  return `${(n / 1_000_000).toFixed(1)}M`
}

/** 百分比：入参是 0~1 的比值，fmtPercent(0.8734) → 87% */
export function fmtPercent(ratio, digits = 0) {
  if (ratio === null || ratio === undefined || ratio === '') return EMPTY
  const n = Number(ratio)
  if (Number.isNaN(n)) return EMPTY
  return `${(n * 100).toFixed(digits)}%`
}

/** 字节：1024 → 1 KB，1536 → 1.5 KB（按 1024 进制，与文件管理器一致） */
export function fmtBytes(value) {
  if (value === null || value === undefined || value === '') return EMPTY
  const n = Number(value)
  if (Number.isNaN(n)) return EMPTY
  if (n < 1024) return `${n} B`
  const units = ['KB', 'MB', 'GB', 'TB']
  let v = n / 1024
  let i = 0
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024
    i++
  }
  return `${v >= 10 ? Math.round(v) : v.toFixed(1)} ${units[i]}`
}

/**
 * 耗时：850ms / 3.2s / 1m20s。
 * 不用 toFixed 后的 "0.9s" 这类值表达亚秒级 —— 排查慢请求时 850ms 与 0.9s 差一个量级感。
 */
export function fmtDuration(ms) {
  if (ms === null || ms === undefined || ms === '') return EMPTY
  const n = Number(ms)
  if (Number.isNaN(n) || n < 0) return EMPTY
  if (n < 1000) return `${Math.round(n)}ms`
  if (n < 60_000) return `${(n / 1000).toFixed(1)}s`
  const m = Math.floor(n / 60_000)
  const s = Math.round((n % 60_000) / 1000)
  // 59.6s 会被四舍五入成 60，写成 "1m60s" 很怪
  return s === 60 ? `${m + 1}m` : `${m}m${s}s`
}

// 风格值 -> 中文标签
const STYLE_MAP = { vivid: '生动', natural: '自然', anime: '动漫', oil: '油画' }
export function styleLabel(v) {
  return STYLE_MAP[v] || v || EMPTY
}
