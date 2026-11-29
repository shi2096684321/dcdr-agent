import { defineStore, acceptHMRUpdate } from 'pinia'
import { getModels } from '@/api'

/** 每模型思考档位的本地存储键: { "<模型标识>": "low" | "medium" | "xhigh" | ... } */
const THINKING_EFFORT_KEY = 'dcdr:thinking-effort'

/**
 * 每模型「上下文大小」的本机覆盖值: { "<模型标识>": 128000 }。
 * <p>没有键 = 跟随模型声明的窗口（/api/models 的 maxInputTokens）。
 * <p><b>有意不入库</b>: 这是"本机想按多大预算估算"的偏好，不是账号设置 ——
 * 沿用 localStorage 而不是 PUT /api/chat/context-limit，后者会写用户表并影响所有模型。
 */
const CONTEXT_WINDOW_KEY = 'dcdr:context-window'

/**
 * 档位取值由**模型**决定(后端 ModelInfo.reasoningEfforts), 不是平台固定集合, 所以这里不做枚举校验;
 * 只校验形状(短标识符), 范围由后端按模型判断 —— 不属于该模型的值会被忽略并回到默认。
 */
const isValidEffort = (v) => typeof v === 'string' && /^[a-z][a-z0-9_-]{1,15}$/i.test(v)

/**
 * 读本地档位表。
 * <p>解析失败/隐私模式禁用 localStorage 时退化成空表 —— 档位是偏好, 丢了只是回到模型默认,
 * 绝不能因为它让整页模型列表渲染不出来。
 */
function readThinkingEfforts() {
  try {
    const raw = localStorage.getItem(THINKING_EFFORT_KEY)
    const map = raw ? JSON.parse(raw) : {}
    if (!map || typeof map !== 'object') return {}
    const clean = {}
    for (const [name, effort] of Object.entries(map)) {
      if (typeof name === 'string' && isValidEffort(effort)) clean[name] = effort
    }
    return clean
  } catch {
    return {}
  }
}

/**
 * 读本机的上下文窗口覆盖表。
 * <p>与思考档位同样兜底：解析失败/隐私模式禁用 localStorage 时退化成空表，
 * 丢的只是"少调了一次预算"，不能让模型列表渲染不出来。
 */
function readContextWindows() {
  try {
    const raw = localStorage.getItem(CONTEXT_WINDOW_KEY)
    const map = raw ? JSON.parse(raw) : {}
    if (!map || typeof map !== 'object') return {}
    const clean = {}
    for (const [name, value] of Object.entries(map)) {
      const n = Number(value)
      if (typeof name === 'string' && Number.isInteger(n) && n > 0) clean[name] = n
    }
    return clean
  } catch {
    return {}
  }
}

/**
 * 全局模型列表 store (F-规范)。
 * 模型列表属于跨页面共享数据, 统一在此加载与缓存, 避免各视图重复请求。
 * <p>每个模型的思考强度也放这里: 它是"模型属性"(跟模型一起被选中/切换),
 * 且输入区与右侧面板都要读同一份值, 放组件里迟早会两处不一致。
 */
export const useModelStore = defineStore('model', {
  state: () => ({
    models: [],
    loaded: false,
    loading: false,
    /** 模型标识 → 思考档位(low/medium/high); 不在表里 = 未设置, 走模型默认 */
    thinkingEfforts: readThinkingEfforts(),
    /** 模型标识 → 本机覆盖的上下文窗口(token); 不在表里 = 跟随模型声明值 */
    contextWindows: readContextWindows()
  }),
  getters: {
    chatModels: (s) => s.models.filter(m => m.type === 'CHAT'),
    imageModels: (s) => s.models.filter(m => m.type === 'IMAGE'),
    videoModels: (s) => s.models.filter(m => m.type === 'VIDEO')
  },
  actions: {
    /**
     * 加载模型列表。幂等: 已加载过或正在加载时直接复用, 不重复请求。
     * @param {boolean} force 是否强制刷新
     */
    async loadModels(force = false) {
      if (this.loaded || this.loading) {
        if (!force) return
      }
      this.loading = true
      try {
        const list = await getModels()
        // 防御: 接口异常返回 null 时, 任何 `models.find(...)` 都会把整页渲染打断
        this.models = Array.isArray(list) ? list : []
        this.loaded = true
      } finally {
        this.loading = false
      }
    },
    /** 某个模型当前的思考档位; 未设置返回 ''(调用方据此不向请求里带字段) */
    thinkingEffortOf(name) {
      if (!name) return ''
      return this.thinkingEfforts[name] || ''
    },
    /**
     * 设置/清除某个模型的思考档位。
     * @param {string} name   模型标识(name)
     * @param {string} effort 该模型声明的档位(如 low/medium/xhigh); 传空串表示恢复"跟随模型默认"
     */
    setThinkingEffort(name, effort) {
      if (!name) return
      const next = { ...this.thinkingEfforts }
      if (isValidEffort(effort)) next[name] = effort
      else delete next[name]
      this.thinkingEfforts = next
      try {
        localStorage.setItem(THINKING_EFFORT_KEY, JSON.stringify(next))
      } catch {
        // 写不进去(隐私模式/配额满)只影响"下次打开还在不在", 本次会话仍然生效
      }
    },
    /**
     * 某个模型本机覆盖的上下文窗口; 未覆盖返回 0(调用方回落到模型声明的 maxInputTokens)
     * @param {string} name 模型标识(name)
     */
    contextWindowOf(name) {
      if (!name) return 0
      return this.contextWindows[name] || 0
    },
    /**
     * 设置/清除某个模型的本机上下文窗口。
     * <p>传 null/非法值 = 清除覆盖、回到模型声明的窗口。
     * <p>只写 localStorage: 需求明确这两项不入库，所以不调 /api/chat/context-limit。
     * @param {string} name   模型标识(name)
     * @param {number|null} tokens 覆盖值(token)
     */
    setContextWindow(name, tokens) {
      if (!name) return
      const next = { ...this.contextWindows }
      const n = Number(tokens)
      if (Number.isInteger(n) && n > 0) next[name] = n
      else delete next[name]
      this.contextWindows = next
      try {
        localStorage.setItem(CONTEXT_WINDOW_KEY, JSON.stringify(next))
      } catch {
        // 同思考档位: 写不进去只影响下次打开还在不在
      }
    },
    /** 默认对话模型名 (优先 isDefault, 否则取第一个对话模型) */
    defaultChatModelName() {
      const def = this.models.find(m => m.type === 'CHAT' && m.isDefault)
        || this.chatModels[0]
      return def ? def.name : ''
    },
    /**
     * 模型标识 → 人话展示名。
     * <p>
     * 落库/日志/Agent 绑定里存的都是稳定标识 name, 自定义模型形如 {@code custom:<uuid>} ——
     * 直接渲染就是一串 id, 谁看都不知道是哪条配置。这里统一翻译成用户自己起的名字。
     * <p>
     * 列表里查不到时(模型已删、或列表还没加载)**也绝不裸露 UUID**: 退化成「自定义模型 · 前 8 位」,
     * 至少能看出这是个自定义模型、并能在多条里区分开。
     */
    labelOf(name) {
      if (!name) return ''
      const hit = (this.models || []).find(m => m.name === name)
      if (hit) return hit.label || hit.model || name
      const s = String(name)
      if (s.startsWith('custom:')) return `自定义模型 · ${s.slice('custom:'.length, 'custom:'.length + 8)}`
      return s
    }
  }
})

/**
 * 让 store 的 actions 也能被 HMR 热替换。
 * <p>
 * 不加这段时, dev server 下改 store 只会在下一次 defineStore 时生效, <b>已挂载页面里的 store 实例
 * 仍然只有旧 actions</b> —— 模板一旦开始调用新 action(如 labelOf)就会 render 抛错,
 * 表现为"页面在、但整块内容空白/无数据", 只有手动硬刷新才能恢复。
 */
if (import.meta.hot) {
  import.meta.hot.accept(acceptHMRUpdate(useModelStore, import.meta.hot))
}
