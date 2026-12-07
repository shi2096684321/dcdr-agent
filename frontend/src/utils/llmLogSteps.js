import { fmtDuration, fmtNumber } from '@/utils/format'

/**
 * 调用链日志的步骤解释层（从 LlmCallLogView 抽出，第 6 批）。
 *
 * <p>这一层只做一件事：把后端记的原始 step（kind + 一堆平铺字段）翻译成"卡片模型" ——
 * 标题、关键 chips、该折叠的其余字段、时间轴位置。它是纯函数，不碰组件状态，
 * 因此详情抽屉（LlmLogDetail）与列表页都能直接用，改一处不会出现两份说法。
 */

/** 步骤字段中文标签(未列出的字段原样显示 key) */
export const STEP_LABELS = {
  purpose: '用途', model: '模型', temperature: '温度',
  messageCount: '上下文消息数', toolSpecCount: '注入工具数',
  inTokens: '输入 token', outTokens: '输出 token', costMs: '耗时',
  interrupted: '是否中断', interruptReason: '中断原因', tools: '工具', query: '检索词',
  kbCount: '知识库数', hits: '命中条数', outputChars: '输出字数',
  // 记忆召回步骤(kind=memory): 与 rag 共用 query/hits/costMs, 额外的两个是它特有的
  chars: '注入字数', memoryIds: '召回记忆',
  ragSource: '检索来源',
  // 联网步骤(kind=web): 与 rag 共用 query/costMs, 其余是它特有的
  // results 对搜索是"清洗后保留条数", 对抓取是"成功篇数"(不含失败) —— 用中性词避免只对一半准确
  rawCount: '上游条数', results: '可用条数',
  extractOk: '抓取成功', extractFailed: '抓取失败',
  contentChars: '正文字数', thinPages: '薄页数', emptyReason: '空结果原因',
  // 内容明细: 搜索条目 / 抓取正文(卡片里单独渲染, 不进折叠区)
  items: '搜索条目', pages: '抓取页面', phase: '阶段'
}

/**
 * 每类步骤在卡片头部(chips)已经展示过的字段 —— 剩下的才进「其余字段」。
 * <p>
 * 用白名单而非黑名单: 后端新增字段时默认落进折叠区(仍可见, 但不挤占首屏),
 * 不会因为前端忘了配置就把字段静默丢掉。
 */
export const STEP_HEAD_FIELDS = {
  llm: ['kind', 'seq', 'purpose', 'model', 'inTokens', 'outTokens', 'costMs', 'interrupted', 'interruptReason',
    'messageCount', 'toolSpecCount', 'temperature', 'finishReason',
    'systemPrompt', 'messages', 'wireRequest', 'outputPreview', 'outputChars'],
  tool: ['kind', 'seq', 'tools', 'costMs', 'interrupted', 'interruptReason', 'calls'],
  rag: ['kind', 'seq', 'query', 'kbCount', 'hits', 'costMs', 'topScore', 'ragSource', 'ragSourceLabel'],
  web: ['kind', 'seq', 'tool', 'query', 'rawCount', 'results', 'extractOk', 'extractFailed',
    'contentChars', 'thinPages', 'emptyReason', 'emptyReasonLabel', 'costMs', 'phase',
    'items', 'pages'],
  memory: ['kind', 'seq', 'query', 'hits', 'chars', 'costMs'],
  ask: ['kind', 'seq', 'tool', 'toolCallId', 'questionCount', 'questions', 'outputPreview', 'outputChars'],
  prompt: ['kind', 'seq', 'systemPromptFingerprint', 'systemPromptChars'],
  citation: ['kind', 'seq', 'citedCount', 'availableCount', 'outOfRange'],
  error: ['kind', 'seq', 'failedStep', 'message'],
  // 汇总层补的中断收尾步骤: 原因只在 chips 里展示一次, 不重复进折叠区
  cancel: ['kind', 'seq', 'interrupted', 'interruptReason']
}

/** 默认的模型名转换: 拿不到 store 时原样显示, 不让整个调用链渲染失败 */
const identity = (v) => v

/** 步骤字段值 → 可读文本(「其余字段」折叠区共用) */
export function fieldValue(k, v, s, modelLabel = identity) {
  if (k === 'costMs') return fmtDuration(v) || '-'
  // 模型: 显示人话名, 但原值留在括号里 —— 排障要拿 custom:<uuid> 去 grep 日志
  if (k === 'model') {
    const label = modelLabel(v)
    return label && label !== v ? `${label}（${v}）` : v
  }
  if (k === 'inTokens' || k === 'outTokens') return v == null ? '-' : fmtNumber(v)
  if (k === 'interrupted') return v ? '是' : '否'
  // 中文名取自后端，原值仍留在括号里：它是按日志/库侧聚合时要 grep 的东西，只留中文反而查不下去
  if (k === 'ragSource') return s.ragSourceLabel ? `${s.ragSourceLabel}（${v}）` : v
  if (k === 'outputChars') return fmtNumber(v) + ' 字'
  if (v !== null && typeof v === 'object') return JSON.stringify(v)
  return (v == null || v === '') ? '-' : v
}

/** 折叠区: 头部没展示过的字段 */
export function leftoverFields(s, modelLabel = identity) {
  const consumed = new Set(STEP_HEAD_FIELDS[s.kind] || ['kind', 'seq', 'costMs'])
  const out = []
  for (const k of Object.keys(s)) {
    // 后端为某字段另发了中文名时(约定 key + 'Label'), 由原值那一行合并展示 —— 否则会出现两个「检索来源」
    if (consumed.has(k) || k.endsWith('Label')) continue
    out.push({ label: STEP_LABELS[k] || k, value: fieldValue(k, s[k], s, modelLabel), mono: k === 'model' })
  }
  return out
}

/** purpose → 人话; 轮次标题与失败步骤名共用同一套说法 */
export function purposeTitle(purpose) {
  if (!purpose) return '模型调用'
  if (purpose === 'routing') return '路由判断'
  if (purpose === 'chatSync') return '同步生成'
  const m = /^round-(\d+)$/.exec(purpose)
  if (m) return `第 ${m[1]} 轮生成`
  return purpose
}

/**
 * 把一个步骤整理成"卡片模型": 标题 + 关键 chips + 明细块。
 * <p>
 * 原先所有字段平铺成 label:value, 模型/token 与「温度」「注入工具数」同等权重, 得逐行找重点。
 * 这里按 kind 把最该看的几项提到 chips(模型、token、命中、相似度、错误), 其余进折叠区。
 */
export function buildStepCard(s, no, modelLabel = identity) {
  const card = {
    raw: s,
    no,
    title: '',
    chips: [],
    quote: '',
    error: '',
    cost: Number(s.costMs) || 0,
    calls: Array.isArray(s.calls) ? s.calls : [],
    items: Array.isArray(s.items) ? s.items : [],
    pages: Array.isArray(s.pages) ? s.pages : [],
    askQuestions: [],
    output: s.outputPreview || '',
    outputChars: Number(s.outputChars) || 0,
    systemPrompt: s.systemPrompt || '',
    messages: Array.isArray(s.messages) ? s.messages : [],
    others: leftoverFields(s, modelLabel),
    barLeft: 0,
    barWidth: 0
  }
  const markInterrupted = () => {
    if (!s.interrupted) return
    card.chips.push({ text: '已中断', tone: 'warn' })
    // 原因与"已中断"并排: 只标中断不说是谁停的, 排查时仍要回去翻服务端日志
    if (s.interruptReason) card.chips.push({ text: s.interruptReason, tone: 'warn' })
  }

  switch (s.kind) {
    case 'llm':
      card.title = purposeTitle(s.purpose)
      if (s.model) card.chips.push({ text: modelLabel(s.model), mono: true, tone: 'model' })
      if (s.inTokens != null || s.outTokens != null) {
        card.chips.push({ text: `${fmtNumber(s.inTokens)}↑ / ${fmtNumber(s.outTokens)}↓`, tone: 'tokens' })
      }
      if (s.messageCount != null) card.chips.push({ text: `${s.messageCount} 条上下文` })
      if (s.toolSpecCount != null) card.chips.push({ text: `${s.toolSpecCount} 个工具` })
      if (s.temperature != null) card.chips.push({ text: `温度 ${s.temperature}` })
      if (s.finishReason && s.finishReason !== 'stop') {
        card.chips.push({ text: `结束 ${s.finishReason}`, tone: 'warn' })
      }
      markInterrupted()
      break
    case 'tool':
      card.title = s.tools || '工具执行'
      card.chips.push({ text: `${card.calls.length} 次调用` })
      markInterrupted()
      break
    case 'rag':
      card.title = s.ragSourceLabel ? `知识库检索 · ${s.ragSourceLabel}` : '知识库检索'
      card.chips.push({ text: `命中 ${s.hits ?? 0} 条`, tone: (s.hits || 0) > 0 ? '' : 'warn' })
      if (s.kbCount != null) card.chips.push({ text: `${s.kbCount} 个知识库` })
      if (s.topScore != null && Number(s.topScore) > 0) {
        card.chips.push({ text: `最高相似度 ${Number(s.topScore).toFixed(3)}` })
      }
      card.quote = s.query || ''
      break
    case 'memory':
      card.title = '长期记忆召回'
      card.chips.push({ text: `召回 ${s.hits ?? 0} 条` })
      if (s.chars != null) card.chips.push({ text: `注入 ${fmtNumber(s.chars)} 字` })
      card.quote = s.query || ''
      break
    case 'web': {
      // 搜索与抓取是两条独立步骤: 标题与筹码按 tool 分开, 内容分别渲染在「搜索结果」与
      // 「抓取页面」两块 —— "搜到了什么"和"抓到了什么"混在一起时, 排查根本分不清是哪一环出的问题
      const isExtract = s.tool === 'web_extract'
      card.title = isExtract ? '网页抓取' : '联网搜索'
      if (isExtract) {
        const ok = s.extractOk || 0
        const failed = s.extractFailed || 0
        card.chips.push({
          text: `成功 ${ok}/${ok + failed} 篇`,
          tone: failed > 0 ? 'warn' : (ok ? '' : 'bad')
        })
        if (s.contentChars != null) card.chips.push({ text: `正文 ${fmtNumber(s.contentChars)} 字` })
        // 薄页 = 抓到了但只有一两句话(登录页/验证码页), 成功率看着正常却对回答零贡献
        if (s.thinPages > 0) card.chips.push({ text: `薄页 ${s.thinPages}`, tone: 'warn' })
        if (card.pages.length) card.chips.push({ text: `${card.pages.length} 篇明细` })
      } else {
        card.chips.push({
          text: `结果 ${s.results ?? 0} 条`,
          tone: (s.results || 0) > 0 ? '' : 'warn'
        })
        if (s.rawCount != null) {
          // 原始条数与保留条数并排才看得出"是上游没给, 还是被清洗规则扔了"
          card.chips.push({ text: `上游 ${s.rawCount} 条` })
          if (s.rawCount > 0) {
            card.chips.push({ text: `存活 ${Math.round((s.results || 0) / s.rawCount * 100)}%` })
          }
        }
        if (card.items.length) card.chips.push({ text: `${card.items.length} 条明细` })
      }
      if (s.emptyReasonLabel) {
        card.chips.push({ text: s.emptyReasonLabel, tone: 'bad' })
      }
      card.quote = s.query || ''
      break
    }
    case 'ask': {
      // 提问轮: 它被编排层拦截、不执行工具, 所以既不是 llm 也不是 tool —— 单独一类,
      // 否则这一轮在时间轴上会凭空缺一段(模型有 token 消耗却没有任何产物)
      const qs = Array.isArray(s.questions) ? s.questions : []
      card.title = '向用户提问'
      card.chips.push({ text: `${s.questionCount || qs.length} 个问题`, tone: 'ask' })
      if (s.toolCallId) card.chips.push({ text: s.toolCallId, mono: true })
      card.quote = qs.map((q) => q && q.question).filter(Boolean).join(' / ')
      card.askQuestions = qs
      break
    }
    case 'prompt':
      card.title = 'System Prompt 指纹'
      if (s.systemPromptFingerprint) card.chips.push({ text: s.systemPromptFingerprint, mono: true })
      if (s.systemPromptChars != null) card.chips.push({ text: `${fmtNumber(s.systemPromptChars)} 字` })
      break
    case 'citation':
      card.title = '引用忠实度校验'
      card.chips.push({ text: `标注 ${s.citedCount ?? 0} 处` })
      card.chips.push({ text: `可用来源 ${s.availableCount ?? 0} 条` })
      if (Array.isArray(s.outOfRange) && s.outOfRange.length) {
        card.chips.push({ text: `越界编号 ${s.outOfRange.join(', ')}`, tone: 'bad' })
      }
      break
    case 'error':
      card.title = s.failedStep || '请求失败'
      card.error = s.message || '未记录错误信息'
      break
    case 'cancel':
      card.title = '请求中断'
      markInterrupted()
      break
    default:
      card.title = s.kind || '步骤'
  }
  return card
}

/**
 * 最终回答预览: 取最后一个「有产物」的步骤。
 * <p>
 * 不能只认 kind=llm: 提问轮(ask)与纯工具轮的正文本来就是空的, 语义产物在工具参数里 ——
 * 它们的 outputPreview 由 recordAsk/renderAsk 写入, 这里一并取, 否则会出现
 * "这一轮明明问了用户一句话, 日志却显示输出为空"。
 */
export function finalOutput(log) {
  const steps = (log && log.steps) || []
  for (let i = steps.length - 1; i >= 0; i--) {
    const s = steps[i]
    if ((s.kind === 'llm' || s.kind === 'ask') && s.outputPreview) return s.outputPreview
  }
  return ''
}

export function endLabel(s) {
  return ({ ON_COMPLETE: '完成', ON_ERROR: '错误', ON_CANCEL: '取消' })[s] || s || '-'
}

export function endClass(s) {
  if (s === 'ON_ERROR') return 'is-err'
  if (s === 'ON_CANCEL') return 'is-warn'
  return 'is-ok'
}

/**
 * 步骤类型短标签(纯文字, 不用 emoji: 等宽字体下 emoji 宽度不稳, 表格会抖)。
 * <p>
 * 这里必须逐类列全: 早先只认 rag/memory/route, 于是 prompt(提示词指纹) 与 citation(引用校验)
 * 都被兜底成 "LLM", 时间轴上看着像多调了两次模型 —— 比不显示更误导。
 */
export function stepLabel(s) {
  if (s.kind === 'rag') return 'RAG'
  if (s.kind === 'memory') return '记忆'
  // 联网拆成两条步骤后, 徽标要跟着分: 都叫"联网"的话在时间轴上还是分不出哪条是搜索、哪条是抓取
  if (s.kind === 'web') return s.tool === 'web_extract' ? '抓取' : '搜索'
  if (s.kind === 'route') return '路由'
  if (s.kind === 'ask') return '提问'
  if (s.kind === 'prompt') return '提示词'
  if (s.kind === 'citation') return '引用'
  if (s.kind === 'error') return '失败'
  if (s.kind === 'cancel') return '中断'
  return s.kind === 'tool' ? '工具' : 'LLM'
}

export function stepClass(kind) {
  if (kind === 'rag') return 'step-rag'
  if (kind === 'memory') return 'step-memory'
  if (kind === 'web') return 'step-web'
  if (kind === 'route') return 'step-route'
  if (kind === 'ask') return 'step-ask'
  if (kind === 'prompt') return 'step-prompt'
  if (kind === 'citation') return 'step-citation'
  if (kind === 'error') return 'step-error'
  if (kind === 'cancel') return 'step-cancel'
  return kind === 'tool' ? 'step-tool' : 'step-llm'
}

export function shortId(id) {
  if (!id) return ''
  return id.length > 12 ? id.slice(0, 6) + '…' + id.slice(-6) : id
}
