/**
 * 思考流里「工具步骤」的展示元数据。
 *
 * <p>为什么需要这层：后端只下发工具名（如 {@code workspace_read}）与一段 JSON 参数，
 * 直接把这两样摊在界面上，用户看到的是「已调用 3 个工具」加三个英文名 ——
 * 知道有工具跑过，但不知道它读了哪个文件、搜了什么词。这里把工具名翻成动作短语，
 * 再从参数里挑出最能说明「这一步在干什么」的字段，作为行内摘要。
 *
 * <p>未收录的工具不隐藏、不报错：退回原始工具名 + 默认图标。新增工具时界面照常可用，
 * 只是少了一句中文，不需要同步改前端。
 */

/**
 * 工具名 → {label, 目标字段候选, 图标分类}；与后端 tool/* 的 NAME 常量一一对应。
 *
 * <p>label 统一用<b>完成态</b>（`已读取` / `已搜索`）且不超过 4 个字：这些行是"扫过去"看的，
 * 动词一变位就要重新读一遍才知道做完了没；宽度一致才能让右侧目标对齐成一列。
 * 唯一的例外是 `加载技能`（它本身就是个动作）与 `向你确认`（还没发生，不能写"已"）。
 */
const TOOL_META = {
  // 工作区（本地文件）
  workspace_read: { label: '已读取', target: ['path', 'file_path'], icon: 'file' },
  workspace_write: { label: '已写入', target: ['path', 'file_path'], icon: 'file' },
  workspace_edit: { label: '已修改', target: ['path', 'file_path'], icon: 'file' },
  workspace_delete: { label: '已删除', target: ['path'], icon: 'file' },
  workspace_list: { label: '已浏览', target: ['path', 'dir'], icon: 'file' },
  workspace_search: { label: '已搜索', target: ['pattern', 'query'], icon: 'search' },
  // V4.0 空间内命令执行: 行内展示命令原文, 退出码另由 execBadge 从结果里取
  workspace_exec: { label: '已执行', target: ['command'], icon: 'tool' },
  // V4.0 产物落盘: 显式交付, 行内点名交付了哪些文件
  present_files: { label: '已交付', target: ['files'], icon: 'file' },
  // 联网 / 知识库: 与工作区搜索同叫"已搜索", 由图标（globe / 放大镜）区分领域
  web_search: { label: '已搜索', target: ['query'], icon: 'globe' },
  web_extract: { label: '已抓取', target: ['url'], icon: 'globe' },
  knowledge_search: { label: '已检索', target: ['query'], icon: 'search' },
  knowledge_base: { label: '已检索', target: ['query'], icon: 'search' },
  memory_search: { label: '已回忆', target: ['query'], icon: 'search' },
  // 内置小工具
  calculator: { label: '已计算', target: ['expression'], icon: 'tool' },
  time: { label: '已查询', target: ['timezone'], icon: 'tool' },
  weather: { label: '已查询', target: ['city'], icon: 'tool' },
  image_generation: { label: '已生成', target: ['prompt'], icon: 'image' },
  skill_load: { label: '加载技能', target: ['name'], icon: 'tool' },
  ask_user: { label: '向你确认', target: [], icon: 'tool' },
  tool_result_read: { label: '查看结果', target: ['id'], icon: 'tool' }
}

/**
 * 需要额外显示「读了哪一段」的工具。
 *
 * <p>为什么单独一列而不是拼进 target：区间是同一文件不同步骤之间唯一的区别 ——
 * 两行都写着 `application.yml` 时，`L820-1119` 和 `L598-819` 才是"它到底看了哪段"的答案。
 * 单独一列还能等宽对齐（等宽字体 + 数字定宽），扫一眼就能看出是不是在重复读同一段。
 */
const RANGE_TOOLS = new Set(['workspace_read'])

/**
 * 需要拼检索范围的工具：形如 `…\application.yml | gpt-4o|claude-3`。
 *
 * <p>不拼范围的话，连续两条 `已搜索 gpt-4o|…` 看起来是同一个动作做了两遍 ——
 * 用户没法判断是模型在原地打转还是换了范围（后者是好行为，前者要打断）。
 */
const SCOPED_TOOLS = new Set(['workspace_search'])

/** 图标用内联 path（不引图标库：一个组件只用到 5 个图标，不值当多一份依赖） */
const ICON_PATHS = {
  file: [
    'M13.5 3.8H7.2c-.9 0-1.6.7-1.6 1.6v13.2c0 .9.7 1.6 1.6 1.6h9.6c.9 0 1.6-.7 1.6-1.6V8.6l-4.9-4.8z',
    'M13.4 3.9v4.7h5'
  ],
  search: [
    'M11 4.6a6.4 6.4 0 1 1 0 12.8 6.4 6.4 0 0 1 0-12.8z',
    'M20 20l-4.2-4.2'
  ],
  globe: [
    'M12 3.6a8.4 8.4 0 1 1 0 16.8 8.4 8.4 0 0 1 0-16.8z',
    'M3.6 12h16.8',
    'M12 3.6c2.3 2.4 3.5 5.3 3.5 8.4s-1.2 6-3.5 8.4c-2.3-2.4-3.5-5.3-3.5-8.4s1.2-6 3.5-8.4z'
  ],
  image: [
    'M4.6 4.8h14.8v14.4H4.6z',
    'M8.6 10.6a1.7 1.7 0 1 0 0-3.4 1.7 1.7 0 0 0 0 3.4z',
    'M19.4 16.4l-4.8-4.6-8.2 7.2'
  ],
  tool: [
    'M14.5 6.2a4 4 0 0 1 5.3 5.1l-8.6 8.6a2.6 2.6 0 0 1-3.7-3.7l8.6-8.6',
    'M4.4 4.4l3.2 3.2'
  ]
}

/** 路径摘要保留的尾部字符数：文件名与邻近目录最有用，开头用 … 省略 */
const PATH_TAIL = 46
/** 搜索范围比路径更短：同一行里还要给关键词留位置 */
const SCOPE_TAIL = 26
/** 关键词/命令等非路径摘要的长度上限 */
const TARGET_MAX = 48
/** 关键词与范围同行时的上限，避免一行被检索词挤满 */
const QUERY_MAX = 32
/** 参数/结果面板单次渲染上限：工具结果动辄上万字符，全量塞进 DOM 会把滚动压垮 */
const DETAIL_MAX = 1600

/** 安全解析工具参数：模型偶尔给非 JSON（如直接给一段文本），解析失败就原样使用 */
function parseArgs(raw) {
  if (raw == null) return null
  if (typeof raw === 'object') return raw
  const text = String(raw).trim()
  if (!text || (text[0] !== '{' && text[0] !== '[')) return null
  try {
    return JSON.parse(text)
  } catch (e) {
    return null
  }
}

/** 按候选字段顺序取第一个非空值，并把换行/连续空白压成单个空格（命令行原文常带换行） */
function firstValue(args, keys) {
  for (const key of keys || []) {
    const v = args[key]
    if (v != null && String(v).trim()) return String(v).replace(/\s+/g, ' ').trim()
  }
  return ''
}

/** 尾部截断：关键词、命令这类"开头最要紧"的值用它 —— 被砍掉的是结尾 */
function clipTail(text, max) {
  const s = text == null ? '' : String(text)
  return s.length > max ? s.slice(0, max) + '…' : s
}

/** 路径截断：保留尾部（`…\resources\application.yml`），被砍掉的是前缀 —— 文件名永远看得见 */
function shortenPath(p, max) {
  const s = p == null ? '' : String(p).replace(/\s+/g, ' ').trim()
  if (s.length <= max) return s
  const tail = s.slice(s.length - max)
  // 尾段开头若正好落在目录名/文件名中间，往后挪到分隔符处：`…n/resources/` 比 `…/resources/` 难读
  const cut = tail.search(/[\\/]/)
  return '…' + (cut >= 0 && cut < 12 ? tail.slice(cut) : tail)
}

/**
 * 行区间：`L820-1119`。
 *
 * <p>只从模型显式给的 offset/limit 推，不猜后端实际读了多少行。未给 limit 时写"末尾"而不是
 * 编一个行号：那时实际页长由后端 {@code read-default-limit} 决定，前端并不知道，
 * 编出来的数字会与真相不符 —— 而这一列的全部价值就是"可信"。
 */
function lineRange(args) {
  const start = Number(args.offset) > 0 ? Math.trunc(Number(args.offset)) : 1
  const count = Number(args.limit) > 0 ? Math.trunc(Number(args.limit)) : 0
  return count ? `L${start}-${start + count - 1}` : `L${start}-末尾`
}

/** 超长文本截断，保留尾部提示，避免用户以为内容就这么点 */
export function clipText(text, max = DETAIL_MAX) {
  const s = text == null ? '' : String(text)
  if (s.length <= max) return s
  return s.slice(0, max) + '\n…(已截断，原始 ' + s.length + ' 字符)'
}

/** 参数格式化成可读 JSON（解析不出结构就原样返回） */
export function prettyArgs(raw) {
  const parsed = parseArgs(raw)
  if (parsed == null) return clipText(raw)
  // 单行紧凑值（如 path 只有一个）不必展开成多行 JSON，省得一步工具占三行
  try {
    return clipText(JSON.stringify(parsed, null, 2))
  } catch (e) {
    return clipText(raw)
  }
}

/**
 * 把工具名与参数翻译成一行展示信息。
 *
 * @param {string} name    后端工具名
 * @param {string} argsRaw 工具参数（JSON 字符串或原始文本）
 * @return {{label: string, target: string, locator: string, icon: string[]}}
 *         label=动作短语，target=行内摘要，locator=定位符（读文件的行区间），icon=svg path 数组
 */
export function describeTool(name, argsRaw) {
  const raw = name || 'tool'
  const meta = TOOL_META[raw]
  const parsed = parseArgs(argsRaw)
  const args = meta && parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : null
  let target = ''
  let locator = ''
  if (args) {
    const paths = Array.isArray(args.paths) ? args.paths.filter(Boolean) : null
    if (RANGE_TOOLS.has(raw) && paths && paths.length) {
      // 批量读：每个文件读的区间各不相同，给一个区间只会误导；说清"读了几个"更有用
      target = paths.length > 1
        ? shortenPath(paths[0], PATH_TAIL) + ' 等 ' + paths.length + ' 个'
        : shortenPath(paths[0], PATH_TAIL)
    } else {
      target = describeTarget(raw, args)
      // 批量读没有单一区间，走上面的分支，这里只处理单文件
      if (RANGE_TOOLS.has(raw)) locator = lineRange(args)
    }
  }
  // MCP 工具名形如 mcp__server__tool：原名太长且带分隔符，只留最后一段更像个动作
  const label = meta
    ? meta.label
    : (raw.startsWith('mcp__') ? '调用 ' + raw.split('__').pop() : raw)
  const iconKey = meta ? meta.icon : 'tool'
  return { label, target, locator, icon: ICON_PATHS[iconKey] || ICON_PATHS.tool }
}

/**
 * 行内摘要：检索类拼「范围 | 关键词」，路径类保留尾部，其余尾部截断。
 *
 * <p>范围取 {@code path} 优先、{@code glob} 其次：模型限定范围时通常给 path，
 * 只按文件名过滤时才给 glob，两者都给时 path 更具体。
 */
function describeTarget(raw, args) {
  const keys = TOOL_META[raw].target || []
  const value = firstValue(args, keys)
  if (!value) return ''
  if (SCOPED_TOOLS.has(raw)) {
    const scope = shortenPath(firstValue(args, ['path', 'glob']), SCOPE_TAIL)
    const query = clipTail(value, QUERY_MAX)
    return scope ? scope + ' | ' + query : query
  }
  const isPath = keys.includes('path') || keys.includes('file_path')
  return isPath ? shortenPath(value, PATH_TAIL) : clipTail(value, TARGET_MAX)
}

/** 命令被拒绝时工具返回的文案前缀（见 AbstractWorkspaceTool#run） */
const EXEC_REJECT_PREFIX = '操作失败:'

/**
 * 命令工具的结果摘要，用于 ThinkingTrace 的行内小标（如 `exit 0` / `超时` / `已拒绝`）。
 *
 * <p>为什么单独解析结果文本而不是让后端多下发一个字段：工具结果本来就是模型读的那段文字，
 * 前端再解析一遍属于"同一事实两个来源"；但这里的解析只用于展示，解析不出就返回 null ——
 * 不会因为后端换了措辞就把界面弄坏，最差只是少一个小标。
 *
 * @param {string} name   工具名
 * @param {string} result 工具结果原文
 * @return {{text: string, ok: boolean}|null}
 */
export function execBadge(name, result) {
  if (name !== 'workspace_exec' || !result) return null
  const text = String(result)
  const exit = /退出码:\s*(-?\d+)/.exec(text)
  if (exit) return { text: 'exit ' + exit[1], ok: exit[1] === '0' }
  if (text.includes('状态: 超时')) return { text: '超时', ok: false }
  if (text.startsWith(EXEC_REJECT_PREFIX)) return { text: '已拒绝', ok: false }
  return null
}

/** 工具调用项 → 时间线里的工具段落（历史消息只有"已完成"这一种状态） */
function toToolSegment(t) {
  return {
    kind: 'tool',
    name: t?.name,
    id: t?.id,
    args: t?.arguments,
    status: 'done',
    opId: t?.opId || ''
  }
}

/**
 * 历史消息 → 思考流时间线。
 *
 * <p>优先用后端落库的 {@code trace}：它是「这段思考有多少字符」+「接着调了哪个工具」的有序列表，
 * 配合 {@code reasoningContent} 的累加偏移，就能把一大段拼接起来的思考切回
 * "想了 → 做了 → 又想了"的真实顺序（落库原因见 Message.trace）。
 *
 * <p>老消息没有 {@code trace}（升级前保存的）：退回"整段思考 + 全部工具"——
 * 那份顺序信息本来就没存，编不出来，只能这样。
 *
 * @param {object} msg 后端返回的消息 DTO
 * @return {Array} 可直接喂给 ThinkingTrace 的 segments
 */
export function buildTraceSegments(msg) {
  if (!msg) return []
  const invocations = Array.isArray(msg.toolInvocations) ? msg.toolInvocations : []
  const reasoning = msg.reasoningContent || ''
  const steps = Array.isArray(msg.trace) ? msg.trace : []

  if (!steps.length) {
    const segs = reasoning ? [{ kind: 'reason', text: reasoning }] : []
    invocations.forEach(t => segs.push(toToolSegment(t)))
    return segs
  }

  const segs = []
  const used = new Set()
  let offset = 0
  for (const step of steps) {
    if (!step) continue
    if (step.t === 'reason') {
      const n = Number(step.n) || 0
      const text = reasoning.slice(offset, offset + n)
      offset += n
      if (text) segs.push({ kind: 'reason', text })
    } else if (step.t === 'tool') {
      // 按 id 找对应的调用；找不到就跳过（宁可少一行，也不张冠李戴到别的工具上）
      const idx = invocations.findIndex((t, i) => !used.has(i) && t?.id && t.id === step.id)
      if (idx < 0) continue
      used.add(idx)
      segs.push(toToolSegment(invocations[idx]))
    }
  }
  // 兜底 1: 时间线没引用到的调用（id 缺失或配对失败）补在末尾，至少不丢信息
  invocations.forEach((t, i) => { if (!used.has(i)) segs.push(toToolSegment(t)) })
  // 兜底 2: 切片没覆盖完的思考尾段（截断/改写过）补一段，避免文字凭空消失
  if (offset < reasoning.length) segs.push({ kind: 'reason', text: reasoning.slice(offset) })
  return segs
}
