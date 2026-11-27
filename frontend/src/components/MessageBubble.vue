<template>
  <div v-if="!isHidden" class="msg-item" :class="'msg-' + msg.role">
    <!-- 只有助手消息带头像与角色名: 用户消息靠右 + 浅蓝底, 已经能说明"这是我说的话",
         再加一个"U / 你"只是噪音, 还白白占掉 54px 内容宽度 -->
    <div v-if="msg.role !== 'user'" class="msg-avatar">
      <img :src="logoUrl" class="avatar-img" alt="DCDR" />
    </div>
    <div class="msg-content">
      <div v-if="msg.role !== 'user'" class="msg-role">DCDR</div>

      <!-- 图片消息 -->
      <div v-if="msg.images && msg.images.length" class="msg-images">
        <div v-for="(img, idx) in msg.images" :key="idx" class="msg-image-wrapper">
          <img :src="img.url || img" :alt="img.name || '图片'" class="msg-image"
               @click="$emit('preview-image', img.url || img)" loading="lazy" decoding="async" />
          <div v-if="img.name" class="image-name">{{ img.name }}</div>
        </div>
      </div>

      <!-- 视频消息 -->
      <div v-if="msg.videos && msg.videos.length" class="msg-videos">
        <div v-for="(vid, idx) in msg.videos" :key="idx" class="msg-video-wrapper">
          <video :src="vid.url || vid" controls class="msg-video" preload="metadata"></video>
          <div v-if="vid.name" class="video-name">{{ vid.name }}</div>
        </div>
      </div>

      <!-- 思考流: 思考文本 + 工具步骤在同一个折叠容器里, 与流式态同构 -->
      <ThinkingTrace
        v-if="traceSegments.length"
        :segments="traceSegments"
        :default-open="reasoningOpen"
        @undo-op="$emit('undo-op', $event)"
        @preview-code="$emit('preview-code', $event)"
      />

      <!-- 提问卡片等"夹在思考与正文之间"的内容从这里插入 -->
      <slot name="after-trace"></slot>

      <!-- 编辑态 -->
      <div v-if="editing" class="edit-box">
        <textarea :value="editBuffer"
                  @input="$emit('update:editBuffer', $event.target.value)"
                  class="edit-textarea" placeholder="编辑消息内容..."
                  @keydown.ctrl.enter="$emit('save-edit', msg)" @keydown.meta.enter="$emit('save-edit', msg)"></textarea>
        <div class="msg-actions">
          <button class="btn btn-small btn-primary" @click="$emit('save-edit', msg)">保存并重新生成</button>
          <button class="btn btn-small" @click="$emit('cancel-edit')">取消</button>
        </div>
      </div>
      <template v-else>
        <!-- 引用来源汇总行(正文上方): 联网搜索显示网页 favicon, 知识库片段显示📚 -->
        <div v-if="hasSources && !hideBody" class="search-summary">
          <svg v-if="allKbSources" class="search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M5 5.5C5 4.4 5.9 3.6 7 3.6h11v14.6H7c-1.1 0-2 .8-2 1.9V5.5z"/><path d="M18 18.2v3.2H7"/></svg>
          <svg v-else class="search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><circle cx="11" cy="11" r="6.6"/><path d="M20 20l-3.6-3.6"/></svg>
          <span class="search-text">{{ allKbSources ? `已参考 ${msg.sources.length} 个知识库片段` : `已阅读 ${msg.sources.length } 个网页` }}</span>
          <div v-if="!allKbSources" class="favicon-stack">
            <img v-for="(f, i) in topFavicons" :key="i" :src="f" class="favicon-img"
                 :style="{ zIndex: topFavicons.length - i }" loading="lazy" decoding="async" referrerpolicy="no-referrer" alt=""
                 @error="onFaviconError" />
          </div>
        </div>

        <!-- V4.0 批 5 中途插话: 这条 user 消息是"等待期间补充"的。
             标记在正文里(见 utils/interject.js), 展示时剥掉并在这里标一下来源 ——
             否则用户回看时会困惑"我什么时候发的这句"。 -->
        <div v-if="isInterject && !hideBody" class="msg-interject-tag">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M4 6.5h16M4 12h10M4 17.5h7" />
          </svg>
          等待期间补充
        </div>

        <div v-if="displayContent && !hideBody" ref="bubbleEl" class="msg-bubble" v-html="bubbleHtml" @click="onBubbleClick"></div>

        <!-- V4.0 批 5 可视化组件: 一律走 sandbox iframe 渲染(见 WidgetFrame 的注释),
             绝不把模型输出的 HTML 交给本页面的 v-html -->
        <div v-if="widgets.length && !hideBody" class="msg-widgets">
          <WidgetFrame v-for="(w, i) in widgets" :key="'widget-' + i" :html="w" />
        </div>

        <!-- 正文下方精简 favicon 汇总(二次强化"有来源"的感知) -->
        <div v-if="hasSources && !hideBody" class="search-summary-bottom">
          <div v-if="!allKbSources" class="favicon-stack">
            <img v-for="(f, i) in topFavicons" :key="i" :src="f" class="favicon-img"
                 :style="{ zIndex: topFavicons.length - i }" loading="lazy" decoding="async" referrerpolicy="no-referrer" alt=""
                 @error="onFaviconError" />
          </div>
          <span class="summary-count">{{ allKbSources ? `${msg.sources.length} 个知识库片段` : `${msg.sources.length} 个网页` }}</span>
          <button class="sources-toggle-mini" @click="sourcesOpen = !sourcesOpen">
            {{ sourcesOpen ? '收起来源' : '查看来源' }}
          </button>
        </div>

        <!-- 引用来源卡片(可展开) -->
        <div v-if="hasSources && !hideBody" v-show="sourcesOpen" class="sources-list">
          <article v-for="(s, idx) in msg.sources" :key="idx"
                   class="source-card" :class="{ highlight: activeCite && (s.index || (idx + 1)) === activeCite }"
                   :ref="el => registerSourceCard(el, s.index || (idx + 1))">
            <div class="source-card-head">
              <span class="source-index">{{ s.index || (idx + 1) }}</span>
              <img v-if="faviconOf(s.url)" :src="faviconOf(s.url)" class="source-favicon" loading="lazy" @error="onFaviconError" />
              <a v-if="s.url" class="source-title" :href="s.url" target="_blank" rel="noopener noreferrer"
                 v-html="sourceHtml[idx]?.title"></a>
              <span v-else class="source-title source-title-plain" v-html="sourceHtml[idx]?.title"></span>
              <span class="source-host">{{ hostOf(s.url) }}</span>
            </div>
            <div class="source-snippet" v-html="sourceHtml[idx]?.body"></div>
            <button v-if="hasLongBody(s, idx)" class="source-toggle"
                    @click="toggleSource(idx)">{{ expandedSources.has(idx) ? '收起 ▲' : '展开全文 ▼' }}</button>
          </article>
        </div>

        <div v-if="msg.interrupted" class="msg-interrupted">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4.5l8.2 14.5H3.8L12 4.5z"/><path d="M12 10v4M12 17h.01"/></svg>
          已中断，以下为已生成的内容
        </div>

        <!-- 元信息 -->
        <div v-if="!hideBody && msg.role === 'assistant' && (msg.tokenUsage != null || msg.durationMs != null)" class="msg-meta">
          <span v-if="msg.durationMs != null" title="本轮耗时（含工具调用，不含准备阶段）">{{ (msg.durationMs / 1000).toFixed(1) }}s</span>
          <span v-if="msg.tokenUsage != null">{{ formatTokens(msg.tokenUsage) }} token</span>
        </div>

        <!-- 操作: 复制 / 编辑历史消息 / 重新生成助手回答 -->
        <div v-if="!streaming && !hideBody" class="msg-actions">
          <button v-if="msg.role === 'user' && !readonly" class="btn btn-small" @click="$emit('start-edit', msg)" title="编辑并重新生成">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h4l9.5-9.5a2.1 2.1 0 0 0-3-3L5 17v3z"/></svg>
            编辑
          </button>
          <!-- V3.3 F-49 撤回: 连同该轮的本地文件改动一起回滚 -->
          <button v-if="msg.role === 'user' && !readonly" class="btn btn-small" @click="$emit('rewind', msg)" title="撤回此轮（含该轮的文件改动，可恢复）">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M9 14L4 9l5-5"/><path d="M4 9h9.5a5.5 5.5 0 0 1 0 11H8"/></svg>
            撤回
          </button>
          <button v-if="msg.role === 'assistant' && !readonly && retryable" class="btn btn-small" @click="$emit('retry', msg)" title="重新生成此回答">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M19.5 12a7.5 7.5 0 1 1-2.2-5.3"/><path d="M19.8 4v4.2h-4.2"/></svg>
            重新生成
          </button>
          <!-- 复制: 只读回看(自动化 → 任务对话)也要能复制, 因此不受 readonly 限制。
               复制的是原始正文(markdown 源码), 不是渲染后的 HTML —— 粘到编辑器里代码块才不会散架 -->
          <button v-if="displayContent" class="btn btn-small" :class="{ 'btn-copied': copied }" @click="copyMessage"
                  :title="copied ? '已复制' : '复制这条消息的正文'">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="11" height="11" rx="2.2"/><path d="M15.6 6.2A2.2 2.2 0 0 0 13.4 4H6.2A2.2 2.2 0 0 0 4 6.2v7.2c0 1 .7 1.8 1.7 2.1"/></svg>
            {{ copied ? '已复制' : '复制' }}
          </button>
        </div>

        <!-- V3.1 F-48 回答反馈(收集): 点赞 / 点踩; 点踩可多选原因 -->
        <div v-if="canFeedback" class="msg-feedback">
          <button class="fb-btn" :class="{ active: feedback === 'up' }" :disabled="fbSubmitting"
                  @click="quickUp" :title="feedback === 'up' ? '已点赞，点击取消' : '这个回答有帮助'" :aria-label="feedback === 'up' ? '已点赞，点击取消' : '这个回答有帮助'">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M7 10.5v9H4.4c-.8 0-1.4-.6-1.4-1.4v-6.2c0-.8.6-1.4 1.4-1.4H7z"/><path d="M7 10.5l4-6.3c1.3.2 2 1 2 2.3v2.6h5.1c1.3 0 2.3 1.2 2 2.5l-1.3 6c-.2.9-1 1.6-2 1.6H7"/></svg>
          </button>
          <button class="fb-btn" :class="{ active: feedback === 'down' }" :disabled="fbSubmitting"
                  @click="openDownPicker" :title="feedback === 'down' ? '已点踩，点击修改' : '这个回答没帮助'" :aria-label="feedback === 'down' ? '已点踩，点击修改' : '这个回答没帮助'">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M17 13.5v-9h2.6c.8 0 1.4.6 1.4 1.4v6.2c0 .8-.6 1.4-1.4 1.4H17z"/><path d="M17 13.5l-4 6.3c-1.3-.2-2-1-2-2.3v-2.6H5.9c-1.3 0-2.3-1.2-2-2.5l1.3-6c.2-.9 1-1.6 2-1.6H17"/></svg>
          </button>
          <span v-if="feedback" class="fb-state">
            {{ feedback === 'up' ? '已点赞' : '已点踩' }}
            <button class="fb-undo" @click="withdraw" :disabled="fbSubmitting">撤销</button>
          </span>
        </div>

        <!-- 点踩原因面板: 采集"为什么不好"的结构化标签, 这是反馈能被归因的前提 -->
        <div v-if="pickerOpen" class="fb-picker">
          <div class="fb-picker-head">
            <span class="fb-picker-title">{{ feedback === 'down' ? '修改反馈内容' : '哪里不满意？' }}</span>
            <span class="fb-picker-tip">可多选（最多 5 个）</span>
          </div>
          <div class="fb-tags">
            <button v-for="t in reasonTags" :key="t.code" class="fb-tag"
                    :class="{ on: picked.includes(t.code) }" @click="toggleTag(t.code)">{{ t.label }}</button>
          </div>
          <textarea v-model="fbComment" class="fb-comment" rows="2" maxlength="1000"
                    placeholder="补充说明（可选）：例如回答缺少出处、步骤跳太快、格式不便阅读…"></textarea>
          <div class="fb-picker-actions">
            <button class="btn btn-small" @click="closePicker" :disabled="fbSubmitting">取消</button>
            <button class="btn btn-small btn-primary" @click="submitDown" :disabled="fbSubmitting">提交</button>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onBeforeUpdate, onBeforeUnmount, onMounted, nextTick, watch } from 'vue'
import logoUrl from '@/assets/dcdr-logo.png'
import ThinkingTrace from '@/components/ThinkingTrace.vue'
import WidgetFrame from '@/components/WidgetFrame.vue'
import { buildTraceSegments } from '@/utils/toolTrace'
import { widgetsFromInvocations } from '@/utils/widget'
import { isInterjection, stripInterjectMarker } from '@/utils/interject'
import { useMarkdown } from '@/composables/useMarkdown'
import { useCodeBlock, copyText } from '@/composables/useCodeBlock'
import { renderMermaidBlocks, handleMermaidClick } from '@/composables/useMermaid'
import { renderMathBlocks } from '@/composables/useMath'
import { submitFeedback, withdrawFeedback, getFeedbackReasonTags, extractMessage } from '@/api'
import { ElMessage } from 'element-plus'

const props = defineProps({
  msg: { type: Object, required: true },
  streaming: { type: Boolean, default: false },
  editing: { type: Boolean, default: false },
  editBuffer: { type: String, default: '' },
  /**
   * 只读: 隐藏「编辑 / 撤回 / 重新生成」与反馈按钮。
   * 用于「自动化 → 任务对话」这类回看页面 —— 那些会话是系统自动跑出来的,
   * 对它们"重新生成"或"撤回"没有语义, 留一排点不动的按钮只会让人以为功能坏了。
   */
  readonly: { type: Boolean, default: false },
  /**
   * 是否显示「重新生成」。
   * <p>
   * 只有最后一条回答可以重新生成（对齐 Gemini 的限制）：中间轮次的重生成必须把它之后的
   * 对话整段截掉，等于"替用户撤销后面几轮"，不是重新生成该有的语义。
   */
  retryable: { type: Boolean, default: true },
  /**
   * 思考是否默认展开。
   * <p>
   * 首页历史消息保持收起（一屏多条回答时，全展开会把正文挤到看不见），
   * 只有「自动化 → 任务对话」传 true：那边一条会话往往只有一条最终回答，
   * 用户点进来就是想看 Agent 想了什么、怎么做的，收起反而要再点一次。
   * <p>
   * 用 {@code :open} 直接绑定而不是挂载时 setAttribute: Vue 只在新旧 vnode 的 open
   * 值不同时才改写 DOM，用户手动收起后（DOM open=false，vnode 仍是 true）不会被重新弹开。
   */
  reasoningOpen: { type: Boolean, default: false },
  /**
   * 只保留思考流, 不渲染正文与来源。
   * <p>用于「提问卡片」所在的那条助手消息: 它的正文是占位文案("我需要先向你确认几个问题。"),
   * 卡片标题已经说了同一件事, 再显示一遍正文等于同一句话出现两次。
   */
  hideBody: { type: Boolean, default: false },
  /**
   * 外部给定的时间线(用于把"提问轮 + 回答轮"合并成同一个思考块)。
   * <p>两轮在库里是两条 assistant 消息(中间隔着用户对提问的回答), 展示上要合成一轮 ——
   * 时间线也就得由调用方拼好传进来, 否则本组件只能看到自己那一条的片段。
   */
  mergedTrace: { type: Array, default: null }
})
const emit = defineEmits(['update:editBuffer', 'start-edit', 'save-edit', 'cancel-edit', 'retry', 'rewind', 'undo-op', 'preview-image', 'preview-code', 'cite-click', 'feedback'])

const { renderMarkdown, renderBubbleHtml } = useMarkdown()
// 代码块按钮实现「复制 / 运行预览」: 预览交给父级统一弹窗
const { handleCodeClick } = useCodeBlock((payload) => emit('preview-code', payload))

const hasSources = computed(() => props.msg?.sources && props.msg.sources.length > 0)

/**
 * token 数展示: >= 1000 用 K(保留一位小数), 否则原值。
 * <p>与上下文弹层同一口径 —— 同一屏里"3.2K"和"3200"并排会看起来像两个量级。
 */
function formatTokens(value) {
  const n = Number(value) || 0
  return n >= 1000 ? `${(n / 1000).toFixed(1)}K` : String(n)
}

/**
 * 历史消息兼容: 旧版本后端会把非图片工具的执行结果原样拼到回答末尾 ——
 * 知识库/联网检索的整段转储, 连"...(工具结果过长已截断: 原始 6057 字符…)…"这类平台标记都在。
 * 这类消息本身已经带 sources 卡片, 正文里的转储纯属重复, 展示时按平台固定开头截掉。
 *
 * 只认后端自己写的那两句开头(不做泛化的"来源"关键词匹配): 用户主动要求"列出参考资料"时,
 * 模型写的正文不该被吞。后端已改为只并入 calculator/time 这类即时工具, 这里是老数据兜底。
 */
const TOOL_DUMP_HEAD = /(^|\n)[ \t]*(从知识库检索到\s*\d+\s*条相关内容|以下是联网检索到的\s*\d+\s*条资料)/
function stripToolDump(text) {
  const m = TOOL_DUMP_HEAD.exec(text)
  return m ? text.slice(0, m.index).trimEnd() : text
}

/**
 * V4.0 批 5 插话: 是不是"等待期间补充"的那条 user 消息。
 * <p>两条来源合一: 流式期间乐观渲染的本地消息带 {@code interjected} 标记;
 * 刷新后从库里回来的那条带正文前缀标记(见 utils/interject.js)。
 */
const isInterject = computed(() => props.msg?.role === 'user'
  && (props.msg?.interjected === true || isInterjection(props.msg?.content)))

/** 实际用于渲染的正文(可能已裁掉历史遗留的工具结果转储 / 插话标记) */
const displayContent = computed(() => {
  let content = props.msg?.content || ''
  // 插话标记是给模型的运行时说明, 不是用户写的话 —— 展示时剥掉
  if (props.msg?.role === 'user') content = stripInterjectMarker(content)
  if (!content || !hasSources.value) return content
  return stripToolDump(content)
})

/**
 * 本条消息里要渲染的可视化组件(V4.0 批 5)。
 * <p>流式刚落库的那条带 {@code widgets}(后端 widget 块); 刷新后从工具调用参数重建 ——
 * 工具结果文本里只有"已渲染 N 字符", 真正的内容在 {@code arguments.html} 里。
 * 两条路径都过同一个清洗器, 不会出现"刷新后换了一份内容"。
 */
const widgets = computed(() => {
  if (Array.isArray(props.msg?.widgets) && props.msg.widgets.length) return props.msg.widgets
  return widgetsFromInvocations(props.msg?.toolInvocations)
})
// 是否全部为知识库片段来源(RAG): 决定汇总行文案与是否显示网页 favicon
const allKbSources = computed(() => hasSources.value
  && props.msg.sources.every(s => s.source === 'knowledge_base'))
// 对用户隐藏的工具往返中间消息: role=tool, 或 role=assistant 仅有 toolCalls 无正文的空壳
// (后端 getMessages 已过滤, 此处为兜底, 避免前端本地流式态出现空气泡)
const isHidden = computed(() => {
  const m = props.msg
  if (!m) return true
  if (m.role === 'tool') return true
  if (m.role === 'assistant'
      && m.toolCalls && m.toolCalls.length
      && !m.content && !m.reasoningContent) {
    return true
  }
  return false
})
/**
 * 思考流的时间线：优先按后端落库的 {@code trace} 还原真实顺序
 * （"这段思考 → 接着调了哪个工具"），老消息没有 trace 时退回"整段思考 + 工具"。
 * <p>顺序信息由 AgentOrchestrator 在每轮边界记录 —— 否则 reasoningContent 只是
 * 各轮思考拼成的一大段，前端无论如何切不出"想了→做了→又想了"。
 */
const traceSegments = computed(() => (props.mergedTrace != null
  ? props.mergedTrace
  : buildTraceSegments(props.msg)))
// 默认收起来源卡片(正文上下两处汇总已足够展示来源存在; 用户点"查看来源"或角标时展开)
const sourcesOpen = ref(false)
const expandedSources = ref(new Set())
const activeCite = ref(0)
const sourceCards = new Map()
function registerSourceCard(el, index) {
  if (el) sourceCards.set(index, el)
  else sourceCards.delete(index)
}
onBeforeUpdate(() => sourceCards.clear())

// === favicon 工具 ===
// 用 Google s2 favicon 服务按域名取图标(国内可访问, 比 deepseek 自建 cdn 更通用)
function faviconOf(url) {
  const host = hostOf(url)
  if (!host) return ''
  return `https://www.google.com/s2/favicons?domain=${encodeURIComponent(host)}&sz=32`
}
// 取 URL 的 host, 失败返回空串
function hostOf(url) {
  if (!url) return ''
  try {
    const u = url.startsWith('http') ? url : 'https://' + url
    return new URL(u).host || ''
  } catch (e) {
    return ''
  }
}
// 正文上下汇总行用: 前 4 个不重复域名的 favicon
const topFavicons = computed(() => {
  if (!hasSources.value) return []
  const seen = new Set()
  const out = []
  for (const s of props.msg.sources) {
    const h = hostOf(s.url)
    if (h && !seen.has(h)) {
      seen.add(h)
      out.push(faviconOf(s.url))
    }
    if (out.length >= 4) break
  }
  return out
})
function onFaviconError(e) {
  // favicon 加载失败: 隐藏 img, 避免显示裂图
  if (e.target) e.target.style.display = 'none'
}

// 把模型正文里的 [[n]] 与行内 [n] 引用标记渲染成圆形数字角标(deepseek 风格)
// 复用 useMarkdown.renderBubbleHtml, 与流式输出保持完全一致。
// 唯独这里是「已经落库的完整消息」, 可以安全地把 ```mermaid 画成图(流式路径不画, 见 useMarkdown 的说明)
function renderBubble(text) {
  return renderBubbleHtml(text, props.msg?.sources, { mermaid: true })
}
// 缓存成 computed: 原先模板里直接调 renderBubble(...), 组件任何一次更新(反馈状态、来源展开、
// 父级重渲染)都会重跑一遍 markdown-it + 高亮。现在只有正文或来源变化才重新解析
// (见 docs/frontend-optimization.md 第 11 项)
const bubbleHtml = computed(() => (displayContent.value ? renderBubble(displayContent.value) : ''))

// ===== 富内容(mermaid 图表 / 数学公式) =====
// 正文经 v-html 注入, 图和公式都得等 DOM 真正挂上之后扫占位节点再画;
// 两者都走懒加载, 没出现图表/公式时不会下载对应组件
const bubbleEl = ref(null)
async function paintRichContent() {
  await nextTick()
  if (!bubbleEl.value) return
  renderMathBlocks(bubbleEl.value)
  renderMermaidBlocks(bubbleEl.value)
}
onMounted(paintRichContent)
// 重画条件是「正文 HTML 变了」而不是「正文文本变了」: 按需高亮语言下载完成后 langVersion 自增,
// bubbleHtml 会重算出一份带高亮的 HTML, v-html 会把整块 innerHTML 换掉 —— 已经画好的 mermaid
// SVG / KaTeX 节点随之一起消失。只 watch msg.content 时这种替换不会被察觉, 图表会永久停在
// 「图表渲染中…」。watch bubbleHtml 同时覆盖了正文变化(编辑后保存 / 重新生成 / 流式结束)这一路。
// 已画过的节点带着 data-mermaid-rendered / data-math-rendered, 会被跳过, 不会重复渲染
watch(bubbleHtml, paintRichContent)

function renderInline(text) {
  if (!text) return ''
  return renderMarkdown(text).replace(/^<p>/, '').replace(/<\/p>$/, '')
}

const BODY_LIMIT = 1200
function sourceBodyHtml(s, idx) {
  const raw = (s.content && String(s.content).trim())
      ? String(s.content)
      : (s.snippet || '')
  if (!raw.trim()) return '<p class="source-empty">（该来源未能提取到正文，仅作链接参考）</p>'
  const collapsed = idx >= 3 && !expandedSources.value.has(idx) && raw.length > BODY_LIMIT
  const shown = collapsed ? raw.slice(0, BODY_LIMIT) + '…' : raw
  return renderMarkdown(shown)
}
// 来源卡片的标题 / 正文同样缓存: 只在来源列表或展开状态变化时重算
const sourceHtml = computed(() => {
  if (props.hideBody) return []
  const list = props.msg?.sources || []
  if (!list.length) return []
  expandedSources.value // 依赖收集: 展开/收起某张卡片时重算
  return list.map((s, idx) => ({
    title: renderInline(s.url ? (s.title || s.url) : (s.title || '知识库片段')),
    body: sourceBodyHtml(s, idx)
  }))
})
function hasLongBody(s, idx) {
  const raw = (s.content && String(s.content).trim()) ? String(s.content) : (s.snippet || '')
  return idx >= 3 && raw.length > BODY_LIMIT
}
function toggleSource(idx) {
  const next = new Set(expandedSources.value)
  if (next.has(idx)) next.delete(idx)
  else next.add(idx)
  expandedSources.value = next
}

// 点击正文内角标: 角标本身是 <a href> 已能跳转, 这里额外展开来源面板并高亮(便于用户回看)
let citeTimer = null
function onBubbleClick(e) {
  // 图表工具条(图表/代码 切换、复制、下载、全屏)优先处理
  if (e.target instanceof Element && e.target.closest('.mmd-tab, .mmd-copy, .mmd-download, .mmd-fullscreen')) {
    handleMermaidClick(e, (payload) => emit('preview-code', payload))
    return
  }
  // 代码块上的「复制 / 运行预览」按钮优先处理(与角标互斥)
  if (e.target instanceof Element && e.target.closest('.code-copy, .code-preview')) {
    handleCodeClick(e)
    return
  }
  // 正文里的 markdown 图片: 点击放大(与上传图片共用同一个预览弹窗)
  if (e.target instanceof Element && e.target.closest('.msg-bubble img')) {
    emit('preview-image', e.target.src)
    return
  }
  const el = e.target.closest('.cite')
  if (!el) return
  const idx = Number(el.dataset.cite)
  if (!sourcesOpen.value) sourcesOpen.value = true
  activeCite.value = idx
  const card = sourceCards.get(idx)
  if (card) {
    setTimeout(() => card.scrollIntoView({ behavior: 'smooth', block: 'center' }), 100)
  }
  clearTimeout(citeTimer)
  citeTimer = setTimeout(() => { activeCite.value = 0 }, 2000)
  emit('cite-click', idx)
}

// ===== 复制整条消息 =====
// 复制 displayContent(==展示出来的正文) 而不是 bubbleHtml: 后者是渲染后的 HTML,
// 粘贴出去会带上标签; 前者是原始 markdown, 代码块/表格粘到编辑器里还能用。
// 复用 useCodeBlock 里的 copyText: 非安全上下文(局域网 http)下 Clipboard API 不可用, 那里有 execCommand 兜底。
const copied = ref(false)
let copyTimer = null
async function copyMessage() {
  const ok = await copyText(displayContent.value || '')
  if (!ok) {
    ElMessage.error('复制失败，请手动选中文本复制')
    return
  }
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copied.value = false }, 1500)
}
onBeforeUnmount(() => clearTimeout(copyTimer))

// ===== V3.1 F-48 回答反馈(点赞/点踩收集) =====
// 反馈以 (sessionId, seq) 定位回答: seq 是后端 messages 表的会话内序号, 刷新后依然稳定。
// 因此流式刚结束时 (seq 尚未回写) 不展示反馈按钮, 避免提交到错误的回答上。
// 注: 不跟随 streaming 隐藏 —— 评价的是已完成的回答, 与正在生成的回答无关
const canFeedback = computed(() => !props.readonly
  && !props.hideBody   // 提问轮的正文是占位文案, 评价它没有意义
  && props.msg?.role === 'assistant'
  && props.msg?.seq != null
  && !props.msg?.error)
// 反馈状态以父级传入的 msg.feedback 为准 (父级在提交成功后回写), 保证与后端一致
const feedback = computed(() => props.msg?.feedback || null)

const fbSubmitting = ref(false)
const pickerOpen = ref(false)
const picked = ref([])
const fbComment = ref('')
const reasonTags = ref([])

// 后端不可用时的兜底标签; 正常情况下以后端 /api/feedback/reason-tags 为准
const FALLBACK_TAGS = [
  { code: 'INACCURATE', label: '内容不准确' },
  { code: 'IRRELEVANT', label: '答非所问' },
  { code: 'INCOMPLETE', label: '回答不完整' },
  { code: 'OUTDATED', label: '信息过时' },
  { code: 'FORMAT', label: '排版/格式差' },
  { code: 'VERBOSE', label: '太啰嗦' },
  { code: 'UNSAFE', label: '内容不安全' },
  { code: 'OTHER', label: '其他' }
]

async function loadReasonTags() {
  if (reasonTags.value.length) return
  try {
    const list = await getFeedbackReasonTags()
    reasonTags.value = (list && list.length) ? list : FALLBACK_TAGS
  } catch (e) {
    reasonTags.value = FALLBACK_TAGS
  }
}

/** 点赞: 再次点击则取消 */
async function quickUp() {
  if (feedback.value === 'up') return withdraw()
  await submit('up', [], null)
}

/** 点踩: 先选原因再提交; 已点踩时点击用于修改 */
async function openDownPicker() {
  await loadReasonTags()
  picked.value = []
  fbComment.value = ''
  pickerOpen.value = true
}

function closePicker() {
  pickerOpen.value = false
}

function toggleTag(code) {
  const i = picked.value.indexOf(code)
  if (i >= 0) picked.value.splice(i, 1)
  else if (picked.value.length < 5) picked.value.push(code)
  else ElMessage.warning('最多选择 5 个原因')
}

async function submitDown() {
  const ok = await submit('down', picked.value.slice(), fbComment.value.trim() || null)
  if (ok) pickerOpen.value = false
}

/**
 * 提交反馈。
 * @param {'up'|'down'} rating
 * @param {string[]} tags 原因标签 code
 * @param {string|null} comment 补充说明
 * @returns {Promise<boolean>} 是否成功
 */
async function submit(rating, tags, comment) {
  const seq = props.msg?.seq
  const sessionId = props.msg?.sessionId
  if (seq == null || !sessionId) return false
  fbSubmitting.value = true
  try {
    await submitFeedback({
      sessionId,
      messageSeq: seq,
      rating,
      reasonTags: tags && tags.length ? tags : undefined,
      comment: comment || undefined
    })
    emit('feedback', { seq, rating })
    return true
  } catch (e) {
    ElMessage.error('反馈提交失败：' + extractMessage(e))
    return false
  } finally {
    fbSubmitting.value = false
  }
}

/** 撤销反馈 (幂等) */
async function withdraw() {
  const seq = props.msg?.seq
  const sessionId = props.msg?.sessionId
  if (seq == null || !sessionId) return
  fbSubmitting.value = true
  try {
    await withdrawFeedback(sessionId, seq)
    pickerOpen.value = false
    emit('feedback', { seq, rating: null })
  } catch (e) {
    ElMessage.error('撤销失败：' + extractMessage(e))
  } finally {
    fbSubmitting.value = false
  }
}
</script>

<!-- 气泡正文公共样式(与 ChatView / MessageBubble 共用), 必须放在本组件样式之前: 下方规则可覆盖它 -->
<style scoped src="@/styles/bubble.css"></style>

<style scoped>
.msg-item { display: flex; gap: 14px; margin-bottom: 28px; max-width: 900px; margin-left: auto; margin-right: auto; width: 100%; animation: fadeInUp 0.3s ease; }
@keyframes fadeInUp { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: translateY(0); } }
.msg-content { flex: 1; min-width: 0; }
.msg-role { font-size: 13px; color: var(--dcdr-text-3); margin-bottom: 6px; font-weight: 500; }

/* 用户消息靠右: 气泡贴右边缘、换成强调色浅底, 不带头像与角色名 ——
   头像一旦出现(尤其 row-reverse 到右边), 那 40px + 14px 间距就从内容列里吃掉一截,
   用户气泡与回答气泡左右各错开, 底部输入框也就跟谁都对不上。
   去掉头像后两侧内容列同宽同位: 助手气泡从左边起, 用户气泡贴右边, 输入框压在两者边缘上。 */
/* 让子元素各自收缩到内容宽度并靠右; 不加这句的话 .msg-content 是 flex:1 的满宽块,
   气泡会被拉满整行, "靠右"就看不出来了 */
.msg-user .msg-content { display: flex; flex-direction: column; align-items: flex-end; }
.msg-user .msg-bubble { max-width: 100%; background: var(--dcdr-accent-wash); border-color: var(--dcdr-accent-line); }
.msg-user .msg-images, .msg-user .msg-videos { justify-content: flex-end; }
.msg-user .msg-meta { justify-content: flex-end; }
.msg-user .msg-actions { justify-content: flex-end; }
/* 编辑框要占满一行: 它内部是 textarea, 收缩到内容宽度会让输入区变成一条细缝 */
.msg-user .edit-box { width: 100%; }

/* 图片消息 */
.image-name { font-size: 11px; color: var(--dcdr-text-3); text-align: center; margin-top: 4px; max-width: 280px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* 视频消息 */
.msg-videos { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 10px; }
.msg-video-wrapper { position: relative; }
.msg-video { max-width: 400px; max-height: 300px; border-radius: 12px; background: #000; }
.video-name { font-size: 11px; color: var(--dcdr-text-3); text-align: center; margin-top: 4px; max-width: 400px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* 思考: 已统一由 ThinkingTrace 承载(思考文本 + 工具步骤同一条时间线), 本组件不再自带样式 */

/* 联网搜索汇总行(正文上方) */
.search-summary { display: flex; align-items: center; gap: 8px; padding: 6px 14px 8px 0; font-size: 13px; color: var(--dcdr-text-2); }
.search-icon { width: 14px; height: 14px; flex: none; }
.search-text { font-weight: 500; }
.favicon-stack { display: flex; }
.favicon-stack .favicon-img { width: 18px; height: 18px; border-radius: 50%; border: 1.5px solid var(--dcdr-border); background: var(--dcdr-bg-subtle); object-fit: cover; margin-left: -6px; box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
.favicon-stack .favicon-img:first-child { margin-left: 0; }

/* 消息气泡 */
.msg-bubble { padding: 14px 18px; border-radius: 14px; background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); font-size: 14px; line-height: 1.8; box-shadow: var(--dcdr-shadow-xs); word-break: break-word; }
/* 代码块内的 <code> 不能沿用行内代码样式: 语法高亮已经接管配色, 否则整段代码会被画成
   一格一格的浅底小块, 高亮主题的背景色也会盖住气泡的深色代码底 */
/* 数学公式: KaTeX 自带 .katex 样式, 这里只管块级布局、横向滚动与加载失败降级 */
.msg-bubble :deep(.math-block) { margin: 12px 0; overflow-x: auto; text-align: center; }
.msg-bubble :deep(.math-block.is-rendered) { padding: 4px 0; }
.msg-bubble :deep(.math-fallback) { font-family: var(--dcdr-font-mono, Consolas, Monaco, monospace); font-size: 13px; background: var(--dcdr-bg-subtle); color: var(--dcdr-text-2); padding: 2px 6px; border-radius: 5px; word-break: break-all; }
/* 代码块: 语言标签 + 复制 / 运行预览 工具条(正文与思考共用) */
/* mermaid 图表: 工具条(图表/代码 + 复制/下载/全屏) + 图区 + 源码区, 对齐 DeepSeek 的图表块。
   图区底色跟着主题走: useMermaid 按 <html data-theme> 在 default / dark 两套主题间切换,
   并重画已渲染的图 —— 只换容器底色而不换图内配色, 深色主题下连线与文字会直接消失。 */
.msg-bubble :deep(.mermaid-block) { margin: 12px 0; border-radius: 11px; overflow: hidden; border: 1px solid var(--dcdr-mermaid-border); background: var(--dcdr-mermaid-bg); }
.msg-bubble :deep(.mmd-bar) { display: flex; align-items: center; gap: 8px; padding: 5px 8px; background: var(--dcdr-code-bar); border-bottom: 1px solid var(--dcdr-code-border); }
.msg-bubble :deep(.mmd-tabs) { display: inline-flex; gap: 2px; padding: 2px; border-radius: 8px; background: rgba(255,255,255,0.06); }
.msg-bubble :deep(.mmd-tab) { border: none; background: transparent; color: var(--dcdr-code-dim); font-size: 12px; line-height: 1.6; padding: 2px 10px; border-radius: 6px; cursor: pointer; transition: 0.15s ease; transition-property: var(--dcdr-transition-props); }
.msg-bubble :deep(.mmd-tab.is-active) { background: rgba(255,255,255,0.14); color: #eaf2ff; }
.msg-bubble :deep(.mmd-actions) { margin-left: auto; display: flex; gap: 6px; }
.msg-bubble :deep(.mmd-btn) { border: 1px solid var(--dcdr-code-border); background: transparent; color: var(--dcdr-code-dim); font-size: 11px; line-height: 1.6; padding: 2px 10px; border-radius: 6px; cursor: pointer; transition: 0.15s ease; transition-property: var(--dcdr-transition-props); }
.msg-bubble :deep(.mmd-btn:hover) { border-color: var(--dcdr-accent); color: #eaf2ff; background: rgba(46,167,255,0.18); }
.msg-bubble :deep(.mmd-btn.is-done) { border-color: var(--dcdr-success); color: var(--dcdr-code-ok); }
/* 工具条是纯文本按钮, 不给焦点环的话键盘用户看不出停在哪 */
.msg-bubble :deep(.mmd-tab:focus-visible), .msg-bubble :deep(.mmd-btn:focus-visible) { outline: 2px solid var(--dcdr-accent); outline-offset: 1px; }
.msg-bubble :deep(.mmd-chart) { padding: 16px; overflow-x: auto; text-align: center; }
.msg-bubble :deep(.mmd-chart svg) { max-width: 100%; height: auto; display: inline-block; }
/* 平移/缩放态: 裁掉溢出的图, 触摸手势交给图表而不是页面滚动 */
.msg-bubble :deep(.mmd-chart.is-panzoom) { position: relative; overflow: hidden; touch-action: none; cursor: grab; user-select: none; }
.msg-bubble :deep(.mmd-chart.is-panzoom.is-panning) { cursor: grabbing; }
/* 源码页: 首次切到「代码」时由 JS 填入, 默认不占位。
   <code> 必须清掉正文行内代码的浅底/蓝字, 否则整段源码会被拆成一串小色块 */
.msg-bubble :deep(.mmd-code) { display: none; margin: 0; border-radius: 0; background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); padding: 14px 16px; overflow-x: auto; text-align: left; font-size: 12px; }
.msg-bubble :deep(.mmd-code code) { background: transparent; padding: 0; border-radius: 0; color: inherit; font-size: inherit; font-family: var(--dcdr-font-mono, Consolas, Monaco, monospace); white-space: pre; }
.msg-bubble :deep(.mermaid-block.is-code .mmd-code) { display: block; }
.msg-bubble :deep(.mermaid-block.is-code .mmd-chart) { display: none; }
/* 失败降级里的源码同理 */
.msg-bubble :deep(.mermaid-source code) { background: transparent; padding: 0; color: inherit; }
/* loading/失败提示放在白底图区里, 不能用应用主题的浅灰文字 */
.msg-bubble :deep(.mermaid-loading) { font-size: 12px; color: #8a94a6; padding: 8px 0; }
/* 渲染失败: 保留源码, 用户至少能自己看懂内容或复制去别处画 */
.msg-bubble :deep(.mermaid-error-tip) { font-size: 12px; color: var(--dcdr-danger, #e5534b); margin-bottom: 8px; text-align: left; }
.msg-bubble :deep(.mermaid-source) { margin: 0; text-align: left; font-size: 12px; }
.msg-bubble :deep(h1) { font-size: 20px; font-weight: 700; margin: 16px 0 10px; color: var(--dcdr-text-1); border-bottom: 2px solid var(--dcdr-border); padding-bottom: 6px; }
.msg-bubble :deep(h2) { font-size: 16px; font-weight: 700; margin: 14px 0 8px; color: var(--dcdr-text-1); }
.msg-bubble :deep(h3) { font-size: 15px; font-weight: 600; margin: 12px 0 6px; color: var(--dcdr-text-1); }
.msg-bubble :deep(ul), .msg-bubble :deep(ol) { margin: 8px 0; padding-left: 22px; }
.msg-bubble :deep(li) { margin: 4px 0; }
.msg-bubble :deep(blockquote) { border-left: 3px solid var(--dcdr-border); background: var(--dcdr-surface); margin: 10px 0; padding: 8px 14px; color: var(--dcdr-text-2); border-radius: 0 8px 8px 0; }
.msg-bubble :deep(strong) { color: var(--dcdr-text-1); }
/* 宽表格包一层滚动容器: 直接铺在气泡里会把单元格压成竖条 */
.msg-bubble :deep(th), .msg-bubble :deep(td) { border: 1px solid var(--dcdr-border); padding: 6px 10px; text-align: left; }
.msg-bubble :deep(th) { background: var(--dcdr-bg-subtle); font-weight: 600; }

/* 引用角标: 圆形数字(deepseek 风格)。底色用纯强调蓝, 不再走蓝→紫渐变 */
.msg-bubble :deep(.cite) { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; min-width: 18px; border-radius: 50%; background: var(--dcdr-accent); color: #fff; font-size: 11px; font-weight: 600; text-decoration: none; margin: 0 2px; vertical-align: super; line-height: 1; cursor: pointer; transition: transform 0.15s ease, box-shadow 0.15s ease; box-shadow: 0 1px 3px var(--dcdr-accent-line); position: relative; top: -1px; }
.msg-bubble :deep(.cite:hover) { transform: scale(1.15); box-shadow: 0 2px 8px var(--dcdr-accent-line); }
.msg-bubble :deep(.cite .cite-num) { pointer-events: none; }

/* 正文下方精简汇总行 */
.search-summary-bottom { display: flex; align-items: center; gap: 8px; padding: 10px 0 4px; }
.summary-count { font-size: 12px; color: var(--dcdr-text-3); }
.sources-toggle-mini { border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); font-size: 12px; font-weight: 500; padding: 3px 10px; border-radius: 16px; cursor: pointer; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); }
.sources-toggle-mini:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }

/* 引用来源卡片列表 */
.sources-list { margin-top: 10px; display: flex; flex-direction: column; gap: 10px; }
.source-card { padding: 12px 14px; border: 1px solid var(--dcdr-border); border-radius: 12px; background: var(--dcdr-surface); box-shadow: var(--dcdr-shadow-xs); scroll-margin: 80px; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); }
.source-card.highlight { border-color: var(--dcdr-accent); box-shadow: 0 0 0 2px var(--dcdr-accent-wash), 0 2px 12px var(--dcdr-accent-wash); animation: citeFlash 1.2s ease; }
@keyframes citeFlash { 0% { background: var(--dcdr-accent-wash); } 100% { background: var(--dcdr-surface); } }
.source-card-head { display: flex; align-items: center; gap: 8px; }
.source-index { flex-shrink: 0; width: 22px; height: 22px; border-radius: 50%; background: var(--dcdr-accent); color: #fff; font-size: 11px; font-weight: 600; display: flex; align-items: center; justify-content: center; }
.source-favicon { width: 16px; height: 16px; border-radius: 50%; flex-shrink: 0; background: var(--dcdr-bg-subtle); }
.source-title { font-size: 14px; font-weight: 600; color: var(--dcdr-text-1); line-height: 1.5; text-decoration: none; flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.source-title:hover { color: var(--dcdr-accent); text-decoration: underline; }
.source-title-plain { cursor: default; }
.source-title-plain:hover { color: var(--dcdr-text-1); text-decoration: none; }
.source-host { font-size: 11px; color: var(--dcdr-text-3); flex-shrink: 0; }
.source-snippet { font-size: 13px; line-height: 1.7; color: var(--dcdr-text-2); margin-top: 8px; word-break: break-word; }
.source-snippet :deep(p) { margin: 4px 0; }
.source-snippet :deep(strong) { color: var(--dcdr-text-1); }
.source-snippet :deep(code) { background: var(--dcdr-bg-subtle); padding: 2px 6px; border-radius: 5px; font-size: 12px; color: var(--dcdr-text-1); }
/* 抓取到的正文里也可能有代码块: 语法高亮是深色主题, 深底必须跟上, 否则浅底白字看不清 */
.source-snippet :deep(pre) { background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); padding: 10px 12px; border-radius: 8px; overflow-x: auto; margin: 6px 0; font-size: 12px; }
.source-snippet :deep(pre code) { background: transparent; padding: 0; border-radius: 0; color: inherit; }
/* 同正文: 来源片段里的代码块也是深底, 选区不能沿用全局 ::selection 的 --dcdr-text-1 */
.source-snippet :deep(pre)::selection,
.source-snippet :deep(pre) ::selection { background: var(--dcdr-code-selection); color: var(--dcdr-code-fg); }
.source-snippet :deep(.table-wrap) { overflow-x: auto; margin: 6px 0; }
.source-snippet :deep(ul), .source-snippet :deep(ol) { margin: 4px 0; padding-left: 20px; }
.source-snippet :deep(li) { margin: 2px 0; }
.source-snippet :deep(a) { color: var(--dcdr-accent); }
.source-empty { color: var(--dcdr-text-3); font-style: italic; }
.source-toggle { margin-top: 6px; background: none; border: none; color: var(--dcdr-accent); font-size: 12px; cursor: pointer; padding: 2px 0; }
.source-toggle:hover { text-decoration: underline; }
.msg-interrupted { margin-top: 6px; display: inline-flex; align-items: center; gap: 6px; font-size: 12px; color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 10%, transparent); border: 1px solid color-mix(in srgb, var(--dcdr-warning) 32%, transparent); border-radius: 8px; padding: 4px 10px; }
.msg-interrupted svg { width: 13px; height: 13px; flex: none; }

/* V4.0 批 5: 插话标签与可视化组件 */
.msg-interject-tag { display: inline-flex; align-items: center; gap: 5px; margin-bottom: 6px; font-size: 11px; color: var(--dcdr-text-3); background: var(--dcdr-bg-subtle); border: 1px dashed var(--dcdr-border); border-radius: 8px; padding: 2px 8px; }
.msg-interject-tag svg { width: 12px; height: 12px; flex: none; }
.msg-widgets { display: flex; flex-direction: column; gap: 8px; margin-top: 8px; }


/* 光标动画 */
.cursor { animation: blink 1s infinite; color: var(--dcdr-accent); font-weight: bold; }
@keyframes blink { 50% { opacity: 0; } }

/* 消息操作(编辑/重试) */
.msg-actions { margin-top: 8px; display: flex; gap: 8px; }
.btn { display: inline-flex; align-items: center; gap: 4px; border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); padding: 5px 12px; border-radius: 8px; font-size: 12px; cursor: pointer; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.btn:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.btn-small { padding: 4px 10px; font-size: 12px; }
.btn-small svg { width: 12px; height: 12px; }
.btn-primary { background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); border-color: transparent; color: #fff; }
.btn-primary:hover { color: #fff; opacity: 0.9; }
/* 复制成功: 与代码块的「✓ 已复制」同一套反馈口径 */
.btn-copied, .btn-copied:hover { border-color: var(--dcdr-success); color: var(--dcdr-success); background: color-mix(in srgb, var(--dcdr-success) 10%, transparent); }

/* 编辑历史消息 */
.edit-box { background: var(--dcdr-surface); border: 1px solid var(--dcdr-accent-wash); border-radius: 14px; padding: 10px; box-shadow: 0 2px 8px var(--dcdr-accent-wash); }
.edit-textarea { width: 100%; min-height: 84px; resize: vertical; border: 1px solid var(--dcdr-border); border-radius: 8px; background: var(--dcdr-bg-subtle); color: var(--dcdr-text-1); padding: 10px 12px; font-size: 14px; line-height: 1.6; outline: none; font-family: inherit; box-sizing: border-box; }
.edit-textarea:focus { border-color: var(--dcdr-accent); background: var(--dcdr-surface); }

/* 元信息 */
.msg-meta { margin-top: 8px; display: flex; gap: 10px; font-size: 12px; color: var(--dcdr-text-3); }
.msg-meta span { background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); border-radius: 8px; padding: 3px 10px; }

/* ===== V3.1 F-48 回答反馈: 点赞/点踩 + 原因选择 ===== */
.msg-feedback { margin-top: 8px; display: flex; align-items: center; gap: 8px; }
.fb-btn { display: inline-flex; align-items: center; justify-content: center; width: 34px; height: 28px; border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); border-radius: 8px; cursor: pointer; color: var(--dcdr-text-3); line-height: 1; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.fb-btn svg { width: 15px; height: 15px; }
.fb-btn:hover:not(:disabled) { border-color: var(--dcdr-accent); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.fb-btn.active { border-color: transparent; color: var(--dcdr-accent-soft); background: var(--dcdr-accent-wash); box-shadow: inset 0 0 0 1px var(--dcdr-accent-line); }
.fb-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.fb-state { font-size: 12px; color: var(--dcdr-text-3); }
.fb-undo { border: none; background: none; color: var(--dcdr-accent); cursor: pointer; font-size: 12px; padding: 0 2px; }
.fb-undo:hover { text-decoration: underline; }
.fb-picker { margin-top: 8px; padding: 12px 14px; border: 1px solid var(--dcdr-border); border-radius: 12px; background: var(--dcdr-bg-subtle); box-shadow: var(--dcdr-shadow-xs); animation: fadeInUp 0.2s ease; }
.fb-picker-head { display: flex; align-items: baseline; gap: 8px; margin-bottom: 10px; }
.fb-picker-title { font-size: 13px; font-weight: 600; color: var(--dcdr-text-1); }
.fb-picker-tip { font-size: 11px; color: var(--dcdr-text-3); }
.fb-tags { display: flex; flex-wrap: wrap; gap: 8px; }
.fb-tag { border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); font-size: 12px; padding: 5px 12px; border-radius: 16px; cursor: pointer; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.fb-tag:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); }
.fb-tag.on { border-color: transparent; background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); color: #fff; }
.fb-comment { width: 100%; margin-top: 10px; resize: vertical; border: 1px solid var(--dcdr-border); border-radius: 8px; background: var(--dcdr-surface); color: var(--dcdr-text-1); padding: 8px 10px; font-size: 13px; line-height: 1.6; outline: none; font-family: inherit; box-sizing: border-box; }
.fb-comment:focus { border-color: var(--dcdr-accent); }
.fb-picker-actions { margin-top: 10px; display: flex; justify-content: flex-end; gap: 8px; }

@media (max-width: 768px) {
  .msg-image { max-width: 100%; }
}
</style>
