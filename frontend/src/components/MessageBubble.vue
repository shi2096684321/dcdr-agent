<template>
  <div v-if="!isHidden" class="msg-item" :class="'msg-' + msg.role">
    <!-- 只有助手消息带头像与角色名: 用户消息靠右 + 浅蓝底, 已经能说明"这是我说的话",
         再加一个"U / 你"只是噪音, 还白白占掉 54px 内容宽度 -->
    <div v-if="msg.role !== 'user'" class="msg-avatar">
      <img :src="logoUrl" class="avatar-img" alt="DCDR" />
    </div>
    <div class="msg-content">
      <div v-if="msg.role !== 'user'" class="msg-head">
        <span class="msg-role">DCDR</span>
        <span v-if="msgTime" class="msg-time">{{ msgTime }}</span>
        <span v-if="!hideBody && (msg.durationMs != null || msg.tokenUsage != null)" class="msg-meta">
          <span v-if="msg.durationMs != null" title="本轮耗时（含工具调用，不含准备阶段）">{{ (msg.durationMs / 1000).toFixed(1) }}s</span>
          <span v-if="msg.tokenUsage != null">{{ formatTokens(msg.tokenUsage) }} token</span>
        </span>
      </div>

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
            <img v-for="(f, i) in topFaviconList" :key="i" :src="f" class="favicon-img"
                 :style="{ zIndex: topFaviconList.length - i }" loading="lazy" decoding="async" referrerpolicy="no-referrer" alt=""
                 @error="hideBrokenFavicon" />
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

        <!-- 正文下方汇总 + 引用来源卡片(第 4 批拆到 MessageSources: 展开/高亮状态自成一套) -->
        <MessageSources ref="sourcesRef" :sources="msg.sources || []" :hide-body="hideBody" />

        <div v-if="msg.interrupted" class="msg-interrupted">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4.5l8.2 14.5H3.8L12 4.5z"/><path d="M12 10v4M12 17h.01"/></svg>
          已中断，以下为已生成的内容
        </div>

        <!-- 上游报错后正常收尾: 正文已落库但只有一半。文案对"空回答兜底"那条路径也成立 -->
        <div v-else-if="msg.error" class="msg-interrupted">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="9"/><path d="M9 9l6 6M15 9l-6 6"/></svg>
          生成失败，内容可能不完整
        </div>

        <!-- 元信息已并入角色行（UI Demo）：耗时 / token 与名字同排，不再压在正文下面 -->
        <!-- 操作区与反馈区(第 4 批拆到 MessageActions: 反馈面板的交互不再牵动正文渲染) -->
        <MessageActions
          :msg="msg"
          :streaming="streaming"
          :hide-body="hideBody"
          :readonly="readonly"
          :retryable="retryable"
          :content="displayContent"
          @start-edit="$emit('start-edit', $event)"
          @rewind="$emit('rewind', $event)"
          @retry="$emit('retry', $event)"
          @feedback="$emit('feedback', $event)"
        />
      </template>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, nextTick, watch } from 'vue'
import logoUrl from '@/assets/dcdr-logo.png'
import ThinkingTrace from '@/components/ThinkingTrace.vue'
import WidgetFrame from '@/components/WidgetFrame.vue'
import MessageSources from '@/components/MessageSources.vue'
import MessageActions from '@/components/MessageActions.vue'
import { buildTraceSegments } from '@/utils/toolTrace'
import { widgetsFromInvocations } from '@/utils/widget'
import { isInterjection, stripInterjectMarker } from '@/utils/interject'
import { hideBrokenFavicon, topFavicons } from '@/utils/sources'
import { useMarkdown } from '@/composables/useMarkdown'
import { useCodeBlock } from '@/composables/useCodeBlock'
import { renderMermaidBlocks, handleMermaidClick } from '@/composables/useMermaid'
import { renderMathBlocks } from '@/composables/useMath'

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

const { renderBubbleHtml } = useMarkdown()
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

/** 角色行里的时间（UI Demo）：HH:mm；解析失败就不显示，绝不占位 */
const msgTime = computed(() => {
  const raw = props.msg?.createdAt
  if (!raw) return ''
  const d = new Date(raw)
  if (Number.isNaN(d.getTime())) return ''
  return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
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
/** 来源组件的句柄: 点正文角标时让它展开并高亮对应卡片（卡片 DOM 在它内部） */
const sourcesRef = ref(null)
// 正文上方汇总行要的 favicon（来源卡片自己算一份，两处走同一个 util，避免图标不一致）
const topFaviconList = computed(() => topFavicons(props.msg?.sources || []))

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

// 点击正文内角标: 角标本身是 <a href> 已能跳转, 这里额外展开来源面板并高亮(便于用户回看)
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
  // 展开与高亮由来源组件自己处理（它持有卡片 DOM 与展开状态）
  sourcesRef.value?.highlightCite(idx)
  emit('cite-click', idx)
}

</script>

<!-- 气泡正文公共样式(与 ChatView / MessageBubble 共用), 必须放在本组件样式之前: 下方规则可覆盖它 -->
<style scoped src="@/styles/bubble.css"></style>

<style scoped>
.msg-item { display: flex; gap: 14px; margin-bottom: 28px; max-width: 900px; margin-left: auto; margin-right: auto; width: 100%; animation: fadeInUp 0.3s ease; }
@keyframes fadeInUp { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: translateY(0); } }
.msg-content { flex: 1; min-width: 0; }
.msg-role { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); margin-bottom: 6px; font-weight: 500; }
/* 角色行：DCDR + 时间 + 耗时/token 同排（UI Demo），正文下面只留操作区 */
.msg-head { display: flex; align-items: baseline; gap: 8px; margin-bottom: 6px; }
.msg-head .msg-role { margin-bottom: 0; }
.msg-time { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-2xs); font-variant-numeric: tabular-nums; }
.msg-head .msg-meta { margin-top: 0; margin-left: auto; gap: 10px; font-size: var(--dcdr-fs-2xs); }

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
.image-name { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); text-align: center; margin-top: 4px; max-width: 280px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* 视频消息 */
.msg-videos { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 10px; }
.msg-video-wrapper { position: relative; }
.msg-video { max-width: 400px; max-height: 300px; border-radius: 12px; background: #000; }
.video-name { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); text-align: center; margin-top: 4px; max-width: 400px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

/* 思考: 已统一由 ThinkingTrace 承载(思考文本 + 工具步骤同一条时间线), 本组件不再自带样式 */

/* 联网搜索汇总行(正文上方) */
.search-summary { display: flex; align-items: center; gap: 8px; padding: 6px 14px 8px 0; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.search-icon { width: 14px; height: 14px; flex: none; }
.search-text { font-weight: 500; }
.favicon-stack { display: flex; }
.favicon-stack .favicon-img { width: 18px; height: 18px; border-radius: 50%; border: 1.5px solid var(--dcdr-border); background: var(--dcdr-bg-subtle); object-fit: cover; margin-left: -6px; box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
.favicon-stack .favicon-img:first-child { margin-left: 0; }

/* 消息气泡 */
.msg-bubble { padding: 14px 18px; border-radius: 14px; background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); font-size: var(--dcdr-fs-md); line-height: 1.8; box-shadow: var(--dcdr-shadow-xs); word-break: break-word; }
/* 代码块内的 <code> 不能沿用行内代码样式: 语法高亮已经接管配色, 否则整段代码会被画成
   一格一格的浅底小块, 高亮主题的背景色也会盖住气泡的深色代码底 */
/* 数学公式: KaTeX 自带 .katex 样式, 这里只管块级布局、横向滚动与加载失败降级 */
.msg-bubble :deep(.math-block) { margin: 12px 0; overflow-x: auto; text-align: center; }
.msg-bubble :deep(.math-block.is-rendered) { padding: 4px 0; }
.msg-bubble :deep(.math-fallback) { font-family: var(--dcdr-font-mono, Consolas, Monaco, monospace); font-size: var(--dcdr-fs-sm); background: var(--dcdr-bg-subtle); color: var(--dcdr-text-2); padding: 2px 6px; border-radius: 5px; word-break: break-all; }
/* 代码块: 语言标签 + 复制 / 运行预览 工具条(正文与思考共用) */
/* mermaid 图表: 工具条(图表/代码 + 复制/下载/全屏) + 图区 + 源码区, 对齐 DeepSeek 的图表块。
   图区底色跟着主题走: useMermaid 按 <html data-theme> 在 default / dark 两套主题间切换,
   并重画已渲染的图 —— 只换容器底色而不换图内配色, 深色主题下连线与文字会直接消失。 */
.msg-bubble :deep(.mermaid-block) { margin: 12px 0; border-radius: 11px; overflow: hidden; border: 1px solid var(--dcdr-mermaid-border); background: var(--dcdr-mermaid-bg); }
.msg-bubble :deep(.mmd-bar) { display: flex; align-items: center; gap: 8px; padding: 5px 8px; background: var(--dcdr-code-bar); border-bottom: 1px solid var(--dcdr-code-border); }
.msg-bubble :deep(.mmd-tabs) { display: inline-flex; gap: 2px; padding: 2px; border-radius: 8px; background: rgba(255,255,255,0.06); }
.msg-bubble :deep(.mmd-tab) { border: none; background: transparent; color: var(--dcdr-code-dim); font-size: var(--dcdr-fs-sm); line-height: 1.6; padding: 2px 10px; border-radius: 6px; cursor: pointer; transition: 0.15s ease; transition-property: var(--dcdr-transition-props); }
.msg-bubble :deep(.mmd-tab.is-active) { background: rgba(255,255,255,0.14); color: #eaf2ff; }
.msg-bubble :deep(.mmd-actions) { margin-left: auto; display: flex; gap: 6px; }
.msg-bubble :deep(.mmd-btn) { border: 1px solid var(--dcdr-code-border); background: transparent; color: var(--dcdr-code-dim); font-size: var(--dcdr-fs-xs); line-height: 1.6; padding: 2px 10px; border-radius: 6px; cursor: pointer; transition: 0.15s ease; transition-property: var(--dcdr-transition-props); }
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
.msg-bubble :deep(.mmd-code) { display: none; margin: 0; border-radius: 0; background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); padding: 14px 16px; overflow-x: auto; text-align: left; font-size: var(--dcdr-fs-sm); }
.msg-bubble :deep(.mmd-code code) { background: transparent; padding: 0; border-radius: 0; color: inherit; font-size: inherit; font-family: var(--dcdr-font-mono, Consolas, Monaco, monospace); white-space: pre; }
.msg-bubble :deep(.mermaid-block.is-code .mmd-code) { display: block; }
.msg-bubble :deep(.mermaid-block.is-code .mmd-chart) { display: none; }
/* 失败降级里的源码同理 */
.msg-bubble :deep(.mermaid-source code) { background: transparent; padding: 0; color: inherit; }
/* loading/失败提示放在白底图区里, 不能用应用主题的浅灰文字 */
.msg-bubble :deep(.mermaid-loading) { font-size: var(--dcdr-fs-sm); color: #8a94a6; padding: 8px 0; }
/* 渲染失败: 保留源码, 用户至少能自己看懂内容或复制去别处画 */
.msg-bubble :deep(.mermaid-error-tip) { font-size: var(--dcdr-fs-sm); color: var(--dcdr-danger, #e5534b); margin-bottom: 8px; text-align: left; }
.msg-bubble :deep(.mermaid-source) { margin: 0; text-align: left; font-size: var(--dcdr-fs-sm); }
.msg-bubble :deep(h1) { font-size: var(--dcdr-fs-3xl); font-weight: 700; margin: 16px 0 10px; color: var(--dcdr-text-1); border-bottom: 2px solid var(--dcdr-border); padding-bottom: 6px; }
.msg-bubble :deep(h2) { font-size: var(--dcdr-fs-xl); font-weight: 700; margin: 14px 0 8px; color: var(--dcdr-text-1); }
.msg-bubble :deep(h3) { font-size: var(--dcdr-fs-lg); font-weight: 600; margin: 12px 0 6px; color: var(--dcdr-text-1); }
.msg-bubble :deep(ul), .msg-bubble :deep(ol) { margin: 8px 0; padding-left: 22px; }
.msg-bubble :deep(li) { margin: 4px 0; }
.msg-bubble :deep(blockquote) { border-left: 3px solid var(--dcdr-border); background: var(--dcdr-surface); margin: 10px 0; padding: 8px 14px; color: var(--dcdr-text-2); border-radius: 0 8px 8px 0; }
.msg-bubble :deep(strong) { color: var(--dcdr-text-1); }
/* 宽表格包一层滚动容器: 直接铺在气泡里会把单元格压成竖条 */
.msg-bubble :deep(th), .msg-bubble :deep(td) { border: 1px solid var(--dcdr-border); padding: 6px 10px; text-align: left; }
.msg-bubble :deep(th) { background: var(--dcdr-bg-subtle); font-weight: 600; }

/* 引用角标: 圆形数字(deepseek 风格)。底色用纯强调蓝, 不再走蓝→紫渐变 */
.msg-bubble :deep(.cite) { display: inline-flex; align-items: center; justify-content: center; width: 18px; height: 18px; min-width: 18px; border-radius: 50%; background: var(--dcdr-accent); color: #fff; font-size: var(--dcdr-fs-xs); font-weight: 600; text-decoration: none; margin: 0 2px; vertical-align: super; line-height: 1; cursor: pointer; transition: transform 0.15s ease, box-shadow 0.15s ease; box-shadow: 0 1px 3px var(--dcdr-accent-line); position: relative; top: -1px; }
.msg-bubble :deep(.cite:hover) { transform: scale(1.15); box-shadow: 0 2px 8px var(--dcdr-accent-line); }
.msg-bubble :deep(.cite .cite-num) { pointer-events: none; }

/* 下方汇总行与来源卡片的样式已随组件搬进 MessageSources.vue */
.msg-interrupted { margin-top: 6px; display: inline-flex; align-items: center; gap: 6px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 10%, transparent); border: 1px solid color-mix(in srgb, var(--dcdr-warning) 32%, transparent); border-radius: 8px; padding: 4px 10px; }
.msg-interrupted svg { width: 13px; height: 13px; flex: none; }

/* V4.0 批 5: 插话标签与可视化组件 */
.msg-interject-tag { display: inline-flex; align-items: center; gap: 5px; margin-bottom: 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); background: var(--dcdr-bg-subtle); border: 1px dashed var(--dcdr-border); border-radius: 8px; padding: 2px 8px; }
.msg-interject-tag svg { width: 12px; height: 12px; flex: none; }
.msg-widgets { display: flex; flex-direction: column; gap: 8px; margin-top: 8px; }


/* 光标动画 */
.cursor { animation: blink 1s infinite; color: var(--dcdr-accent); font-weight: bold; }
@keyframes blink { 50% { opacity: 0; } }

/* .msg-actions / .btn* 在 styles/bubble.css（与 MessageActions 共用），本组件不再重复定义 */

/* 编辑历史消息 */
.edit-box { background: var(--dcdr-surface); border: 1px solid var(--dcdr-accent-wash); border-radius: 14px; padding: 10px; box-shadow: 0 2px 8px var(--dcdr-accent-wash); }
.edit-textarea { width: 100%; min-height: 84px; resize: vertical; border: 1px solid var(--dcdr-border); border-radius: 8px; background: var(--dcdr-bg-subtle); color: var(--dcdr-text-1); padding: 10px 12px; font-size: var(--dcdr-fs-md); line-height: 1.6; outline: none; font-family: inherit; box-sizing: border-box; }
.edit-textarea:focus { border-color: var(--dcdr-accent); background: var(--dcdr-surface); }

/* 元信息 */
.msg-meta { margin-top: 8px; display: flex; gap: 10px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); }
.msg-meta span { background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); border-radius: 8px; padding: 3px 10px; }

/* 反馈区的样式随组件搬进 MessageActions.vue */

@media (max-width: 768px) {
  .msg-image { max-width: 100%; }
}
</style>
