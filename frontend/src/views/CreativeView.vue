<template>
  <div class="creative-mode">
    <!-- ===== 左栏: 生成控制面板 ===== -->
    <aside class="control-panel">
      <div class="cp-tabs">
        <!-- 图片 / 视频 生成切换(第 20 项: 可键盘操作, aria-pressed 表达当前选中) -->
        <div class="gen-type-tabs">
          <div class="gtab" :class="{active: genType==='image'}" role="button" tabindex="0"
               :aria-pressed="genType==='image'" @click="genType='image'"
               @keydown.enter.prevent="genType='image'" @keydown.space.prevent="genType='image'">图片生成</div>
          <div class="gtab" :class="{active: genType==='video'}" role="button" tabindex="0"
               :aria-pressed="genType==='video'" @click="genType='video'"
               @keydown.enter.prevent="genType='video'" @keydown.space.prevent="genType='video'">视频生成</div>
        </div>
      </div>

      <div class="cp-body">
        <!-- 图片生成控制面板(第 5 批拆出: 纯表单, 状态仍在本组件, 生成时要一次读全参数) -->
        <CreativeImagePanel
          v-if="genType==='image'"
          :selected-image-model="selectedImageModel"
          @update:selected-image-model="onSelectImageModel"
          v-model:prompt="prompt"
          v-model:refer-image="referImage"
          v-model:size="size"
          v-model:style-val="styleVal"
          v-model:n="n"
          v-model:prompt-extend="promptExtend"
          v-model:watermark="watermark"
          v-model:negative-prompt="negativePrompt"
          :image-models="imageModels"
        />

        <!-- 视频生成控制面板(第 5 批拆出): 能力开关由后端下发, 这里只传"能不能用" -->
        <CreativeVideoPanel
          v-else
          :selected-video-model="selectedVideoModel"
          @update:selected-video-model="onSelectVideoModel"
          v-model:video-prompt="videoPrompt"
          v-model:video-duration="videoDuration"
          v-model:video-aspect="videoAspect"
          v-model:video-refer-image="videoReferImage"
          v-model:video-end-image="videoEndImage"
          v-model:video-negative-prompt="videoNegativePrompt"
          v-model:video-seed="videoSeed"
          :video-models="videoModels"
          :cap-end-image="capEndImage"
          :cap-negative-prompt="capNegativePrompt"
          :cap-seed="capSeed"
        />
      </div>

      <div class="cp-footer">
        <div class="thread-status" :class="{busy: activePool && activePool.available === 0}">
          <span class="ts-dot"></span>
          <span class="ts-text">{{ genType === 'image' ? '生成线程' : '视频线程' }} 可用 <b>{{ activePool ? activePool.available : '-' }}</b> / {{ activePool ? activePool.maxPoolSize : '-' }}<template v-if="activePool">（活跃 {{ activePool.activeCount }}）</template></span>
        </div>
        <button v-if="genType==='image'" class="gen-btn gradient-green" @click="generate" :disabled="!prompt.trim() || generating">{{ generating ? '生成中...' : `生成 ${n} 张` }}</button>
        <button v-else class="gen-btn gradient-green" @click="generateVideo" :disabled="!videoPrompt.trim() || videoGenerating">{{ videoGenerating ? '生成中...' : '生成视频' }}</button>
      </div>
    </aside>

    <!-- ===== 右栏: 预览 + 信息条 + 胶片条 ===== -->
    <div class="preview-area">
      <div class="pv-header">
        <div class="pv-title-wrap">
          <el-select v-model="currentProjectId" filterable placeholder="选择项目" size="default" class="proj-select" @change="switchProject">
            <el-option v-for="p in projects" :key="p.id" :label="p.name" :value="p.id" />
          </el-select>
          <span class="pv-tag">{{ genType === 'image' ? 'IMAGE' : 'VIDEO' }} · {{ genType === 'image' ? imageTotal : videoTotal }} {{ genType === 'image' ? '张' : '个' }}</span>
        </div>
        <div class="pv-actions">
          <button class="pv-btn" @click="newProject">+ 新建项目</button>
          <el-dropdown @command="onProjectCommand">
            <button class="pv-icon-btn" title="项目操作">⋯</button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="rename">重命名项目</el-dropdown-item>
                <el-dropdown-item command="delete" divided>删除项目</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <button class="pv-btn primary" :disabled="exporting || exportCount === 0" @click="exportZip">
            {{ exporting ? '打包中...' : '导出 ZIP' }}
          </button>
        </div>
      </div>

      <div class="pv-stage">
        <!-- 图片预览 -->
        <template v-if="genType==='image'">
          <ErrorState v-if="bootError" :message="bootError" @retry="bootstrap" />
          <div v-else-if="bootLoading" class="stage-skel">
            <SkeletonState variant="media" label="正在加载项目" />
          </div>
          <div v-else-if="!generating && images.length===0" class="empty">
            <img :src="logoUrl" class="empty-icon" alt="DCDR" /><p>等待生成</p><p class="hint">输入提示词并点击生成</p>
          </div>
          <!-- 选中失败记录: 用破裂图片占位 + 错误原因 -->
          <div v-else-if="!generating && selectedGenFailed" class="failed-preview">
            <div class="failed-preview-icon">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5"><rect x="3" y="3" width="18" height="18" rx="2" opacity="0.35"/><path d="M9 15l3-6 3 6M10 17h4" stroke-linecap="round" stroke-linejoin="round"/><path d="M5 5l14 14" stroke="currentColor" stroke-opacity="0.6" stroke-dasharray="2 3" stroke-linecap="round"/></svg>
            </div>
            <p class="failed-preview-title">图片生成失败</p>
            <p class="failed-preview-msg" v-if="currentSel && currentSel.errorMessage">{{ currentSel.errorMessage }}</p>
          </div>
          <img v-else-if="currentImg" :src="currentImg" class="result-img" />
          <div v-else-if="generating" class="empty">
            <img :src="logoUrl" class="empty-icon" alt="DCDR" /><p>正在生成 {{ doneCount }} / {{ totalCount }}</p><p class="hint">结果会实时出现在下方胶片条</p>
          </div>
          <div v-else class="empty">
            <img :src="logoUrl" class="empty-icon" alt="DCDR" /><p>等待生成</p><p class="hint">从下方胶片条选择一张查看</p>
          </div>
          <div v-if="!generating && (currentImg || currentSel)" class="stage-actions">
            <button class="act primary" @click="regenerate">重新生成</button>
            <button class="act secondary" @click="openDetail(currentSel)">查看详情</button>
            <a v-if="currentImg" class="act secondary" :href="currentImg" download>下载</a>
          </div>
        </template>

        <!-- 视频预览 -->
        <template v-else>
          <ErrorState v-if="bootError" :message="bootError" @retry="bootstrap" />
          <div v-else-if="bootLoading" class="stage-skel">
            <SkeletonState variant="media" label="正在加载项目" />
          </div>
          <div v-else-if="videoStatus==='pending' || videoStatus==='processing'" class="video-progress">
            <div class="vp-status">{{ videoStageLabel }}</div>
            <div class="vp-bar"><i :style="{ width: videoProgressPercent + '%' }"></i></div>
            <div class="vp-metrics">
              <div class="vp-metric">
                <span class="vp-metric-label">排队耗时</span>
                <span class="vp-metric-value">{{ videoQueueText }}</span>
              </div>
              <div class="vp-metric">
                <span class="vp-metric-label">渲染用时</span>
                <span class="vp-metric-value">{{ videoRenderText }}</span>
              </div>
            </div>
            <div class="vp-stage-track">
              <span class="vp-stage" :class="{active: videoStageIndex>=0, done: videoStageIndex>0}">① 排队</span>
              <span class="vp-stage" :class="{active: videoStageIndex>=1, done: videoStageIndex>1}">② 渲染</span>
              <span class="vp-stage" :class="{active: videoStageIndex>=2, done: videoStageIndex>2}">③ 收尾</span>
            </div>
            <p class="vp-tip">视频生成无真实进度，进度为阶段估算；排队/渲染时间取自后端真实时间节点</p>
          </div>
          <div v-else-if="!currentVideo && !resultVideo && !currentVideoSelFailed" class="empty">
            <img :src="logoUrl" class="empty-icon" alt="DCDR" /><p>等待生成视频</p><p class="hint">输入提示词并点击生成视频</p>
          </div>
          <!-- 选中失败视频记录: 占位展示 -->
          <div v-else-if="currentVideoSelFailed" class="failed-preview">
            <div class="failed-preview-icon"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5"><rect x="3" y="3" width="18" height="18" rx="2" opacity="0.35"/><path d="M9 15l3-6 3 6M10 17h4" stroke-linecap="round" stroke-linejoin="round"/><path d="M5 5l14 14" stroke="currentColor" stroke-opacity="0.6" stroke-dasharray="2 3" stroke-linecap="round"/></svg></div>
            <p class="failed-preview-title">视频生成失败</p>
            <p class="failed-preview-msg" v-if="currentVideoSelFailed.errorMessage">{{ currentVideoSelFailed.errorMessage }}</p>
          </div>
          <video v-else :src="currentVideo || resultVideo" class="result-img" controls autoplay loop></video>
          <div v-if="(currentVideo || resultVideo || currentVideoSelFailed) && !videoGenerating" class="stage-actions">
            <a v-if="currentVideo || resultVideo" class="act secondary" :href="currentVideo || resultVideo" download>下载</a>
            <button class="act secondary" @click="openDetail(currentVideoSelFailed || videos[videoSelIdx])">查看详情</button>
          </div>
        </template>
      </div>

      <!-- 参数信息条: 等宽字体, 一眼看清这条结果是怎么来的 -->
      <div class="pv-info" v-if="selMetaText">
        <span class="pi-meta">{{ selMetaText }}</span>
        <span class="pi-variant" v-if="selVariantText">{{ selVariantText }}</span>
      </div>

      <!-- 胶片条: 生成中显示实时任务, 空闲显示当前历史页(第 5 批拆出) -->
      <CreativeFilmstrip
        v-if="filmCells.length"
        :cells="filmCells"
        :generating="filmGenerating"
        :done-count="doneCount"
        :total-count="totalCount"
        :page="filmPage"
        :total-pages="filmTotalPages"
        :total="filmTotal"
        :gen-type="genType"
        :sel-idx="selIdx"
        @select="selectFilm"
        @go="filmGo"
        @detail="cell => openDetail(genAt(cell))"
      />
    </div>

    <!-- 详情弹窗 -->
    <GenerationDetailDialog
      :detail-gen="detailGen"
      @close="closeDetail"
      @apply-params="applyParams"
      @apply-video-params="applyVideoParams"
    />
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onUnmounted, watch } from 'vue'
import { usePolling } from '@/composables/usePolling'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  getProjects, createProject, generateImage, getGeneration, getGenerations,
  getThreadPoolStats, deleteProject, renameProject
} from '@/api'
import { generateVideo as submitVideoTask, getVideoStatus } from '@/api/video'
import { buildZip, downloadBlob } from '@/utils/zip'
import logoUrl from '@/assets/dcdr-logo.png'
import GenerationDetailDialog from '@/components/GenerationDetailDialog.vue'
import CreativeImagePanel from '@/components/CreativeImagePanel.vue'
import CreativeVideoPanel from '@/components/CreativeVideoPanel.vue'
import CreativeFilmstrip from '@/components/CreativeFilmstrip.vue'
import ErrorState from '@/components/ErrorState.vue'
import SkeletonState from '@/components/SkeletonState.vue'

const props = defineProps({ currentModel: String, imageModels: Array, videoModels: Array })
const emit = defineEmits(['update:currentModel'])
// 图片 / 视频 生成模式切换
const genType = ref('image')
// 图片/视频各自独立持有选中模型(以对应类型为准, 互不干扰)
// 默认取各自类型列表的第一项, 避免共用单一 currentModel 导致的互相串号
const selectedImageModel = ref('')
const selectedVideoModel = ref('')
/**
 * 模型列表就绪后初始化各自类型的选中项。
 * <p>
 * 顶栏已选过的模型优先继承: 切换模型不再自动跳页之后, 用户的典型路径变成"先在顶栏选好模型, 再自己进创作页" ——
 * 这时若仍无条件取列表第一项, 他刚才的选择会被无声覆盖。只有顶栏那个模型类型对不上(比如还是对话模型)时才回落默认。
 */
function syncDefaultModels() {
  const header = props.currentModel
  const inList = (list) => (list || []).some(m => m.name === header)
  if (!selectedImageModel.value) {
    selectedImageModel.value = inList(props.imageModels) ? header : (props.imageModels?.[0]?.name || '')
  }
  if (!selectedVideoModel.value) {
    selectedVideoModel.value = inList(props.videoModels) ? header : (props.videoModels?.[0]?.name || '')
  }
}
// 选中图片模型: 仅更新本地图片状态, 并回传顶栏(创作模式下展示用)
function onSelectImageModel(val) { selectedImageModel.value = val; emit('update:currentModel', val) }
// 选中视频模型: 仅更新本地视频状态
function onSelectVideoModel(val) {
  selectedVideoModel.value = val
  emit('update:currentModel', val)
  // 切换模型后清理不兼容的参数, 避免脏数据带入请求
  videoEndImage.value = ''
  videoNegativePrompt.value = ''
  videoSeed.value = null
}
// 同步顶栏模型: 无论默认初始化 / 手动切换 / 切换 Tab, 顶栏始终显示"当前类型选中的模型"
watch([selectedImageModel, selectedVideoModel, genType], () => {
  emit('update:currentModel', genType.value === 'video' ? selectedVideoModel.value : selectedImageModel.value)
})

// ===== 顶栏模型与本页的匹配 =====
// 顶栏切换模型已不再自动跳页(F-09-004 调整), 于是可能"停在创作页、顶栏却选着对话模型"。
// 本页的生成始终用下面自己选的图片/视频模型, 顶栏那个对话模型并不参与 —— 所以不拦生成, 只在使用时说清楚。
function isHeaderModelMismatch(kind) {
  if (!props.currentModel) return false
  const list = kind === 'video' ? (props.videoModels || []) : (props.imageModels || [])
  return !list.some(m => m.name === props.currentModel)
}

// 已提示过的顶栏模型名: 只在"换了一个不匹配的模型"之后提示一次, 而不是每次点生成都弹一遍
let mismatchHinted = ''

/**
 * 生成前的模型校验与提示。
 * <p>
 * 提示分两类, 都只在<b>真正点生成时</b>出现(切换模型时不打扰):
 * <ul>
 *   <li>硬拦截: 本页没有可用的图片/视频模型、或尚未选中 —— 这时确实无法生成;</li>
 *   <li>软提示: 顶栏选的是对话模型, 但本页会用自己选的模型生成 —— 说清楚用哪个, 避免"以为用的是顶栏那个"。</li>
 * </ul>
 *
 * @param {'image'|'video'} kind 生成类型
 * @returns true 表示可以继续生成
 */
function ensureCreativeModel(kind) {
  const isVideo = kind === 'video'
  const list = isVideo ? (props.videoModels || []) : (props.imageModels || [])
  const selected = isVideo ? selectedVideoModel.value : selectedImageModel.value
  const label = isVideo ? '视频' : '图片'
  if (!list.length) {
    ElMessage.warning(`当前没有可用的${label}生成模型, 请联系管理员在模型配置中启用`)
    return false
  }
  if (!selected) {
    ElMessage.warning(`请先选择${label}生成模型`)
    return false
  }
  if (isHeaderModelMismatch(kind) && mismatchHinted !== props.currentModel) {
    mismatchHinted = props.currentModel
    const hit = list.find(m => m.name === selected)
    ElMessage.info(`顶栏选中的是对话模型, 本次${label}生成使用「${hit?.label || selected}」`)
  }
  return true
}
const projects = ref([])
/** 首屏: 项目列表 + 首个项目的历史记录都还没到, 此时预览区显示占位而不是「等待生成」 */
const bootLoading = ref(true)
const bootError = ref('')
const currentProjectId = ref(null)
const prompt = ref('')
const referImage = ref('')
const size = ref('1024x1024')
const styleVal = ref('vivid')
const negativePrompt = ref('')
const n = ref(1)
const promptExtend = ref(true)
const watermark = ref(false)
const seed = ref(null)
const generating = ref(false)
// 生成进度: 总任务数 / 已完成数 / 逐张实时结果
const totalCount = ref(0)
const doneCount = ref(0)
const failedCount = ref(0)
const liveImages = ref([])
// 生成线程池运行态(可用线程等), 仅用于展示
const threadStats = ref(null)
// 线程池状态轮询见文件末尾 threadPolling(usePolling)
// 当前类型对应的线程池(图片/视频各一套), 供底部状态条展示
const activePool = computed(() => genType.value === 'image' ? threadStats.value?.imagePool : threadStats.value?.videoPool)
async function loadThreadPoolStats() {
  try { threadStats.value = await getThreadPoolStats() } catch (e) { /* 非关键指标, 忽略 */ }
}
const images = ref([])       // 当前页的图片 generation 对象数组 (后端分页)
const selIdx = ref(-1)
// 胶片条一页 4 格, 与"本次生成"的 4 格展位一致
const HISTORY_PAGE_SIZE = 4
const historyPage = ref(1)
const imageTotal = ref(0)
const historyTotalPages = computed(() => Math.max(1, Math.ceil(imageTotal.value / HISTORY_PAGE_SIZE)))
const pagedHistory = computed(() => images.value.map((g, idx) => ({ g, idx })))
const detailGen = ref(null)    // 当前查看的 generation
const exporting = ref(false)   // ZIP 打包中
// ===== 视频生成状态 =====
const videoPrompt = ref('')
const videoDuration = ref(5)
const videoAspect = ref('16:9')
const videoReferImage = ref('')   // 首帧参考图(图生视频, base64 dataURL)
const videoEndImage = ref('')     // 尾帧参考图(首尾帧模式, 仅可灵支持, 需配合首帧)
const videoNegativePrompt = ref('') // 反向提示词(仅万相支持)
const videoSeed = ref(null)       // 随机种子复现(仅万相支持)
// 当前视频模型支持的可选能力(由后端 ModelInfo.capabilities 下发)
const videoCaps = computed(() => {
  const m = props.videoModels?.find(x => x.name === selectedVideoModel.value)
  return m?.capabilities || []
})
const capEndImage = computed(() => videoCaps.value.includes('end-image'))
const capNegativePrompt = computed(() => videoCaps.value.includes('negative-prompt'))
const capSeed = computed(() => videoCaps.value.includes('seed'))
const videoGenerating = ref(false)
const resultVideo = ref('')
const videoStatus = ref('')   // pending | processing | succeeded | failed
let videoPollTimer = null
// 视频生成阶段式进度(纯前端估算, 厂商无真实百分比)
// 0: 排队 1: 渲染 2: 收尾 3: 完成(成功)
const videoStageIndex = ref(0)
// 各阶段预计耗时(秒); 渲染耗时与视频时长正相关
// 排队阶段不预测真实时长(取决于池空闲), 仅给一个上限用于估算爬升
const QUEUE_EST_SEC = 8
const videoStageEst = computed(() => {
  const dur = Number(videoDuration.value) || 5
  return [QUEUE_EST_SEC, Math.max(20, dur * 6), 6]   // 排队 / 渲染 / 收尾
})
const videoTotalEstSec = computed(() => videoStageEst.value.reduce((a, b) => a + b, 0))
const videoStartTs = ref(0)             // 提交时刻(ms, 前端记, 仅兜底)
const videoStageStartTs = ref(0)        // 进入当前阶段的时刻(ms)
const videoNow = ref(Date.now())        // 响应式时钟(每秒自增), 驱动进度/时长重算
// 后端真实时间节点(轮询回填): createdAt 提交时刻, startedAt 进入渲染时刻(ms), durationMs 总耗时
const videoCreatedAtMs = ref(0)
const videoStartedAtMs = ref(0)
const videoDurationMs = ref(0)
let videoRafTimer = null
// 基于计时 + 阶段推进的实时进度(估算值, 非厂商真实百分比)
const videoProgressPercent = computed(() => {
  if (videoStageIndex.value >= 3) return 100
  if (videoStageIndex.value === 0) {
    // 排队中: 缓慢爬升, 上限 15%(避免真实排队时长不可预测导致进度跑飞)
    const q = Math.min((videoNow.value - videoStageStartTs.value) / 1000 / QUEUE_EST_SEC, 1)
    return Math.round(Math.min(q, 1) * 15)
  }
  let done = 0
  for (let i = 0; i < videoStageIndex.value; i++) done += videoStageEst.value[i]
  const cur = videoStageEst.value[videoStageIndex.value] || 1
  const stageElapsed = (videoNow.value - videoStageStartTs.value) / 1000
  done += Math.min(stageElapsed, cur)
  return Math.max(0, Math.min(99, Math.round((done / videoTotalEstSec.value) * 100)))
})
// 排队耗时: 提交 -> 进入渲染; 渲染前实时(now-提交), 渲染开始后固定(startedAt-提交)
const videoQueueMs = computed(() => {
  if (!videoCreatedAtMs.value) return 0
  return videoStartedAtMs.value
    ? videoStartedAtMs.value - videoCreatedAtMs.value
    : Math.max(0, videoNow.value - videoCreatedAtMs.value)
})
// 渲染用时: 进入渲染 -> 完成; 渲染前为0, 渲染中实时(now-startedAt), 完成用 durationMs
const videoRenderMs = computed(() => {
  if (!videoStartedAtMs.value) return 0
  if (videoDurationMs.value) return videoDurationMs.value
  return Math.max(0, videoNow.value - videoStartedAtMs.value)
})
const videoQueueText = computed(() => fmtDuration(Math.floor(videoQueueMs.value / 1000)))
const videoRenderText = computed(() => fmtDuration(Math.floor(videoRenderMs.value / 1000)))
const videoStageLabel = computed(() => ['排队中...', '渲染中...', '收尾处理中...', '即将完成'][videoStageIndex.value] || '排队中...')
function fmtDuration(sec) {
  const m = Math.floor(sec / 60), s = sec % 60
  return m > 0 ? `${m}分${s}秒` : `${s}秒`
}
// 视频历史(按 type==='video' 区分, 与图片互不混入, 后端分页)
const videos = ref([])         // 当前页的视频 generation 对象数组
const videoSelIdx = ref(-1)
const videoHistoryPage = ref(1)
const videoTotal = ref(0)
const videoHistoryTotalPages = computed(() => Math.max(1, Math.ceil(videoTotal.value / HISTORY_PAGE_SIZE)))
const pagedVideoHistory = computed(() => videos.value.map((g, idx) => ({ g, idx })))
// 当前选中的视频(历史点击或刚生成)
const currentVideo = computed(() => videoSelIdx.value >= 0 ? videos.value[videoSelIdx.value]?.resultUrl : null)
// 选中的失败视频记录(用于占位/详情展示)
const currentVideoSelFailed = computed(() => videoSelIdx.value >= 0 && videos.value[videoSelIdx.value]?.status === 'failed' ? videos.value[videoSelIdx.value] : null)
const currentImg = computed(() => selIdx.value >= 0 ? images.value[selIdx.value]?.resultUrl : null)
// 当前选中的记录对象(含失败记录, 用于占位/详情/重生成)
const currentSel = computed(() => selIdx.value >= 0 ? images.value[selIdx.value] : null)
const selectedGenFailed = computed(() => currentSel.value && currentSel.value.status === 'failed')

/** 解析后端存的 paramsJson(可能为空或脏数据) */
function parseParams(g) {
  if (!g?.paramsJson) return {}
  try { return JSON.parse(g.paramsJson) || {} } catch (e) { return {} }
}
function pad2(v) { return String(v).padStart(2, '0') }
// 错误信息兜底提取(接口异常时 e 可能是 Error / {message} / 字符串)
function extractMessage(e) {
  if (!e) return ''
  if (typeof e === 'string') return e
  return e.message || e.error || ''
}

// ===== 胶片条 =====
// 生成中: 展示实时任务格(完成一张填一张); 空闲: 展示当前历史页
const filmCells = computed(() => {
  if (genType.value === 'image') {
    if (generating.value) {
      return liveImages.value.map((g, i) => ({
        key: 'live-' + i,
        url: g?.resultUrl || '',
        video: false,
        failed: g?.status === 'failed',
        busy: !g || (!g.resultUrl && g.status !== 'failed'),
        label: g?.status === 'failed' ? '失败' : (g?.resultUrl ? '' : '生成中'),
        idx: -1
      }))
    }
    return pagedHistory.value.map(item => ({
      key: item.g.id || ('h-' + item.idx),
      url: item.g.resultUrl || '',
      video: false,
      failed: item.g.status === 'failed',
      busy: false,
      label: item.g.status === 'failed' ? '失败' : '',
      idx: item.idx
    }))
  }
  if (videoGenerating.value) {
    return [{
      key: 'live-video', url: '', video: true, failed: false,
      busy: true, label: videoStageLabel.value, idx: -1
    }]
  }
  return pagedVideoHistory.value.map(item => ({
    key: item.g.id || ('v-' + item.idx),
    url: item.g.resultUrl || '',
    video: true,
    failed: item.g.status === 'failed',
    busy: false,
    label: item.g.status === 'failed' ? '失败' : '',
    idx: item.idx
  }))
})
const filmGenerating = computed(() => genType.value === 'image' ? generating.value : videoGenerating.value)
const filmPage = computed(() => genType.value === 'image' ? historyPage.value : videoHistoryPage.value)
const filmTotalPages = computed(() => genType.value === 'image' ? historyTotalPages.value : videoHistoryTotalPages.value)
const filmTotal = computed(() => genType.value === 'image' ? imageTotal.value : videoTotal.value)
function filmGo(p) {
  if (genType.value === 'image') changeImagePage(p)
  else changeVideoPage(p)
}
// 点击胶片格选中对应记录(图片/视频各自一套选中下标)
function selectFilm(cell) {
  if (genType.value === 'image') selIdx.value = cell.idx
  else videoSelIdx.value = cell.idx
}
function genAt(cell) {
  return genType.value === 'image' ? images.value[cell.idx] : videos.value[cell.idx]
}

// ===== 参数信息条 =====
const selMetaText = computed(() => {
  if (genType.value === 'image') {
    const g = currentSel.value
    if (!g) return ''
    const p = parseParams(g)
    const parts = [g.model, g.size]
    if (p.seed != null && p.seed !== '') parts.push('seed ' + p.seed)
    if (g.durationMs) parts.push((g.durationMs / 1000).toFixed(1) + ' s')
    return parts.filter(Boolean).join(' · ')
  }
  const g = videoSelIdx.value >= 0 ? videos.value[videoSelIdx.value] : null
  if (!g) return ''
  const p = parseParams(g)
  const parts = [g.model]
  if (p.duration) parts.push(String(p.duration))
  if (p.aspectRatio) parts.push(p.aspectRatio)
  if (g.durationMs) parts.push((g.durationMs / 1000).toFixed(1) + ' s')
  return parts.filter(Boolean).join(' · ')
})
const selVariantText = computed(() => {
  if (genType.value === 'image') {
    if (selIdx.value < 0 || !images.value.length) return ''
    return `变体 ${pad2(selIdx.value + 1)} / ${pad2(images.value.length)}`
  }
  if (videoSelIdx.value < 0 || !videos.value.length) return ''
  return `片段 ${pad2(videoSelIdx.value + 1)} / ${pad2(videos.value.length)}`
})

// ===== 项目操作 =====
const currentProjectName = computed(() => projects.value.find(p => p.id === currentProjectId.value)?.name || 'dcdr')
// 当前页可导出的文件数(仅终态成功记录)
const exportCount = computed(() => {
  const list = genType.value === 'image' ? images.value : videos.value
  return list.filter(g => g.resultUrl).length
})
async function onProjectCommand(cmd) {
  const p = projects.value.find(x => x.id === currentProjectId.value)
  if (!p) { ElMessage.warning('请先选择项目'); return }
  if (cmd === 'rename') {
    try {
      const { value } = await ElMessageBox.prompt('新的项目名称', '重命名项目', {
        inputValue: p.name,
        inputPattern: /\S/,
        inputErrorMessage: '名称不能为空',
        confirmButtonText: '保存',
        cancelButtonText: '取消'
      })
      await renameProject(p.id, String(value).trim())
      await loadProjects()
      ElMessage.success('已重命名')
    } catch (e) { /* 用户取消 */ }
  } else if (cmd === 'delete') {
    await removeProject(p)
  }
}
// 导出当前页所有成功文件为 ZIP(前端本地打包, 不经过后端)
async function exportZip() {
  const list = (genType.value === 'image' ? images.value : videos.value).filter(g => g.resultUrl)
  if (!list.length) { ElMessage.warning('当前页没有可导出的文件'); return }
  exporting.value = true
  try {
    const entries = []
    for (const [i, g] of list.entries()) {
      const resp = await fetch(g.resultUrl)
      if (!resp.ok) throw new Error(`第 ${i + 1} 个文件下载失败 (${resp.status})`)
      const buf = new Uint8Array(await resp.arrayBuffer())
      const ext = (g.resultUrl.split('?')[0].match(/\.(\w{2,5})$/) || [])[1] || (genType.value === 'image' ? 'png' : 'mp4')
      entries.push({ name: `${pad2(i + 1)}-${g.id || i}.${ext}`, data: buf })
    }
    downloadBlob(buildZip(entries), `${currentProjectName.value}.zip`)
    ElMessage.success(`已打包 ${entries.length} 个文件`)
  } catch (e) {
    console.error('导出 ZIP 失败', e)
    ElMessage.error('导出失败：' + (extractMessage(e) || '未知错误'))
  } finally {
    exporting.value = false
  }
}

async function loadProjects() { projects.value = await getProjects() }
// 从后端分页加载某项目下历史生成记录 (图片/视频各自分页, 互不混入)
// 加载当前页: 图片加载 historyPage, 视频加载 videoHistoryPage
async function loadProjectImages(id, newIds = null) {
  if (!id) { images.value = []; selIdx.value = -1; imageTotal.value = 0; videos.value = []; videoSelIdx.value = -1; videoTotal.value = 0; return }
  try {
    // 新生成记录优先跳到第 1 页 (最新在前), 便于自动定位
    if (newIds && newIds.length) {
      historyPage.value = 1
      videoHistoryPage.value = 1
    }
    await Promise.all([loadImagePage(id), loadVideoPage(id)])
    // 优先选中本次刚生成的记录(按 id 定位), 否则默认显示最新一张
    let imgSel = 0
    if (newIds && newIds.length) {
      const found = images.value.findIndex(g => newIds.includes(g.id))
      if (found >= 0) imgSel = found
    }
    selIdx.value = images.value.length ? imgSel : -1
    let vidSel = 0
    if (newIds && newIds.length) {
      const found = videos.value.findIndex(g => newIds.includes(g.id))
      if (found >= 0) vidSel = found
    }
    videoSelIdx.value = videos.value.length ? vidSel : -1
  } catch (e) { console.error('加载历史记录失败', e); images.value = []; selIdx.value = -1; imageTotal.value = 0; videos.value = []; videoSelIdx.value = -1; videoTotal.value = 0 }
}

// 图片历史分页加载 (后端仅返回终态: completed/failed, total 与展示一致)
async function loadImagePage(id) {
  const page = await getGenerations(id, { type: 'image', page: historyPage.value, size: HISTORY_PAGE_SIZE })
  images.value = page?.records || []
  imageTotal.value = page?.total || 0
  // 仅保留当前页范围内的选中(切换页后重置选中, 避免越界)
  if (selIdx.value >= images.value.length) selIdx.value = -1
}

// 视频历史分页加载 (后端仅返回终态)
async function loadVideoPage(id) {
  const page = await getGenerations(id, { type: 'video', page: videoHistoryPage.value, size: HISTORY_PAGE_SIZE })
  videos.value = page?.records || []
  videoTotal.value = page?.total || 0
  if (videoSelIdx.value >= videos.value.length) videoSelIdx.value = -1
}

// 图片历史翻页 (后端)
async function changeImagePage(p) {
  const max = historyTotalPages.value
  const next = Math.min(Math.max(p, 1), max)
  if (next === historyPage.value) return
  historyPage.value = next
  selIdx.value = -1
  await loadImagePage(currentProjectId.value)
}

// 视频历史翻页 (后端)
async function changeVideoPage(p) {
  const max = videoHistoryTotalPages.value
  const next = Math.min(Math.max(p, 1), max)
  if (next === videoHistoryPage.value) return
  videoHistoryPage.value = next
  videoSelIdx.value = -1
  await loadVideoPage(currentProjectId.value)
}
async function newProject() {
  const p = await createProject({ name: 'New Project', mode: 'image', model: selectedImageModel.value || props.currentModel })
  projects.value.unshift(p); currentProjectId.value = p.id
  images.value = []; selIdx.value = -1; historyPage.value = 1; imageTotal.value = 0
  videos.value = []; videoSelIdx.value = -1; videoHistoryPage.value = 1; videoTotal.value = 0
  prompt.value = ''
}
function openDetail(gen) {
  detailGen.value = gen
}
function closeDetail() {
  detailGen.value = null
}
/** 将详情中的参数套用到当前控制面板 */
function applyParams({ gen, params }) {
  if (!params || Object.keys(params).length === 0) {
    ElMessage.warning('该记录没有可套用的参数')
    return
  }
  const applied = []
  if (params.prompt) { prompt.value = params.prompt; applied.push('提示词') }
  if (params.size) size.value = params.size
  else if (gen.size) size.value = gen.size
  if (params.size || gen.size) applied.push('尺寸')
  if (params.style) { styleVal.value = params.style; applied.push('风格') }
  if (params.negativePrompt != null) { negativePrompt.value = params.negativePrompt; applied.push('反向提示词') }
  if (params.n != null) { n.value = params.n; applied.push('数量') }
  if (params.promptExtend != null) { promptExtend.value = params.promptExtend; applied.push('智能改写') }
  if (params.watermark != null) { watermark.value = params.watermark; applied.push('水印') }
  // 参考图(base64 未存储)无法回填
  if (params.hasReferImage) {
    ElMessage.info('参考图未保存，无法回填（仅记录使用了参考图）')
  }
  closeDetail()
  ElMessage.success('已套用：' + (applied.join('、') || '无可用字段'))
}
/** 把后端存的 duration 字符串(如 "5s")转成秒数 */
function parseDurationToSeconds(d) {
  if (typeof d === 'number') return d
  const m = String(d).match(/(\d+)/)
  return m ? parseInt(m[1], 10) : 5
}
/** 套用视频参数到视频控制面板 */
function applyVideoParams({ params }) {
  if (!params || Object.keys(params).length === 0) {
    ElMessage.warning('该记录没有可套用的参数')
    return
  }
  const applied = []
  if (params.prompt) { videoPrompt.value = params.prompt; applied.push('提示词') }
  if (params.aspectRatio) { videoAspect.value = params.aspectRatio; applied.push('比例') }
  if (params.duration) { videoDuration.value = parseDurationToSeconds(params.duration); applied.push('时长') }
  if (params.negativePrompt != null) { videoNegativePrompt.value = params.negativePrompt; applied.push('反向提示词') }
  if (params.seed != null) { videoSeed.value = params.seed; applied.push('随机种子') }
  if (params.model) {
    selectedVideoModel.value = params.model
    emit('update:currentModel', params.model)
    applied.push('模型')
  }
  // 首帧/尾帧(base64 未存储)无法回填
  const unfilled = []
  if (params.hasReferImage) unfilled.push('首帧参考图')
  if (params.hasEndImage) unfilled.push('尾帧参考图')
  if (unfilled.length) ElMessage.info(unfilled.join('、') + '未保存，无法回填（仅记录使用了参考图）')
  closeDetail()
  ElMessage.success('已套用：' + (applied.join('、') || '无可用字段'))
}
// 隐式确保有归属项目(直接生成但尚无项目时), 不重置用户输入
async function ensureProject() {
  if (currentProjectId.value) return
  const p = await createProject({ name: 'New Project', mode: 'image', model: selectedImageModel.value || props.currentModel })
  projects.value.unshift(p); currentProjectId.value = p.id
}
async function switchProject(id) {
  currentProjectId.value = id
  historyPage.value = 1
  videoHistoryPage.value = 1
  await loadProjectImages(id)
}

async function removeProject(p) {
  if (!confirm(`确定删除项目「${p.name}」？该操作不可恢复，项目下所有图片也会一并删除。`)) return
  try {
    await deleteProject(p.id)
    if (currentProjectId.value === p.id) {
      currentProjectId.value = null
      images.value = []
      selIdx.value = -1
      imageTotal.value = 0
      historyPage.value = 1
    }
    await loadProjects()
    if (!currentProjectId.value && projects.value.length) {
      currentProjectId.value = projects.value[0].id
      await loadProjectImages(currentProjectId.value)
    }
  } catch (e) {
    console.error('删除项目失败', e)
  }
}
// 参考图的读取在各自的表单组件里（纯前端动作，父组件不需要知道 FileReader 细节）
// 轮询生成任务状态, 直到完成/失败或超时
async function pollGeneration(id, interval = 2000, timeout = 180000) {
  const start = Date.now()
  while (Date.now() - start < timeout) {
    const g = await getGeneration(id)
    if (g && g.status && g.status !== 'pending') return g
    await new Promise(r => setTimeout(r, interval))
  }
  return null
}
// 重新生成: 用当前选中图片已保存的 prompt/参数回填控制面板后再提交,
// 这样即使文本框为空(如刷新页面/切换项目后)也能正常重生成, 而不是被守卫静默 return
async function regenerate() {
  const cur = images.value[selIdx.value]
  if (cur) {
    if (cur.prompt) prompt.value = cur.prompt
    if (cur.paramsJson) {
      try {
        const p = JSON.parse(cur.paramsJson)
        if (p.size) size.value = p.size
        if (p.style) styleVal.value = p.style
        if (p.negativePrompt != null) negativePrompt.value = p.negativePrompt
        if (p.n != null) n.value = p.n
        if (p.promptExtend != null) promptExtend.value = p.promptExtend
        if (p.watermark != null) watermark.value = p.watermark
      } catch (e) { console.error('解析重生成参数失败', e) }
    }
  }
  await generate()
}

async function generate() {
  if (!prompt.value.trim() || generating.value) return
  if (!ensureCreativeModel('image')) return
  if (!currentProjectId.value) await ensureProject()
  generating.value = true
  doneCount.value = 0
  failedCount.value = 0
  try {
    // 1. 提交任务, 立即拿到 n 条 pending 记录(每张独立一个任务)
    const tasks = await generateImage({
      model: selectedImageModel.value, prompt: prompt.value, size: size.value,
      style: styleVal.value, referImage: referImage.value || null,
      negativePrompt: negativePrompt.value || null,
      n: n.value,
      promptExtend: promptExtend.value,
      watermark: watermark.value,
      seed: seed.value || null,
      projectId: currentProjectId.value
    })
    totalCount.value = tasks.length
    liveImages.value = tasks.map(() => null)
    loadThreadPoolStats()   // 提交后立即反映线程占用
    // 2. 逐张轮询, 每完成一张即时填充并推进进度条
    let timedOut = false
    const newIds = []   // 本次成功生成的图片 id, 用于生成后自动定位到新图
    await Promise.all(tasks.map((t, idx) => (async () => {
      const r = await pollGeneration(t.id)
      if (r && r.status === 'completed' && r.resultUrl) {
        liveImages.value[idx] = r
        doneCount.value++
        if (r.id) newIds.push(r.id)
      } else if (r && r.status === 'failed') {
        liveImages.value[idx] = r   // 标记失败以展示失败角标
        failedCount.value++
      } else {
        timedOut = true
      }
    })()))
    // 3. 整批结束, 用权威数据刷新项目图片与计数, 并定位到刚生成的图片
    //    以下刷新即使失败也不应阻塞按钮复位(各自兜底, 不让 generating 卡死)
    try { await loadProjectImages(currentProjectId.value, newIds) }
    catch (e) { console.error('刷新历史图片失败', e); ElMessage.error('刷新历史图片失败，请手动刷新') }
    try { await loadProjects() }
    catch (e) { console.error('刷新项目列表失败', e) }
    if (failedCount.value) ElMessage.error(`有 ${failedCount.value} 张生成失败`)
    else if (timedOut && doneCount.value === 0) ElMessage.warning('生成超时，请稍后在项目历史中查看')
  } catch (e) {
    console.error(e)
    const msg = extractMessage(e) || e
    ElMessage.error('提交生成任务失败：' + msg)
  } finally {
    // 关键: 无论成功/失败/刷新异常, 都必须复位 generating, 否则按钮会卡死, 之后点击被静默忽略
    generating.value = false
  }
}
async function generateVideo() {
  if (!videoPrompt.value.trim() || videoGenerating.value) return
  if (!ensureCreativeModel('video')) return
  if (!currentProjectId.value) await ensureProject()
  videoGenerating.value = true
  resultVideo.value = ''
  videoStatus.value = 'pending'
  // 初始化阶段式进度
  videoStageIndex.value = 0
  videoStartTs.value = Date.now()
  videoStageStartTs.value = videoStartTs.value
  // 清空后端时间节点, 待轮询回填(createdAt 兜底用本地提交时刻)
  videoCreatedAtMs.value = videoStartTs.value
  videoStartedAtMs.value = 0
  videoDurationMs.value = 0
  startVideoProgressTicker()
  try {
    const data = await submitVideoTask({
      prompt: videoPrompt.value,
      model: selectedVideoModel.value,
      duration: videoDuration.value,
      aspectRatio: videoAspect.value,
      referImage: videoReferImage.value || null,
      endImage: capEndImage.value ? (videoEndImage.value || null) : null,
      negativePrompt: capNegativePrompt.value ? (videoNegativePrompt.value || null) : null,
      seed: capSeed.value ? (videoSeed.value || null) : null,
      projectId: currentProjectId.value
    })
    // 后端返回 pending 任务, 启动轮询
    startVideoPolling(data.id)
  } catch (e) {
    ElMessage.error(e?.message || '视频生成失败')
    videoStatus.value = ''
    stopVideoProgress()
  }
}
function startVideoPolling(id) {
  stopVideoPolling()
    const tick = async () => {
    try {
      const st = await getVideoStatus(id)
      videoStatus.value = st.status
      // 回填后端真实时间节点
      if (st.createdAt) videoCreatedAtMs.value = new Date(st.createdAt).getTime()
      if (st.startedAt) videoStartedAtMs.value = st.startedAt
      if (st.durationMs) videoDurationMs.value = st.durationMs
      if (st.status === 'completed' || st.status === 'succeeded') {
        // 真实完成, 进度拉满
        videoStageIndex.value = 3
        resultVideo.value = st.resultUrl
        stopVideoPolling()
        stopVideoProgress()
        // 刷新历史并定位到刚生成的视频
        if (currentProjectId.value) await loadProjectImages(currentProjectId.value, [st.id])
      } else if (st.status === 'processing') {
        // 后端真实回写: 已拿到线程, 进入渲染阶段(②)
        if (videoStageIndex.value < 1) {
          videoStageIndex.value = 1
          videoStageStartTs.value = videoNow.value
        }
      } else if (st.status === 'pending') {
        // 后端真实状态: 仍在队列中排队(①), 保底置阶段 0
        videoStageIndex.value = 0
        videoStageStartTs.value = videoStartTs.value
      } else if (st.status === 'failed') {
        ElMessage.error(st.error || '视频生成失败')
        stopVideoPolling()
        stopVideoProgress()
      }
    } catch (e) {
      // 单次查询失败仅提示, 不清进度 ticker, 也不停轮询(下次重试)
      ElMessage.warning(e?.message || '查询视频状态失败，将自动重试')
    }
  }
  tick()
  videoPollTimer = setInterval(tick, 3000)
}
function startVideoProgressTicker() {
  stopVideoProgressTicker()
  // 仅刷新响应式时钟 videoNow(驱动进度%/已等待时长重算)
  // 阶段(排队/渲染/收尾)完全由轮询返回的 status 决定, 不再用前端计时伪造推进
  videoRafTimer = setInterval(() => {
    videoNow.value = Date.now()
    // 安全上限: 超过 10 分钟仍无结果, 停止估算并提示(避免无限卡)
    if ((videoNow.value - videoStartTs.value) / 1000 > 600) {
      stopVideoProgress()
      ElMessage.error('视频生成超时（>10 分钟），请稍后在历史中查看或重试')
    }
  }, 1000)
}
function stopVideoProgressTicker() {
  if (videoRafTimer) { clearInterval(videoRafTimer); videoRafTimer = null }
}
// 统一收尾: 仅清理进度 ticker 与状态(由生成成功/失败调用, 不被轮询错误误杀)
function stopVideoProgress() {
  stopVideoProgressTicker()
  videoGenerating.value = false
}
function stopVideoPolling() {
  if (videoPollTimer) { clearInterval(videoPollTimer); videoPollTimer = null }
}
onMounted(async () => {
  await bootstrap()
  // 每 6s 刷新线程池状态, 展示实时可用线程(频率已调低, 降低请求压力)。
  // 走 usePolling: 标签页隐藏时停, 回来再续 —— 见 usePolling.js
  // 首屏数据由 start() 的 immediate 立刻拉一次, 不再单独 await 一遍(否则进页面就重复请求)
  threadPolling.start()
})

/** 首屏数据: 项目列表 + 首个项目的历史记录。失败要能重试, 不能停在「等待生成」 */
async function bootstrap() {
  bootError.value = ''
  bootLoading.value = true
  try {
    await loadProjects()
    // 模型列表由父组件注入(props), 此处初始化各自的默认选中(以对应类型为准)
    syncDefaultModels()
    if (projects.value.length) {
      currentProjectId.value = projects.value[0].id
      await loadProjectImages(currentProjectId.value)
    }
  } catch (e) {
    // 优先后端给的 message, 其次 axios 的 "Request failed with status code 500"
    bootError.value = e?.response?.data?.message || extractMessage(e) || '加载项目失败'
  } finally {
    bootLoading.value = false
  }
}
// autoStart=false: 由上面 onMounted 末尾显式 start()(首次数据也由它的 immediate 负责);
// 恢复可见时 immediate 会补拉一次
const threadPolling = usePolling(loadThreadPoolStats, 6000, { autoStart: false })
onUnmounted(() => { stopVideoPolling() })
</script>

<style scoped>
/* ===== 设计令牌 =====
   这页早于全站令牌层，自带一套 --surface / --text。现在通用色值直接用全局 --dcdr-*，只剩本页特有的 --cv-* 令牌(见 docs/frontend-optimization.md 第 4 项)，
   两套主题自动跟随 —— 不要再写 `:global(:root[data-theme='light']) .creative-mode`
   那种覆盖块：scoped 样式里那个写法会被错误解析，选择器落不到本页元素上
   （同一个错误之前把 <html> 的 opacity 打成了 0.1，整站发灰）。 */
.creative-mode {
  --cv-bg-glow: var(--dcdr-accent-wash);
  --cv-surface: var(--dcdr-surface-glass);
  --cv-surface-2: var(--dcdr-hover);
  --cv-surface-hover: var(--dcdr-hover);
  --cv-accent-glow: var(--dcdr-accent-wash);
  --cv-radius-card: 14px;
  --cv-radius-input: 10px;
  --cv-ease: cubic-bezier(0.4, 0, 0.2, 1);
  flex: 1; display: flex; overflow: hidden; position: relative;
  background:
    radial-gradient(1200px 800px at 0% 0%, var(--cv-bg-glow), transparent 55%),
    radial-gradient(1000px 700px at 100% 100%, var(--dcdr-accent-wash), transparent 55%),
    var(--dcdr-bg);
  color: var(--dcdr-text-1);
}

/* ===== 自定义滚动条 ===== */
.creative-mode ::-webkit-scrollbar { width: 8px; height: 8px; }
.creative-mode ::-webkit-scrollbar-track { background: transparent; }
.creative-mode ::-webkit-scrollbar-thumb { background: var(--dcdr-scroll-thumb); border-radius: var(--dcdr-radius-pill); }
.creative-mode ::-webkit-scrollbar-thumb:hover { background: var(--dcdr-scroll-thumb-hover); }

/* ===== 左栏: 生成控制面板 ===== */
.control-panel {
  width: 360px; flex: none; min-width: 0; display: flex; flex-direction: column;
  background: var(--dcdr-surface-faint);
  border-right: 1px solid var(--dcdr-border);
  -webkit-backdrop-filter: blur(20px); backdrop-filter: blur(20px);
}
.cp-tabs { flex: none; padding: 16px 18px 0; }
.cp-body { flex: 1; min-height: 0; overflow-y: auto; padding: 16px 18px 20px; }
.cp-footer {
  flex: none; display: flex; flex-direction: column; gap: 10px;
  padding: 12px 18px 16px; border-top: 1px solid var(--dcdr-border);
}

/* ===== 图片/视频 切换 Tab ===== */
.gen-type-tabs { display: flex; gap: 6px; background: var(--cv-surface); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill); padding: 4px; }
.gtab { flex: 1; text-align: center; padding: 8px 0; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); border-radius: var(--dcdr-radius-pill); cursor: pointer; transition: 0.2s var(--cv-ease); transition-property: var(--dcdr-transition-props); user-select: none; }
.gtab:hover { color: var(--dcdr-text-1); background: var(--cv-surface-hover); }
.gtab.active { color: #fff; background: linear-gradient(135deg, var(--dcdr-accent), var(--dcdr-accent-2)); box-shadow: 0 2px 12px var(--cv-accent-glow); }

/* 表单控件的样式在两个面板组件里，共用 styles/creative-form.css（--cv-* 令牌会继承进去） */

.thread-status {
  display: flex; align-items: center; gap: 9px;
  padding: 10px 12px; border-radius: 10px;
  background: var(--cv-surface); border: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2);
}
.thread-status .ts-dot {
  width: 8px; height: 8px; border-radius: 50%; background: var(--dcdr-success);
  box-shadow: 0 0 0 3px rgba(52, 211, 153, 0.18); flex-shrink: 0;
  animation: pulse-dot 2s ease-in-out infinite;
}
.thread-status.busy .ts-dot { background: var(--dcdr-warning); box-shadow: 0 0 0 3px rgba(251, 191, 36, 0.18); }
.thread-status .ts-text { line-height: 1.2; }
.thread-status .ts-text b { color: var(--dcdr-accent); font-weight: 600; font-variant-numeric: tabular-nums; }
@keyframes pulse-dot { 0%, 100% { opacity: 1; } 50% { opacity: 0.6; } }

.gen-btn {
  width: 100%; height: 44px; border: none;
  border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-sm); font-weight: 600;
  color: #fff; cursor: pointer; letter-spacing: 0.02em;
  box-shadow: 0 6px 22px rgba(46, 167, 255, 0.26);
  transition: 0.2s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.gen-btn:hover:not(:disabled) { filter: brightness(1.08); transform: translateY(-1px); box-shadow: 0 10px 28px rgba(46, 167, 255, 0.36); }
.gen-btn:active:not(:disabled) { transform: translateY(0); }
.gen-btn:disabled {
  cursor: not-allowed; box-shadow: inset 0 0 0 1px var(--dcdr-border);
  background: var(--dcdr-surface); color: var(--dcdr-text-3);
}

/* ===== 右栏: 预览 + 信息条 + 胶片条 ===== */
.preview-area {
  flex: 1; min-width: 0; display: flex; flex-direction: column;
  background: var(--dcdr-surface-faint);
}
.pv-header {
  flex: none; display: flex; align-items: center; justify-content: space-between;
  gap: 12px; padding: 12px 20px; border-bottom: 1px solid var(--dcdr-border);
}
.pv-title-wrap { display: flex; align-items: center; gap: 10px; min-width: 0; }
.proj-select { width: 220px; flex: none; }
.pv-tag {
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 1px;
  color: var(--dcdr-text-3); text-transform: uppercase; white-space: nowrap;
}
.pv-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.pv-btn {
  height: 30px; padding: 0 14px; border-radius: var(--dcdr-radius-pill);
  border: 1px solid var(--dcdr-border); background: var(--cv-surface); color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs); cursor: pointer; white-space: nowrap;
  transition: 0.18s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.pv-btn:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-border-strong); background: var(--cv-surface-2); }
.pv-btn.primary {
  background: linear-gradient(135deg, var(--dcdr-accent), var(--dcdr-accent-2));
  color: #fff; border-color: transparent; box-shadow: 0 2px 12px var(--cv-accent-glow);
}
.pv-btn.primary:hover { filter: brightness(1.08); }
.pv-btn:disabled { opacity: 0.5; cursor: not-allowed; }
.pv-icon-btn {
  width: 30px; height: 30px; border-radius: 8px; border: 1px solid var(--dcdr-border);
  background: var(--cv-surface); color: var(--dcdr-text-3); cursor: pointer;
  font-size: var(--dcdr-fs-md); line-height: 1; display: inline-flex; align-items: center; justify-content: center;
  transition: 0.18s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.pv-icon-btn:hover { color: var(--dcdr-text-1); background: var(--cv-surface-2); border-color: var(--dcdr-border-strong); }

.pv-stage {
  flex: 1; min-height: 0; position: relative; overflow: hidden;
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 18px; padding: 22px 26px;
}
.empty { text-align: center; color: var(--dcdr-text-3); }
/* 首屏占位: 与结果图同样的圆角区间, 加载完只换内容不换布局 */
.stage-skel { align-self: stretch; flex: 1; min-height: 0; display: flex; }
.stage-skel .skeleton { flex: 1; }
.empty-icon {
  width: 80px; height: 80px; border-radius: 18px; object-fit: cover;
  margin-bottom: 18px; opacity: 0.4; filter: grayscale(0.3);
  animation: float 4s ease-in-out infinite;
}
.empty p { color: var(--dcdr-text-2); font-size: var(--dcdr-fs-md); font-weight: 500; margin: 0; }
.hint { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); margin-top: 4px; font-weight: 400 !important; }
@keyframes float { 0%, 100% { transform: translateY(0); } 50% { transform: translateY(-8px); } }

.result-img {
  max-width: 100%; max-height: 100%; min-height: 0; border-radius: 14px;
  box-shadow: 0 20px 60px rgba(0, 0, 0, 0.6), 0 0 0 1px var(--dcdr-border);
  animation: fadein 0.4s var(--cv-ease);
}
.stage-actions { display: flex; gap: 10px; flex: none; }

/* ===== 失败记录占位(破裂图片) ===== */
.failed-preview {
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 10px; max-width: 85%; padding: 40px 48px; text-align: center;
  background: rgba(255, 255, 255, 0.02);
  border: 1px dashed rgba(248, 113, 113, 0.35); border-radius: 16px;
  color: var(--dcdr-text-3);
}
.failed-preview-icon {
  width: 96px; height: 96px; color: rgba(248, 113, 113, 0.55);
  filter: drop-shadow(0 0 18px rgba(248, 113, 113, 0.15));
}
.failed-preview-icon svg { width: 100%; height: 100%; }
.failed-preview-title { font-size: var(--dcdr-fs-lg); font-weight: 600; color: var(--dcdr-danger); margin: 0; }
.failed-preview-msg {
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); margin: 0; max-width: 420px;
  word-break: break-all; line-height: 1.6;
  background: rgba(248, 113, 113, 0.08); border-radius: 8px; padding: 8px 12px;
}

/* ===== 视频阶段式进度 ===== */
.video-progress {
  display: flex; flex-direction: column; align-items: center; justify-content: center;
  gap: 14px; width: 100%; max-width: 420px; padding: 24px;
}
@keyframes vp-bob { 0%, 100% { transform: translateY(0); } 50% { transform: translateY(-8px); } }
.vp-status { font-size: var(--dcdr-fs-lg); font-weight: 600; color: var(--dcdr-text-1); letter-spacing: 0.02em; }
.vp-bar {
  width: 100%; height: 8px; border-radius: var(--dcdr-radius-pill);
  background: rgba(255, 255, 255, 0.08); overflow: hidden; border: 1px solid var(--dcdr-border);
}
.vp-bar > i {
  display: block; height: 100%; border-radius: var(--dcdr-radius-pill);
  background: linear-gradient(90deg, var(--dcdr-accent), var(--dcdr-accent-2), var(--dcdr-success));
  background-size: 200% 100%;
  transition: width 0.5s var(--cv-ease);
  animation: vp-flow 1.6s linear infinite;
}
@keyframes vp-flow { 0% { background-position: 0% 0%; } 100% { background-position: 200% 0%; } }
.vp-metrics { display: flex; gap: 10px; margin-top: 4px; width: 100%; }
.vp-metric { flex: 1; background: var(--cv-accent-glow); border: 1px solid var(--dcdr-border); border-radius: 8px; padding: 4px 8px; display: flex; flex-direction: column; gap: 2px; }
.vp-metric-label { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); }
.vp-metric-value { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-accent); font-variant-numeric: tabular-nums; }
.vp-stage-track { display: flex; gap: 10px; margin-top: 4px; }
.vp-stage {
  font-size: var(--dcdr-fs-xs); padding: 4px 12px; border-radius: var(--dcdr-radius-pill);
  background: var(--cv-surface); border: 1px solid var(--dcdr-border); color: var(--dcdr-text-3);
  transition: 0.3s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.vp-stage.active { color: var(--dcdr-accent); border-color: var(--dcdr-accent); background: var(--cv-accent-glow); }
.vp-stage.done { color: var(--dcdr-success); border-color: rgba(52, 211, 153, 0.4); background: rgba(52, 211, 153, 0.12); }
.vp-tip { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin: 0; text-align: center; }

/* ===== 参数信息条 ===== */
.pv-info {
  flex: none; display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding: 9px 20px; border-top: 1px solid var(--dcdr-border);
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); letter-spacing: 0.04em;
  color: var(--dcdr-text-3); white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.pv-info .pi-variant { color: var(--dcdr-text-2); flex: none; }

/* 胶片条样式随组件搬进 CreativeFilmstrip.vue */
@keyframes fadein { from { opacity: 0; } to { opacity: 1; } }

/* ===== 操作按钮(预览区下方) ===== */
.act {
  padding: 9px 20px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  font-size: var(--dcdr-fs-sm); cursor: pointer; text-decoration: none; display: inline-flex; align-items: center;
  font-weight: 500; -webkit-backdrop-filter: blur(12px); backdrop-filter: blur(12px);
  transition: 0.2s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.act.primary {
  background: var(--dcdr-accent-grad); color: #fff;
  border-color: transparent; box-shadow: 0 4px 16px rgba(46, 167, 255, 0.28);
}
.act.primary:hover { filter: brightness(1.08); transform: translateY(-1px); }
.act.secondary { background: var(--cv-surface); color: var(--dcdr-text-1); }
.act.secondary:hover { background: var(--cv-surface-2); border-color: var(--dcdr-border-strong); }
</style>
