<template>
  <div class="monitor-mode">
    <PageHeader title="监控与成本"
                subtitle="工作流执行监控 / LLM token 成本统计 / 配额使用情况 / 回答反馈" />

    <div class="toolbar">
      <el-select v-model="days" size="small" style="width:130px" @change="reloadAll">
        <el-option label="近 7 天" :value="7" />
        <el-option label="近 30 天" :value="30" />
        <el-option label="近 90 天" :value="90" />
      </el-select>
      <el-select v-if="authStore.isAdmin" v-model="scope" size="small" style="width:140px" @change="reloadAll">
        <el-option label="仅自己" value="" />
        <el-option label="全局 (管理员)" value="global" />
      </el-select>
      <el-button size="small" @click="reloadAll" :loading="loading">刷新</el-button>
    </div>

    <!-- V3.1 F-44.2: 顶部按语义分页签, 避免单页纵向堆叠过长 -->
    <ErrorState v-if="loadError" :message="loadError" @retry="loadAll" />
    <el-tabs v-else v-model="activeTab" class="monitor-tabs">
      <el-tab-pane label="执行监控" name="exec">

    <!-- 首屏: 先摆出配额卡/统计卡/趋势卡/表格的形状, 避免先看到一排 "-" 和"暂无用量" -->
    <template v-if="loading && !overview">
      <div class="sk-panel">
        <SkeletonState variant="text" :rows="2" />
      </div>
      <SkeletonState variant="stats" :rows="8" />
      <div class="sk-chart-row">
        <SkeletonState variant="chart" :plot-height="150" />
        <SkeletonState variant="chart" :plot-height="150" />
      </div>
      <div class="sk-panel">
        <SkeletonState variant="table" :rows="4" :columns="7" />
      </div>
    </template>
    <template v-else>

    <!-- 配额卡片 (F-39) -->
    <div class="quota-card" v-if="quota">
      <div class="quota-title">
        我的 Token 配额
        <el-tag v-if="quota.quotaEnabled" size="small" type="danger" effect="plain">已启用限额</el-tag>
        <el-tag v-else size="small" type="info" effect="plain">仅统计未限额</el-tag>
      </div>
      <div class="quota-bars">
        <div class="quota-item">
          <div class="q-label">今日</div>
          <el-progress :percentage="dailyPercent" :status="dailyPercent >= 100 ? 'exception' : undefined" />
          <div class="q-text">{{ fmtCompact(quota.dailyUsed) }} / {{ quota.dailyLimit ? fmtCompact(quota.dailyLimit) : '不限' }}</div>
        </div>
        <div class="quota-item">
          <div class="q-label">本月</div>
          <el-progress :percentage="monthlyPercent" :status="monthlyPercent >= 100 ? 'exception' : undefined" />
          <div class="q-text">{{ fmtCompact(quota.monthlyUsed) }} / {{ quota.monthlyLimit ? fmtCompact(quota.monthlyLimit) : '不限' }}</div>
        </div>
      </div>
    </div>

    <!-- 执行监控卡片 -->
    <div class="stat-cards">
      <StatCard label="总执行次数">{{ overview ? overview.totalExecutions : '-' }}</StatCard>
      <StatCard label="成功" tone="success">{{ overview?.successCount ?? '-' }}</StatCard>
      <StatCard label="失败" tone="danger">{{ overview?.failedCount ?? '-' }}</StatCard>
      <StatCard label="暂停待审批" tone="warn">{{ overview?.pausedCount ?? '-' }}</StatCard>
      <StatCard label="成功率">{{ overview ? (overview.successRate == null ? '-' : (overview.successRate * 100).toFixed(1) + '%') : '-' }}</StatCard>
      <StatCard label="平均耗时">{{ overview && overview.avgDurationMs != null ? (overview.avgDurationMs / 1000).toFixed(1) + 's' : '-' }}</StatCard>
      <StatCard label="总 Token">{{ cost ? fmtCompact(cost.totalTokens) : '-' }}</StatCard>
      <StatCard label="LLM 调用次数">{{ cost ? fmtCompact(cost.callCount) : '-' }}</StatCard>
    </div>

    <div class="charts">
      <!-- 按天 token 用量 -->
      <div class="chart-card">
        <div class="c-title">按天 Token 用量</div>
        <div class="bar-chart" v-if="dailyRows.length">
          <div v-for="d in dailyRows" :key="d.date" class="bar-row">
            <span class="bar-date">{{ d.date.slice(5) }}</span>
            <div class="bar-track">
              <div class="bar-fill in" :style="{ width: pct(d.inputTokens) }" :title="'输入 ' + fmtCompact(d.inputTokens)"></div>
              <div class="bar-fill out" :style="{ width: pct(d.outputTokens) }" :title="'输出 ' + fmtCompact(d.outputTokens)"></div>
            </div>
            <span class="bar-val">{{ fmtCompact(d.totalTokens) }}</span>
          </div>
        </div>
        <EmptyState v-else size="sm" title="窗口内暂无用量记录" />
      </div>

      <!-- 按模型用量 -->
      <div class="chart-card">
        <div class="c-title">按模型用量</div>
        <div class="bar-chart" v-if="modelRows.length">
          <div v-for="m in modelRows" :key="m.model" class="bar-row">
            <span class="bar-date model" :title="m.model">{{ modelLabel(m.model) }}</span>
            <div class="bar-track">
              <div class="bar-fill in" :style="{ width: pctModel(m.inputTokens) }"></div>
              <div class="bar-fill out" :style="{ width: pctModel(m.outputTokens) }"></div>
            </div>
            <span class="bar-val">{{ fmtCompact(m.totalTokens) }}</span>
          </div>
        </div>
        <EmptyState v-else size="sm" title="窗口内暂无用量记录" />
      </div>
    </div>

    <!-- 按工作流聚合 -->
    <div class="chart-card">
      <div class="c-title">按工作流聚合</div>
      <el-table :data="overview?.byWorkflow || []" size="small">
        <el-table-column prop="workflowName" label="工作流" min-width="160">
          <template #default="{ row }">{{ row.workflowName || row.workflowId }}</template>
        </el-table-column>
        <el-table-column prop="executions" label="执行" width="70" />
        <el-table-column prop="successCount" label="成功" width="70" />
        <el-table-column prop="failedCount" label="失败" width="70" />
        <el-table-column label="成功率" width="90">
          <template #default="{ row }">{{ row.successRate == null ? '-' : (row.successRate * 100).toFixed(0) + '%' }}</template>
        </el-table-column>
        <el-table-column label="平均耗时" width="100">
          <template #default="{ row }">{{ row.avgDurationMs == null ? '-' : (row.avgDurationMs / 1000).toFixed(1) + 's' }}</template>
        </el-table-column>
        <el-table-column label="Token" width="100">
          <template #default="{ row }">{{ fmtCompact(row.totalTokens) }}</template>
        </el-table-column>
        <el-table-column label="最近执行" min-width="150">
          <template #default="{ row }">{{ fmtDateTime(row.lastExecutedAt) }}</template>
        </el-table-column>
      </el-table>
      <EmptyState v-if="!overview?.byWorkflow?.length" size="sm" title="窗口内暂无工作流执行记录" />
    </div>

    <!-- LLM 服务调用与熔断 (F-40.2/F-40.4, 内置监控面板) -->
    <div class="chart-card">
      <div class="c-title">LLM 服务调用与熔断</div>
      <div class="stat-cards">
        <StatCard label="LLM 调用总数">{{ llm ? llm.totalCalls : '-' }}</StatCard>
        <StatCard label="失败总数" :tone="(llm?.totalErrors || 0) > 0 ? 'danger' : 'default'">{{ llm ? llm.totalErrors : '-' }}</StatCard>
        <StatCard label="总体失败率" :tone="(llm?.overallErrorRate || 0) > 0.05 ? 'danger' : 'default'">{{ llm ? (llm.overallErrorRate * 100).toFixed(1) + '%' : '-' }}</StatCard>
      </div>
      <el-table :data="llmRows" size="small" style="margin-top: var(--dcdr-space-4)">
        <el-table-column prop="provider" label="模型" min-width="150">
          <template #default="{ row }">
            <span :title="row.provider">{{ modelLabel(row.provider) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="calls" label="调用" width="90" />
        <el-table-column label="失败" width="90">
          <template #default="{ row }">
            <span :class="{ 'llm-err': (row.errors || 0) > 0 }">{{ row.errors }}</span>
          </template>
        </el-table-column>
        <el-table-column label="失败率" width="100">
          <template #default="{ row }">{{ ((row.errorRate || 0) * 100).toFixed(1) }}%</template>
        </el-table-column>
        <el-table-column label="平均耗时" width="110">
          <template #default="{ row }">{{ (row.latencyMeanSeconds || 0).toFixed(2) }}s</template>
        </el-table-column>
        <el-table-column label="熔断状态" width="130">
          <template #default="{ row }">
            <el-tag size="small" :type="cbType(row.cbState)" effect="plain">{{ row.cbState }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <EmptyState v-if="!llmRows.length" size="sm" title="暂无 LLM 调用记录（发一条对话后出现）" />
    </div>

    </template>
      </el-tab-pane>

      <!-- ===== V3.1 F-44.2 成本分析报表: 日/周/月趋势 + 模型占比 + Top 用户 + CSV ===== -->
      <el-tab-pane label="成本分析" name="cost">
        <!-- 筛选条常驻: 加载中也能改口径, 不用等这一轮回来 -->
        <div class="toolbar">
          <el-radio-group v-model="costGranularity" size="small" @change="loadCostReport">
            <el-radio-button label="day">按天</el-radio-button>
            <el-radio-button label="week">按周</el-radio-button>
            <el-radio-button label="month">按月</el-radio-button>
          </el-radio-group>
          <el-date-picker v-model="costRange" type="daterange" size="small" value-format="YYYY-MM-DD"
                          range-separator="~" start-placeholder="开始日期" end-placeholder="结束日期"
                          :clearable="false" style="width: 250px" @change="loadCostReport" />
          <el-button size="small" @click="loadCostReport" :loading="costLoading">刷新</el-button>
          <span class="cost-hint">
            统计窗口 {{ costReport ? `${costReport.from} ~ ${costReport.to}` : '—' }}
          </span>
        </div>

        <template v-if="costLoading && !costReport">
          <SkeletonState variant="stats" :rows="5" />
          <div class="sk-chart-row">
            <SkeletonState variant="chart" :plot-height="150" />
            <SkeletonState variant="chart" :plot-height="150" />
          </div>
        </template>
        <template v-else>
        <div class="stat-cards">
          <StatCard label="总 Token">{{ costReport ? fmtCompact(costReport.totalTokens) : '-' }}</StatCard>
          <StatCard label="输入 Token">{{ costReport ? fmtCompact(costReport.inputTokens) : '-' }}</StatCard>
          <StatCard label="输出 Token">{{ costReport ? fmtCompact(costReport.outputTokens) : '-' }}</StatCard>
          <StatCard label="调用次数">{{ costReport ? costReport.callCount : '-' }}</StatCard>
          <StatCard label="金额合计" :tone="costReport && !costReport.costDataAvailable ? 'warn' : 'default'">{{ costReport && costReport.costDataAvailable ? money(costReport.totalCost) : '—' }}</StatCard>
        </div>

        <el-alert v-if="costReport && !costReport.costDataAvailable" type="info" :closable="false" show-icon
                  class="cost-alert"
                  title="未配置模型定价，金额维度不可用"
                  description="在 application.yml 的 agent.v3.cost.pricing 中按实际单价填写后, 新产生的调用才会记录金额(存量记录不追溯)。当前仅按 token 口径统计。" />

        <div class="charts">
          <!-- 消耗趋势 (按所选粒度: 日/周/月) -->
          <div class="chart-card">
            <div class="c-title">
              消耗趋势
              <el-tag size="small" type="info" effect="plain">{{ granularityLabel }}</el-tag>
              <el-button size="small" text type="primary" style="margin-left:auto"
                         @click="doExportCsv('trend')" :loading="costExporting">导出 CSV</el-button>
            </div>
            <div class="bar-chart" v-if="trendRows.length">
              <div v-for="p in trendRows" :key="p.period" class="bar-row">
                <span class="bar-date">{{ p.period }}</span>
                <div class="bar-track">
                  <div class="bar-fill in" :style="{ width: pctTrend(p.inputTokens) }" :title="'输入 ' + fmtCompact(p.inputTokens)"></div>
                  <div class="bar-fill out" :style="{ width: pctTrend(p.outputTokens) }" :title="'输出 ' + fmtCompact(p.outputTokens)"></div>
                </div>
                <span class="bar-val">{{ fmtCompact(p.totalTokens) }}</span>
                <span class="bar-money">{{ money(p.cost) }}</span>
              </div>
            </div>
            <EmptyState v-else size="sm" title="窗口内暂无用量记录" />
          </div>

          <!-- 模型成本占比 -->
          <div class="chart-card">
            <div class="c-title">
              模型成本占比
              <el-button size="small" text type="primary" style="margin-left:auto"
                         @click="doExportCsv('model')" :loading="costExporting">导出 CSV</el-button>
            </div>
            <div class="bar-chart" v-if="(costReport?.byModel || []).length">
              <div v-for="m in costReport.byModel" :key="m.model" class="bar-row">
                <span class="bar-date model" :title="m.model">{{ modelLabel(m.model) }}</span>
                <div class="bar-track">
                  <div class="bar-fill in" :style="{ width: pctCostModel(m.inputTokens) }"></div>
                  <div class="bar-fill out" :style="{ width: pctCostModel(m.outputTokens) }"></div>
                </div>
                <span class="bar-val">{{ fmtCompact(m.totalTokens) }}</span>
                <span class="bar-money">{{ ratioText(m) }}</span>
              </div>
            </div>
            <EmptyState v-else size="sm" title="窗口内暂无用量记录" />
          </div>
        </div>

        <!-- Top 用户 (仅管理员全局视图) -->
        <div class="chart-card" v-if="canSeeTopUsers">
          <div class="c-title">
            Top 用户
            <span class="c-hint">按 token 消耗降序; 需要「全局」视角才会展示</span>
            <el-button size="small" text type="primary" style="margin-left:auto"
                       @click="doExportCsv('user')" :loading="costExporting">导出 CSV</el-button>
          </div>
          <el-table :data="costReport?.byUser || []" size="small">
            <el-table-column label="#" type="index" width="50" />
            <el-table-column label="用户" min-width="150">
              <template #default="{ row }">{{ row.username || row.userId || '—' }}</template>
            </el-table-column>
            <el-table-column prop="calls" label="调用" width="90" />
            <el-table-column label="Token" width="110">
              <template #default="{ row }">{{ fmtCompact(row.totalTokens) }}</template>
            </el-table-column>
            <el-table-column label="金额(元)" width="120">
              <template #default="{ row }">{{ money(row.cost) }}</template>
            </el-table-column>
          </el-table>
          <EmptyState v-if="!(costReport?.byUser || []).length" size="sm" title="窗口内暂无用户维度数据" />
        </div>

        <!-- 调用来源 -->
        <div class="chart-card">
          <div class="c-title">
            调用来源
            <el-button size="small" text type="primary" style="margin-left:auto"
                       @click="doExportCsv('source')" :loading="costExporting">导出 CSV</el-button>
          </div>
          <el-table :data="costReport?.bySource || []" size="small">
            <el-table-column prop="sourceLabel" label="来源" width="140" />
            <el-table-column prop="calls" label="调用" width="100" />
            <el-table-column label="Token" width="130">
              <template #default="{ row }">{{ fmtCompact(row.totalTokens) }}</template>
            </el-table-column>
            <el-table-column label="金额(元)" width="130">
              <template #default="{ row }">{{ money(row.cost) }}</template>
            </el-table-column>
          </el-table>
          <EmptyState v-if="!(costReport?.bySource || []).length" size="sm" title="窗口内暂无来源维度数据" />
        </div>
        </template>
      </el-tab-pane>

      <!-- ===== V3.1 F-48 回答反馈 (点赞/点踩收集): 好评率趋势 + 差评归因 ===== -->
      <el-tab-pane label="回答反馈" name="feedback">
    <template v-if="loading && !stats">
      <SkeletonState variant="stats" :rows="4" />
      <div class="sk-chart-row">
        <SkeletonState variant="chart" :plot-height="150" />
        <SkeletonState variant="chart" :plot-height="150" />
      </div>
      <div class="sk-panel">
        <SkeletonState variant="table" :rows="5" :columns="7" />
      </div>
    </template>
    <template v-else>
    <div class="chart-card">
      <div class="c-title">
        回答反馈
        <el-tag v-if="stats?.global" size="small" type="warning" effect="plain">全局</el-tag>
        <el-tag v-else size="small" type="info" effect="plain">仅自己</el-tag>
        <span class="c-hint">好评率低于 80% 标红，先看"点踩原因分布"定位问题类型，再看"按模型"定位问题链路</span>
      </div>

      <div class="stat-cards">
        <StatCard label="反馈总数">{{ stats ? stats.total : '-' }}</StatCard>
        <StatCard label="点赞" tone="success">{{ stats ? stats.up : '-' }}</StatCard>
        <StatCard label="点踩" tone="danger">{{ stats ? stats.down : '-' }}</StatCard>
        <StatCard label="好评率" :tone="stats && stats.total > 0 && stats.satisfaction < 0.8 ? 'warn' : 'default'">{{ stats ? (stats.satisfaction * 100).toFixed(1) + '%' : '-' }}</StatCard>
      </div>

      <div class="charts" style="margin-top: var(--dcdr-space-6)">
        <!-- 按天反馈趋势 (绿=点赞 / 红=点踩) -->
        <div>
          <div class="c-sub">按天反馈趋势</div>
          <div class="bar-chart" v-if="feedbackDayRows.length">
            <div v-for="d in feedbackDayRows" :key="d.date" class="bar-row">
              <span class="bar-date">{{ d.date.slice(5) }}</span>
              <div class="bar-track">
                <div class="bar-fill up" :style="{ width: pctFb(d.up) }" :title="'点赞 ' + d.up"></div>
                <div class="bar-fill down" :style="{ width: pctFb(d.down) }" :title="'点踩 ' + d.down"></div>
              </div>
              <span class="bar-val">{{ d.total }}</span>
            </div>
          </div>
          <EmptyState v-else size="sm" title="窗口内暂无反馈" />
        </div>

        <!-- 点踩原因分布 -->
        <div>
          <div class="c-sub">点踩原因分布</div>
          <div class="reason-list" v-if="stats?.reasonCounts?.length">
            <div v-for="r in stats.reasonCounts" :key="r.code" class="reason-row">
              <span class="reason-label" :title="r.code">{{ r.label }}</span>
              <div class="reason-track">
                <div class="reason-fill" :style="{ width: pctReason(r.count) }"></div>
              </div>
              <span class="reason-count">{{ r.count }}</span>
            </div>
          </div>
          <EmptyState v-else size="sm" title="窗口内暂无点踩记录" />
        </div>
      </div>

      <div class="c-sub" style="margin-top: var(--dcdr-space-6)">按模型好评率</div>
      <el-table :data="stats?.modelStats || []" size="small">
        <el-table-column prop="model" label="模型" min-width="170">
          <template #default="{ row }">{{ modelLabel(row.model) }}</template>
        </el-table-column>
        <el-table-column prop="total" label="反馈数" width="90" />
        <el-table-column prop="up" label="点赞" width="80" />
        <el-table-column prop="down" label="点踩" width="80" />
        <el-table-column label="好评率" width="100">
          <template #default="{ row }">
            <span :class="{ 'fb-bad': row.satisfaction < 0.8 }">{{ (row.satisfaction * 100).toFixed(0) }}%</span>
          </template>
        </el-table-column>
      </el-table>
      <EmptyState v-if="!stats?.modelStats?.length" size="sm" title="窗口内暂无反馈" />
    </div>

    <!-- 反馈明细: 差评列表就是待处理的坏 case 清单 -->
    <div class="chart-card">
      <div class="c-title">
        反馈明细
        <el-select v-model="fbRating" size="small" style="width: 120px" @change="onFbFilterChange">
          <el-option label="全部" value="" />
          <el-option label="仅点赞" value="up" />
          <el-option label="仅点踩" value="down" />
        </el-select>
      </div>
      <el-table :data="fbList?.content || []" size="small">
        <el-table-column label="时间" width="160">
          <template #default="{ row }">{{ fmtDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="评价" width="76">
          <template #default="{ row }">
            <el-tag size="small" :type="row.rating === 'up' ? 'success' : 'danger'" effect="plain">
              {{ row.rating === 'up' ? '赞' : '踩' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="model" label="模型" min-width="140">
          <template #default="{ row }">{{ modelLabel(row.model) }}</template>
        </el-table-column>
        <el-table-column label="原因" min-width="200">
          <template #default="{ row }">
            <el-tag v-for="c in (row.reasonTags || [])" :key="c" size="small" type="info" effect="plain" class="fb-tag">
              {{ tagLabel(c) }}
            </el-tag>
            <span v-if="!(row.reasonTags || []).length" class="fb-dim">—</span>
          </template>
        </el-table-column>
        <el-table-column label="补充说明" min-width="220">
          <template #default="{ row }">
            <span v-if="row.comment" class="fb-comment">{{ row.comment }}</span>
            <span v-else class="fb-dim">—</span>
          </template>
        </el-table-column>
        <el-table-column label="上下文" width="180">
          <template #default="{ row }">
            <span class="fb-dim">
              <template v-if="row.webSearch">联网 · </template>
              {{ row.sourceCount }} 来源 · {{ row.messageChars }} 字
            </span>
          </template>
        </el-table-column>
        <el-table-column label="定位" width="150">
          <template #default="{ row }">
            <span class="fb-dim" :title="row.sessionId + ' #seq ' + row.messageSeq">
              {{ shortId(row.sessionId) }}#{{ row.messageSeq }}
            </span>
          </template>
        </el-table-column>
      </el-table>
      <EmptyState v-if="!fbList?.content?.length" size="sm" title="窗口内暂无反馈记录（在对话里点「赞 / 踩」后出现）" />
      <el-pagination v-if="(fbList?.totalElements || 0) > 0" small background
                     layout="prev, pager, next, total" :total="fbList.totalElements"
                     :page-size="fbPageSize" :current-page="fbPage + 1" @current-change="onFbPage"
                     style="margin-top: var(--dcdr-space-4); justify-content: center" />
    </div>
    </template>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<script setup>
import { computed, ref, onMounted } from 'vue'
import { ElMessage } from 'element-plus'
import {
  getWorkflowMonitor, getCostStats, getQuotaUsage, getLlmMonitor, extractMessage,
  getCostReport, exportCostCsv,
  getFeedbackStats, listFeedback, getFeedbackReasonTags
} from '@/api'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'
import ErrorState from '@/components/ErrorState.vue'
import SkeletonState from '@/components/SkeletonState.vue'
import { useLoadError } from '@/composables/useLoadError'
import PageHeader from '@/components/PageHeader.vue'
import StatCard from '@/components/StatCard.vue'
import EmptyState from '@/components/EmptyState.vue'
import { fmtCompact, fmtDateTime } from '@/utils/format'

const authStore = useAuthStore()
const modelStore = useModelStore()
/**
 * 模型名兜底: 报表里落的是模型标识(自定义模型为 custom:<uuid>)。
 * <p>用可选调用 + 原值兜底, 是为了 store 尚未热更新(缺 labelOf)时降级成显示原值, 而不是让
 * 整个渲染函数抛错 —— 那会让图表和表格一起变成"没有数据", 看起来像后端挂了。
 */
const modelLabel = (name) => (modelStore?.labelOf ? modelStore.labelOf(name) : (name || ''))
const loading = ref(false)
const { loadError, loadOk, loadFail } = useLoadError()
const days = ref(30)
const scope = ref('')
const overview = ref(null)
const cost = ref(null)
const quota = ref(null)
const llm = ref(null)

// ===== V3.1 F-48 回答反馈 =====
const stats = ref(null)
const fbList = ref(null)
const fbRating = ref('')
const fbPage = ref(0)
const fbPageSize = ref(20)
// 原因标签 code → 展示名 (由后端下发, 避免前后端文案不一致)
const tagMap = ref({})

const dailyRows = computed(() => (cost.value?.daily || []).slice().reverse())
const modelRows = computed(() => cost.value?.byModel || [])
const maxTotal = computed(() => Math.max(1, ...dailyRows.value.map(d => d.totalTokens)))
const maxModelTotal = computed(() => Math.max(1, ...modelRows.value.map(m => m.totalTokens)))

// LLM 服务状态 (合并熔断快照)
const cbMap = computed(() => {
  const m = {}
  ;(llm.value?.circuitBreaker || []).forEach(c => { m[c.provider] = c.state })
  return m
})
const llmRows = computed(() =>
  (llm.value?.providers || []).map(p => ({ ...p, cbState: cbMap.value[p.provider] || 'CLOSED' }))
)
const cbType = (s) => (s === 'OPEN' ? 'danger' : s === 'HALF_OPEN' ? 'warning' : 'success')

const pct = (v) => Math.min(90, (v / maxTotal.value) * 90) + '%'
const pctModel = (v) => Math.min(90, (v / maxModelTotal.value) * 90) + '%'

const dailyPercent = computed(() => {
  if (!quota.value || !quota.value.dailyLimit) return 0
  return Math.min(100, Math.round((quota.value.dailyUsed / quota.value.dailyLimit) * 100))
})
const monthlyPercent = computed(() => {
  if (!quota.value || !quota.value.monthlyLimit) return 0
  return Math.min(100, Math.round((quota.value.monthlyUsed / quota.value.monthlyLimit) * 100))
})

// ===== V3.1 F-48 回答反馈 =====
// 按天趋势: 后端已按窗口补齐无数据的日期, 这里倒序让最近的在最上面
const feedbackDayRows = computed(() => (stats.value?.dayStats || []).slice().reverse())
const maxFbDay = computed(() => Math.max(1, ...feedbackDayRows.value.map(d => d.total)))
const maxReason = computed(() => Math.max(1, ...(stats.value?.reasonCounts || []).map(r => r.count)))
const pctFb = (v) => Math.min(90, (v / maxFbDay.value) * 90) + '%'
const pctReason = (v) => Math.min(96, (v / maxReason.value) * 96) + '%'
const tagLabel = (code) => tagMap.value[code] || code
const shortId = (id) => (id ? (id.length > 14 ? id.slice(0, 12) + '…' : id) : '-')

/** 反馈明细 (分页 + 评价类型过滤); 失败静默, 不影响其余监控数据展示 */
async function loadFeedbackList() {
  const params = { page: fbPage.value, size: fbPageSize.value }
  if (fbRating.value) params.rating = fbRating.value
  if (authStore.isAdmin && scope.value) params.scope = scope.value
  try {
    fbList.value = await listFeedback(params)
  } catch (e) {
    fbList.value = null
  }
}

function onFbFilterChange() {
  fbPage.value = 0
  loadFeedbackList()
}

/** el-pagination 是 1 起, 后端分页从 0 起 */
function onFbPage(p) {
  fbPage.value = p - 1
  loadFeedbackList()
}

async function loadAll() {
  loading.value = true
  const params = { days: days.value }
  if (authStore.isAdmin && scope.value) params.scope = scope.value
  try {
    const [wo, cs, qu, lm, st, tags] = await Promise.all([
      getWorkflowMonitor(params),
      getCostStats(params),
      getQuotaUsage(),
      getLlmMonitor(),
      getFeedbackStats(params),
      getFeedbackReasonTags()
    ])
    overview.value = wo
    cost.value = cs
    quota.value = qu
    llm.value = lm
    stats.value = st
    tagMap.value = Object.fromEntries((tags || []).map(t => [t.code, t.label]))
    await loadFeedbackList()
    loadOk()
  } catch (e) {
    loadFail(e, '加载监控数据失败', !!overview.value)
  } finally {
    loading.value = false
  }
}

// ===== V3.1 F-44.2 成本分析 =====
/** 页签: exec 执行监控 / cost 成本分析 / feedback 回答反馈 */
const activeTab = ref('exec')
const costGranularity = ref('day')
const costRange = ref(defaultCostRange())
const costReport = ref(null)
const costLoading = ref(false)
const costExporting = ref(false)

const trendRows = computed(() => (costReport.value?.trend || []).slice().reverse())
const granularityLabel = computed(
  () => ({ day: '按天', week: '按周', month: '按月' }[costGranularity.value] || '按天')
)
/** Top 用户是跨用户数据, 只有管理员的「全局」视角才展示 */
const canSeeTopUsers = computed(() => authStore.isAdmin && scope.value === 'global')

const maxTrendTokens = computed(() => Math.max(1, ...trendRows.value.map(p => p.totalTokens)))
const maxCostModelTokens = computed(
  () => Math.max(1, ...(costReport.value?.byModel || []).map(m => m.totalTokens))
)
const pctTrend = (v) => Math.min(90, (v / maxTrendTokens.value) * 90) + '%'
const pctCostModel = (v) => Math.min(90, (v / maxCostModelTokens.value) * 90) + '%'

/** 金额展示: 未配置定价时统一降级为 "—", 不把"没有定价"显示成"零成本" */
function money(v) {
  if (!costReport.value?.costDataAvailable) return '—'
  return '¥' + Number(v || 0).toFixed(4)
}

/** 模型行占比文案: 有金额时给"金额占比 · 金额", 否则退化为 token 占比 */
function ratioText(m) {
  if (costReport.value?.costDataAvailable && m.costRatio != null) {
    return `${(m.costRatio * 100).toFixed(1)}% · ${money(m.cost)}`
  }
  return `${(m.tokenRatio * 100).toFixed(1)}%`
}

/** 默认统计窗口: 近 30 天 (与后端缺省一致) */
function defaultCostRange() {
  const to = new Date()
  const from = new Date(to.getTime() - 29 * 24 * 3600 * 1000)
  return [fmtDate(from), fmtDate(to)]
}

/** yyyy-MM-dd (本地时区)。注意不能用 toISOString: 后端字段是 LocalDateTime, 带 Z 会反序列化失败 */
function fmtDate(d) {
  const p = (n) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`
}

/** 组装后端参数: 日期区间转 LocalDateTime, 止日 +1 天以构成左闭右开区间 */
function costParams() {
  const [from, to] = costRange.value || []
  const params = { granularity: costGranularity.value, topN: 10 }
  if (from) params.from = `${from}T00:00:00`
  if (to) {
    const end = new Date(`${to}T00:00:00`)
    end.setDate(end.getDate() + 1)
    params.to = `${fmtDate(end)}T00:00:00`
  }
  if (authStore.isAdmin && scope.value) params.scope = scope.value
  return params
}

async function loadCostReport() {
  costLoading.value = true
  try {
    costReport.value = await getCostReport(costParams())
  } catch (e) {
    costReport.value = null
    ElMessage.error(extractMessage(e) || '加载成本报表失败')
  } finally {
    costLoading.value = false
  }
}

/** 导出 CSV: 后端返回带 BOM 的二进制流, 前端用 Blob 触发下载(不能走 unwrap) */
async function doExportCsv(dimension) {
  costExporting.value = true
  try {
    const blob = await exportCostCsv({ ...costParams(), dimension })
    const url = URL.createObjectURL(new Blob([blob], { type: 'text/csv;charset=utf-8' }))
    const a = document.createElement('a')
    a.href = url
    a.download = `cost-${dimension}-${fmtDate(new Date())}.csv`
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '导出失败')
  } finally {
    costExporting.value = false
  }
}

/** 顶部筛选变化时刷新两个页签的数据(执行监控 + 成本分析共用 days/scope) */
function reloadAll() {
  loadAll()
  loadCostReport()
}

onMounted(() => {
  reloadAll()
  // 报表里落的是模型标识(自定义模型为 custom:<uuid>), 需要模型列表才能翻译成展示名
  modelStore.loadModels().catch(() => {})
})
</script>

<style scoped>
.monitor-mode { flex: 1; overflow-y: auto; padding: var(--dcdr-space-7) var(--dcdr-space-8); background: var(--dcdr-bg-subtle); display: flex; flex-direction: column; gap: var(--dcdr-space-5); }
/* 本页用 gap 排版，页头不再自带下边距，否则与 flex gap 叠加成双倍间距 */
.monitor-mode > .ph { margin-bottom: 0; }
.toolbar { display: flex; align-items: center; gap: var(--dcdr-space-3); }

.quota-card { background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-radius: 10px; padding: var(--dcdr-space-6) var(--dcdr-space-7); }
.quota-title { font-weight: 600; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); margin-bottom: var(--dcdr-space-4); display: flex; align-items: center; gap: var(--dcdr-space-2); }
.quota-bars { display: grid; grid-template-columns: 1fr 1fr; gap: var(--dcdr-space-8); }
.q-label { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); margin-bottom: var(--dcdr-space-1); }
.q-text { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); margin-top: var(--dcdr-space-1); }

.stat-cards { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: var(--dcdr-space-5); }

/* 窄屏：统计卡 4 → 2 列，图表上下堆叠；否则数字被压到换行 */
@media (max-width: 1280px) {
  .stat-cards { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
/* 卡片外观在 StatCard 里，这里只管排布 */

.charts { display: grid; grid-template-columns: 1fr 1fr; gap: var(--dcdr-space-6); }

@media (max-width: 1280px) {
  .charts { grid-template-columns: 1fr; }
}
.chart-card { background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); padding: var(--dcdr-space-6); }
.c-title { font-weight: 600; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); margin-bottom: var(--dcdr-space-4); display: flex; align-items: center; gap: var(--dcdr-space-3); flex-wrap: wrap; }
.c-sub { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-2); margin-bottom: var(--dcdr-space-3); }
.c-hint { font-weight: 400; font-size: var(--dcdr-fs-xs); color: #a0a6b5; }
.bar-chart { display: flex; flex-direction: column; gap: var(--dcdr-space-2); max-height: 280px; overflow-y: auto; }
.bar-row { display: flex; align-items: center; gap: var(--dcdr-space-2); }
.bar-date { width: 52px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); text-align: right; flex-shrink: 0; }
.bar-date.model { width: 140px; text-align: right; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bar-track { flex: 1; display: flex; height: 8px; background: var(--dcdr-bg-subtle); border-radius: 6px; overflow: hidden; }
.bar-fill { height: 100%; }
.bar-fill.in { background: linear-gradient(90deg, var(--dcdr-accent), #8b9cf5); border-radius: 6px 0 0 6px; }
.bar-fill.out { background: linear-gradient(90deg, var(--dcdr-accent-2), #9d78c9); border-radius: 0 6px 6px 0; }
.bar-val { width: 56px; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); flex-shrink: 0; }

/* ===== V3.1 F-48 回答反馈看板 ===== */
.bar-fill.up { background: linear-gradient(90deg, var(--dcdr-success), #95d475); border-radius: 6px 0 0 6px; }
.bar-fill.down { background: linear-gradient(90deg, var(--dcdr-danger), #f89898); border-radius: 0 6px 6px 0; }
.reason-list { display: flex; flex-direction: column; gap: var(--dcdr-space-2); max-height: 280px; overflow-y: auto; }
.reason-row { display: flex; align-items: center; gap: var(--dcdr-space-2); }
.reason-label { width: 96px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); text-align: right; flex-shrink: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.reason-track { flex: 1; height: 12px; background: var(--dcdr-bg-subtle); border-radius: 6px; overflow: hidden; }
.reason-fill { height: 100%; background: linear-gradient(90deg, var(--dcdr-warning), #f3b45f); border-radius: 6px; }
.reason-count { width: 40px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); flex-shrink: 0; }
.fb-bad { color: var(--dcdr-danger); font-weight: 600; }
.fb-tag { margin-right: var(--dcdr-space-1); margin-bottom: 2px; }
.fb-comment { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); word-break: break-word; }
.fb-dim { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }

/* ===== V3.1 F-44.2 成本分析页签 ===== */
/* 胶囊页签已在 styles/element.css 全站收口，这里只调本页的间距 */
.monitor-tabs { margin-top: var(--dcdr-space-1); }
/* 首屏骨架: 与真实内容同列宽, 上下留出与 .charts 一致的间距 */
.monitor-tabs :deep(.skeleton) { margin-bottom: var(--dcdr-space-5); }
.sk-chart-row { display: grid; grid-template-columns: 1fr 1fr; gap: var(--dcdr-space-6); }
/* 骨架里的「卡片容器」: 与 .quota-card / .chart-card 同一形, 表格不裸露在页面底色上 */
.sk-panel { background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-radius: 10px; padding: var(--dcdr-space-6); }
.monitor-tabs :deep(.el-tabs__header) { margin: 0; }
.monitor-tabs :deep(.el-tabs__item) { margin: 6px 0; }
.monitor-tabs :deep(.el-tabs__content) { padding-top: var(--dcdr-space-5); }
.cost-hint { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
/* el-date-picker 的根节点自带 flex:1, 放在 flex 工具栏里会无视 style="width:250px" 拉满整行 */
.monitor-tabs :deep(.el-range-editor.el-input__wrapper) { flex: 0 0 250px; }
.cost-alert { margin-top: var(--dcdr-space-1); }
.bar-money { width: 92px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); text-align: right; flex-shrink: 0; }
</style>
