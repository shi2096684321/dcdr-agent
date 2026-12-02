<template>
  <div v-if="!hideBody && sources.length">
    <!-- 正文下方精简 favicon 汇总(二次强化"有来源"的感知) -->
    <div class="search-summary-bottom">
      <div v-if="!allKbSources" class="favicon-stack">
        <img v-for="(f, i) in favicons" :key="i" :src="f" class="favicon-img"
             :style="{ zIndex: favicons.length - i }" loading="lazy" decoding="async" referrerpolicy="no-referrer" alt=""
             @error="hideBrokenFavicon" />
      </div>
      <span class="summary-count">{{ allKbSources ? `${sources.length} 个知识库片段` : `${sources.length} 个网页` }}</span>
      <button class="sources-toggle-mini" @click="sourcesOpen = !sourcesOpen">
        {{ sourcesOpen ? '收起来源' : '查看来源' }}
      </button>
    </div>

    <!-- 引用来源卡片(可展开) -->
    <div v-show="sourcesOpen" class="sources-list">
      <article v-for="(s, idx) in sources" :key="idx"
               class="source-card" :class="{ highlight: activeCite && (s.index || (idx + 1)) === activeCite }"
               :ref="el => registerSourceCard(el, s.index || (idx + 1))">
        <div class="source-card-head">
          <span class="source-index">{{ s.index || (idx + 1) }}</span>
          <img v-if="faviconOf(s.url)" :src="faviconOf(s.url)" class="source-favicon" loading="lazy" @error="hideBrokenFavicon" />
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
  </div>
</template>

<script setup>
import { computed, onBeforeUpdate, ref } from 'vue'
import { useMarkdown } from '@/composables/useMarkdown'
import { faviconOf, hideBrokenFavicon, hostOf, topFavicons } from '@/utils/sources'

/**
 * 引用来源区（从 MessageBubble 拆出，第 4 批）。
 *
 * <p>它自成一套状态：是否展开、哪些卡片展开、哪一条被角标高亮、卡片 DOM 引用。
 * 这些状态此前和"正文渲染 / 编辑 / 反馈"挤在同一个组件里，任何一次来源展开都会让
 * 整条消息重算 markdown —— 现在只重算来源这一块。
 *
 * <p>正文里的 [[n]] 角标由父组件渲染（在 v-html 里），点角标时通过
 * {@link highlightCite} 通知这里展开并高亮对应卡片。
 */
const props = defineProps({
  sources: { type: Array, default: () => [] },
  /** 只保留思考流时不渲染来源（提问卡片那条消息的正文是占位文案） */
  hideBody: { type: Boolean, default: false }
})

const { renderMarkdown } = useMarkdown()

// 是否全部为知识库片段来源(RAG): 决定汇总行文案与是否显示网页 favicon
const allKbSources = computed(() => props.sources.length > 0
  && props.sources.every(s => s.source === 'knowledge_base'))
const favicons = computed(() => topFavicons(props.sources))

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

const BODY_LIMIT = 1200
function renderInline(text) {
  if (!text) return ''
  return renderMarkdown(text).replace(/^<p>/, '').replace(/<\/p>$/, '')
}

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
  const list = props.sources || []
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

let citeTimer = null
/**
 * 正文角标被点: 展开来源并按序号高亮对应卡片，2 秒后自动取消高亮。
 * <p>由父组件的 onBubbleClick 调（角标是 v-html 里的元素，父组件才知道用户点了哪个）。
 */
function highlightCite(idx) {
  sourcesOpen.value = true
  activeCite.value = idx
  const card = sourceCards.get(idx)
  if (card) {
    setTimeout(() => card.scrollIntoView({ behavior: 'smooth', block: 'center' }), 100)
  }
  clearTimeout(citeTimer)
  citeTimer = setTimeout(() => { activeCite.value = 0 }, 2000)
}

defineExpose({ highlightCite })
</script>

<style scoped>
/* 正文下方精简汇总行 */
.search-summary-bottom { display: flex; align-items: center; gap: 8px; padding: 10px 0 4px; }
.favicon-stack { display: flex; }
.favicon-stack .favicon-img { width: 18px; height: 18px; border-radius: 50%; border: 1.5px solid var(--dcdr-border); background: var(--dcdr-bg-subtle); object-fit: cover; margin-left: -6px; box-shadow: 0 1px 3px rgba(0,0,0,0.1); }
.favicon-stack .favicon-img:first-child { margin-left: 0; }
.summary-count { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); }
.sources-toggle-mini { border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); font-weight: 500; padding: 3px 10px; border-radius: 16px; cursor: pointer; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); }
.sources-toggle-mini:hover { border-color: var(--dcdr-accent); color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }

/* 引用来源卡片列表 */
.sources-list { margin-top: 10px; display: flex; flex-direction: column; gap: 10px; }
.source-card { padding: 12px 14px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface); box-shadow: var(--dcdr-shadow-xs); scroll-margin: 80px; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); }
.source-card.highlight { border-color: var(--dcdr-accent); box-shadow: 0 0 0 2px var(--dcdr-accent-wash), 0 2px 12px var(--dcdr-accent-wash); animation: citeFlash 1.2s ease; }
@keyframes citeFlash { 0% { background: var(--dcdr-accent-wash); } 100% { background: var(--dcdr-surface); } }
.source-card-head { display: flex; align-items: center; gap: 8px; }
.source-index { flex-shrink: 0; width: 22px; height: 22px; border-radius: 50%; background: var(--dcdr-accent); color: #fff; font-size: var(--dcdr-fs-xs); font-weight: 600; display: flex; align-items: center; justify-content: center; }
.source-favicon { width: 16px; height: 16px; border-radius: 50%; flex-shrink: 0; background: var(--dcdr-bg-subtle); }
.source-title { font-size: var(--dcdr-fs-md); font-weight: 600; color: var(--dcdr-text-1); line-height: 1.5; text-decoration: none; flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.source-title:hover { color: var(--dcdr-accent); text-decoration: underline; }
.source-title-plain { cursor: default; }
.source-title-plain:hover { color: var(--dcdr-text-1); text-decoration: none; }
.source-host { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); flex-shrink: 0; }
.source-snippet { font-size: var(--dcdr-fs-sm); line-height: 1.7; color: var(--dcdr-text-2); margin-top: 8px; word-break: break-word; }
.source-snippet :deep(p) { margin: 4px 0; }
.source-snippet :deep(strong) { color: var(--dcdr-text-1); }
.source-snippet :deep(code) { background: var(--dcdr-bg-subtle); padding: 2px 6px; border-radius: 5px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
/* 抓取到的正文里也可能有代码块: 语法高亮是深色主题, 深底必须跟上, 否则浅底白字看不清 */
.source-snippet :deep(pre) { background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); padding: 10px 12px; border-radius: 8px; overflow-x: auto; margin: 6px 0; font-size: var(--dcdr-fs-sm); }
.source-snippet :deep(pre code) { background: transparent; padding: 0; border-radius: 0; color: inherit; }
/* 同正文: 来源片段里的代码块也是深底, 选区不能沿用全局 ::selection 的 --dcdr-text-1 */
.source-snippet :deep(pre)::selection,
.source-snippet :deep(pre) ::selection { background: var(--dcdr-code-selection); color: var(--dcdr-code-fg); }
.source-snippet :deep(.table-wrap) { overflow-x: auto; margin: 6px 0; }
.source-snippet :deep(ul), .source-snippet :deep(ol) { margin: 4px 0; padding-left: 20px; }
.source-snippet :deep(li) { margin: 2px 0; }
.source-snippet :deep(a) { color: var(--dcdr-accent); }
.source-empty { color: var(--dcdr-text-3); font-style: italic; }
.source-toggle { margin-top: 6px; background: none; border: none; color: var(--dcdr-accent); font-size: var(--dcdr-fs-sm); cursor: pointer; padding: 2px 0; }
.source-toggle:hover { text-decoration: underline; }
</style>
