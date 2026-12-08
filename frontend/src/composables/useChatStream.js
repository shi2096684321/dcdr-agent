import { computed, onUnmounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getMessages, interjectChat, stopChat, streamChat, streamChatImage, uploadFile } from '@/api'
import { useMarkdown } from '@/composables/useMarkdown'
import { stablePrefixLength } from '@/utils/streamMarkdown'

/** 流式渲染节流间隔(ms): 约 12 帧/秒。再快没有人眼能分辨, 只是白烧 CPU */
const STREAM_RENDER_INTERVAL = 80

/**
 * 对话的流式状态机（从 ChatView 抽出，第 3 批）。
 *
 * <p>它管的是"一轮回答从发起到收尾"的全部可变状态：正文、思考时间线、图片、组件、
 * 联网流水线、引用来源、本轮 token 用量，以及 SSE 三个回调（chunk / done / error）。
 * 这些状态互相依赖（正文节流要读来源、时间线要读状态提示），拆得更细只会来回传递。
 *
 * <p><b>不在这里的东西</b>：会话增删、消息列表的增删改查、审批卡片的通道选择。
 * 它们属于"对话之外的业务"，本模块只通过 ctx 回调去要（见下）。
 *
 * @param {object} ctx 依赖注入。全部是回调或 ref —— 传 ref 是为了让两边看到同一份状态
 * @param {import('vue').Ref<string|null>} ctx.currentSessionId 当前会话
 * @param {import('vue').Ref<Array>} ctx.messages 当前会话的消息列表
 * @param {import('vue').Ref<object|null>} ctx.contextUsage 上下文占用（流里会更新）
 * @param {import('vue').Ref<string|null>} ctx.contextWarning 上下文告警
 * @param {() => string} ctx.model 当前模型名
 * @param {() => boolean} ctx.webSearch 联网搜索开关
 * @param {() => boolean} ctx.thinkingEnabled 思考开关
 * @param {() => string} ctx.thinkingEffort 思考档位
 * @param {import('vue').Ref<Array>} ctx.selectedKbIds 已选知识库
 * @param {import('vue').Ref<Array>} ctx.selectedSkillNames 已选技能
 * @param {import('vue').Ref<string>} ctx.selectedAgentId 已选专家
 * @param {import('vue').Ref<Array>} ctx.selectedFiles 输入区附件
 * @param {() => string} ctx.getDraft 取输入框草稿
 * @param {() => void} ctx.clearDraft 清空输入框
 * @param {(t: string) => void} ctx.setDraft 回填输入框（插话失败时退化发送用）
 * @param {() => Promise<void>} ctx.ensureSession 没有会话时新建（父组件的 newSession）
 * @param {() => boolean} ctx.ensureChatModel 发送前的模型校验
 * @param {object} ctx.approval 审批状态：{ approvalRound, approvalBusy, clearRound }
 * @param {() => void} ctx.refreshPanels 刷新输入区的两个面板计数
 * @param {() => void} ctx.forceScrollBottom 强制滚到底
 * @param {() => void} ctx.scrollBottom 贴底才跟随滚动
 * @param {() => void} ctx.loadTodos 刷新任务清单
 * @param {() => void} ctx.loadSessions 刷新会话列表
 * @param {(id: string) => void} ctx.loadSummary 刷新历史摘要
 * @param {(id?: string) => void} ctx.loadPendingApprovals 刷新挂起中的审批
 */
export function useChatStream(ctx) {
  const streaming = ref(false)
  // 本轮是否以「请求失败」收尾: 只用于读屏播报的措辞, 不影响界面(见模板里的 role="status")
  const streamFailed = ref(false)
  // 方案 B: 流式输出归属会话隔离。streamSessionId 记录当前流式输出归属的会话。
  // 由于同一时刻最多只有一个流式(send/sendImage 均有 streaming 互斥), 全局流式展示变量
  // 即代表该唯一活跃流; 切换会话时仅通过 streamSessionId===currentSessionId 控制显示,
  // 不中断流, 切回该会话时继续展示, onDone 时只把回答写入归属会话。
  const streamSessionId = ref(null)
  const interruptedRef = ref(false)
  const streamContent = ref('')
  /**
   * 流式正文的「渲染副本」。
   * <p>
   * 后端按 token 逐块下发, 而模板里是 `v-html` + 全量 markdown 重渲染 —— 每个 chunk 都重跑一遍
   * `md.render` 并整块替换 DOM, 长回复(几千字 / 多个代码块)时会明显掉帧, 滚动也跟着卡,
   * 体感上就像"后端很慢"。
   * <p>
   * 这里把「累积」和「渲染」解耦: streamContent 仍然每个 chunk 都累加(收尾/落库用的是它),
   * 只把重渲染压到约 12 次/秒。流结束时 watch 会立刻补最后一帧, 不会留下半截内容。
   */
  const streamRenderContent = ref('')
  let streamRenderTimer = 0
  let streamRenderAt = 0

  watch(streamContent, (v) => {
    if (!v) {
      if (streamRenderTimer) { clearTimeout(streamRenderTimer); streamRenderTimer = 0 }
      streamRenderContent.value = ''
      return
    }
    const wait = STREAM_RENDER_INTERVAL - (Date.now() - streamRenderAt)
    // 首帧必须立即渲染: 容器由 v-if="streamContent" 控制, 晚一拍会出现空白气泡
    if (wait <= 0 || !streamRenderContent.value) {
      streamRenderAt = Date.now()
      streamRenderContent.value = v
      return
    }
    if (streamRenderTimer) return
    streamRenderTimer = setTimeout(() => {
      streamRenderTimer = 0
      streamRenderAt = Date.now()
      streamRenderContent.value = streamContent.value
    }, wait)
  })
  onUnmounted(() => { if (streamRenderTimer) clearTimeout(streamRenderTimer) })

  const { renderBubbleHtml } = useMarkdown()
  // 流式正文实时渲染 Markdown(含引用角标), 与最终落库的 MessageBubble 完全一致
  const renderStreamBubble = (text) => renderBubbleHtml(text, streamSources.value)

  /**
   * 流式正文的增量渲染(第 12 项)。
   * <p>
   * 上面那个节流只解决了"每秒重渲染多少次"(12 次/秒), 没解决"每次多重" —— 每帧仍然把
   * 全文喂给 markdown-it + 高亮, 回答越长单帧越慢, 总开销 O(n²)。
   * <p>
   * 这里把正文切成「已闭合的前缀 + 未完成的尾巴」: 前缀渲染一次缓存成 HTML, 之后每帧只
   * 渲染尾巴再拼起来。切分点由 utils/streamMarkdown 给出(空行, 且不在代码块 / 公式 / 列表续行上)。
   * 流结束后落库消息会由 MessageBubble 整篇重渲染, 所以切分只是渲染优化, 不影响最终展示。
   */
  let streamCache = { len: 0, html: '', sources: null }
  const streamHtml = computed(() => {
    const text = streamRenderContent.value
    if (!text) {
      streamCache = { len: 0, html: '', sources: null }
      return ''
    }
    // 来源变化(引用角标的 href)或文本回退(新一轮回答)时, 前缀缓存必须作废
    if (streamCache.sources !== streamSources.value || streamCache.len > text.length) {
      streamCache = { len: 0, html: '', sources: streamSources.value }
    }
    const cut = stablePrefixLength(text)
    if (cut > streamCache.len) {
      streamCache = { ...streamCache, len: cut, html: renderStreamBubble(text.slice(0, cut)) }
    }
    const tail = text.slice(streamCache.len)
    return streamCache.html + (tail ? renderStreamBubble(tail) : '')
  })

  const reasoningContent = ref('')
  const streamImages = ref([])
  /**
   * 本轮收到的可视化组件（V4.0 批 5，后端已清洗）。
   * <p>凭什么单独存一份：{@code widget} 块不属于正文也不属于工具面板 ——
   * 它要长在回答里，且刷新后由 MessageBubble 从 toolInvocations 重建（见 utils/widget.js）。
   * 这条 ref 只在"这一刻"有用，收尾时随消息落到本地 messages 上。
   */
  const streamWidgets = ref([])
  const statusHint = ref('')
  // 思考中计时(秒): 等待首个内容块期间显示。准备阶段(记忆召回/知识库检索/图片识别/路由)可能持续十几秒,
  // 实测路由单次可达 17~22s —— 有秒数用户才能确认"仍在工作"而不是卡死。
  const thinkSeconds = ref(0)
  let thinkTimer = null
  watch(streaming, (active) => {
    if (thinkTimer) { clearInterval(thinkTimer); thinkTimer = null }
    thinkSeconds.value = 0
    if (active) {
      thinkTimer = setInterval(() => { thinkSeconds.value += 1 }, 1000)
    }
  })
  onUnmounted(() => {
    if (thinkTimer) clearInterval(thinkTimer)
  })
  // 联网搜索三步流水线状态: null 表示非搜索; {stage:1|2|3, done:bool}
  const pipeline = ref(null)
  const streamSources = ref([])
  // ===== 思考流(trace) =====
  /**
   * 本轮的时间线段落: {kind:'reason', text} / {kind:'tool', ...} / {kind:'note', text}。
   * <p>为什么要合并成一条数组: 后端把思考 token 与 tool_call 当作两类独立事件下发,
   * 分别塞进两个 ref 就只能渲染成"思考面板 + 工具面板"两块, 读到的顺序变成
   * "所有想法 → 所有工具"。按到达顺序落到同一条数组里, 才是模型真实的"想了→做了→又想了"。
   */
  const streamTrace = ref([])
  /** 本轮工具调用清单(供落库与刷新后对齐): 从时间线里派生, 不再单独维护一份 */
  const streamToolInvocations = computed(() =>
    streamTrace.value.filter(s => s.kind === 'tool')
      .map(s => ({ name: s.name, id: s.id, arguments: s.args })))
  /** 工具执行中的实时提示会重复描述正在跑的那一步, 交给时间线自己的行状态就够了 */
  const traceLiveNote = computed(() => (/^正在调用工具/.test(statusHint.value) ? '' : statusHint.value))

  /** 追加思考文本: 同一次推理是逐 token 到达的, 必须追加到最后一段而不是每 token 新起一段 */
  function appendReasoning(text) {
    if (!text) return
    const last = streamTrace.value[streamTrace.value.length - 1]
    if (last && last.kind === 'reason') last.text += text
    else streamTrace.value.push({ kind: 'reason', text })
  }

  /** 工具开始执行: 先入时间线并标记 running, 结果到达时原地翻成 done/error */
  function beginToolStep(call) {
    streamTrace.value.push({
      kind: 'tool',
      name: call.tool,
      id: call.id,
      args: call.args,
      result: '',
      status: 'running',
      startedAt: Date.now(),
      ms: null
    })
  }

  /**
   * 工具执行结束。
   * <p>优先按后端下发的 tool_call_id 精确配对 —— 同一批里两个同名工具时，按名字回配会串位。
   * 老分块没有 id 时退回按工具名倒序找"仍在运行"的最后一步（串行执行时先入的必先出）。
   */
  function finishToolStep(chunk) {
    const steps = streamTrace.value
    const result = chunk.result
    let idx = -1
    if (chunk.id) {
      idx = steps.findIndex(s => s.kind === 'tool' && s.id === chunk.id && s.status === 'running')
    }
    if (idx < 0) {
      for (let i = steps.length - 1; i >= 0; i--) {
        const s = steps[i]
        if (s.kind !== 'tool' || s.name !== chunk.tool || s.status !== 'running') continue
        idx = i
        break
      }
    }
    if (idx < 0) return
    const s = steps[idx]
    s.status = String(result || '').includes('工具执行失败') ? 'error' : 'done'
    s.result = result || ''
    s.ms = Date.now() - (s.startedAt || Date.now())
  }

  /** 出错收尾: 仍在 running 的步骤不会再有结果, 标成失败, 避免时间线上永远转圈 */
  function failRunningTools() {
    streamTrace.value.forEach(s => { if (s.kind === 'tool' && s.status === 'running') s.status = 'error' })
  }

  // ===== 流的公共收尾 =====

  /** 清空本轮所有流式状态（发起前 / 收尾后各调一次，保证不残留上一轮） */
  function resetStream(keepHint = '') {
    streamContent.value = ''
    reasoningContent.value = ''
    streamImages.value = []
    streamWidgets.value = []
    streamSources.value = []
    streamTrace.value = []
    statusHint.value = keepHint
    pipeline.value = null
    interruptedRef.value = false
  }

  /** 本轮 token 用量与耗时: 随回答落到本地消息上 */
  const lastTokenUsage = ref(null)
  const lastDurationMs = ref(null)

  /** 等这一轮真正结束（插话没排上时用来退化成普通发送；超时返回，不无限等） */
  function waitStreamingEnd(timeoutMs = 5000) {
    if (!streaming.value) return Promise.resolve()
    return new Promise((resolve) => {
      const timer = setTimeout(done, timeoutMs)
      const stopWatch = watch(streaming, (v) => { if (!v) done() })
      function done() { clearTimeout(timer); stopWatch(); resolve() }
    })
  }

  /** 本轮待回答的提问 {id, questions}；收尾时挂到 assistant 消息上后清空 */
  const askRound = ref(null)

  /**
   * 接一条「续跑流」（V4.0 批 3）。
   *
   * <p>审批恢复与计划确认返回的是<b>同一种块协议</b>，差别只有入口地址与首句提示，因此共用一份：
   * 复制两份的代价是"改了恢复的收尾、忘了计划的"，表现为一个入口刷新后消息对得上、另一个对不上。
   * <p>这里只处理"续跑之后会出现"的几类块（正文 / 工具 / 再挂起 / 错误）；收尾直接以后端历史为准
   * （{@code getMessages}）—— 这两轮的消息形状（assistant + 工具结果）本地拼不齐。
   *
   * @param {string} sid     归属会话
   * @param {string} hint    首个状态提示
   * @param {(onChunk, onDone, onError) => Promise} start 发起请求
   * @param {string} failText 连接失败时的提示
   */
  async function runContinuation(sid, hint, start, failText) {
    streaming.value = true
    streamFailed.value = false
    streamSessionId.value = sid
    resetStream(hint)
    askRound.value = null
    ctx.forceScrollBottom()
    await start(
      (chunk) => {
        if (chunk.type === 'status') { statusHint.value = chunk.message || ''; ctx.scrollBottom(); return }
        if (chunk.type === 'error') { streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
        if (chunk.type === 'tool_call') { beginToolStep(chunk); statusHint.value = `正在调用工具：${chunk.tool || ''}…`; ctx.scrollBottom(); return }
        if (chunk.type === 'tool_result') {
          statusHint.value = ''
          finishToolStep(chunk)
          if (chunk.tool === 'todo_write') ctx.loadTodos()
          ctx.scrollBottom()
          return
        }
        if (chunk.type === 'exec_approval_request') {
          // 续跑里模型又发起了一条需要确认的命令: 同一个通道再挂起一次
          statusHint.value = ''
          ctx.approval.approvalRound.value = chunk.execApprovals || []
          return
        }
        if (chunk.type === 'done') {
          statusHint.value = ''
          pipeline.value = null
          lastTokenUsage.value = chunk.tokenUsage?.total ?? null
          lastDurationMs.value = chunk.durationMs ?? null
          return
        }
        if (chunk.type !== 'chunk') return
        statusHint.value = ''
        if (chunk.reasoningContent) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent) }
        if (chunk.content) streamContent.value += chunk.content
        ctx.scrollBottom()
      },
      async () => {
        const stillOnOwnerSession = streamSessionId.value === ctx.currentSessionId.value
        resetStream()
        streamSessionId.value = null
        streaming.value = false
        ctx.approval.approvalBusy.value = false
        ctx.approval.clearRound()
        // 以后端历史为准: 这一轮真正落库的是 assistant(工具往返) + 工具结果,
        // 恢复后紧接着的生成也可能又挂起了另一条命令
        if (stillOnOwnerSession) {
          try { ctx.messages.value = await getMessages(sid) } catch (e) { /* 保持现有列表 */ }
        }
        await ctx.loadPendingApprovals(sid)
        ctx.loadSessions()
        ctx.loadTodos()
        ctx.refreshPanels()
        ctx.scrollBottom()
      },
      (e) => {
        // 连接异常也要复位: 否则发送按钮会一直卡在"取消"
        statusHint.value = ''
        streaming.value = false
        streamFailed.value = true
        streamSessionId.value = null
        streamContent.value = ''
        ctx.approval.approvalBusy.value = false
        ElMessage.error(e?.message || failText)
        ctx.loadPendingApprovals(sid)
      }
    )
  }

  // ===== 插话 =====
  /** 插话请求在途（防连点：连点会往队列里塞两条一模一样的话） */
  const interjecting = ref(false)

  /**
   * 流式中途插话（V4.0 批 5）。
   *
   * <p><b>不是"打断再重发"</b>：那等于把已经跑完的工具全部重跑一遍 ——
   * 文件被重复写、命令被重复执行、清单从头再来，用户看到的是"它怎么又开始了"。
   * 这里只把这句话排进当前回合的队列，后端在下一个轮次边界并入上下文。
   *
   * <p>插话后立刻乐观渲染到对话里：等 HTTP 回来再显示，用户会以为"没发出去"，
   * 然后按回车再发一遍 —— 队列里就有两句一样的话了。
   */
  async function interject(text) {
    const content = (text || '').trim()
    if (!content || interjecting.value || !streaming.value) return
    // 插话只能补充文字: 附件要走上传 + 多模态那条链路, 不在本批范围内 ——
    // 静默丢掉用户选的文件比直接说"不行"更糟
    if (ctx.selectedFiles.value.length) {
      ElMessage.warning('插话只能补充文字；附件请等这一轮结束后再发')
      return
    }
    // 流可能属于另一个会话(方案 B: 切走不显示但仍在跑)。往那个回合排话没问题,
    // 但乐观渲染会落到当前这个会话的列表里 —— 所以只允许在归属会话内插话
    if (streamSessionId.value && streamSessionId.value !== ctx.currentSessionId.value) {
      ElMessage.warning('当前对话正在后台生成，请先切回它再插话')
      return
    }
    const sid = ctx.currentSessionId.value
    if (!sid) return

    const optimistic = { id: Date.now(), role: 'user', content, interjected: true }
    ctx.messages.value.push(optimistic)
    ctx.clearDraft()
    ctx.forceScrollBottom()
    interjecting.value = true
    try {
      const res = await interjectChat(sid, content)
      if (res && res.accepted === false) {
        // 这一轮刚好收尾了: 这句话还没进任何上下文 —— 退化成普通发送, 不能丢
        ctx.messages.value = ctx.messages.value.filter((m) => m !== optimistic)
        await waitStreamingEnd()
        ctx.setDraft(content)
        await send()
      }
    } catch (e) {
      ctx.messages.value = ctx.messages.value.filter((m) => m !== optimistic)
      ctx.setDraft(content)
      ElMessage.error('插话失败：' + (e?.message || '网络异常'))
    } finally {
      interjecting.value = false
    }
  }

  /**
   * 连接因空闲被本地看门狗中止(不是用户点停止)。
   *
   * <p>必须显式说一句: 后端那一刻只会记「客户端断开 SSE(下游取消订阅)」, 界面上再一声不吭,
   * 用户看到的就是"我没动, 它自己停了" —— 有了这句才知道是"上游没数据", 而不是自己误触。
   * 内容不丢: 走的是 onDone, 已生成的部分照常落成一条 interrupted 消息。
   */
  function onStreamIdle() {
    interruptedRef.value = true
    ElMessage.warning('连接长时间没有收到数据，已结束本轮生成（已生成的内容已保留）')
  }

  // ===== 发送 =====
  async function send(opts = {}) {
    const overrideImages = opts.images || null
    // opts.text: 点选项/跳过时由卡片直接给出文案, 不必先塞进输入框再读回来(会闪一下)
    const text = (opts.text != null ? String(opts.text) : ctx.getDraft()).trim()
    // 重新生成(只跑回答) / 撤回后重生成(复用原图片)都不该把输入框里刚选的文件混进来
    const hasFiles = !opts.regenerate && !opts.reuseImages && ctx.selectedFiles.value.length > 0
    // V4.0 重新生成: 提问已经在库里, 本轮只是重跑回答 —— 不重复插入用户气泡, 也不动输入框里的草稿
    const regenerate = !!opts.regenerate

    // V4.0 批 5: 流式期间"再发一句"就是插话, 不是第二条收发路径 ——
    // 两条路径共用本函数, 差别只在"排队"还是"新起一轮"。
    // 带结构化载荷的(提问卡答复 / 命令审批 / 图片重试)不走插话: 那些必须作为独立请求进来
    // 才能与上一轮的 tool_call 配对, 排进队列只会让配对永远补不上。
    const structured = !!(opts.questionAnswer || opts.execApprovals || opts.execDenials
      || overrideImages || (opts.text != null))
    if (streaming.value) {
      if (!structured) await interject(text)
      return
    }

    // 只点了选项没打字也允许发送: questionAnswer 本身就是一条完整的回答
    if (!text && !hasFiles && !overrideImages && !opts.questionAnswer) return
    if (!ctx.ensureChatModel()) return
    ctx.contextWarning.value = null
    lastTokenUsage.value = null
    lastDurationMs.value = null

    if (!ctx.currentSessionId.value) await ctx.ensureSession()

    // 构建用户消息
    const userMsg = { id: Date.now(), role: 'user', content: text }

    // 处理文件上传
    if (hasFiles) {
      userMsg.images = []
      userMsg.videos = []

      for (const sf of ctx.selectedFiles.value) {
        try {
          if (!sf.uploaded) {
            const result = await uploadFile(sf.file)
            sf.uploaded = true
            sf.url = result.url || result
          }
          if (sf.file.type.startsWith('image/')) {
            userMsg.images.push({ url: sf.url, name: sf.file.name })
          } else {
            userMsg.videos.push({ url: sf.url, name: sf.file.name })
          }
        } catch (err) {
          console.error('文件上传失败:', err)
          ElMessage.error(`上传 ${sf.file.name} 失败`)
        }
      }
    } else if (overrideImages) {
      // 编辑/重试时复用已上传的图片(无需重新上传)
      userMsg.images = overrideImages.map(i => typeof i === 'string' ? { url: i, name: '' } : i)
      userMsg.videos = []
    }

    // 重新生成不插本地用户气泡: 那条提问本来就在列表里, 再 push 一次就又多出一份"用户说过的话"
    if (!regenerate) {
      ctx.messages.value.push(userMsg)
      ctx.clearDraft()
      ctx.selectedFiles.value = []
    }

    streaming.value = true
    streamFailed.value = false
    streamSessionId.value = ctx.currentSessionId.value  // 记录该流归属会话(方案 B: 切走不显示、返回继续)
    resetStream()
    askRound.value = null
    ctx.approval.clearRound()
    // 刚发出消息: 无论之前是否上滚, 都要立刻看到这一轮
    ctx.forceScrollBottom()

    await streamChat(
      {
        sessionId: ctx.currentSessionId.value,
        message: text,
        // V4.0: 只替换回答, 后端不再重复落库这条提问(否则每次重试库里多一条相同的用户消息)
        regenerate: regenerate || undefined,
        // 对提问卡片的回答: key=questionId, value=选中值列表。
        // 后端据此把答案补成那次 ask_user 调用的工具结果(见 ToolPairingRepair)。
        questionAnswer: opts.questionAnswer,
        // V4.0 批 2 命令审批: 用户点"允许/拒绝"时带回的凭证(哈希)。
        // 服务端只认它 —— 模型在回复里写一句"用户已批准"不算数。
        execApprovals: opts.execApprovals,
        execDenials: opts.execDenials,
        model: ctx.model(),
        images: (userMsg.images || []).map(i => i.url),
        webSearch: ctx.webSearch(),
        thinkingEnabled: ctx.thinkingEnabled(),
        // 档位只在开启思考时有意义(后端关闭优先), 但照原样发: 用户取消再打开不该丢选择
        thinkingEffort: ctx.thinkingEffort() || undefined,
        // 总是传数组: 空数组 = 用户明确没挂库, 后端据此把会话的挂载一起清掉;
        // 传 undefined 会让后端"沿用会话里挂的", 用户清空后仍会被强制检索
        knowledgeBaseIds: ctx.selectedKbIds.value.slice(),
        // 手动指定的技能: 后端会直接把其正文注入本轮上下文(不再等模型调 skill_load)
        skillNames: ctx.selectedSkillNames.value.length > 0 ? ctx.selectedSkillNames.value.slice() : undefined,
        agentId: ctx.selectedAgentId.value || undefined
      },
      (chunk) => {
        if (chunk.type === 'status') {
          if (pipeline.value) {
            // 三步流水线: STEP1 检索 → STEP2 提取整理 → STEP3 整合生成
            if (chunk.message.includes('抓取相关页面')) pipeline.value.stage = 1
            else if (chunk.message.includes('合并去重')) pipeline.value.stage = 2
          } else {
            statusHint.value = chunk.message || ''
          }
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'error') { statusHint.value = ''; pipeline.value = null; failRunningTools(); streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
        if (chunk.type === 'interrupted') { statusHint.value = ''; pipeline.value = null; failRunningTools(); interruptedRef.value = true; return }
        if (chunk.type === 'context_warning') { statusHint.value = ''; ctx.contextWarning.value = chunk.message || '对话已较长，建议开启新对话'; return }
        if (chunk.type === 'tool_call') {
          // 工具步骤直接进时间线: 边流边出现在思考里, 不必刷新页面等历史接口的聚合结果
          beginToolStep(chunk)
          if (chunk.tool === 'image_generation') {
            statusHint.value = '正在调用工具生成图片…'
          } else if (chunk.tool === 'web_search') {
            pipeline.value = { stage: 0, done: false }
          } else {
            statusHint.value = `正在调用工具：${chunk.tool || ''}…`
          }
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'tool_result') {
          statusHint.value = ''
          finishToolStep(chunk)
          // 清单刚被模型改写: 立刻刷新进度条, 别等这一轮结束(用户正盯着"还剩几步")
          if (chunk.tool === 'todo_write') ctx.loadTodos()
          if (chunk.tool === 'web_search') {
            pipeline.value = pipeline.value || { stage: 0, done: false }
            pipeline.value.stage = 3
          }
          // 联网搜索等工具回传引用来源, 累计到本次会话
          // 注意: chunk.result 是喂给模型的检索上下文(含 [[n]] 标记的来源清单),
          // 不应拼进用户可见的正文 —— 来源已通过 sources 卡片单独渲染, 重复展示会一团乱
          if (chunk.sources && chunk.sources.length) {
            streamSources.value = streamSources.value.concat(chunk.sources)
            if (chunk.tool === 'web_search' && pipeline.value) pipeline.value.done = true
          }
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'image') { statusHint.value = ''; streamImages.value.push(chunk.imageUrl); ctx.scrollBottom(); return }
        if (chunk.type === 'widget') {
          // V4.0 批 5: 后端已白名单清洗; 渲染侧(WidgetFrame)还会再洗一遍并套 sandbox iframe
          statusHint.value = ''
          if (chunk.widgetHtml) { streamWidgets.value.push(chunk.widgetHtml); ctx.scrollBottom() }
          return
        }
        if (chunk.type === 'user_input_request') {
          // 模型需要确认: 本轮到此结束(紧随其后的只有 done)。先记下来, 卡片在 onDone 里挂到消息上 ——
          // 挂在临时状态里刷新就没了, 挂在消息上才能回看。
          statusHint.value = ''
          askRound.value = { id: chunk.id, questions: chunk.questions || [] }
          return
        }
        if (chunk.type === 'exec_approval_request') {
          // 同一轮的多条命令已由后端合并: 这里只做展示, 不允许前端拆分后再逐条确认
          statusHint.value = ''
          ctx.approval.approvalRound.value = chunk.execApprovals || []
          return
        }
        if (chunk.type === 'context_usage') {
          // 后端在调用模型前下发本轮占用明细。仅归属会话当前展示时更新 ——
          // 期间切走了的话, 这个数字属于另一个会话, 写进来会把当前会话的圆环带偏
          if (streamSessionId.value === ctx.currentSessionId.value) ctx.contextUsage.value = chunk.contextUsage || null
          return
        }
        if (chunk.type === 'done') {
          statusHint.value = ''
          pipeline.value = null
          // done 块可能携带最终的引用来源
          if (chunk.sources && chunk.sources.length) streamSources.value = streamSources.value.concat(chunk.sources)
          lastTokenUsage.value = chunk.tokenUsage?.total ?? null
          lastDurationMs.value = chunk.durationMs ?? null
          return
        }
        if (chunk.type !== 'chunk') return
        statusHint.value = ''
        const ok = (v) => v != null
        if (ok(chunk.reasoningContent)) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent); ctx.scrollBottom() }
        if (ok(chunk.content)) { streamContent.value += chunk.content; ctx.scrollBottom() }
      },
      () => {
        // 方案 B: 仅当当前展示的会话就是该流归属会话时, 才把回答写入本地 messages;
        // 若期间已切到其他会话, 不污染当前列表(返回归属会话时靠 getMessages 拉取后端已落库的完整回答)
        const stillOnOwnerSession = streamSessionId.value === ctx.currentSessionId.value
        // 本轮流式累积的工具调用清单, 随回答一起落到本地消息上(与后端 getMessages 的聚合结果结构一致)
        const roundInvocations = streamToolInvocations.value.slice()
        // 提问轮: 正文可能是空的(模型直接发工具调用), 也要落一条消息, 否则卡片挂不上去;
        // toolCalls 的形状必须和后端落库的那份一致, 刷新前后才渲染成同一种卡片。
        const asked = askRound.value
        const askToolCalls = asked
          ? [{ id: asked.id, name: 'ask_user', arguments: JSON.stringify({ questions: asked.questions }) }]
          : undefined
        // 只看组件也要落一条: 模型可能一句话不说直接调 show_widget, 不落消息它刷新就没了
        if (stillOnOwnerSession && (streamContent.value || reasoningContent.value
          || streamImages.value.length || streamWidgets.value.length || asked)) {
          ctx.messages.value.push({
            id: Date.now(),
            role: 'assistant',
            content: streamContent.value,
            reasoningContent: reasoningContent.value,
            images: streamImages.value.length ? streamImages.value.map(u => ({ url: u, name: '' })) : undefined,
            widgets: streamWidgets.value.length ? streamWidgets.value.slice() : undefined,
            sources: streamSources.value.length ? streamSources.value.slice() : undefined,
            toolInvocations: roundInvocations.length ? roundInvocations : undefined,
            toolCalls: askToolCalls,
            // 待审批命令随消息留在界面上; 刷新后由 pendingApprovalsOf 从工具结果重新推导
            pendingApprovals: ctx.approval.approvalRound.value ? ctx.approval.approvalRound.value.slice() : undefined,
            type: streamImages.value.length ? 'image' : 'text',
            interrupted: interruptedRef.value,
            tokenUsage: lastTokenUsage.value,
            durationMs: lastDurationMs.value
          })
        }
        askRound.value = null
        ctx.approval.clearRound()
        ctx.approval.approvalBusy.value = false
        streamContent.value = ''
        reasoningContent.value = ''
        streamImages.value = []
        streamWidgets.value = []
        streamTrace.value = []
        statusHint.value = ''
        pipeline.value = null
        streamSessionId.value = null
        streaming.value = false
        ctx.loadSessions()
        ctx.loadTodos()
        // resume 形态: 这一轮可能刚挂起了命令, 卡片要从后端表拿(流里的 approvalRound 收尾即清空)
        ctx.loadPendingApprovals()
        ctx.scrollBottom()
        // 模型这一轮可能刚改过文件 / 刚跑过命令, 两个面板的计数要跟着走,
        // 否则用户得手动点开面板才看到(命令输出尤其: 数字不变会让人以为没留存)
        ctx.refreshPanels()
        // 压缩发生在准备阶段: 这一轮结束后摘要可能刚生成/刚更新, 面板要跟上
        if (ctx.currentSessionId.value) ctx.loadSummary(ctx.currentSessionId.value)
        // 将后端 seq 回写到本地消息, 以支持编辑/重试时按 seq 截断历史(同样仅在归属会话当前展示时)
        if (stillOnOwnerSession && ctx.currentSessionId.value) {
          getMessages(ctx.currentSessionId.value)
            .then(list => {
              if (!list?.length) return
              // 按顺序对齐回写, 不再要求"条数完全相等":
              // 空回答 / 中断时本地可能比后端少一条, 老写法会整段跳过 —— 用户消息因此永远拿不到 seq,
              // 重新生成时截断位置算错, 同一问题越点越多(见 BUGS.md)。
              // role 对不上就停: 说明本地与后端已错位, 后面的 seq 不可信, 宁可留着不写。
              const n = Math.min(list.length, ctx.messages.value.length)
              for (let i = 0; i < n; i++) {
                const local = ctx.messages.value[i]
                const remote = list[i]
                if (!local || !remote || local.role !== remote.role) break
                local.seq = remote.seq
                // 一并回写 sessionId / feedback: 回答反馈以 (sessionId, seq) 定位, 缺一则无法提交
                local.sessionId = remote.sessionId
                local.feedback = remote.feedback || undefined
                // 时间线(思考↔工具顺序): 流式 chunk 不带 trace, 本地这条消息一直缺它,
                // buildTraceSegments 因而退回"整段思考 + 全部工具"的旧排法 —— 与刷新后看到的不一致。
                // 后端随落库记好了 trace, 这里回写让"刚生成"和"刷新后"是同一条时间线。
                if (remote.trace?.length) local.trace = remote.trace
                // 后端聚合的工具调用清单作为兜底: 本地流式未累积到(如期间切换过会话)时补齐
                if (!local.toolInvocations && remote.toolInvocations?.length) {
                  local.toolInvocations = remote.toolInvocations
                } else if (local.toolInvocations && remote.toolInvocations?.length) {
                  // 补齐 opId: 流式事件里没有它, 只有后端从工具结果里提取后才带回来。
                  // 不补的话刚跑完的这一轮看不到「撤销这次改动」, 得刷新页面才出现。
                  const byId = new Map(remote.toolInvocations.filter(t => t.id).map(t => [t.id, t]))
                  local.toolInvocations.forEach(t => {
                    const r = t.id ? byId.get(t.id) : null
                    if (r?.opId) t.opId = r.opId
                  })
                }
              }
            })
            .catch(() => {})
        }
        // 追问建议: 只在正常结束、且仍停在归属会话时通知上层。
        // 中断不触发 —— 用户已经表达了"别说了", 这时再递三个建议是打扰。
        // 用可选回调而不是让本 composable import 新接口: 谁要用谁接, 关掉后完全不动。
        if (!interruptedRef.value && stillOnOwnerSession && typeof ctx.onRoundDone === 'function') {
          try {
            ctx.onRoundDone({ sessionId: ctx.currentSessionId.value })
          } catch {
            // 建议是增强项: 回调抛错不能反过来打断收尾
          }
        }
      },
      (e) => { streaming.value = false; streamFailed.value = true; streamSessionId.value = null; streamContent.value = ''; reasoningContent.value = ''; failRunningTools(); statusHint.value = ''; ElMessage.error('对话请求失败：' + (e?.message || '网络异常')) },
      onStreamIdle
    )
  }

  /** 文生图(按钮触发): 将输入框内容作为提示词, 调用 /api/chat/image 即时生成图片 */
  async function sendImage() {
    const text = ctx.getDraft().trim()
    if (!text) { ElMessage.warning('请先在输入框填写图片描述'); return }
    if (streaming.value) return
    ctx.contextWarning.value = null
    lastTokenUsage.value = null
    lastDurationMs.value = null
    if (!ctx.currentSessionId.value) await ctx.ensureSession()

    const userMsg = { id: Date.now(), role: 'user', content: text }
    ctx.messages.value.push(userMsg)
    ctx.clearDraft()
    ctx.selectedFiles.value = []

    streaming.value = true
    streamFailed.value = false
    streamSessionId.value = ctx.currentSessionId.value  // 记录该流归属会话(方案 B)
    resetStream('正在生成图片，请稍候…')
    // 同上: 刚发出生成请求, 立刻回到最新位置
    ctx.forceScrollBottom()

    await streamChatImage(
      { sessionId: ctx.currentSessionId.value, prompt: text },
      (chunk) => {
        if (chunk.type === 'status') {
          if (pipeline.value) {
            if (chunk.message.includes('抓取相关页面')) pipeline.value.stage = 1
            else if (chunk.message.includes('合并去重')) pipeline.value.stage = 2
          } else {
            statusHint.value = chunk.message || ''
          }
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'tool_call') {
          beginToolStep(chunk)
          if (chunk.tool === 'image_generation') {
            statusHint.value = '正在生成图片…'
          } else if (chunk.tool === 'web_search') {
            pipeline.value = { stage: 0, done: false }
          } else {
            statusHint.value = `正在调用工具：${chunk.tool || ''}…`
          }
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'tool_result') {
          statusHint.value = ''
          finishToolStep(chunk)
          if (chunk.tool === 'web_search') {
            pipeline.value = pipeline.value || { stage: 0, done: false }
            pipeline.value.stage = 3
            if (chunk.sources && chunk.sources.length) pipeline.value.done = true
          }
          // 文生图场景下的 tool_result 同样不拼正文(来源已由 sources 卡片展示)
          ctx.scrollBottom(); return
        }
        if (chunk.type === 'error') { statusHint.value = ''; streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
        if (chunk.type === 'interrupted') { statusHint.value = ''; interruptedRef.value = true; return }
        if (chunk.type === 'context_warning') { statusHint.value = ''; ctx.contextWarning.value = chunk.message || ''; return }
        if (chunk.type === 'image') { statusHint.value = ''; streamImages.value.push(chunk.imageUrl); ctx.scrollBottom(); return }
        if (chunk.type === 'context_usage') {
          // 后端在调用模型前下发本轮占用明细。仅归属会话当前展示时更新 ——
          // 期间切走了的话, 这个数字属于另一个会话, 写进来会把当前会话的圆环带偏
          if (streamSessionId.value === ctx.currentSessionId.value) ctx.contextUsage.value = chunk.contextUsage || null
          return
        }
        if (chunk.type === 'done') {
          statusHint.value = ''
          lastTokenUsage.value = chunk.tokenUsage?.total ?? null
          lastDurationMs.value = chunk.durationMs ?? null
          return
        }
        if (chunk.type !== 'chunk') return
        statusHint.value = ''
        if (chunk.reasoningContent) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent); ctx.scrollBottom() }
        if (chunk.content) { streamContent.value += chunk.content; ctx.scrollBottom() }
      },
      () => {
        // 方案 B: 仅当当前展示会话是该流归属会话时才写入本地 messages
        const stillOnOwnerSession = streamSessionId.value === ctx.currentSessionId.value
        const roundInvocations = streamToolInvocations.value.slice()
        if (stillOnOwnerSession && (streamImages.value.length || streamContent.value || reasoningContent.value)) {
          ctx.messages.value.push({
            id: Date.now(),
            role: 'assistant',
            content: streamContent.value,
            reasoningContent: reasoningContent.value,
            images: streamImages.value.length ? streamImages.value.map(u => ({ url: u, name: '' })) : undefined,
            toolInvocations: roundInvocations.length ? roundInvocations : undefined,
            type: streamImages.value.length ? 'image' : 'text',
            interrupted: interruptedRef.value,
            tokenUsage: lastTokenUsage.value,
            durationMs: lastDurationMs.value
          })
        }
        streamContent.value = ''
        reasoningContent.value = ''
        streamImages.value = []
        statusHint.value = ''
        pipeline.value = null
        streamSessionId.value = null
        streaming.value = false
        ctx.loadSessions()
        ctx.loadTodos()
        ctx.scrollBottom()
        // 回写后端 seq, 支持编辑/重试时按 seq 截断历史(仅在归属会话当前展示时)
        if (stillOnOwnerSession && ctx.currentSessionId.value) {
          getMessages(ctx.currentSessionId.value)
            .then(list => {
              if (list && list.length === ctx.messages.value.length) {
                list.forEach((m, i) => {
                  if (!ctx.messages.value[i]) return
                  ctx.messages.value[i].seq = m.seq
                  // 一并回写 sessionId / feedback: 回答反馈以 (sessionId, seq) 定位, 缺一则无法提交
                  ctx.messages.value[i].sessionId = m.sessionId
                  ctx.messages.value[i].feedback = m.feedback || undefined
                  // 时间线(思考↔工具顺序): 流式 chunk 不带 trace, 本地这条消息一直缺它,
                  // buildTraceSegments 因而退回"整段思考 + 全部工具"的旧排法 —— 与刷新后看到的不一致。
                  // 后端随落库记好了 trace, 这里回写让"刚生成"和"刷新后"是同一条时间线。
                  if (m.trace?.length) ctx.messages.value[i].trace = m.trace
                  // 后端聚合的工具调用清单作为兜底: 本地流式未累积到(如期间切换过会话)时补齐
                  if (!ctx.messages.value[i].toolInvocations && m.toolInvocations?.length) {
                    ctx.messages.value[i].toolInvocations = m.toolInvocations
                  } else if (ctx.messages.value[i].toolInvocations && m.toolInvocations?.length) {
                    // 补齐 opId: 流式事件里没有它, 只有后端从工具结果里提取后才带回来。
                    // 不补的话刚跑完的这一轮看不到「撤销这次改动」, 得刷新页面才出现。
                    const byId = new Map(m.toolInvocations.filter(t => t.id).map(t => [t.id, t]))
                    ctx.messages.value[i].toolInvocations.forEach(t => {
                      const remote = t.id ? byId.get(t.id) : null
                      if (remote?.opId) t.opId = remote.opId
                    })
                  }
                })
              }
            })
            .catch(() => {})
        }
      },
      (e) => { streaming.value = false; streamFailed.value = true; streamSessionId.value = null; streamContent.value = ''; reasoningContent.value = ''; streamImages.value = []; failRunningTools(); statusHint.value = ''; ElMessage.error('文生图请求失败：' + (e?.message || '网络异常')) },
      onStreamIdle
    )
  }

  /** 中断当前会话(停止生成) */
  function stop() {
    if (!streaming.value || !ctx.currentSessionId.value) return
    interruptedRef.value = true
    stopChat(ctx.currentSessionId.value)
  }

  return {
    streaming, streamFailed, streamSessionId, streamContent, streamHtml,
    reasoningContent, streamImages, streamWidgets, statusHint, thinkSeconds,
    pipeline, streamSources, streamTrace, streamToolInvocations, traceLiveNote,
    interjecting, appendReasoning, beginToolStep, finishToolStep, failRunningTools,
    waitStreamingEnd, interject, send, sendImage, stop, runContinuation
  }
}
