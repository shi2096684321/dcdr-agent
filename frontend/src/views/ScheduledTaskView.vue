<template>
  <div class="sched-mode">
    <!-- 左侧: 任务列表 -->
    <aside class="sidebar" :class="{collapsed: sidebarCollapsed}">
      <div class="sidebar-header">
        <button class="new-btn gradient-bg" @click="openCreateDialog">+ 新建定时任务</button>
        <button class="collapse-btn" @click="sidebarCollapsed = true" title="收起" aria-label="收起">«</button>
      </div>
      <div v-if="tasks.length" class="task-search">
        <el-input v-model="taskKeyword" size="small" placeholder="按名称 / cron / 专家筛选" clearable />
      </div>
      <div class="task-list">
        <div v-for="t in taskItems" :key="t.id"
             class="task-item" :class="{active: t.id === currentTaskId}"
             @click="selectTask(t.id)">
          <div class="task-icon">⏰</div>
          <div class="task-info">
            <div class="task-name">
              {{ t.name }}
              <el-tag v-if="!t.enabled" size="small" type="info" class="tag">停用</el-tag>
            </div>
            <div class="task-meta">
              <span class="cron" :title="t.cron">{{ cronText(t.cron) }}</span>
              <span>·</span>
              <span>{{ agentLabel(t) }}</span>
            </div>
            <div class="task-status">
              <el-tag v-if="t.lastStatus" size="small" :type="statusTagType(t.lastStatus)" class="tag">
                {{ statusLabel(t.lastStatus) }}
              </el-tag>
              <span v-if="t.nextRunAt" class="next-run">下次: {{ fmtDateTime(t.nextRunAt) }}</span>
            </div>
          </div>
        </div>
        <SkeletonState v-if="loading && !tasks.length" variant="list" :rows="4" />
        <ErrorState v-if="loadError" :message="loadError" @retry="loadTasks()" />
        <EmptyState v-else-if="!tasks.length && !loading" size="sm" icon="clock"
                    title="暂无定时任务" hint="点上方「新建定时任务」，选个专家和 cron 就能跑" />
        <EmptyState v-else-if="!taskItems.length" size="sm" icon="search"
                    title="没有匹配的任务" hint="换个关键字，或清空搜索看全部" />
      </div>
    </aside>
    <button v-if="sidebarCollapsed" class="sidebar-expand" @click="sidebarCollapsed = false">»</button>

    <!-- 右侧: 任务详情 -->
    <div class="task-main">
      <template v-if="currentTask">
        <div class="task-toolbar">
          <div class="task-toolbar-left">
            <h2>{{ currentTask.name }}</h2>
            <el-tag v-if="currentTask.enabled" size="small" type="success">启用中</el-tag>
            <el-tag v-else size="small" type="info">已停用</el-tag>
          </div>
          <div class="task-toolbar-right">
            <el-button type="primary" size="small" :loading="triggering" @click="triggerTask(false)">立即触发</el-button>
            <!-- 执行中的任务没有正文可看, 唯一能看到"它到底在干什么"的地方是那次执行的会话 -->
            <el-button size="small" :disabled="!conversationSessionId" @click="openConversation()">
              任务对话
            </el-button>
            <!-- 手动触发默认不推送(结果就在本页), 但"能不能收到推送"必须有个当场能验证的入口 -->
            <el-button v-if="currentTask.notifyEnabled" size="small" :loading="triggering"
                       @click="triggerTask(true)">执行并推送</el-button>
            <el-button size="small" @click="notifyConfigVisible = true">推送配置</el-button>
            <el-button v-if="currentTask.notifyEnabled" size="small" :loading="testingNotify" @click="testNotify">
              测试推送
            </el-button>
            <el-button v-if="currentTask.notifyEnabled" size="small" @click="openPreview">
              预览消息
            </el-button>
            <el-button size="small" @click="openEditDialog">编辑</el-button>
            <el-button type="danger" size="small" @click="removeTask">删除</el-button>
          </div>
        </div>

        <div class="task-detail">
          <div class="detail-row">
            <div class="detail-label">关联专家</div>
            <div class="detail-value">{{ agentLabel(currentTask) }}</div>
          </div>
          <div class="detail-row">
            <div class="detail-label">执行模型</div>
            <div class="detail-value">{{ modelLabel(currentTask.model) }}</div>
          </div>
          <div class="detail-row">
            <div class="detail-label">执行时间</div>
            <div class="detail-value">
              {{ cronText(currentTask.cron) }}
              <code class="cron-raw" :title="currentTask.cron">{{ currentTask.cron }}</code>
            </div>
          </div>
          <div class="detail-row">
            <div class="detail-label">提示词</div>
            <div class="detail-value pre">{{ currentTask.inputMessage || '(默认: 定时触发)' }}</div>
          </div>
          <div class="detail-row">
            <div class="detail-label">下次运行</div>
            <div class="detail-value">{{ currentTask.nextRunAt ? fmtDateTime(currentTask.nextRunAt) : '—' }}</div>
          </div>
          <div class="detail-row">
            <div class="detail-label">最近运行</div>
            <div class="detail-value">
              <span v-if="currentTask.lastRunAt">{{ fmtDateTime(currentTask.lastRunAt) }}</span>
              <el-tag v-if="currentTask.lastStatus" size="small" :type="statusTagType(currentTask.lastStatus)" style="margin-left:8px">
                {{ statusLabel(currentTask.lastStatus) }}
              </el-tag>
            </div>
          </div>
          <div class="detail-row" v-if="currentTask.lastError">
            <div class="detail-label">最近错误</div>
            <div class="detail-value error">{{ currentTask.lastError }}</div>
          </div>
          <div class="detail-row">
            <div class="detail-label">结果推送</div>
            <div class="detail-value">
              <template v-if="currentTask.notifyEnabled">
                <el-tag size="small" type="success">已开启</el-tag>
                <span class="notify-channel-name">{{ notifyChannelLabel(currentTask.notifyChannel) }}</span>
                <el-tag v-if="currentTask.notifyLastStatus" size="small"
                        :type="notifyTagType(currentTask.notifyLastStatus)" style="margin-left:8px">
                  {{ notifyStatusLabel(currentTask.notifyLastStatus) }}
                </el-tag>
                <span v-if="currentTask.notifyLastAt" class="notify-time">{{ fmtDateTime(currentTask.notifyLastAt) }}</span>
              </template>
              <el-tag v-else size="small" type="info">未开启</el-tag>
            </div>
          </div>
          <div class="detail-row" v-if="currentTask.notifyEnabled && currentTask.notifyLastError">
            <!-- skipped 与 failed 语义不同: 前者是"按规则没发"(节流/未开启), 前者红字会让人误以为推送坏了 -->
            <div class="detail-label">{{ currentTask.notifyLastStatus === 'failed' ? '推送失败原因' : '推送跳过原因' }}</div>
            <div class="detail-value" :class="currentTask.notifyLastStatus === 'failed' ? 'error' : 'muted'">
              {{ currentTask.notifyLastError }}
            </div>
          </div>
        </div>

        <!-- 触发结果 -->
        <div v-if="triggerResult" class="trigger-result">
          <div class="tr-head">
            <span>触发结果</span>
            <el-tag size="small" :type="statusTagType(triggerResult.status)">{{ statusLabel(triggerResult.status) }}</el-tag>
            <el-tag v-if="triggerResult.notifyStatus" size="small" :type="notifyTagType(triggerResult.notifyStatus)">
              {{ notifyStatusLabel(triggerResult.notifyStatus) }}
            </el-tag>
            <span v-if="triggerResult.durationMs" class="tr-meta">耗时 {{ fmtDuration(triggerResult.durationMs) }}</span>
            <el-button v-if="triggerResult.sessionId" link type="primary" size="small"
                       @click="openConversation(triggerResult.sessionId)">查看任务对话</el-button>
          </div>
          <!-- 未推送/推送失败必须写出来: 否则"执行成功但没收到消息"只能靠猜 -->
          <div v-if="triggerResult.notifyReason" class="tr-note" :class="{ warn: triggerResult.notifyStatus === 'failed' }">
            {{ triggerResult.notifyReason }}
          </div>
          <pre class="tr-output">{{ triggerResult.output || triggerResult.error || '(无输出)' }}</pre>
        </div>

        <!-- 执行历史 -->
        <div class="run-history">
          <div class="rh-head">
            <span>执行历史</span>
            <div class="rh-actions">
              <span v-if="runs.length" class="rh-count">最近 {{ runs.length }} 条</span>
              <el-button link type="primary" size="small" @click="loadRuns">刷新</el-button>
            </div>
          </div>
          <div v-if="runsLoading" class="rh-empty">加载中…</div>
          <div v-else-if="!runs.length" class="rh-empty">
            暂无执行记录（定时触发或手动触发后产生）
          </div>
          <div v-else class="rh-list">
            <div v-for="r in runs" :key="r.id" class="rh-item" @click="openRun(r)">
              <el-tag size="small" :type="statusTagType(r.status)">{{ statusLabel(r.status) }}</el-tag>
              <span class="rh-time">{{ fmtDateTime(r.startedAt) }}</span>
              <span class="rh-dur">{{ r.status === 'running' ? runningElapsed(r) : fmtDuration(r.durationMs) }}</span>
              <span class="rh-preview" :class="{ 'rh-running-text': r.status === 'running' }">{{ runPreview(r) }}</span>
              <!-- 执行中的记录没有正文, 正文在会话里; 单独给个入口, 不要逼用户先点开空详情 -->
              <a v-if="r.sessionId" class="rh-run-link" @click.stop="openConversation(r.sessionId)">对话</a>
            </div>
          </div>
        </div>
      </template>
      <EmptyState v-else class="empty-detail" size="lg" icon="clock"
                  title="还没有选中任务"
                  hint="从左侧选一个看执行记录与推送配置，或新建一个定时任务" />
    </div>

    <!-- 创建/编辑对话框 -->
    <el-dialog v-model="dialogVisible" :title="editing ? '编辑定时任务' : '新建定时任务'"
               class="task-edit-dialog" width="min(920px, 94vw)" top="5vh"
               :close-on-click-modal="false" @closed="resetForm">
      <el-form :model="form" label-width="100px">
        <el-form-item label="名称" required>
          <el-input v-model="form.name" placeholder="如: 每日晨报" maxlength="100" />
        </el-form-item>
        <el-form-item label="关联专家">
          <el-select v-model="form.agentId" placeholder="可选: 留空则用默认助手执行" filterable clearable style="width:100%">
            <el-option v-for="a in agents" :key="a.id" :label="a.name + (a.isTemplate ? ' (模板)' : '')" :value="a.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="执行模型">
          <el-select v-model="form.model" clearable filterable
                     placeholder="可选: 留空则用专家配置的模型 / 平台默认" style="width:100%">
            <el-option-group label="平台模型">
              <el-option v-for="m in platformChatModels" :key="m.name" :label="m.label" :value="m.name" />
            </el-option-group>
            <el-option-group v-if="customChatModels.length" label="我的自定义模型">
              <el-option v-for="m in customChatModels" :key="m.name" :label="m.label" :value="m.name" />
            </el-option-group>
          </el-select>
          <div class="notify-hint">指定后优先级最高：即使专家配置了别的模型，也按这里执行。</div>
        </el-form-item>
        <el-form-item label="执行时间" required>
          <div class="sched-config">
            <el-select v-model="form.scheduleType" style="width:128px">
              <el-option v-for="o in scheduleTypes" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <el-select v-if="form.scheduleType === 'weekly'" v-model="form.weekday" style="width:96px">
              <el-option v-for="d in weekdays" :key="d.value" :label="d.label" :value="d.value" />
            </el-select>
            <el-select v-if="form.scheduleType === 'monthly'" v-model="form.monthDay" style="width:104px">
              <el-option v-for="d in 31" :key="d" :label="d + ' 日'" :value="d" />
            </el-select>
            <el-time-select v-if="needTimeOfDay" v-model="form.timeOfDay" start="00:00" step="00:05" end="23:55"
                            placeholder="时间" style="width:118px" />
            <template v-if="form.scheduleType === 'hourly'">
              <span class="sched-word">第</span>
              <el-input-number v-model="form.minuteOfHour" :min="0" :max="59" controls-position="right" style="width:92px" />
              <span class="sched-word">分</span>
            </template>
            <template v-if="form.scheduleType === 'minutes'">
              <span class="sched-word">每</span>
              <el-input-number v-model="form.intervalMinutes" :min="1" :max="59" controls-position="right" style="width:92px" />
              <span class="sched-word">分钟</span>
            </template>
          </div>
          <el-input v-if="form.scheduleType === 'custom'" v-model="form.cron"
                    placeholder="Spring 6 字段: 秒 分 时 日 月 周 (如: 0 0 9 * * *)" style="margin-top:8px" />
          <div class="cron-presets" v-if="form.scheduleType === 'custom'">
            <el-button v-for="p in cronPresets" :key="p.value" link type="primary" @click="form.cron = p.value">
              {{ p.label }}
            </el-button>
          </div>
          <div class="cron-hint">
            {{ cronText(effectiveCron) }}<template v-if="form.scheduleType === 'custom'"> · {{ effectiveCron }}</template>
          </div>
        </el-form-item>
        <el-form-item label="提示词">
          <!-- 任务提示词常有一整段检索条件与输出格式, 3 行编辑等于盲改:
               默认给 10 行, 随内容最高长到 18 行, 仍可手动拖拽调整 -->
          <el-input v-model="form.inputMessage" type="textarea" resize="vertical"
                    :autosize="{ minRows: 10, maxRows: 18 }"
                    placeholder="每次触发时发给模型的提示词 (留空则用 '(定时触发)')" />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
        <el-form-item label="结果推送">
          <div class="notify-row">
            <el-switch v-model="form.notifyEnabled" />
            <el-select v-if="form.notifyEnabled" v-model="form.notifyChannel" size="small"
                       placeholder="跟随默认渠道" clearable style="width:220px">
              <el-option v-for="c in notifyChannels" :key="c.value"
                         :label="c.label + (c.configured ? '' : ' (未配置)')"
                         :value="c.value" />
            </el-select>
          </div>
          <div class="notify-hint">
            执行完成后把结果推到<i>你自己的</i>机器人：企业微信（经「微信插件」可在个人微信收到）或钉钉。
            失败消息必定推送；成功消息同一任务在节流窗口内最多一条，避免刷屏。
            <el-button link type="primary" size="small" @click="notifyConfigVisible = true">
              去配置推送渠道
            </el-button>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">确定</el-button>
      </template>
    </el-dialog>

    <!-- 消息模板预览：用示例数据渲染，不发送 -->
    <el-dialog v-model="previewVisible" title="消息预览" width="680px">
      <div v-if="previewData">
        <div class="preview-meta">
          渠道：{{ previewData.channelLabel }} · 单条上限
          {{ previewData.maxSize }} {{ previewData.unit === 'BYTES' ? '字节' : '字符' }}
        </div>
        <el-tabs v-model="previewTab">
          <el-tab-pane label="执行成功" name="success">
            <pre class="preview-pre">{{ previewData.successContent }}</pre>
          </el-tab-pane>
          <el-tab-pane label="执行失败" name="failure">
            <pre class="preview-pre">{{ previewData.failureContent }}</pre>
          </el-tab-pane>
        </el-tabs>
        <div class="preview-hint">
          这是发给机器人的原始文本（markdown 源码），实际排版以群内渲染结果为准。
        </div>
      </div>
      <div v-else class="preview-loading">加载中…</div>
      <template #footer>
        <el-button @click="previewVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- 执行历史详情 -->
    <el-dialog v-model="runVisible" title="执行详情" width="720px">
      <div v-if="runDetail">
        <div class="preview-meta">
          <el-tag size="small" :type="statusTagType(runDetail.status)">{{ statusLabel(runDetail.status) }}</el-tag>
          <span class="rh-time">{{ fmtDateTime(runDetail.startedAt) }}</span>
          <span class="rh-dur">
            {{ runDetail.status === 'running' ? runningElapsed(runDetail) : fmtDuration(runDetail.durationMs) }}
          </span>
          <a v-if="runDetail.shareUrl" :href="runDetail.shareUrl" target="_blank" rel="noopener" class="rh-link">
            分享页
          </a>
        </div>
        <!-- 执行中的记录没有正文: 与其显示一个空白框, 不如直接把人送到会话里 -->
        <div v-if="runDetail.status === 'running'" class="run-running">
          <span class="running-dot"></span>
          <span>Agent 正在执行，结果尚未回写。执行过程可以在「任务对话」里看到。</span>
          <el-button v-if="runDetail.sessionId" link type="primary" size="small"
                     @click="openConversation(runDetail.sessionId)">查看任务对话</el-button>
        </div>
        <pre v-else class="preview-pre">{{ runDetail.output || runDetail.error || '(无输出)' }}</pre>
      </div>
      <div v-else class="preview-loading">加载中…</div>
      <template #footer>
        <el-button @click="runVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <!-- V3.3 个人推送渠道配置: 与任务解耦, 配一次所有任务共用 -->
    <NotifyConfigDialog v-model="notifyConfigVisible" @saved="loadNotifyConfigs" />
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import { usePolling } from '@/composables/usePolling'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getScheduledTasks, createScheduledTask, updateScheduledTask, deleteScheduledTask, triggerScheduledTask,
  testScheduledTaskNotify, previewScheduledTaskNotify, getScheduledTaskRuns, getScheduledTaskRun,
  getAgents, getNotifyConfigs, extractMessage
} from '@/api'
import NotifyConfigDialog from '@/components/NotifyConfigDialog.vue'
import { useModelStore } from '@/stores/model'
import ErrorState from '@/components/ErrorState.vue'
import SkeletonState from '@/components/SkeletonState.vue'
import { useLoadError } from '@/composables/useLoadError'
import { useListQuery } from '@/composables/useListQuery'
import EmptyState from '@/components/EmptyState.vue'
import { fmtDateTime, fmtDuration } from '@/utils/format'

/**
 * 执行中的任务没有正文, 唯一能看到它在干什么的地方是那次执行的会话 ——
 * 交给容器切到「任务对话」页(本页与它同在自动化工作台里, 不需要跨页跳转)
 */
const emit = defineEmits(['open-conversation'])

const loading = ref(false)
const { loadError, loadOk, loadFail } = useLoadError()
const tasks = ref([])

// 侧栏搜索：任务数量不大但名字难记（多为「每日 X」「每周 Y」），按名称 / cron / 专家名都能找
// 侧栏本身是滚动列表，不做分页 —— 用 filtered 而不是 items
const { keyword: taskKeyword, filtered: taskItems } = useListQuery(tasks, {
  search: (t) => [t.name, t.cron, agentLabel(t)]
})
const currentTaskId = ref('')
const currentTask = computed(() => tasks.value.find(t => t.id === currentTaskId.value) || null)
const sidebarCollapsed = ref(false)

const agents = ref([])

const triggering = ref(false)
const triggerResult = ref(null)
const testingNotify = ref(false)
const previewVisible = ref(false)
const previewData = ref(null)
const previewTab = ref('success')

// 执行历史
const runs = ref([])
const runsLoading = ref(false)
const runVisible = ref(false)
const runDetail = ref(null)

/**
 * 执行中的本地计时 + 轮询 (V3.3 补丁)。
 * <p>
 * 「已运行 X 分 Y 秒」由前端每秒自己算, 不靠后端回写 durationMs —— 否则要么后端每秒写一次库,
 * 要么界面上的数字 3 秒一跳。轮询只在确实有执行中的记录时进行, 跑完自动停下。
 */
const clock = ref(Date.now())

const hasRunning = computed(() =>
  runs.value.some((r) => r.status === 'running')
  // 其他任务在跑时列表也要跟着翻牌, 但 2 小时还停在 running 的多半是实例中途没了, 不再轮询
  || tasks.value.some((t) => t.lastStatus === 'running' && !isStale(t.lastRunAt)))

/** 任务对话的目标会话: 优先正在执行的那条; 没有执行中的就取最近一次留下会话的执行 */
const conversationSessionId = computed(() => {
  const running = runs.value.find((r) => r.status === 'running' && r.sessionId)
  if (running) return running.sessionId
  const latest = runs.value.find((r) => r.sessionId)
  return latest ? latest.sessionId : ''
})

const dialogVisible = ref(false)
const editing = ref(false)
const saving = ref(false)

const DEFAULT_TIME = '09:00'
// scheduleType 是"给人看"的选项, 真正存库的仍是 cron(兼容存量任务与内部调度)
const form = reactive({
  id: '', name: '', agentId: '', model: '',
  scheduleType: 'daily', timeOfDay: DEFAULT_TIME, weekday: 'MON', monthDay: 1,
  minuteOfHour: 0, intervalMinutes: 30,
  cron: '', inputMessage: '', enabled: true, notifyEnabled: false, notifyChannel: ''
})

const modelStore = useModelStore()

// ===== V3.3 用户级推送配置 =====
const notifyConfigVisible = ref(false)
const notifyConfigs = ref([])

/**
 * 渠道清单唯一来源是后端 /api/notify-config。
 * 前端再维护一份常量, 新增渠道时必然漏改一处, 表现为"能配不能选"或"选了发不出去"。
 */
const notifyChannels = computed(() =>
  notifyConfigs.value.map((c) => ({
    value: c.channel,
    label: c.channelLabel,
    configured: c.configured && c.enabled
  })))

async function loadNotifyConfigs() {
  try {
    notifyConfigs.value = await getNotifyConfigs()
  } catch (e) {
    // 静默失败会让下拉整体变成"(未配置)", 看起来像"配置丢了", 必须提示
    console.warn('[ScheduledTaskView] 加载推送配置失败:', e)
    ElMessage.warning('推送配置加载失败，渠道列表可能不完整')
  }
}

// ===== 执行时间: 可读选项 → cron =====
const scheduleTypes = [
  { value: 'daily', label: '每天' },
  { value: 'workdays', label: '工作日' },
  { value: 'weekly', label: '每周' },
  { value: 'monthly', label: '每月' },
  { value: 'hourly', label: '每小时' },
  { value: 'minutes', label: '按分钟间隔' },
  { value: 'custom', label: '自定义 Cron' }
]
const weekdays = [
  { value: 'MON', label: '周一' },
  { value: 'TUE', label: '周二' },
  { value: 'WED', label: '周三' },
  { value: 'THU', label: '周四' },
  { value: 'FRI', label: '周五' },
  { value: 'SAT', label: '周六' },
  { value: 'SUN', label: '周日' }
]
const WEEK_LABEL = Object.fromEntries(weekdays.map((d) => [d.value, d.label]))

// Spring cron 的星期字段同时接受名称(MON)和数字(0/7=周日, 1=周一), 展示与回填都要认
const DAY_NAMES = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT']

function normalizeWeek(w) {
  const s = String(w || '').toUpperCase()
  return /^[0-7]$/.test(s) ? DAY_NAMES[Number(s) % 7] : s
}

/** 哪些类型需要"几点几分" */
const needTimeOfDay = computed(() =>
  ['daily', 'workdays', 'weekly', 'monthly'].includes(form.scheduleType))

/** 由可读选项拼出的 cron; 自定义模式直接用用户填的 */
const effectiveCron = computed(() => {
  const [h, m] = String(form.timeOfDay || DEFAULT_TIME).split(':').map(Number)
  switch (form.scheduleType) {
    case 'daily': return `0 ${m} ${h} * * *`
    case 'workdays': return `0 ${m} ${h} * * MON-FRI`
    case 'weekly': return `0 ${m} ${h} * * ${form.weekday}`
    case 'monthly': return `0 ${m} ${h} ${form.monthDay} * *`
    case 'hourly': return `0 ${form.minuteOfHour} * * * *`
    case 'minutes': return `0 0/${Math.min(59, Math.max(1, form.intervalMinutes || 1))} * * * *`
    default: return (form.cron || '').trim()
  }
})

// ===== 模型 =====
const platformChatModels = computed(() =>
  modelStore.chatModels.filter((m) => !String(m.name).startsWith('custom:')))
const customChatModels = computed(() =>
  modelStore.chatModels.filter((m) => String(m.name).startsWith('custom:')))

function modelLabel(name) {
  if (!name) return '跟随专家/平台默认'
  // 统一走 store.labelOf: 自定义模型是 custom:<uuid>, 查不到时也不能把 UUID 直接摆到界面上
  return modelStore?.labelOf ? modelStore.labelOf(name) : name
}

// 常用 cron 预设
const cronPresets = [
  { label: '每分钟', value: '0 * * * * *' },
  { label: '每小时', value: '0 0 * * * *' },
  { label: '每天 9:00', value: '0 0 9 * * *' },
  { label: '每天 0:00', value: '0 0 0 * * *' },
  { label: '工作日 9:00', value: '0 0 9 * * MON-FRI' },
  { label: '每周一 9:00', value: '0 0 9 * * MON' }
]

function statusTagType(s) {
  if (s === 'success') return 'success'
  if (s === 'failed') return 'danger'
  if (s === 'running') return 'warning'
  return 'info'
}
function statusLabel(s) {
  // 统一的叫法是「执行中」: 页面上所有"在跑"的地方(任务卡 / 执行历史 / 详情)用同一个词
  return ({ success: '成功', failed: '失败', running: '执行中' })[s] || s
}

/** 执行中记录已运行的时长(本地时钟驱动, 每秒重算) */
function runningElapsed(r) {
  return fmtDuration(elapsedMs(r))
}

function elapsedMs(r) {
  if (!r || !r.startedAt) return 0
  const start = new Date(r.startedAt).getTime()
  if (Number.isNaN(start)) return 0
  return Math.max(0, clock.value - start)
}

/**
 * 超过 2 小时还停在 running 的判定。
 * <p>实例中途被杀 / 重启时记录会永远停在 running（没有心跳列可判活）, 与其让用户一直等,
 * 不如在前端把它标成"可能已中断" —— 只改展示, 不回写数据, 免得把另一实例正在跑的任务误判成失败。
 */
const STALE_MS = 2 * 60 * 60 * 1000
function isStale(iso) {
  if (!iso) return false
  const t = new Date(iso).getTime()
  return !Number.isNaN(t) && clock.value - t > STALE_MS
}

/** 执行中没有 preview(正文要等结束才有), 这里给一句"去哪看"的指引 */
function runPreview(r) {
  if (r.status !== 'running') return r.preview || r.error || '(无输出)'
  return elapsedMs(r) > STALE_MS ? '执行中（已超过 2 小时，可能已中断）' : '执行中，点右侧「对话」看实时进展'
}

/** 跳到「自动化 → 任务对话」并选中这次执行的会话 */
function openConversation(sessionId) {
  const sid = sessionId || conversationSessionId.value
  if (!sid) {
    ElMessage.warning('这次执行没有留下会话，无法查看任务对话')
    return
  }
  emit('open-conversation', sid)
}
// 关联专家可选: 未关联时用默认助手执行
function agentLabel(t) {
  return t.agentName || t.agentId || '默认助手（未关联）'
}
function notifyChannelLabel(code) {
  if (!code) return '跟随默认渠道'
  const hit = notifyChannels.value.find((c) => c.value === code)
  return hit ? hit.label : code
}
function notifyStatusLabel(s) {
  // skipped 不是故障: 总开关关闭 / 触发节流都会走到这里, 单独一种配色避免误判为失败
  return ({ success: '推送成功', failed: '推送失败', skipped: '已跳过' })[s] || s
}
function notifyTagType(s) {
  if (s === 'success') return 'success'
  if (s === 'failed') return 'danger'
  return 'info'
}
/**
 * cron → 人话。只覆盖平台自己生成的几种形态 (列表/详情展示用),
 * 其它一律回落成 "自定义 (原始 cron)", 绝不猜错时间点。
 */
function cronText(cron) {
  const p = String(cron || '').trim().split(/\s+/)
  if (p.length !== 6) return '自定义时间'
  const [s, m, h, d, mo, w] = p
  const week = normalizeWeek(w)
  const star = week === '*' || week === '?'
  const hhmm = (h, m) => `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
  if (s !== '0') return `自定义 (${cron})`
  if (h === '*' && m === '*' && d === '*' && mo === '*' && star) return '每分钟'
  if (h === '*' && /^\d+$/.test(m) && d === '*' && mo === '*' && star) return `每小时第 ${m} 分`
  const everyN = /^(?:\*|0)\/(\d+)$/.exec(m)
  if (h === '*' && everyN && d === '*' && mo === '*' && star) return `每 ${everyN[1]} 分钟`
  if (/^\d+$/.test(h) && /^\d+$/.test(m) && mo === '*') {
    const t = hhmm(h, m)
    if (d === '*' && star) return `每天 ${t}`
    if (d === '*' && week === 'MON-FRI') return `工作日 ${t}`
    if (d === '*' && WEEK_LABEL[week]) return `每${WEEK_LABEL[week]} ${t}`
    if (/^\d+$/.test(d) && star) return `每月 ${d} 日 ${t}`
  }
  return `自定义 (${cron})`
}

/** cron → 表单选项 (编辑存量任务时用); 认不出来就落到"自定义", 原样保留 */
function parseCronToForm(cron) {
  form.timeOfDay = DEFAULT_TIME
  form.weekday = 'MON'
  form.monthDay = 1
  form.minuteOfHour = 0
  form.intervalMinutes = 30
  form.cron = cron || ''
  const p = String(cron || '').trim().split(/\s+/)
  if (p.length !== 6) { form.scheduleType = 'custom'; return }
  const [s, m, h, d, mo, w] = p
  const week = normalizeWeek(w)
  const star = week === '*' || week === '?'
  if (s === '0' && /^\d+$/.test(m) && /^\d+$/.test(h) && mo === '*') {
    const time = `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
    if (d === '*' && star) { form.scheduleType = 'daily'; form.timeOfDay = time; return }
    if (d === '*' && week === 'MON-FRI') { form.scheduleType = 'workdays'; form.timeOfDay = time; return }
    if (d === '*' && WEEK_LABEL[week]) {
      form.scheduleType = 'weekly'; form.weekday = week; form.timeOfDay = time; return
    }
    if (/^\d+$/.test(d) && star) {
      form.scheduleType = 'monthly'; form.monthDay = Number(d); form.timeOfDay = time; return
    }
  }
  if (s === '0' && h === '*' && /^\d+$/.test(m) && d === '*' && mo === '*' && star) {
    form.scheduleType = 'hourly'; form.minuteOfHour = Number(m); return
  }
  const everyN = /^(?:\*|0)\/(\d+)$/.exec(m)
  if (s === '0' && h === '*' && everyN && d === '*' && mo === '*' && star) {
    form.scheduleType = 'minutes'; form.intervalMinutes = Number(everyN[1]); return
  }
  form.scheduleType = 'custom'
}

/**
 * @param {boolean} silent 轮询用的静默刷新: 不走 loading 态, 否则执行中每 3 秒闪一次"加载中…"
 */
async function loadTasks(silent = false) {
  if (!silent) loading.value = true
  try {
    tasks.value = await getScheduledTasks()
    if (!silent) loadOk()
    if (!currentTaskId.value && tasks.value.length) {
      currentTaskId.value = tasks.value[0].id
    }
  } catch (e) {
    // 静默刷新失败不打扰用户: 下一轮还会再来。只有首次加载 / 手动刷新失败且列表为空时才置失败态
    if (silent && tasks.value.length) return
    loadFail(e, '加载定时任务列表失败', !silent && tasks.value.length > 0)
  } finally {
    if (!silent) loading.value = false
  }
}

async function loadAgents() {
  try {
    agents.value = await getAgents()
  } catch (e) {
    console.warn('[ScheduledTaskView] 加载 Agent 列表失败:', e)
  }
}

function selectTask(id) {
  currentTaskId.value = id
  triggerResult.value = null
  runs.value = []
  loadRuns()
}

function openCreateDialog() {
  editing.value = false
  resetForm()
  dialogVisible.value = true
}

function openEditDialog() {
  if (!currentTask.value) return
  editing.value = true
  const t = currentTask.value
  form.id = t.id
  form.name = t.name
  form.agentId = t.agentId || ''
  form.model = t.model || ''
  parseCronToForm(t.cron)
  form.inputMessage = t.inputMessage || ''
  form.enabled = t.enabled
  form.notifyEnabled = !!t.notifyEnabled
  form.notifyChannel = t.notifyChannel || ''
  dialogVisible.value = true
}

function resetForm() {
  form.id = ''
  form.name = ''
  form.agentId = ''
  form.model = ''
  form.scheduleType = 'daily'
  form.timeOfDay = DEFAULT_TIME
  form.weekday = 'MON'
  form.monthDay = 1
  form.minuteOfHour = 0
  form.intervalMinutes = 30
  form.cron = ''
  form.inputMessage = ''
  form.enabled = true
  form.notifyEnabled = false
  form.notifyChannel = ''
}

async function submitForm() {
  if (!form.name || !form.name.trim()) { ElMessage.warning('请填写任务名称'); return }
  const cron = effectiveCron.value
  if (!cron) { ElMessage.warning('请填写 Cron 表达式'); return }
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      agentId: form.agentId || null,
      model: form.model || null,
      cron,
      inputMessage: form.inputMessage || null,
      enabled: form.enabled,
      notifyEnabled: form.notifyEnabled,
      notifyChannel: form.notifyChannel || null
    }
    if (editing.value) {
      await updateScheduledTask(form.id, payload)
      ElMessage.success('任务已更新')
    } else {
      const created = await createScheduledTask(payload)
      ElMessage.success('任务已创建')
      currentTaskId.value = created.id
    }
    dialogVisible.value = false
    await loadTasks()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存失败')
  } finally {
    saving.value = false
  }
}

async function removeTask() {
  if (!currentTask.value) return
  try {
    await ElMessageBox.confirm(`确定删除任务 "${currentTask.value.name}" 吗?`, '提示', { type: 'warning' })
    await deleteScheduledTask(currentTask.value.id)
    ElMessage.success('已删除')
    if (currentTaskId.value === currentTask.value.id) currentTaskId.value = ''
    await loadTasks()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error(extractMessage(e) || '删除失败')
  }
}

async function triggerTask(notify = false) {
  if (!currentTask.value) return
  triggering.value = true
  triggerResult.value = null
  try {
    triggerResult.value = await triggerScheduledTask(currentTask.value.id, null, notify)
    const r = triggerResult.value
    if (notify) {
      // 推送结果当场回显: 这是用户点「执行并推送」唯一想知道的事
      if (r && r.notifyStatus === 'success') {
        ElMessage.success('执行完成，已推送到' + notifyChannelLabel(currentTask.value.notifyChannel))
      } else if (r && r.notifyStatus === 'failed') {
        ElMessage.error('执行完成，但推送失败：' + (r.notifyReason || '未知原因'))
      } else {
        ElMessage.warning('执行完成，但未推送：' + ((r && r.notifyReason) || '未开启结果推送'))
      }
    } else {
      ElMessage.success('触发完成')
    }
    // 刷新列表以获取最新状态, 并重新拉历史（手动触发也会落一条执行记录）
    await loadTasks()
    await loadRuns()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '触发失败')
  } finally {
    triggering.value = false
  }
}

async function testNotify() {
  if (!currentTask.value) return
  testingNotify.value = true
  try {
    const r = await testScheduledTaskNotify(currentTask.value.id)
    if (r && r.success) {
      // 渠道名从任务配置取: 写死"企业微信"的话, 钉钉用户会去企微里找一条永远不会有的消息
      ElMessage.success('测试推送已发出（' + notifyChannelLabel(currentTask.value.notifyChannel) + '），请查看对应群消息')
    } else {
      // skipped 也走这里: 总开关没开时用户需要知道"不是网络问题, 是配置没开"
      ElMessage.error((r && (r.error || r.reason)) || '推送未成功')
    }
  } catch (e) {
    ElMessage.error(extractMessage(e) || '推送失败')
  } finally {
    testingNotify.value = false
  }
}

async function openPreview() {
  if (!currentTask.value) return
  previewVisible.value = true
  previewData.value = null
  previewTab.value = 'success'
  try {
    // 传任务的渠道；任务没选则传 null，由后端回退全局默认
    previewData.value = await previewScheduledTaskNotify(
      currentTask.value.id, currentTask.value.notifyChannel || null)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '预览失败')
    previewVisible.value = false
  }
}

async function loadRuns(silent = false) {
  if (!currentTask.value) return
  if (!silent) runsLoading.value = true
  try {
    runs.value = await getScheduledTaskRuns(currentTask.value.id, 20)
  } catch (e) {
    // 历史是辅助信息，失败不该打断主流程
    console.warn('[ScheduledTaskView] 加载执行历史失败:', e)
    if (!silent) runs.value = []
  } finally {
    if (!silent) runsLoading.value = false
  }
}

/**
 * 执行中的静默刷新 (V3.3 补丁)。
 * <p>
 * 只做两件必要的事: 让 running 行翻成结果、让任务卡的状态跟着变。顺带把开着的执行详情
 * 一起刷新 —— 否则用户盯着"执行中"的弹窗, 结果出来了也不会自己出现。
 */
async function refreshWhileRunning() {
  await Promise.all([loadTasks(true), loadRuns(true)])
  if (runVisible.value && runDetail.value && runDetail.value.status === 'running'
      && currentTask.value) {
    try {
      runDetail.value = await getScheduledTaskRun(currentTask.value.id, runDetail.value.id)
    } catch (e) {
      // 记录可能在这期间被保留策略清掉了; 关掉弹窗比留一个空壳更诚实
      console.warn('[ScheduledTaskView] 刷新执行详情失败:', e)
      runVisible.value = false
      runDetail.value = null
    }
  }
}

async function openRun(r) {
  if (!currentTask.value) return
  runVisible.value = true
  runDetail.value = null
  try {
    runDetail.value = await getScheduledTaskRun(currentTask.value.id, r.id)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '加载执行详情失败')
    runVisible.value = false
  }
}


onMounted(async () => {
  await loadTasks()
  loadAgents()
  loadRuns()
  loadNotifyConfigs()
  // 模型列表用于"执行模型"下拉; store 内部幂等, 重复调用不会重复请求
  modelStore.loadModels().catch(() => {})
})

// 两个定时器都走 usePolling: 标签页隐藏时停, 回来再续(见 usePolling.js)。
// 每秒一次: 驱动执行中记录的"已运行 X 分 Y 秒"(纯本地计算, 不打后端);
// 没有执行中的任务时每分钟才改一次 clock(isStale 的「可能已中断」判定仍会按时翻牌),
// 避免整页每秒无意义重渲染
usePolling(() => {
  const now = Date.now()
  if (hasRunning.value || now - clock.value >= 60000) clock.value = now
}, 1000)
// 每 3 秒看一眼: 只有在跑的时候才真的发请求, 空闲时什么都不做
usePolling(() => { if (hasRunning.value) return refreshWhileRunning() }, 3000, { immediate: false })
</script>

<style scoped>
.sched-mode { flex: 1; display: flex; overflow: hidden; }
.sidebar { width: 280px; background: var(--dcdr-bg-subtle); border-right: 1px solid var(--dcdr-border); display: flex; flex-direction: column; transition: width 0.2s; }
.sidebar.collapsed { width: 0; overflow: hidden; }
.sidebar-expand { position: absolute; left: 0; top: 56px; width: 20px; height: 40px; background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-left: none; border-radius: 0 6px 6px 0; cursor: pointer; z-index: 10; }
.sidebar-header { padding: 12px; display: flex; gap: 8px; align-items: center; }
.task-search { padding: 0 12px 8px; }
.new-btn { flex: 1; padding: 8px 12px; border: none; border-radius: 8px; color: #fff; font-size: var(--dcdr-fs-sm); cursor: pointer; }
.collapse-btn { width: 28px; height: 32px; border: 1px solid var(--dcdr-border); background: var(--dcdr-surface); border-radius: 6px; cursor: pointer; color: var(--dcdr-text-3); }
.task-list { flex: 1; overflow-y: auto; padding: 0 8px 12px; }
.task-item { display: flex; gap: 10px; padding: 10px; border-radius: 8px; cursor: pointer; margin-bottom: 4px; }
.task-item:hover { background: var(--dcdr-bg); }
.task-item.active { background: linear-gradient(135deg, var(--dcdr-accent-wash) 0%, var(--dcdr-accent-wash) 100%); }
.task-icon { width: 32px; height: 32px; border-radius: 8px; background: var(--dcdr-bg); display: flex; align-items: center; justify-content: center; font-size: var(--dcdr-fs-lg); flex-shrink: 0; }
.task-info { flex: 1; min-width: 0; }
.task-name { font-size: var(--dcdr-fs-sm); font-weight: 500; color: var(--dcdr-text-1); display: flex; align-items: center; gap: 4px; }
.task-name .tag { transform: scale(0.85); }
.task-meta { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin-top: 2px; display: flex; gap: 4px; }
.task-meta .cron { font-family: monospace; }
.task-status { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin-top: 4px; display: flex; align-items: center; gap: 6px; }
.next-run { }
.empty-tip { text-align: center; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); padding: 40px 12px; line-height: 1.8; }

.task-main { flex: 1; display: flex; flex-direction: column; overflow: hidden; background: var(--dcdr-surface); padding: var(--dcdr-space-4) var(--dcdr-space-7) var(--dcdr-space-7); }
.task-toolbar { display: flex; align-items: center; justify-content: space-between; padding-bottom: var(--dcdr-space-4); border-bottom: 1px solid var(--dcdr-border); }
.task-toolbar-left { display: flex; align-items: center; gap: var(--dcdr-space-2); }
.task-toolbar-left h2 { margin: 0; font-size: var(--dcdr-fs-lg); font-weight: 600; line-height: 1.3; }
.task-toolbar-right { display: flex; gap: var(--dcdr-space-2); }

.task-detail { padding: 16px 0; }
.detail-row { display: flex; padding: 10px 0; border-bottom: 1px dashed var(--dcdr-border); }
.detail-label { width: 100px; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); flex-shrink: 0; }
.detail-value { flex: 1; color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm); }
.detail-value.pre { white-space: pre-wrap; word-break: break-word; }
.detail-value code { background: var(--dcdr-bg-subtle); padding: 2px 6px; border-radius: 4px; font-family: monospace; }
.detail-value.error { color: var(--dcdr-danger); }
/* skipped 的原因不是故障: 与 failed 用同一种红色会让人以为推送坏了 */
.detail-value.muted { color: var(--dcdr-text-3); }
.cron-hint { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); margin-top: 4px; }
.cron-raw { margin-left: 10px; background: var(--dcdr-bg-subtle); padding: 1px 6px; border-radius: 4px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
/* 执行时间的可读配置行 */
.sched-config { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; width: 100%; }
.sched-word { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }

.trigger-result { margin-top: 16px; background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); border-radius: 8px; padding: 12px 14px; }
.tr-head { display: flex; align-items: center; gap: 8px; margin-bottom: 8px; font-size: var(--dcdr-fs-sm); font-weight: 500; }
.tr-meta { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); font-weight: 400; }
/* 未推送/推送失败的原因: 单独一行, 不要塞进正文里被长输出淹没 */
.tr-note { margin-bottom: 8px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.tr-note.warn { color: var(--dcdr-danger); }
.tr-output { background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-radius: 4px; padding: 8px; white-space: pre-wrap; word-break: break-word; font-family: inherit; font-size: var(--dcdr-fs-xs); max-height: 240px; overflow-y: auto; margin: 0; }

/* 空态外观交给 EmptyState，这里只负责占满右侧内容区 */
.empty-detail { flex: 1; }

.cron-presets { margin-top: 6px; display: flex; flex-wrap: wrap; gap: 4px; }

/* V3.3 结果推送 */
.notify-row { display: flex; align-items: center; gap: 10px; }
.notify-hint { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); line-height: 1.6; margin-top: 4px; }
.notify-channel-name { margin-left: 8px; color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); }
.notify-time { margin-left: 8px; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); }

/* 消息预览 */
.preview-meta { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); margin-bottom: 10px; }
.preview-pre { background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); border-radius: 6px; padding: 10px 12px; white-space: pre-wrap; word-break: break-word; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: var(--dcdr-fs-xs); line-height: 1.6; max-height: 320px; overflow-y: auto; margin: 0; }
.preview-hint { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); margin-top: 10px; line-height: 1.6; }
.preview-loading { padding: 40px; text-align: center; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); }

/* 执行历史 */
.run-history { margin-top: 20px; }
.rh-head { display: flex; align-items: center; justify-content: space-between; padding-bottom: 8px; border-bottom: 1px solid var(--dcdr-border); font-size: var(--dcdr-fs-sm); font-weight: 500; color: var(--dcdr-text-1); }
.rh-actions { display: flex; align-items: center; gap: 8px; }
.rh-count { font-size: var(--dcdr-fs-xs); font-weight: 400; color: var(--dcdr-text-3); }
.rh-empty { padding: 20px 0; text-align: center; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); }
.rh-list { max-height: 260px; overflow-y: auto; }
.rh-item { display: flex; align-items: center; gap: 10px; padding: 8px 4px; border-bottom: 1px dashed var(--dcdr-border); cursor: pointer; }
.rh-item:hover { background: var(--dcdr-bg-subtle); }
.rh-time { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); flex-shrink: 0; }
.rh-dur { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); flex-shrink: 0; min-width: 56px; }
.rh-preview { flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rh-link { margin-left: auto; font-size: var(--dcdr-fs-xs); color: var(--dcdr-accent); text-decoration: none; }
/* 执行中的那一行: 文案有指引作用, 不能和"无输出"一样灰 */
.rh-running-text { color: var(--dcdr-warning, var(--dcdr-accent)); }
.rh-run-link { flex-shrink: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-accent); cursor: pointer; }
.rh-run-link:hover { text-decoration: underline; }
.run-running { display: flex; align-items: center; gap: 8px; padding: 12px 14px; background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); border-radius: 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); line-height: 1.6; }
/* 一个会呼吸的圆点: 比静止图标更能说明"这会儿还在动" */
.running-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--dcdr-accent); flex-shrink: 0; animation: running-pulse 1.2s ease-in-out infinite; }
@keyframes running-pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.25; } }

/* 编辑弹窗加宽后, 内容可能超过一屏: 让弹窗体自己滚,
   避免提示词拖高时把底部「保存」按钮顶出视口 */
.task-edit-dialog :deep(.el-dialog__body) { max-height: 72vh; overflow-y: auto; }
</style>
