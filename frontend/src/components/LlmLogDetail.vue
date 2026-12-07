<template>
  <el-drawer v-model="visible" size="680px" :with-header="false" append-to-body class="chain-drawer">
    <div v-loading="loading" class="cd-wrap">
      <template v-if="log">
        <!-- 粘性头部: 往下滚看细节时, 始终知道这是哪一次请求、结果如何 -->
        <header class="cd-head">
          <div class="cd-head-top">
            <span class="cd-title">调用链详情</span>
            <span class="cd-turn">#{{ log.turnId }}</span>
            <span class="cd-state" :class="endClass(log.endSignal)">{{ endLabel(log.endSignal) }}</span>
            <button class="cd-close" @click="visible = false" title="关闭" aria-label="关闭">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
            </button>
          </div>
          <div class="cd-metrics">
            <span class="cd-metric"><b>{{ log.llmCalls || 0 }}</b> 次 LLM 调用</span>
            <span class="cd-metric"><b>{{ log.toolSteps || 0 }}</b> 工具步</span>
            <span class="cd-metric"><b>{{ fmtNumber(log.totalInTokens) }}</b>↑ / <b>{{ fmtNumber(log.totalOutTokens) }}</b>↓</span>
            <span class="cd-metric"><b>{{ fmtDuration(log.totalDurationMs) || '—' }}</b></span>
            <span class="cd-time">{{ fmtDateTime(log.createdAt) }}</span>
          </div>

          <!-- 耗时构成: 先回答"这几秒花在模型、工具还是检索上", 再往下看逐步明细 -->
          <div v-if="phaseStats.length" class="cd-phase">
            <div class="cd-phase-bar">
              <span v-for="p in phaseStats" :key="p.kind" class="cd-phase-seg" :class="'ph-' + p.kind"
                    :style="{ width: p.pct + '%' }" :title="`${p.label} ${fmtDuration(p.ms)}`"></span>
            </div>
            <div class="cd-phase-legend">
              <span v-for="p in phaseStats" :key="p.kind" class="cd-phase-item">
                <i class="cd-phase-dot" :class="'ph-' + p.kind"></i>{{ p.label }}
                <b>{{ fmtDuration(p.ms) }}</b><em>{{ p.pct }}%</em>
              </span>
            </div>
          </div>

          <!-- 失败原因: 否则"错误"两个字之外什么都没有, 得回服务端翻日志 -->
          <div v-if="log.errorMessage || log.failedStep" class="cd-fail">
            <span class="cd-fail-tag">失败</span>
            <span v-if="log.failedStep" class="cd-fail-step">{{ log.failedStep }}</span>
            <span class="cd-fail-msg">{{ log.errorMessage || '未记录错误信息' }}</span>
          </div>

          <div class="cd-msg">{{ log.userMessage || '(空)' }}</div>
          <div class="cd-sub">
            <span v-if="log.sessionId">会话 <code>{{ log.sessionId }}</code></span>
            <span v-if="log.userId && isAdmin">用户 <code>{{ log.userId }}</code></span>
            <span v-if="log.chain">链路 <code>{{ log.chain }}</code></span>
          </div>
        </header>

        <!-- 时间轴: 按"请求准备 → 各轮生成(含该轮的工具/检索) → 失败节点"分段, 段头可折叠 -->
        <div class="cd-steps">
          <div v-for="g in stepGroups" :key="g.key" class="cd-group">
            <button class="cd-group-head" @click="toggleGroup(g.key)">
              <span class="cd-group-caret" :class="{ open: isGroupOpen(g.key) }">▸</span>
              <span class="cd-group-title">{{ g.title }}</span>
              <span v-if="g.tag" class="cd-group-tag">{{ g.tag }}</span>
              <span class="cd-group-meta">
                <span v-if="g.inTokens || g.outTokens" class="cd-group-tokens">
                  {{ fmtNumber(g.inTokens) }}↑ / {{ fmtNumber(g.outTokens) }}↓
                </span>
                <span class="cd-group-cost">{{ fmtDuration(g.costMs) || '—' }}</span>
              </span>
            </button>

            <div v-show="isGroupOpen(g.key)" class="cd-group-body">
              <div v-for="sv in g.steps" :key="sv.no" class="cd-step">
                <div class="cd-rail">
                  <span class="cd-dot" :class="stepClass(sv.raw.kind)"></span>
                </div>
                <div class="cd-card" :class="{ 'is-failed': sv.raw.kind === 'error' }">
                  <div class="cd-card-head">
                    <span class="step-badge" :class="stepClass(sv.raw.kind)">{{ stepLabel(sv.raw) }}</span>
                    <span class="cd-seq">#{{ sv.no }}</span>
                    <span class="cd-name">{{ sv.title }}</span>
                    <span class="cd-cost">{{ fmtDuration(sv.cost) }}</span>
                  </div>

                  <!-- 关键信息做成 chips(模型/token/上下文/命中…), 次要字段收进「其余字段」 -->
                  <div v-if="sv.chips.length" class="cd-chips">
                    <span v-for="(c, ci) in sv.chips" :key="ci" class="cd-chip"
                          :class="[c.tone ? 'is-' + c.tone : '', { mono: c.mono }]">{{ c.text }}</span>
                  </div>

                  <p v-if="sv.quote" class="cd-quote">{{ sv.quote }}</p>
                  <p v-if="sv.error" class="cd-error-msg">{{ sv.error }}</p>

                  <!-- 单步耗时条: 按累计耗时定位, 宽度即该步占整条链路的比例(瀑布) -->
                  <div v-if="sv.cost > 0" class="cd-bar">
                    <span class="cd-bar-fill" :class="stepClass(sv.raw.kind)"
                          :style="{ marginLeft: sv.barLeft + '%', width: sv.barWidth + '%' }"></span>
                  </div>

                  <div v-for="(c, ci) in sv.calls" :key="'c' + ci" class="cd-tool">
                    <div class="cd-tool-head">工具调用 · {{ c.name }}</div>
                    <pre v-if="c.args" class="cd-pre">{{ c.args }}</pre>
                    <pre v-if="c.resultPreview" class="cd-pre">{{ c.resultPreview }}</pre>
                  </div>

                  <!-- 提问明细: 这一轮的语义产物全在工具参数里, 不渲染出来就只剩一个空输出 -->
                  <div v-if="sv.askQuestions.length" class="cd-ask">
                    <div class="cd-web-head">提问 · {{ sv.askQuestions.length }} 个</div>
                    <div v-for="(q, qi) in sv.askQuestions" :key="'ask' + qi" class="cd-ask-item">
                      <div class="cd-ask-q">
                        <span v-if="q.header" class="cd-ask-header">{{ q.header }}</span>
                        {{ q.question }}
                      </div>
                      <div v-if="q.options && q.options.length" class="cd-ask-opts">
                        <span v-for="(o, oi) in q.options" :key="oi" class="cd-ask-opt">{{ o.label }}</span>
                      </div>
                    </div>
                  </div>

                  <!-- 联网内容明细: 搜索条目 / 抓取页面(两块互斥, 一次调用要么搜要么抓) -->
                  <div v-if="sv.items.length" class="cd-web">
                    <div class="cd-web-head">搜索结果 · {{ sv.items.length }} 条</div>
                    <div v-for="(it, ii) in sv.items" :key="'si' + ii" class="cd-web-item">
                      <div class="cd-web-item-head">
                        <span class="cd-web-idx">[{{ it.index }}]</span>
                        <span class="cd-web-title">{{ it.title || '(无标题)' }}</span>
                      </div>
                      <a v-if="it.url" class="cd-web-url" :href="it.url" target="_blank" rel="noreferrer">{{ it.url }}</a>
                      <p v-if="it.snippet" class="cd-web-text">{{ it.snippet }}</p>
                    </div>
                  </div>

                  <div v-if="sv.pages.length" class="cd-web">
                    <div class="cd-web-head">抓取页面 · {{ sv.pages.length }} 篇</div>
                    <div v-for="(pg, pi) in sv.pages" :key="'wp' + pi" class="cd-web-item">
                      <div class="cd-web-item-head">
                        <span class="cd-web-idx">[{{ pg.index }}]</span>
                        <span class="cd-web-title">{{ pg.title || '(无标题)' }}</span>
                        <span class="cd-web-tag" :class="pg.ok ? 'is-ok' : 'is-bad'">
                          {{ pg.ok ? fmtNumber(pg.chars) + ' 字' : '抓取失败' }}
                        </span>
                      </div>
                      <a v-if="pg.url" class="cd-web-url" :href="pg.url" target="_blank" rel="noreferrer">{{ pg.url }}</a>
                      <p v-if="!pg.ok" class="cd-web-fail">{{ pg.reason || '未知原因' }}</p>
                      <!-- 正文默认折叠: 单篇可达数千字, 六篇全展开会把整条链路顶到屏幕外 -->
                      <details v-if="pg.content" class="cd-raw">
                        <summary>正文全文 · {{ fmtNumber(pg.chars) }} 字</summary>
                        <pre class="cd-pre">{{ pg.content }}</pre>
                      </details>
                    </div>
                  </div>

                  <div v-if="sv.output" class="cd-out">
                    <div class="cd-out-head">
                      本轮模型输出
                      <span v-if="sv.outputChars" class="cd-hint">{{ fmtNumber(sv.outputChars) }} 字</span>
                      <span v-if="sv.outputChars > 500" class="cd-hint">仅前 500 字，完整正文见该会话消息</span>
                    </div>
                    <pre class="cd-pre">{{ sv.output }}</pre>
                  </div>

                  <!-- 原始数据只留三个入口: 实际请求体已包含在原始 JSON 里, 不再单独占一项 -->
                  <div class="cd-raws">
                    <details v-if="sv.systemPrompt" class="cd-raw">
                      <summary>System Prompt</summary>
                      <pre class="cd-pre">{{ sv.systemPrompt }}</pre>
                    </details>
                    <details v-if="sv.messages.length" class="cd-raw">
                      <summary>消息列表 · {{ sv.messages.length }} 条</summary>
                      <div v-for="(mm, mi) in sv.messages" :key="mi" class="cd-msg-item">
                        <div class="cd-msg-head">
                          <span class="cd-role" :class="'role-' + mm.role">{{ mm.role }}</span>
                          <span v-if="mm.name" class="cd-msg-name">{{ mm.name }}</span>
                          <span v-if="mm.toolCallId" class="cd-msg-name">tool_call_id: {{ mm.toolCallId }}</span>
                        </div>
                        <pre class="cd-pre">{{ mm.content || '(空)' }}</pre>
                        <pre v-if="mm.toolCalls" class="cd-pre">{{ mm.toolCalls }}</pre>
                      </div>
                    </details>
                    <details v-if="sv.others.length" class="cd-raw">
                      <summary>其余字段 · {{ sv.others.length }}</summary>
                      <div class="cd-fields">
                        <span v-for="(e, ei) in sv.others" :key="ei" class="cf">
                          <i>{{ e.label }}</i><b :class="{ mono: e.mono }">{{ e.value }}</b>
                        </span>
                      </div>
                    </details>
                    <details class="cd-raw">
                      <summary>原始 JSON（含实际请求体）</summary>
                      <pre class="cd-pre">{{ JSON.stringify(sv.raw, null, 2) }}</pre>
                    </details>
                  </div>
                </div>
              </div>
            </div>
          </div>
          <div v-if="!stepGroups.length" class="cd-empty">这次请求没有记录步骤明细</div>
        </div>
      </template>
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getLlmCallLogDetail, extractMessage } from '@/api'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'
import { fmtDateTime, fmtDuration, fmtNumber } from '@/utils/format'
import { buildStepCard, endClass, endLabel, purposeTitle, stepClass, stepLabel } from '@/utils/llmLogSteps'

/**
 * 调用链详情抽屉（从 LlmCallLogView 拆出，第 6 批）。
 *
 * <p>它自带一次详情请求：列表接口不返回 systemPrompt / messages（单条可达数十 KB），
 * 所以打开时先用列表行渲染基本信息（秒开），详情回来后再整体替换。
 * 步骤解释逻辑在 utils/llmLogSteps.js —— 纯函数，列表页也用同一套。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** 列表里的那一行：先拿它渲染头部，避免抽屉打开时空白（详情回来后再整体替换） */
  row: { type: Object, default: null }
})
const emit = defineEmits(['update:modelValue'])

const authStore = useAuthStore()
const isAdmin = computed(() => authStore.isAdmin)
const modelStore = useModelStore()
/** 模型名兜底: store 缺 labelOf(尚未热更新)时降级显示原值, 不让整页渲染抛错 */
const modelLabel = (name) => (modelStore?.labelOf ? modelStore.labelOf(name) : (name || ''))

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit('update:modelValue', v)
})

const log = ref(null)
const loading = ref(false)
/** 折叠的分组(默认全展开: 一次请求通常只有 2~5 段, 收起来反而要多点几下) */
const collapsedGroups = ref(new Set())

watch(() => [props.modelValue, props.row], async ([open, row]) => {
  if (!open) return
  // 每次打开都回到"全展开": 上一条日志的折叠状态(按分组 key 记)对新日志没有意义
  collapsedGroups.value = new Set()
  log.value = row || null
  const id = row?.id
  if (!id) return
  loading.value = true
  try {
    log.value = await getLlmCallLogDetail(id)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '加载调用链详情失败')
  } finally {
    loading.value = false
  }
}, { deep: false })

function toggleGroup(key) {
  const next = new Set(collapsedGroups.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  collapsedGroups.value = next
}
function isGroupOpen(key) {
  return !collapsedGroups.value.has(key)
}

/**
 * 步骤视图: 给每步补上"整条链路中的位置"。
 * <p>
 * 步骤是<b>串行</b>执行的, 所以用累计 costMs 就能还原时间轴 —— 不需要后端额外记录每步起始时间戳。
 * 分母取「总耗时」与「各步之和」的较大者: 总耗时含网络往返与收尾, 通常更大, 用它才能如实反映占比。
 */
const stepView = computed(() => {
  const steps = (log.value && log.value.steps) || []
  const sum = steps.reduce((a, s) => a + (Number(s.costMs) || 0), 0)
  const denom = Math.max(Number(log.value && log.value.totalDurationMs) || 0, sum) || 1
  let acc = 0
  return steps.map((s, i) => {
    const card = buildStepCard(s, i + 1, modelLabel)
    card.barLeft = +(acc / denom * 100).toFixed(2)
    // 给极短的步骤一个最小可见宽度, 否则 5ms 的步骤在条上就是"不存在"
    card.barWidth = card.cost > 0 ? Math.max(+(card.cost / denom * 100).toFixed(2), 0.8) : 0
    acc += card.cost
    return card
  })
})

const phaseTotalMs = computed(() => {
  const sum = stepView.value.reduce((a, s) => a + s.cost, 0)
  return Math.max(Number(log.value && log.value.totalDurationMs) || 0, sum)
})

/** 耗时构成: 模型 / 工具 / 检索 / 记忆, 差额记为「其他」(网络往返、排队、SSE 收尾) */
const phaseStats = computed(() => {
  const total = phaseTotalMs.value
  if (!total) return []
  const defs = [
    { kind: 'llm', label: '模型' },
    { kind: 'tool', label: '工具' },
    { kind: 'rag', label: '检索' },
    { kind: 'memory', label: '记忆' },
    { kind: 'web', label: '联网' }
  ]
  const stats = defs
    .map((d) => {
      const ms = stepView.value
        .filter((s) => s.raw.kind === d.kind)
        .reduce((a, s) => a + s.cost, 0)
      return { ...d, ms, pct: +(ms / total * 100).toFixed(1) }
    })
    .filter((p) => p.ms > 0)
  const rest = total - stats.reduce((a, p) => a + p.ms, 0)
  if (rest > 0) {
    stats.push({ kind: 'other', label: '其他', ms: rest, pct: +(rest / total * 100).toFixed(1) })
  }
  return stats
})

/**
 * 轮次分组: 「请求准备 → 路由判断 → 检索与记忆 → 第 1 轮生成(含该轮工具) → 第 2 轮生成 …」
 * <p>
 * 原先所有步骤摊成一条等价直线, 用户看不出"为什么调了两次模型" —— 而这正是 agentic 调用链
 * 最需要解释的事。以 LLM 轮次为骨架分组后, 每段自带小计耗时与 token, 故事线就出来了。
 */
const stepGroups = computed(() => {
  const groups = []
  let pending = []
  let current = null

  const flushPending = () => {
    if (!pending.length) return
    const kinds = new Set(pending.map((s) => s.raw.kind))
    const title = kinds.has('rag') || kinds.has('memory') ? '检索与记忆' : '请求准备'
    groups.push(makeGroup('p' + groups.length, title, pending, false))
    pending = []
  }

  for (const sv of stepView.value) {
    if (sv.raw.kind === 'llm') {
      flushPending()
      const isRound = /^round-\d+$/.test(sv.raw.purpose || '') || sv.raw.purpose === 'chatSync'
      current = makeGroup('l' + sv.no, purposeTitle(sv.raw.purpose), [sv], isRound)
      groups.push(current)
      continue
    }
    // 轮次内的工具/检索归该轮; 第一轮之前(或路由之后)的准备动作先攒着, 合成「检索与记忆」
    if (current && current.round) current.steps.push(sv)
    else pending.push(sv)
  }
  flushPending()

  for (const g of groups) {
    g.costMs = g.steps.reduce((a, s) => a + s.cost, 0)
    const llmSteps = g.steps.filter((s) => s.raw.kind === 'llm')
    g.inTokens = llmSteps.reduce((a, s) => a + (Number(s.raw.inTokens) || 0), 0)
    g.outTokens = llmSteps.reduce((a, s) => a + (Number(s.raw.outTokens) || 0), 0)
    g.tag = `${g.steps.length} 步`
  }
  return groups
})

function makeGroup(key, title, steps, round) {
  return { key, title, steps: [...steps], round, costMs: 0, inTokens: 0, outTokens: 0, tag: '' }
}
</script>

<!-- 步骤徽标配色与列表页共用 -->
<style scoped src="@/styles/step-badge.css"></style>

<style scoped>
/* 抽屉 body 的 padding/overflow 在 styles/element.css 里处理:
   el-drawer 会 teleport 到 body, 组件内的 :deep() 拿不到它自己的 body 元素 */

.cd-wrap { flex: 1; min-height: 0; height: 100%; display: flex; flex-direction: column; }

/* 粘性头部: 一行身份 + 一行指标 + 用户消息 */
.cd-head {
  flex: none;
  padding: 16px 20px 14px;
  background: var(--dcdr-surface);
  border-bottom: 1px solid var(--dcdr-border);
}
.cd-head-top { display: flex; align-items: center; gap: 10px; }
.cd-title { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-1); }
.cd-turn { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-soft); }
.cd-state { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; }
.cd-state.is-ok { color: var(--dcdr-success); }
.cd-state.is-warn { color: var(--dcdr-warning); }
.cd-state.is-err { color: var(--dcdr-danger); }
.cd-close {
  margin-left: auto; width: 26px; height: 26px; flex: none;
  display: inline-flex; align-items: center; justify-content: center; padding: 0;
  border: 1px solid transparent; border-radius: 6px; background: transparent;
  color: var(--dcdr-text-3); cursor: pointer; transition: 0.16s var(--dcdr-ease); transition-property: var(--dcdr-transition-props);
}
.cd-close svg { width: 13px; height: 13px; }
.cd-close:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border); background: var(--dcdr-hover); }

.cd-metrics { display: flex; align-items: baseline; gap: 14px; margin-top: 10px; flex-wrap: wrap; }
.cd-metric { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cd-metric b { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-1); margin-right: 2px; }
.cd-time { margin-left: auto; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }

.cd-msg {
  margin-top: 10px; font-size: var(--dcdr-fs-xs); line-height: 1.65; color: var(--dcdr-text-1);
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
  border-radius: 7px; padding: 8px 11px;
  display: -webkit-box; -webkit-line-clamp: 3; line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden;
}
.cd-sub { display: flex; align-items: center; gap: 16px; margin-top: 9px; flex-wrap: wrap; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cd-sub code { font-family: var(--dcdr-font-mono); color: var(--dcdr-text-2); margin-left: 4px; }

/* ===== 耗时构成条 ===== */
.cd-phase { margin-top: 12px; }
.cd-phase-bar { display: flex; height: 8px; border-radius: 4px; overflow: hidden; background: var(--dcdr-hover); }
.cd-phase-seg { display: block; height: 100%; }
.ph-llm { background: var(--dcdr-accent); }
.ph-tool { background: var(--dcdr-success); }
.ph-rag { background: var(--dcdr-warning); }
.ph-memory { background: var(--dcdr-accent-2); }
.ph-other { background: var(--dcdr-border-strong); }
.cd-phase-legend { display: flex; flex-wrap: wrap; gap: 4px 14px; margin-top: 7px; }
.cd-phase-item { display: inline-flex; align-items: center; gap: 5px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cd-phase-item b { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); font-weight: 600; color: var(--dcdr-text-2); }
.cd-phase-item em { font-style: normal; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cd-phase-dot { flex: none; width: 7px; height: 7px; border-radius: 2px; }

/* ===== 失败横幅 ===== */
.cd-fail {
  display: flex; align-items: baseline; gap: 8px; margin-top: 10px;
  padding: 8px 11px; border-radius: 7px; font-size: var(--dcdr-fs-xs); line-height: 1.6;
  color: var(--dcdr-danger); background: color-mix(in srgb, var(--dcdr-danger) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--dcdr-danger) 28%, transparent);
}
.cd-fail-tag {
  flex: none; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.5px;
  padding: 1px 5px; border-radius: 3px; color: #fff; background: var(--dcdr-danger);
}
.cd-fail-step { flex: none; font-weight: 600; }
.cd-fail-msg { color: var(--dcdr-text-1); word-break: break-word; }

/* ===== 轮次分组 ===== */
.cd-group { margin-bottom: 6px; }
.cd-group-head {
  width: 100%; display: flex; align-items: center; gap: 8px;
  padding: 7px 8px 7px 2px; background: transparent; border: none;
  border-bottom: 1px dashed var(--dcdr-border); cursor: pointer;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); text-align: left;
}
.cd-group-caret { flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); transition: transform 0.16s var(--dcdr-ease); }
.cd-group-caret.open { transform: rotate(90deg); color: var(--dcdr-accent-soft); }
.cd-group-title { flex: none; font-weight: 600; color: var(--dcdr-text-1); }
.cd-group-tag {
  flex: none; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
  background: var(--dcdr-hover); padding: 1px 6px; border-radius: 4px;
}
.cd-group-meta {
  margin-left: auto; flex: none; display: flex; align-items: center; gap: 10px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
}
.cd-group-cost { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); }
.cd-group-body { padding-top: 10px; }

/* ===== 卡片内的关键字段(chips) ===== */
.cd-chips { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 8px; }
.cd-chip {
  font-size: var(--dcdr-fs-2xs); line-height: 1.75; padding: 0 7px; border-radius: 5px;
  color: var(--dcdr-text-2); background: var(--dcdr-hover); border: 1px solid transparent;
}
.cd-chip.mono { font-family: var(--dcdr-font-mono); }
.cd-chip.is-model { color: var(--dcdr-accent-soft); background: var(--dcdr-accent-wash); border-color: var(--dcdr-accent-line); }
.cd-chip.is-tokens { font-family: var(--dcdr-font-mono); color: var(--dcdr-text-1); background: var(--dcdr-surface); border-color: var(--dcdr-border); }
.cd-chip.is-warn { color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 12%, transparent); }
.cd-chip.is-bad { color: var(--dcdr-danger); background: color-mix(in srgb, var(--dcdr-danger) 12%, transparent); }

.cd-quote {
  margin: 8px 0 0; padding-left: 8px; border-left: 2px solid var(--dcdr-border-strong);
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); line-height: 1.6; word-break: break-word;
}
.cd-error-msg { margin: 8px 0 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-danger); line-height: 1.65; word-break: break-word; }

/* 单步瀑布条: 位置=开始时间, 宽度=该步占整条链路的比例 */
.cd-bar { position: relative; height: 4px; margin-top: 9px; border-radius: 2px; background: var(--dcdr-hover); overflow: hidden; }
.cd-bar-fill { position: absolute; top: 0; left: 0; height: 100%; border-radius: 2px; opacity: 0.85; }
.cd-bar-fill.step-llm { background: var(--dcdr-accent); }
.cd-bar-fill.step-tool { background: var(--dcdr-success); }
.cd-bar-fill.step-rag { background: var(--dcdr-warning); }
.cd-bar-fill.step-memory { background: var(--dcdr-accent-2); }
.cd-bar-fill.step-web { background: var(--dcdr-accent); }
.cd-bar-fill.step-prompt, .cd-bar-fill.step-citation { background: var(--dcdr-text-3); }
.cd-bar-fill.step-ask { background: var(--dcdr-accent-2); }
.cd-bar-fill.step-cancel { background: var(--dcdr-warning); }

/* 时间轴主体 */
.cd-steps { flex: 1; min-height: 0; overflow-y: auto; padding: 16px 20px 24px; }
.cd-step { display: flex; gap: 12px; }
.cd-rail { position: relative; flex: none; width: 10px; display: flex; justify-content: center; }
/* 竖线连到下一个节点, 最后一个节点不画 */
.cd-rail::before {
  content: ''; position: absolute; top: 16px; bottom: -12px; left: 50%;
  width: 1px; background: var(--dcdr-border); transform: translateX(-50%);
}
.cd-step:last-child .cd-rail::before { display: none; }
.cd-dot {
  position: relative; z-index: 1; width: 8px; height: 8px; margin-top: 12px;
  border-radius: 50%; background: var(--dcdr-text-3);
  box-shadow: 0 0 0 3px var(--dcdr-surface);
}
.cd-dot.step-llm { background: var(--dcdr-accent-soft); }
.cd-dot.step-tool { background: var(--dcdr-success); }
.cd-dot.step-rag { background: var(--dcdr-warning); }
.cd-dot.step-memory { background: var(--dcdr-accent-2); }
.cd-dot.step-web { background: var(--dcdr-accent); }
.cd-dot.step-route { background: var(--dcdr-text-3); }
.cd-dot.step-prompt { background: var(--dcdr-text-3); }
.cd-dot.step-citation { background: var(--dcdr-accent-2); }
.cd-dot.step-ask { background: var(--dcdr-accent-2); }
.cd-dot.step-error { background: var(--dcdr-danger); }
.cd-dot.step-cancel { background: var(--dcdr-warning); }

.cd-card {
  flex: 1; min-width: 0; margin-bottom: 12px;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
  border-radius: 9px; padding: 11px 13px;
  transition: border-color 0.16s var(--dcdr-ease);
}
.cd-card:hover { border-color: var(--dcdr-border-strong); }
/* 失败节点: 时间轴上要有明确的"红色终点", 而不是让人从头翻找哪一步不对劲 */
.cd-card.is-failed {
  border-color: color-mix(in srgb, var(--dcdr-danger) 35%, transparent);
  background: color-mix(in srgb, var(--dcdr-danger) 5%, var(--dcdr-surface-faint));
}
.cd-card-head { display: flex; align-items: center; gap: 8px; }
.cd-seq { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cd-name { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.cd-cost { margin-left: auto; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); flex: none; }

/* 字段: 行内紧凑排布, 一个字段一处, 不铺两列大网格 */
.cd-fields { display: flex; flex-wrap: wrap; gap: 6px 16px; margin-top: 9px; }
.cf { display: inline-flex; align-items: baseline; gap: 5px; }
.cf i { font-style: normal; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; color: var(--dcdr-text-3); }
.cf b { font-weight: 500; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-1); }
.cf b.mono { font-family: var(--dcdr-font-mono); }

.cd-tool { margin-top: 10px; }
.cd-tool-head { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; color: var(--dcdr-text-3); margin-bottom: 4px; }

/* 联网内容明细(搜索条目 / 抓取页面): 每条一段, 标题与 URL 一行、摘要/正文另起 ——
   排查时是"扫一遍标题找可疑项", 挤成一坨反而看不出哪条是哪条 */
.cd-web { margin-top: 10px; }
.cd-web-head { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; color: var(--dcdr-text-3); margin-bottom: 4px; }
.cd-web-item { padding: 7px 9px; margin-bottom: 5px; border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface); }
.cd-web-item-head { display: flex; align-items: baseline; gap: 6px; }
.cd-web-idx { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); flex: none; }
.cd-web-title { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); line-height: 1.5; word-break: break-word; }
.cd-web-tag { flex: none; margin-left: auto; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); padding: 1px 5px; border-radius: 3px; }
.cd-web-tag.is-ok { color: var(--dcdr-success); background: color-mix(in srgb, var(--dcdr-success) 14%, transparent); }
.cd-web-tag.is-bad { color: var(--dcdr-danger); background: color-mix(in srgb, var(--dcdr-danger) 14%, transparent); }
.cd-web-url { display: block; margin-top: 2px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-soft); text-decoration: none; word-break: break-all; }
.cd-web-url:hover { text-decoration: underline; }
.cd-web-text { margin: 4px 0 0; font-size: var(--dcdr-fs-2xs); line-height: 1.65; color: var(--dcdr-text-2); word-break: break-word; }
.cd-web-fail { margin: 4px 0 0; font-size: var(--dcdr-fs-2xs); line-height: 1.6; color: var(--dcdr-danger); word-break: break-word; }

/* 提问明细: 与联网内容同构(一块标题 + 若干卡片), 不再单独发明一套排版 */
.cd-ask { margin-top: 10px; }
.cd-ask-item { padding: 7px 9px; margin-bottom: 5px; border: 1px solid var(--dcdr-border); border-radius: 6px; background: var(--dcdr-surface); }
.cd-ask-q { font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-1); word-break: break-word; }
.cd-ask-header { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-2); margin-right: 6px; }
.cd-ask-opts { display: flex; flex-wrap: wrap; gap: 5px; margin-top: 5px; }
.cd-ask-opt { font-size: var(--dcdr-fs-2xs); padding: 1px 6px; border-radius: 4px; color: var(--dcdr-text-2); background: var(--dcdr-hover); }

.cd-out { margin-top: 10px; }
.cd-out-head { display: flex; align-items: baseline; gap: 8px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; color: var(--dcdr-text-3); margin-bottom: 4px; }
.cd-hint { font-family: var(--dcdr-font-sans); font-size: var(--dcdr-fs-2xs); letter-spacing: 0; }

.cd-pre {
  margin: 0 0 4px; padding: 8px 10px;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-radius: 6px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); line-height: 1.65;
  color: var(--dcdr-text-2); white-space: pre-wrap; word-break: break-word;
  /* 抽屉里本来就有一层滚动: 原文块再各自滚会变成"滚动条套滚动条", 尽量一次看全 */
  max-height: 320px; overflow-y: auto;
}

/* 折叠区: 统一去掉浏览器默认三角, 用等宽标签 + 前后箭头 */
.cd-raws { display: flex; flex-direction: column; gap: 2px; margin-top: 10px; }
.cd-raw { border-top: 1px dashed var(--dcdr-border); padding-top: 6px; }
.cd-raw > summary {
  display: flex; align-items: center; gap: 6px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px;
  color: var(--dcdr-text-3); cursor: pointer; user-select: none; list-style: none;
  padding: 3px 0; transition: color 0.16s var(--dcdr-ease);
}
.cd-raw > summary::-webkit-details-marker { display: none; }
.cd-raw > summary::before {
  content: '▸'; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3);
  transition: transform 0.16s var(--dcdr-ease);
}
.cd-raw[open] > summary::before { transform: rotate(90deg); }
.cd-raw > summary:hover { color: var(--dcdr-text-1); }
.cd-raw > summary:hover::before { color: var(--dcdr-accent-soft); }
.cd-raw .cd-pre { margin-top: 4px; }

.cd-msg-item { margin-top: 6px; }
.cd-msg-head { display: flex; align-items: center; gap: 8px; margin-bottom: 3px; }
.cd-role { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; border-radius: 3px; padding: 1px 5px; }
.cd-role.role-system { color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 14%, transparent); }
.cd-role.role-user { color: var(--dcdr-success); background: color-mix(in srgb, var(--dcdr-success) 14%, transparent); }
.cd-role.role-assistant { color: var(--dcdr-accent-soft); background: var(--dcdr-accent-wash); }
.cd-role.role-tool { color: var(--dcdr-accent-2); background: color-mix(in srgb, var(--dcdr-accent-2) 14%, transparent); }
.cd-msg-name { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }

.cd-empty { padding: 40px 0; text-align: center; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
</style>
