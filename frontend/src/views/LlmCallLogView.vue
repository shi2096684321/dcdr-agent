<template>
  <div class="llm-log-mode">
    <!-- 页头: 与外层 hub 页签呼应, 不重复"运维台"字样, 只说明这一页看什么 -->
    <PageHeader title="调用链" subtitle="每次请求的完整链路 · 路由判断 / 生成轮 / 工具步骤 / token / 耗时">
      <template #actions>
        <el-select v-if="authStore.isAdmin" v-model="filterUserId" size="small" style="width:132px" @change="onFilterChange">
          <!-- 取值必须非空: 空串会被 el-select 当作"未选择", 于是默认态下输入框什么都不显示,
               用户看不出当前查的是谁(而"全部用户"取值是 all, 标签能正常渲染 —— 两个选项表现不一致)。
               默认态本身就是"仅自己", 所以它该是一个真实取值而不是"没有值" -->
          <el-option label="仅自己" value="self" />
          <el-option label="全部用户" value="all" />
        </el-select>
        <el-select v-model="filterSource" size="small" style="width:112px" @change="onFilterChange">
          <el-option v-for="o in SOURCE_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
        </el-select>
        <el-button size="small" @click="loadLogs" :loading="loading">刷新</el-button>
      </template>
    </PageHeader>

    <!-- 指标条: 全部由当前页样本算出, 标签上写清"本页", 不冒充全量 -->
    <div class="metric-row" v-if="logs.length">
      <StatCard dense label="总记录">{{ total }}</StatCard>
      <StatCard dense label="本页平均 LLM 调用">{{ avgLlmCalls }}</StatCard>
      <StatCard dense label="本页平均耗时">{{ avgDuration }}</StatCard>
      <StatCard dense label="本页工具步">{{ totalToolSteps }}</StatCard>
      <StatCard dense label="本页异常" :tone="abnormalCount > 0 ? 'danger' : 'default'">{{ abnormalCount }}</StatCard>
    </div>

    <!-- 行式列表: 一行一条调用链, 点行在原地展开步骤明细(不跳页、不弹窗) -->
    <div class="log-table">
      <div class="lt-head">
        <span>时间</span>
        <span>追踪</span>
        <span>来源</span>
        <span>用户消息</span>
        <span class="ta-r">LLM 调用</span>
        <span class="ta-r">工具</span>
        <span class="ta-r">Token ↑ / ↓</span>
        <span class="ta-r">耗时</span>
        <span class="ta-r">状态</span>
      </div>

      <SkeletonState v-if="loading && !logs.length" variant="rows" :rows="8" :columns="9" />

      <template v-for="log in logs" :key="log.id">
        <div class="lt-row" :class="{ open: expanded.has(log.id) }" @click="toggle(log.id)">
          <span class="lt-time">{{ fmtDateTime(log.createdAt) }}</span>
          <span class="lt-turn">
            <svg class="lt-caret" :class="{ open: expanded.has(log.id) }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 6l6 6-6 6"/></svg>
            #{{ log.turnId }}
          </span>
          <!-- 来源徽标: 定时任务与工作流的日志混在同一张表里, 不标出来就只能靠"用户消息长什么样"猜 -->
          <span class="lt-src" :class="'src-' + (log.source || 'user')" :title="log.sourceLabel || '用户对话'">
            {{ srcShort(log.source) }}
          </span>
          <span class="lt-msg" :title="log.userMessage">{{ log.userMessage || '—' }}</span>
          <span class="lt-num">{{ log.llmCalls || 0 }}</span>
          <span class="lt-num">{{ log.toolSteps || 0 }}</span>
          <span class="lt-num">
            {{ fmtNumber(log.totalInTokens) }}<i class="lt-sep">/</i>{{ fmtNumber(log.totalOutTokens) }}
          </span>
          <span class="lt-num">{{ fmtDuration(log.totalDurationMs) || '—' }}</span>
          <!-- title 挂上失败原因: 列表里不用展开就能看到"这次为什么红" -->
          <span class="lt-state" :class="endClass(log.endSignal)"
                :title="log.errorMessage ? `${log.failedStep || ''} ${log.errorMessage}`.trim() : ''">
            {{ endLabel(log.endSignal) }}
          </span>
        </div>

        <div v-if="expanded.has(log.id)" class="lt-detail">
          <div class="ld-row" v-if="log.chain">
            <span class="ld-k">链路</span>
            <code class="ld-chain">{{ log.chain }}</code>
          </div>
          <div class="ld-row" v-if="finalOutput(log)">
            <span class="ld-k">模型输出</span>
            <p class="ld-out">{{ finalOutput(log) }}</p>
          </div>

          <div class="ld-steps" v-if="log.steps && log.steps.length">
            <div v-for="(s, i) in log.steps" :key="i" class="ld-step">
              <span class="step-badge" :class="stepClass(s.kind)">{{ stepLabel(s) }}</span>
              <span class="step-model" v-if="s.model" :title="s.model">{{ modelLabel(s.model) }}</span>
              <span class="step-purpose" v-if="s.purpose">{{ s.purpose }}</span>
              <span class="step-src" v-if="s.ragSource">{{ s.ragSourceLabel || s.ragSource }}</span>
              <span class="step-meta" v-if="s.query" :title="s.query">{{ s.query }}</span>
              <span class="step-meta" v-if="s.hits != null">命中 {{ s.hits }}</span>
              <span class="step-meta" v-if="s.kbCount != null">{{ s.kbCount }} 库</span>
              <span class="step-meta" v-if="s.outputChars">输出 {{ fmtNumber(s.outputChars) }} 字</span>
              <span class="step-cost" v-if="s.costMs != null">{{ fmtDuration(s.costMs) }}</span>
              <span class="step-interrupted" v-if="s.interrupted"
                    :title="s.interruptReason || ''">已中断<template v-if="s.interruptReason"> · {{ s.interruptReason }}</template></span>
            </div>
          </div>

          <div class="ld-foot">
            <span class="ld-user" v-if="log.userId && authStore.isAdmin">用户 {{ shortId(log.userId) }}</span>
            <button v-if="authStore.isAdmin" class="ld-detail-btn" @click.stop="openDetail(log)">查看完整详情</button>
          </div>
        </div>
      </template>

      <ErrorState v-if="loadError" :message="loadError" @retry="loadLogs" />
      <EmptyState v-else-if="!loading && !logs.length" icon="clock"
                  title="暂无调用链日志"
                  hint="在对话页面任意提问一次，即可生成一条完整调用链记录" />
    </div>

    <!-- 分页: 只要有一条数据就常显(不按"是否超过一页"隐藏) —— 否则数据不足 20 条时
         用户完全看不到分页入口, 会以为这一页不支持翻页/没法改每页条数 -->
    <div class="pager" v-if="total > 0">
      <el-pagination background layout="total, sizes, prev, pager, next, jumper" :total="total"
                     :page-sizes="[10, 20, 50, 100]" v-model:page-size="pageSize"
                     v-model:current-page="page" @current-change="loadLogs" @size-change="onSizeChange" />
    </div>

    <!-- 调用链详情抽屉(第 6 批拆出): 一次请求的完整时间轴, 打开时自己去拉详情 -->
    <LlmLogDetail v-model="detailVisible" :row="detailLog" />
  </div>
</template>

<script setup>
import { ref, computed, onMounted } from 'vue'
import { getLlmCallLogs } from '@/api'
import LlmLogDetail from '@/components/LlmLogDetail.vue'
import { endClass, endLabel, finalOutput, shortId, stepClass, stepLabel } from '@/utils/llmLogSteps'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'
import ErrorState from '@/components/ErrorState.vue'
import SkeletonState from '@/components/SkeletonState.vue'
import { useLoadError } from '@/composables/useLoadError'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import { fmtDateTime, fmtDuration, fmtNumber } from '@/utils/format'

const authStore = useAuthStore()
const modelStore = useModelStore()
/** 模型名兜底: store 缺 labelOf(尚未热更新)时降级显示原值, 不让整页渲染抛错 */
const modelLabel = (name) => (modelStore?.labelOf ? modelStore.labelOf(name) : (name || ''))
const loading = ref(false)
const { loadError, loadOk, loadFail } = useLoadError()
const logs = ref([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)

/** 切换每页条数: 回到第一页重新加载(避免当前页越界) */
function onSizeChange() {
  page.value = 1
  loadLogs()
}
const filterUserId = ref('self')
/**
 * 来源筛选与徽标文案的唯一清单。
 * 后端 /api/llm-calls/logs 用同一套 code(SessionSource), 这里不做二次翻译 ——
 * 加一个新来源时改这一处, 下拉与徽标会同时生效, 不会出现"筛得到但显示成英文"。
 */
const SOURCE_OPTIONS = [
  { value: 'all', label: '全部来源', short: '全部' },
  { value: 'user', label: '用户对话', short: '对话' },
  { value: 'schedule', label: '定时任务', short: '定时' },
  { value: 'workflow', label: '工作流', short: '流程' },
]
const filterSource = ref('all')
/** 列表列宽只有 52px, 用短标签; 完整名字放在 title 里 */
function srcShort(src) {
  return (SOURCE_OPTIONS.find((o) => o.value === (src || 'user')) || SOURCE_OPTIONS[1]).short
}
const expanded = ref(new Set())

/**
 * 筛选条件变化: 必须先回到第 1 页再查。
 * 否则在第 3 页把范围从"全部用户"切回"仅自己"后, 第 3 页很可能已经越界, 表现为"一切换就空白"。
 */
function onFilterChange() {
  page.value = 1
  loadLogs()
}

// ===== 详情抽屉 =====
// 详情请求与步骤解释都在 LlmLogDetail（它自己按 id 拉），这里只负责"打开哪一条"
const detailVisible = ref(false)
const detailLog = ref(null)

function openDetail(row) {
  detailLog.value = row
  detailVisible.value = true
}

const avgLlmCalls = computed(() => {
  if (!logs.value.length) return '0'
  const sum = logs.value.reduce((a, l) => a + (l.llmCalls || 0), 0)
  return (sum / logs.value.length).toFixed(1)
})

/** 当前页平均总耗时(样本口径, 与指标条标签一致) */
const avgDuration = computed(() => {
  const withDur = logs.value.filter((l) => l.totalDurationMs != null)
  if (!withDur.length) return '—'
  const sum = withDur.reduce((a, l) => a + Number(l.totalDurationMs || 0), 0)
  return fmtDuration(Math.round(sum / withDur.length))
})

const totalToolSteps = computed(() =>
  logs.value.reduce((a, l) => a + Number(l.toolSteps || 0), 0)
)

/** 非正常结束(错误/取消)的条数 */
const abnormalCount = computed(() =>
  logs.value.filter((l) => l.endSignal && l.endSignal !== 'ON_COMPLETE').length
)

function toggle(id) {
  const next = new Set(expanded.value)
  next.has(id) ? next.delete(id) : next.add(id)
  expanded.value = next
}

async function loadLogs() {
  loading.value = true
  try {
    const params = { page: page.value - 1, size: pageSize.value }
    // 只有"全部用户"需要带参数: 后端仅在 userId=all 时查全部, 其余取值(含不传)一律查自己
    if (authStore.isAdmin && filterUserId.value === 'all') params.userId = filterUserId.value
    // 不传 = 全部来源: 让"默认看全部"成为服务端行为, 前端少发一个无意义参数
    if (filterSource.value !== 'all') params.source = filterSource.value
    const data = await getLlmCallLogs(params)
    logs.value = Array.isArray(data) ? data : (data.content || [])
    total.value = Array.isArray(data) ? data.length : (data.totalElements || data.length)
    loadOk()
  } catch (e) {
    loadFail(e, '加载调用链日志失败', logs.value.length > 0)
  } finally {
    loading.value = false
  }
}

onMounted(() => {
  loadLogs()
  // 模型名要翻译成本地配置里的展示名, 依赖全局模型列表(幂等, 已加载则直接复用)
  modelStore.loadModels().catch(() => {})
})
</script>

<!-- 步骤徽标配色与列表展开区共用 -->
<style scoped src="@/styles/step-badge.css"></style>

<style scoped>
/* 根容器改为"页头 + 指标条 + 列表 + 分页"四段竖排, 只有列表滚: 分页器因此始终贴在底部可见,
   不会因为列表有 20 行(或展开了几条)就要一直滚到最下面才找得到 */
.llm-log-mode { flex: 1; display: flex; flex-direction: column; overflow: hidden; padding: 18px 24px 16px; }

/* ===== 页头 ===== */
.log-toolbar { flex: none; display: flex; align-items: center; gap: 16px; margin-bottom: 14px; }
/* ===== 指标条：卡片样式在 StatCard 里，这里只管排布 ===== */
.metric-row { flex: none; display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 10px; margin-bottom: 14px; }

/* 窄屏：五个指标卡降成三列 / 两列，数字不至于被压成「1…」 */
@media (max-width: 1320px) {
  .metric-row { grid-template-columns: repeat(3, minmax(0, 1fr)); }
}

@media (max-width: 980px) {
  .metric-row { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
.m-value.bad { color: var(--dcdr-danger); }

/* ===== 行式列表 ===== */
.log-table {
  /* flex:1 + min-height:0: 列表吃掉剩余高度并自己滚(父级是竖排 flex, 少了 min-height:0 会被内容撑开、
     把分页器顶出可视区); overflow-y 交给列表, 表头才能 sticky 在本区域内而不是整页顶部。
     overflow-x 也是 auto: 九列在 900px 以下挤不开, 横向滚动比把「用户消息」压成 0 宽好。 */
  flex: 1; min-height: 0; overflow: auto;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
}
.lt-head,
.lt-row {
  display: grid;
  grid-template-columns: 116px 104px 52px minmax(0, 1fr) 48px 48px 116px 62px 62px;
  gap: 12px; align-items: center; padding: 0 14px;
  /* 列宽总额小于这个值时横向滚动, 而不是让消息列被压成一列省略号 */
  min-width: 820px;
}

@media (max-width: 1320px) {
  .lt-head,
  .lt-row { gap: 8px; padding: 0 10px; }
}
.lt-head {
  position: sticky; top: 0; z-index: 1;
  height: 34px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.6px;
  color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border); background: var(--dcdr-bg-subtle);
}
.lt-row {
  height: 40px; font-size: var(--dcdr-fs-xs); cursor: pointer;
  border-bottom: 1px solid var(--dcdr-border);
  transition: background-color 0.14s var(--dcdr-ease);
}
.lt-row:hover { background: var(--dcdr-hover); }
/* 展开态只用中性提亮 + 左侧强调线: 整行涂强调色会把下面紧邻的展开区压暗, 层级反而乱 */
.lt-row.open {
  background: var(--dcdr-hover);
  border-bottom-color: transparent;
  box-shadow: inset 2px 0 0 var(--dcdr-accent-line);
}
.lt-time { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.lt-turn { display: flex; align-items: center; gap: 4px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-soft); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lt-caret { width: 10px; height: 10px; flex: none; color: var(--dcdr-text-3); transition: transform 0.16s var(--dcdr-ease); }
.lt-caret.open { transform: rotate(90deg); color: var(--dcdr-accent-soft); }
.lt-msg { color: var(--dcdr-text-1); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.lt-num { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); text-align: right; white-space: nowrap; }
.lt-sep { font-style: normal; color: var(--dcdr-text-3); margin: 0 2px; }
.lt-state { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.4px; text-align: right; }
.lt-state.is-ok { color: var(--dcdr-success); }
.lt-state.is-warn { color: var(--dcdr-warning); }
.lt-state.is-err { color: var(--dcdr-danger); }
/* 来源徽标: 用描边而非实心, 避免和右侧的"状态"色块抢注意力 —— 它只是分类, 不是结论 */
.lt-src {
  display: inline-flex; align-items: center; justify-content: center;
  height: 18px; padding: 0 6px; border-radius: 4px;
  font-size: var(--dcdr-fs-2xs); font-family: var(--dcdr-font-mono); letter-spacing: 0.2px;
  border: 1px solid transparent; overflow: hidden; white-space: nowrap;
}
/* 用户对话不标色: 它是绝对多数, 每条都染色等于没有信息量 */
.lt-src.src-user { color: var(--dcdr-text-3); border-color: var(--dcdr-border); }
.lt-src.src-schedule { color: var(--dcdr-accent-soft); border-color: var(--dcdr-accent-soft); }
.lt-src.src-workflow { color: var(--dcdr-warning); border-color: var(--dcdr-warning); }

/* ===== 展开区 ===== */
.lt-detail {
  padding: 12px 14px 14px 14px; border-bottom: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface); display: flex; flex-direction: column; gap: 9px;
}
.ld-row { display: flex; gap: 10px; align-items: baseline; }
.ld-k { flex: none; width: 56px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.5px; color: var(--dcdr-text-3); }
.ld-chain { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); }
.ld-out {
  flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); line-height: 1.6;
  display: -webkit-box; -webkit-line-clamp: 3; line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden;
}
.ld-steps { display: flex; flex-direction: column; gap: 5px; margin-top: 2px; }
.ld-step { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; padding: 5px 9px; background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); border-radius: 6px; }
.step-src { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-2); background: color-mix(in srgb, var(--dcdr-accent-2) 12%, transparent); border-radius: 4px; padding: 0 5px; }
.step-model { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); }
.step-purpose { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); }
.step-meta, .step-cost { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.step-interrupted { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-warning); }
.ld-foot { display: flex; align-items: center; gap: 12px; margin-top: 2px; }
.ld-user { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.ld-detail-btn {
  margin-left: auto; height: 26px; padding: 0 12px; border-radius: 6px; cursor: pointer;
  font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent-soft);
  background: var(--dcdr-accent-wash); border: 1px solid var(--dcdr-accent-line);
  transition: border-color 0.15s var(--dcdr-ease);
}
.ld-detail-btn:hover { border-color: var(--dcdr-accent); }

.pager { flex: none; margin-top: 12px; display: flex; justify-content: center; }


</style>
