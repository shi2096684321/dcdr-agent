<template>
  <div class="tt" :class="{ 'is-live': live, 'is-open': open }">
    <button class="tt-head" type="button" @click="toggle">
      <span class="tt-mark" :class="live ? 'running' : 'finished'">
        <span v-if="live" class="tt-spin"></span>
        <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12.5l4.2 4.2L19 7"/></svg>
      </span>
      <span class="tt-title">{{ live ? '思考中' : '思考' }}</span>
      <span v-if="live && elapsed > 0" class="tt-meta">{{ elapsed }}s</span>
      <span v-if="reasonCount > 1" class="tt-meta">{{ reasonCount }} 轮</span>
      <span v-if="toolCount" class="tt-meta">{{ toolCount }} 个工具</span>
      <svg class="tt-chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 10l4 4 4-4"/></svg>
    </button>

    <div v-show="open" ref="bodyEl" class="tt-body" @scroll.passive="onBodyScroll">
      <template v-for="(seg, i) in view" :key="i">
        <!-- 思考文本：每一轮思考独立成一个可折叠块（自带标题与收起态），与工具步骤同一条时间线。
             顺序就是模型"先想什么、再做什么"的真实顺序：轮次边界靠块的边界表达，不靠段间距 -->
        <ReasoningBlock v-if="seg.kind === 'reason'" :text="seg.text" :live="seg.live"
                        :index="seg.ord" :total="seg.total" :default-open="defaultOpen"
                        @preview-code="$emit('preview-code', $event)" />

        <!-- 状态提示：准备阶段的临时说明（识别图片/检索知识库…），做完即被下一步覆盖 -->
        <div v-else-if="seg.kind === 'note'" class="tt-note">{{ seg.text }}</div>

        <!-- 工具步骤 -->
        <div v-else class="tt-tool" :class="seg.status">
          <button class="tt-tool-row" type="button" @click="toggleTool(i)">
            <span class="tt-tool-icon">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">
                <path v-for="(d, k) in seg.icon" :key="k" :d="d" />
              </svg>
            </span>
            <span class="tt-tool-label">{{ seg.label }}</span>
            <span v-if="seg.target" class="tt-tool-target" :title="seg.target">{{ seg.target }}</span>
            <span v-if="seg.locator" class="tt-tool-locator" :title="seg.locator">{{ seg.locator }}</span>
            <span v-if="seg.exec" class="tt-exec" :class="{ bad: !seg.exec.ok }">{{ seg.exec.text }}</span>
            <span class="tt-tool-right">
              <span v-if="seg.cost" class="tt-tool-cost">{{ seg.cost }}</span>
              <span v-if="seg.status === 'running'" class="tt-spin small"></span>
              <svg v-else-if="seg.status === 'error'" class="tt-state fail" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M8 8l8 8M16 8l-8 8"/></svg>
              <svg v-else class="tt-state ok" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 12.5l3.5 3.5L18 7.5"/></svg>
              <svg class="tt-chevron small" :class="{ flipped: expanded.has(i) }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 10l4 4 4-4"/></svg>
            </span>
          </button>
          <div v-if="expanded.has(i)" class="tt-tool-detail">
            <template v-if="seg.argsText">
              <div class="tt-detail-label">参数</div>
              <pre class="tt-pre">{{ seg.argsText }}</pre>
            </template>
            <template v-if="seg.resultText">
              <div class="tt-detail-label">结果</div>
              <pre class="tt-pre">{{ seg.resultText }}</pre>
            </template>
            <div v-if="!seg.argsText && !seg.resultText" class="tt-detail-label">这一步没有可展示的参数或结果</div>
            <button v-if="seg.opId" class="tt-undo" type="button" @click.stop="$emit('undo-op', seg.opId)">
              撤销这次改动
            </button>
          </div>
        </div>
      </template>

      <!-- 思考中/工具执行中的实时提示，跟在最后一步后面，像"正在读第 3 个文件" -->
      <div v-if="live && liveNote" class="tt-live">
        <span class="think-dots"><i></i><i></i><i></i></span>
        <span>{{ liveNote }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 思考流：把「模型的想法」和「工具的执行」放在同一个折叠容器里，按发生顺序排成一条时间线。
 *
 * <p>为什么不分成「思考面板 + 工具面板」两块：那样用户读到的顺序是"先看完所有想法，再看到所有工具"，
 * 而真实过程是想了 → 读了文件 → 又想了 → 又搜了一下。分成两块等于把时间线拆散，
 * 还在两处各占一份纵向空间；合起来之后，一次回答的过程是从头到尾顺着读下来的。
 *
 * <p>两级折叠：外层是本轮的总览（用时 / 几轮思考 / 几个工具），内层每一轮思考各自成一个可折叠块
 * （见 {@link ReasoningBlock}）。这样 agent 循环跑了几轮、每轮想了什么，收起态下也是一份可扫读的大纲 ——
 * 单层容器做不到这件事，所有轮次只能挤成一整段流水。
 *
 * <p>折叠策略：流式过程中外层展开并自动跟随最新一步，内层只有"正在写的那一轮"展开；
 * 一轮结束（后面来了工具或下一轮思考）它自己收成一行；用户手动点过之后一律尊重手动选择。
 */
import { computed, nextTick, ref, watch } from 'vue'
import ReasoningBlock from '@/components/ReasoningBlock.vue'
import { clipText, describeTool, execBadge, prettyArgs } from '@/utils/toolTrace'
import { fmtDuration } from '@/utils/format'

const props = defineProps({
  /** 时间线段落：{kind:'reason', text} | {kind:'tool', name, args, result, status, ms, opId} | {kind:'note', text} */
  segments: { type: Array, default: () => [] },
  /** 是否仍在流式生成（决定展开/计时/动画） */
  live: { type: Boolean, default: false },
  /** 初始是否展开（「任务对话」这类回看页面传 true：用户点进来就想看过程） */
  defaultOpen: { type: Boolean, default: false },
  /** 已思考秒数（流式态由父组件计时） */
  elapsed: { type: Number, default: 0 },
  /** 正文是否已经开始输出（一开始输出就自动收起，把视线让给答案） */
  hasAnswer: { type: Boolean, default: false },
  /** 流式态的临时状态提示（"正在识别图片…"），跟在时间线末尾 */
  liveNote: { type: String, default: '' }
})
// 只声明事件：模板里用 $emit 抛，脚本内不再持有 emit
defineEmits(['undo-op', 'preview-code'])

const open = ref(props.defaultOpen || props.live)
/** 用户是否手动干预过展开状态：干预之后所有"自动收起/自动展开"都让位 */
const manual = ref(false)
function toggle() {
  open.value = !open.value
  manual.value = true
}

const expanded = ref(new Set())
function toggleTool(i) {
  const next = new Set(expanded.value)
  if (next.has(i)) next.delete(i)
  else next.add(i)
  expanded.value = next
}

const toolCount = computed(() => props.segments.filter(s => s.kind === 'tool').length)
/** 本轮想过几轮：外层总览与内层序号共用同一个值 */
const reasonCount = computed(() => props.segments.filter(s => s.kind === 'reason').length)

/**
 * 这一段是不是"仍在生成的那一轮思考"。
 * <p>三个条件缺一不可：整体仍在流式；正文还没开始输出（一开始输出就说明思考已经结束，
 * 只是 segments 里没有正文这个段落，靠位置判断不出来）；而且是最后一段。
 */
function isLiveReason(i) {
  return props.live && !props.hasAnswer && i === props.segments.length - 1
}

/** 模板用的视图模型：把工具名/参数翻译成人能读的一行，避免模板里再算一遍 */
const view = computed(() => {
  const total = reasonCount.value
  let ord = -1
  return props.segments.map((seg, i) => {
    if (seg.kind === 'reason') {
      ord += 1
      return { kind: 'reason', text: seg.text, ord, total, live: isLiveReason(i) }
    }
    if (seg.kind !== 'tool') return seg
    return toToolView(seg)
  })
})

/** 单个工具步骤 → 模板视图（与轮次无关，单独拆出来保持上面的 map 只有一条主线） */
function toToolView(seg) {
  const info = describeTool(seg.name, seg.args)
  const status = seg.status || 'done'
  return {
    kind: 'tool',
    name: seg.name,
    id: seg.id,
    status,
    opId: seg.opId || '',
    label: info.label,
    target: info.target,
    locator: info.locator,
    icon: info.icon,
    cost: seg.ms == null ? '' : fmtDuration(seg.ms),
    // 命令步骤多一个小标(退出码/超时/拒绝): 命令是"撤不回"的操作, 结果状态必须不用展开就能看见。
    // 执行中不解析: 那时 result 还没到, 解析出来是空标, 只会闪一下
    exec: status === 'running' ? null : execBadge(seg.name, seg.result),
    argsText: prettyArgs(seg.args),
    // 结果只在用户主动展开时渲染，但取值先截断：工具结果上万的场景很常见
    resultText: seg.result ? clipText(seg.result) : ''
  }
}

// 流式结束(通常是消息已落库、该组件被换掉)后收起，保持与历史消息一致的默认态
watch(() => props.live, (v) => {
  if (v) {
    open.value = true
    manual.value = false
    nearBottom.value = true
  } else if (!manual.value) {
    open.value = props.defaultOpen
  }
})

// 正文开始输出时不再整块收起：每一轮思考会各自收成一行(见 ReasoningBlock 的 live 切换)，
// 留下的是一份几行的过程大纲。整块收起会把这份大纲一起抹掉，等于又回到"过程看不见"。
// 只有外层被用户手动收起过，才保持收起。

const bodyEl = ref(null)
/** 距底部多少像素以内算"贴底"：与消息区同一阈值，轻微滚动不算离开 */
const BOTTOM_THRESHOLD = 120
/** 是否贴着思考面板底部：用户上滚回看时不再把视口拽回最新内容 */
const nearBottom = ref(true)
function onBodyScroll() {
  const el = bodyEl.value
  if (el) nearBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight <= BOTTOM_THRESHOLD
}

/** 内容尾部签名：思考文本按 token 增长、工具步骤按条增加，两者都要触发自动跟随 */
const tail = computed(() => {
  const n = props.segments.length
  if (!n) return 0
  const last = props.segments[n - 1]
  return n * 100000 + (last.text ? last.text.length : 0) + (last.status === 'done' ? 1 : 0)
})
watch(tail, () => {
  if (!props.live || !open.value || !nearBottom.value) return
  nextTick(() => {
    const el = bodyEl.value
    if (el) el.scrollTop = el.scrollHeight
  })
})
</script>

<style scoped>
.tt {
  margin-bottom: 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2);
  overflow: hidden;
  transition: border-color 0.2s var(--dcdr-ease), background 0.2s var(--dcdr-ease);
}
.tt.is-live { border-color: var(--dcdr-accent-line); background: var(--dcdr-surface); }

/* 头部是一整条可点区域：折叠容器的点击热区不该只有一个 12px 的小三角 */
.tt-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  background: transparent;
  border: none;
  cursor: pointer;
  text-align: left;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}
.tt-head:hover { background: var(--dcdr-hover); }
.tt-mark { display: inline-flex; align-items: center; justify-content: center; width: 15px; height: 15px; flex: none; color: var(--dcdr-text-3); }
.tt-mark.finished { color: var(--dcdr-success); }
.tt-mark svg { width: 13px; height: 13px; }
.tt-title { font-weight: 600; color: var(--dcdr-text-1); }
.is-live .tt-title { color: var(--dcdr-accent); }
/* 秒数每秒跳一次, 等宽数字避免宽度抖动把后面的"个工具"推来推去 */
.tt-meta { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.tt-meta + .tt-meta::before { content: '·'; margin-right: 6px; }
.tt-chevron { width: 14px; height: 14px; margin-left: auto; color: var(--dcdr-text-3); transition: transform 0.2s var(--dcdr-ease); }
.tt.is-open .tt-chevron { transform: rotate(180deg); }
.tt-chevron.small { margin-left: 0; width: 12px; height: 12px; }
.tt-chevron.flipped { transform: rotate(180deg); }

/* 时间线主体：限高 + 内部滚动，避免"一段长思考把答案顶到两屏之外"。
   上限跟视口走: 固定 420px 在小窗口里只剩一条缝, 大屏上又读不到两段 */
.tt-body {
  max-height: min(60vh, 520px);
  overflow-y: auto;
  padding: 2px 12px 10px;
  border-top: 1px solid var(--dcdr-border);
}

/* 单轮思考的排版与折叠在 ReasoningBlock 里(标题行 + 左侧竖线 + 段内 markdown 交给 ThinkingReason);
   这里只管时间线的容器与工具行, 不重复定义思考样式 —— 两边各一份, 改一处必漏一处。
   状态提示没有竖线, 左缩进与思考正文对齐，读起来是同一列内容 */
.tt-note { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); padding: 4px 0 4px 12px; margin: 6px 0; }

/* 工具步骤行: 与思考正文刻意两套语言 —— 三角形是"元数据行", 思考是"自然语言正文"。
   间距放大到 8px, 让相邻两条工具步骤不粘成一块 */
.tt-tool { border-radius: 8px; margin: 8px 0; background: var(--dcdr-surface-faint); }
.tt-tool.running { background: var(--dcdr-accent-wash); }
.tt-tool-row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 9px;
  background: transparent;
  border: none;
  border-radius: 8px;
  cursor: pointer;
  text-align: left;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}
.tt-tool-row:hover { background: var(--dcdr-hover); }
.tt-tool-icon { display: inline-flex; flex: none; color: var(--dcdr-text-3); }
.tt-tool-icon svg { width: 13px; height: 13px; }
/* 固定最小宽度：所有 label 都不超过 4 个字，右侧目标才会对齐成一列（参差的起点最影响扫读） */
.tt-tool-label { font-weight: 600; color: var(--dcdr-text-1); flex: none; min-width: 4em; }
.tt-tool-target {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  background: var(--dcdr-bg-subtle);
  border-radius: 5px;
  padding: 1px 6px;
  max-width: 60%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* 行区间定位符: 等宽 + 数字定宽 —— 连续几步的 L820-1119 对齐成一列后，
   "是不是在反复读同一段" 扫一眼就能看出来，而这正是最该被用户发现的问题 */
.tt-tool-locator {
  flex: none;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  font-variant-numeric: tabular-nums;
  color: var(--dcdr-text-3);
  white-space: nowrap;
}
/* 命令步骤的退出码小标: 等宽小字, 成功用次级色、失败用警示色 —— 它是"能不能信这轮结果"的第一眼信息 */
.tt-exec {
  flex: none; padding: 0 5px; border-radius: 4px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2); background: var(--dcdr-bg-subtle);
}
.tt-exec.bad { color: var(--dcdr-danger); }
.tt-tool-right { margin-left: auto; display: inline-flex; align-items: center; gap: 6px; flex: none; }
.tt-tool-cost { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.tt-state { width: 12px; height: 12px; }
.tt-state.ok { color: var(--dcdr-success); }
.tt-state.fail { color: var(--dcdr-danger); }

/* 展开后的参数 / 结果 */
.tt-tool-detail { padding: 2px 10px 9px 30px; }
.tt-detail-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); margin: 6px 0 3px; }
.tt-pre {
  margin: 0;
  padding: 7px 9px;
  background: var(--dcdr-bg-subtle);
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.55;
  color: var(--dcdr-text-2);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow: auto;
}
.tt-undo {
  margin-top: 8px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  padding: 2px 10px;
  cursor: pointer;
}
.tt-undo:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }

/* 实时提示 */
.tt-live { display: flex; align-items: center; gap: 7px; padding: 6px 0 2px 2px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }

/* 旋转圈：思考中与"正在执行"共用 */
.tt-spin {
  width: 12px; height: 12px; flex: none;
  border: 1.6px solid var(--dcdr-accent-line);
  border-top-color: var(--dcdr-accent);
  border-radius: 50%;
  animation: ttSpin 0.75s linear infinite;
}
.tt-spin.small { width: 11px; height: 11px; border-width: 1.4px; }
@keyframes ttSpin { to { transform: rotate(360deg); } }

/* 三点跳动：沿用首页已有的 think-dots 视觉语言 */
.think-dots { display: inline-flex; gap: 3px; align-items: center; }
.think-dots i { width: 4px; height: 4px; border-radius: 50%; background: var(--dcdr-accent); animation: ttDot 1.1s ease-in-out infinite; }
.think-dots i:nth-child(2) { animation-delay: 0.15s; }
.think-dots i:nth-child(3) { animation-delay: 0.3s; }
@keyframes ttDot { 0%, 100% { opacity: 0.3; transform: translateY(0); } 50% { opacity: 1; transform: translateY(-2px); } }
</style>
