/**
 * Demo 数据：全部为前端 mock，不请求任何后端接口。
 * 文案与文件名取自仓库中真实存在的模块，方便对照正式页面。
 */

export const sessions = [
  {
    id: 'kb',
    title: 'V4.0 发布状态梳理',
    snippet: '26 个施工项已完成，尚未发版',
    time: '10:42',
    group: '置顶',
    pinned: true,
    messages: [
      {
        id: 'kb-u1',
        role: 'user',
        time: '10:41',
        text: '总结 V4.0 的发布状态，标出还没发版的部分。'
      },
      {
        id: 'kb-a1',
        role: 'assistant',
        time: '10:42',
        reasoning: {
          duration: '2.4s',
          steps: [
            '问题指向发布状态，先定位 docs/02-版本规划/V4.0-规划.md 的施工状态总览',
            '区分「已实现」与「已发版」两个口径',
            '按批 1–5 归纳，避免与 V3.4 混淆'
          ]
        },
        tools: [
          { name: '检索知识库', detail: 'kb/工程文档 · top 3', duration: '640ms', state: 'done' },
          { name: '读取文档', detail: 'docs/02-版本规划/V4.0-规划.md', duration: '220ms', state: 'done' },
          { name: '生成摘要', detail: '结构化输出 · 4 段', duration: '1.1s', state: 'done' }
        ],
        text: 'V4.0 的 26 个施工项（批 1–5）全部实现，但还没有发版。V3.4 是最后一个已发布版本，pom 里的 4.0.0 只是当前坐标。\n\n未发版的部分集中在三处：数据库 schema 的 v4.0 脚本尚未随版本归档、桌面宠物仍是独立子项目、发布说明还没有生成。',
        sources: [
          { label: 'docs/02-版本规划/V4.0-规划.md', kind: '知识库' },
          { label: 'docs/03-设计与实现/02-代码地图.md', kind: '知识库' },
          { label: 'RELEASE-V3.4.md', kind: '发布记录' }
        ],
        artifact: {
          name: 'V4.0-发布状态摘要.md',
          meta: 'Markdown · 4.2 KB · 3 个来源',
          tone: 'doc'
        },
        approval: {
          title: '导出产物到空间',
          detail: '写入 /workspace/docs/V4.0-发布状态摘要.md',
          state: 'pending'
        },
        meta: '6.8s · 2,418 token'
      }
    ]
  },
  {
    id: 'flow',
    title: 'DAG 节点跳过排查',
    snippet: '上游输出为空，触发跳过条件',
    time: '09:18',
    group: '今天',
    messages: [
      {
        id: 'fl-u1',
        role: 'user',
        time: '09:16',
        text: 'DAG 里第二个节点为什么没执行？'
      },
      {
        id: 'fl-a1',
        role: 'assistant',
        time: '09:18',
        reasoning: {
          duration: '1.2s',
          steps: ['先看运行日志里的节点状态', '确认是跳过还是失败']
        },
        tools: [
          { name: '读取运行日志', detail: 'workflow/2026-12-02-09.json', duration: '380ms', state: 'done' }
        ],
        text: '不是失败，是跳过：节点一返回了空字符串，而节点二的执行条件是「上游非空」。把条件改成「非空时执行，否则跳过」后重跑，只会执行节点二及其下游。',
        sources: [{ label: 'WorkflowEngine.java', kind: '代码' }],
        artifact: null,
        approval: {
          title: '重跑工作流',
          detail: '从节点二开始 · 只执行下游 3 个节点',
          state: 'pending'
        },
        meta: '3.1s · 986 token'
      }
    ]
  },
  {
    id: 'image',
    title: '产品页配图方向',
    snippet: '三张 16:9 候选图待挑选',
    time: '昨天',
    group: '更早',
    messages: [
      {
        id: 'im-u1',
        role: 'user',
        time: '昨天 17:20',
        text: '给产品页生成一组配图，横向 16:9，冷色。'
      },
      {
        id: 'im-a1',
        role: 'assistant',
        time: '昨天 17:23',
        text: '已生成三张候选图，统一 1440 × 900、冷色低饱和。选中一张后可以继续指定裁切比例或风格。',
        sources: [],
        artifact: {
          name: 'hero-wide.webp',
          meta: '1440 × 900 · 3 张候选',
          tone: 'image'
        },
        approval: null,
        meta: '12.4s · 1,102 token'
      }
    ]
  },
  {
    id: 'empty',
    title: '知识库接入清单',
    snippet: '等待第一个问题',
    time: '昨天',
    group: '更早',
    messages: []
  }
]

export const contextItems = [
  { id: 'doc', label: 'docs/02-版本规划/V4.0-规划.md', kind: '知识库', tone: 'doc' },
  { id: 'map', label: 'docs/03-设计与实现/02-代码地图.md', kind: '知识库', tone: 'doc' },
  { id: 'code', label: 'AgentOrchestrator.java', kind: '代码', tone: 'code' },
  { id: 'session', label: '本会话 2 条消息', kind: '会话', tone: 'session' }
]

export const contextUsage = 42

export const artifactHistory = [
  { id: 'a1', name: 'V4.0-发布状态摘要.md', meta: '10:42 · 已生成', tone: 'doc' },
  { id: 'a2', name: 'hero-wide.webp', meta: '昨天 · 候选图', tone: 'image' }
]

export const knowledgeStats = [
  { id: 'docs', label: '文档', value: '128', hint: '本周 +6', spark: [22, 30, 26, 38, 34, 48, 52] },
  { id: 'chunks', label: '分块', value: '3,412', hint: '平均 27 块 / 篇', spark: [30, 32, 36, 35, 42, 44, 46] },
  { id: 'hit', label: '检索命中率', value: '92%', hint: '近 7 天', spark: [40, 44, 43, 50, 48, 56, 59] },
  { id: 'latency', label: '索引延迟', value: '1.2s', hint: 'P95 · 正常', spark: [52, 44, 46, 40, 38, 34, 32] }
]

export const knowledgeDocs = [
  {
    id: 'd1',
    name: 'docs/02-版本规划/V4.0-规划.md',
    path: 'docs/',
    kb: '工程文档',
    chunks: 86,
    size: '182 KB',
    status: 'ready',
    updated: '3 分钟前',
    owner: '工程'
  },
  {
    id: 'd2',
    name: 'docs/03-设计与实现/02-代码地图.md',
    path: 'docs/',
    kb: '工程文档',
    chunks: 54,
    size: '96 KB',
    status: 'ready',
    updated: '12 分钟前',
    owner: '工程'
  },
  {
    id: 'd3',
    name: '产品定位与边界.pdf',
    path: '产品/',
    kb: '产品资料',
    chunks: 41,
    size: '2.4 MB',
    status: 'processing',
    updated: '处理中 · 62%',
    owner: '产品'
  },
  {
    id: 'd4',
    name: '客户访谈纪要-11月.docx',
    path: '客户/',
    kb: '客户反馈',
    chunks: 0,
    size: '740 KB',
    status: 'failed',
    updated: '18 分钟前',
    owner: '售前'
  },
  {
    id: 'd5',
    name: 'RELEASE-V3.4.md',
    path: 'docs/',
    kb: '发布记录',
    chunks: 29,
    size: '38 KB',
    status: 'ready',
    updated: '昨天',
    owner: '工程'
  },
  {
    id: 'd6',
    name: '评测集-检索-v3.jsonl',
    path: 'eval/',
    kb: '评测',
    chunks: 12,
    size: '1.1 MB',
    status: 'ready',
    updated: '2 天前',
    owner: '算法'
  }
]

export const ingestTasks = [
  { id: 't1', name: '产品定位与边界.pdf', detail: '解析第 18 / 29 页', progress: 62, state: 'running' },
  { id: 't2', name: '客户访谈纪要-11月.docx', detail: '解析失败：编码不支持', progress: 0, state: 'failed' },
  { id: 't3', name: '评测集-检索-v3.jsonl', detail: '已写入 12 个分块', progress: 100, state: 'done' }
]

export const agents = [
  {
    id: 'ag1',
    name: '知识库问答',
    desc: '只基于知识库作答，先检索再回答，每个结论带来源。',
    model: 'qwen-max',
    tags: ['RAG', '带引用'],
    calls: '1,284',
    version: 'v6',
    tone: 'accent',
    initial: '知'
  },
  {
    id: 'ag2',
    name: '工作流调试',
    desc: '读取运行日志与 DAG 定义，定位跳过、重试和超时原因。',
    model: 'deepseek-chat',
    tags: ['工具调用', '日志'],
    calls: '642',
    version: 'v3',
    tone: 'mint',
    initial: '流'
  },
  {
    id: 'ag3',
    name: '代码评审',
    desc: '按团队评审口径输出分级问题清单，附可执行改法。',
    model: 'qwen-max',
    tags: ['代码', '评审'],
    calls: '2,106',
    version: 'v9',
    tone: 'violet',
    initial: '评'
  },
  {
    id: 'ag4',
    name: '发布说明',
    desc: '按固定格式汇总本次改动，生成 docs/RELEASE-*.md。',
    model: 'qwen-plus',
    tags: ['文档', '发布'],
    calls: '318',
    version: 'v4',
    tone: 'amber',
    initial: '发'
  },
  {
    id: 'ag5',
    name: '数据整理',
    desc: '把表格、日志与接口返回整理成结构化 JSON，字段缺失时先提问。',
    model: 'deepseek-chat',
    tags: ['结构化', '工具调用'],
    calls: '874',
    version: 'v2',
    tone: 'blue',
    initial: '数'
  }
]

export const workflowRuns = [
  { id: 'w1', name: '每日知识库同步', detail: '4 个节点 · 每天 02:00', state: 'success', time: '今天 02:00', duration: '48s' },
  { id: 'w2', name: '发布前检查', detail: '6 个节点 · 手动触发', state: 'running', time: '今天 10:36', duration: '运行 2m' },
  { id: 'w3', name: '客户反馈归档', detail: '3 个节点 · 每周一', state: 'failed', time: '昨天 09:00', duration: '12s' }
]
