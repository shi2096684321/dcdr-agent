<template>
  <!-- 语言包: Element Plus 未配置 locale 时默认英文, 于是下拉框空态是 "Select"、
       分页是 "Total 12"、日期面板是 "Nov 2026" —— 与全站中文混在一起。
       config-provider 只渲染插槽(不产生额外 DOM), 包在最外层即可让所有 el-* 组件生效。 -->
  <el-config-provider :locale="zhCn">
    <div class="app-container">
      <a class="skip-link" href="#app-main">跳到主内容</a>
      <!-- 装饰层：辉光 + 网格。纯视觉，不接任何事件 -->
      <div class="app-bg" aria-hidden="true">
        <div class="app-bg__glow app-bg__glow--cyan" />
        <div class="app-bg__glow app-bg__glow--violet" />
        <div class="app-bg__glow app-bg__glow--mint" />
        <div class="app-bg__grid" />
      </div>

      <!-- V2.2: 认证状态未确认时显示加载占位, 避免子组件在 Token 校验完成前发起 API 请求 -->
      <div v-if="!authReady" class="auth-loading">
        <div class="auth-loading-spinner" />
        <p>正在加载…</p>
      </div>
      <AuthView v-else-if="!authStore.isLoggedIn && showAuth" @success="onAuthSuccess" />
      <template v-else>
        <!-- 模型选择器 / 联网搜索开关都已挪到对话输入区(见 ChatInputBox / ModelPicker),
             顶栏只留全局入口: 命令面板、主题、用户菜单 -->
        <AppHeader
          @show-auth="showAuth = true"
          @update:mode="requestMode"
          @open-palette="paletteOpen = true"
        />

        <div class="app-body">
          <IconRail :model-value="mode" :items="NAV_ITEMS" @update:model-value="requestMode" />

          <main id="app-main" class="app-main">
            <!-- 对话页切走时只停用、不卸载：保留 SSE 读取与流式状态，返回后继续展示。
                 V4.0: 「对话」与「空间」是同一个 ChatView 的两种用途, 由 session-mode 区分:
                 对话零文件工具, 空间按授权档位给文件与命令能力(见 docs/02-版本规划/V4.0-规划 第 10 节)。
                 key 不能省: KeepAlive 按 vnode key 缓存, 同类型组件不给 key 会共用一个实例 ——
                 表现为切到「空间」后会话列表、流式状态、当前会话全是「对话」那边的。 -->
            <KeepAlive>
              <ChatView
                v-if="mode === 'chat'"
                key="chat"
                session-mode="chat"
                v-model:current-model="currentModel"
                v-model:web-search="webSearch"
                v-model:thinking-enabled="thinkingEnabled"
                :models="models"
              />
              <ChatView
                v-else-if="mode === 'space'"
                key="space"
                session-mode="agent"
                v-model:current-model="currentModel"
                v-model:web-search="webSearch"
                v-model:thinking-enabled="thinkingEnabled"
                :models="models"
              />
            </KeepAlive>
            <CreativeView
              v-if="mode === 'creative'"
              :current-model="currentModel"
              :image-models="imageModels"
              :video-models="videoModels"
              @update:current-model="currentModel = $event"
            />
            <KnowledgeBaseView v-else-if="mode === 'knowledge'" />
            <!-- 三个工作台: 各自把同类页面收在一个入口下, 内部二级切换 -->
            <ExpertHubView v-else-if="mode === 'expert'" />
            <AutoHubView v-else-if="mode === 'auto'" />
            <OpsHubView v-else-if="mode === 'ops'" />
            <MemoryView v-else-if="mode === 'memory'" />
            <AdminView v-else-if="mode === 'admin' && authStore.isAdmin" />
          </main>
        </div>
      </template>

      <CommandPalette
        v-model="commandOpen"
        :nav-items="NAV_ITEMS"
        :is-admin="authStore.isAdmin"
        @select="onCommandSelect"
      />
    </div>
  </el-config-provider>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch, defineAsyncComponent } from 'vue'
import { ElMessage } from 'element-plus'
// 中文字典: 组件内文案(分页 / 日期面板 / 空态 / 确认框按钮)全部走它, 不自己拼中文
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'
import { useThemeStore } from '@/stores/theme'
import { NAV_ITEMS, NAV_SHORTCUTS } from '@/constants/nav'
import { confirmLeave } from '@/utils/unsavedGuard'
import AppHeader from '@/components/AppHeader.vue'
import IconRail from '@/components/IconRail.vue'
import CommandPalette from '@/components/CommandPalette.vue'
import PageLoading from '@/components/PageLoading.vue'
import PageLoadError from '@/components/PageLoadError.vue'

// 首屏视图（对话页 / 登录页）也走异步加载：它们是入口 chunk 里最大的一块，
// 同步引入会让首屏 JS 长期卡在预算线上。其余视图同样按需拆包，
// 第一次切过去时才下载对应 chunk（见 docs/04-测试与质量/04-前端优化清单.md 第 9 项）。
//
// 拆包有个代价: chunk 到货之前组件并不存在, 切过去那一下内容区是空的 —— 点了像没反应。
// 所以统一套一层 asyncView: 下载超过 120ms 才显示加载画面(更快的不要闪一下);
// 下载失败(发版后旧标签点新入口, 旧 chunk 已 404)显示"刷新页面"而不是永久空白。
const asyncView = (loader) => defineAsyncComponent({
  loader,
  loadingComponent: PageLoading,
  errorComponent: PageLoadError,
  delay: 120,
  timeout: 20000
})

const ChatView = asyncView(() => import('@/views/ChatView.vue'))
const AuthView = asyncView(() => import('@/views/AuthView.vue'))
const CreativeView = asyncView(() => import('@/views/CreativeView.vue'))
const KnowledgeBaseView = asyncView(() => import('@/views/KnowledgeBaseView.vue'))
// 三个工作台容器: 内部再挂各自的二级页(专家/技能/市场、工作流/DAG/定时、
// 监控/调用链/路由/检索健康), 故那些视图不在 App 层引用; 容器拆包后二级页也跟着进各自的 chunk
const ExpertHubView = asyncView(() => import('@/views/ExpertHubView.vue'))
const AutoHubView = asyncView(() => import('@/views/AutoHubView.vue'))
const OpsHubView = asyncView(() => import('@/views/OpsHubView.vue'))
const MemoryView = asyncView(() => import('@/views/MemoryView.vue'))
const AdminView = asyncView(() => import('@/views/AdminView.vue'))

// 登录后空闲时预取最常用的两个视图, 让第一次切换几乎无等待(失败无所谓, 真正切换时会重试)
const prefetchViews = () => {
  const run = () => { import('@/views/KnowledgeBaseView.vue').catch(() => {}); import('@/views/CreativeView.vue').catch(() => {}) }
  ;(window.requestIdleCallback || ((fn) => setTimeout(fn, 2000)))(run)
}

const authStore = useAuthStore()
const modelStore = useModelStore()
const themeStore = useThemeStore()

const mode = ref('chat')
const models = computed(() => modelStore.models)
const currentModel = ref('')
const webSearch = ref(false)
// 深度思考开关(仅思考型模型生效): false 时后端传厂商参数真关闭, 省思考 token 与首字延迟
const thinkingEnabled = ref(true)
// 控制 AuthView 显示: 启动时若已有 Token 则尝试拉取用户, 失败时再显示登录页
const showAuth = ref(false)
// V2.2: 认证状态确认标志, false 时显示加载占位, 阻止子组件 onMounted 发起 API 请求
const authReady = ref(false)
// ⌘K 全局命令面板
const commandOpen = ref(false)

const imageModels = computed(() => modelStore.imageModels)
const videoModels = computed(() => modelStore.videoModels)

/**
 * 对话 / 空间与创作共用 currentModel，但创作页选模型时会把 currentModel 改成图片/视频模型。
 * 切回对话若直接沿用，输入框会显示图片模型名（或 custom:xxx），发送也会带错模型。
 * 这里记住最近一次选过的对话模型，切回对话/空间时换回来；都没有则回到默认对话模型。
 */
const lastChatModel = ref('')
const isChatModel = (name) => (modelStore.chatModels || []).some((m) => m.name === name)
watch(currentModel, (v) => {
  if (isChatModel(v)) lastChatModel.value = v
})
watch(mode, (m) => {
  if (m !== 'chat' && m !== 'space') return
  if (isChatModel(currentModel.value)) return
  currentModel.value = lastChatModel.value || modelStore.defaultChatModelName()
})

async function loadModels() {
  try {
    await modelStore.loadModels()
    currentModel.value = modelStore.defaultChatModelName()
  } catch (e) {
    // 失败也需可见, 否则表现为"登录后没加载模型"
    console.error('[App] 加载模型列表失败:', e)
  }
  // 每条"已登录"路径都会走到这里: 顺手在空闲时预取常用视图
  prefetchViews()
}

function onAuthSuccess() {
  showAuth.value = false
  authReady.value = true
  mode.value = 'chat'
  loadModels()
}

/**
 * 用户主动切换一级入口: 会卸载当前页面, 有未保存的改动(目前是 DAG 画布)时先确认。
 * onAuthSuccess / 401 这类系统性的跳转不走这里 —— 登录态都没了, 拦着也没有意义。
 */
function requestMode(target) {
  if (target === mode.value) return
  confirmLeave().then((ok) => { if (ok) mode.value = target })
}

function onCommandSelect(cmd) {
  if (cmd.type === 'nav') {
    requestMode(cmd.value)
    return
  }
  if (cmd.type === 'theme') {
    themeStore.setMode(cmd.value)
    return
  }
  if (cmd.type === 'action' && cmd.value === 'toggle-theme') {
    themeStore.toggle()
  }
}

/**
 * 全局快捷键：
 *   修饰键+K 命令面板（Mac 为 ⌘K，Windows 为 Ctrl+K）
 *   修饰键+1…8 切换一级入口（与图标轨道顺序一致；V4.0 起含「空间」）
 */
function onKeydown(e) {
  const meta = e.metaKey || e.ctrlKey
  if (!meta) return

  const key = e.key.toLowerCase()
  if (key === 'k') {
    e.preventDefault()
    commandOpen.value = !commandOpen.value
    return
  }

  const target = NAV_SHORTCUTS[e.key]
  if (target && authStore.isLoggedIn) {
    e.preventDefault()
    requestMode(target)
  }
}

// V2.2: 监听 401 事件需在 onMounted 之前注册, 避免子组件请求先返回 401 时错过事件
function handleUnauthorized() {
  showAuth.value = true
  authReady.value = true
  mode.value = 'chat'
  ElMessage.warning('登录已过期, 请重新登录')
}

window.addEventListener('auth:unauthorized', handleUnauthorized)
window.addEventListener('keydown', onKeydown)

onMounted(async () => {
  // V2.2: 启动时校验已有 Token, 有效则恢复登录态, 无效则显示登录页
  if (authStore.accessToken) {
    const user = await authStore.fetchCurrentUser()
    if (!user) {
      showAuth.value = true
      authReady.value = true
      return
    }
  } else {
    showAuth.value = true
    authReady.value = true
    return
  }
  authReady.value = true
  await loadModels()
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  window.removeEventListener('auth:unauthorized', handleUnauthorized)
})

// 双保险: 登录态变为已登录时(无论通过 emit 还是刷新恢复)都确保拉取模型列表
watch(
  () => authStore.isLoggedIn,
  (loggedIn, was) => {
    if (loggedIn && !was) loadModels()
  }
)
</script>

<style scoped>
.app-container {
  position: relative;
  height: 100vh;
  display: flex;
  flex-direction: column;
  background: var(--dcdr-bg);
  color: var(--dcdr-text-1);
  overflow: hidden;
}

/* ---------- 装饰层 ---------- */
.app-bg {
  position: absolute;
  inset: 0;
  pointer-events: none;
  overflow: hidden;
  z-index: 0;
}

.app-bg__glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(80px);
  /* 深色下辉光是"光"，浅色下它只能是"极淡的冷色阴影"，否则整屏发灰。
     强度由令牌控制 —— 不要在这里写 :global(:root[data-theme='light']) 覆盖：
     那个写法在 scoped 样式里会被错误解析，把 opacity 落到 <html> 上，
     导致整个页面（含正文）被压到一成不透明度。 */
  opacity: var(--dcdr-glow-opacity);
}


.app-bg__glow--cyan {
  top: -46%;
  left: 24%;
  width: 1100px;
  height: 1000px;
  background: radial-gradient(circle, rgba(46, 167, 255, 0.35) 0%, rgba(93, 82, 255, 0.14) 48%, transparent 72%);
}

.app-bg__glow--violet {
  bottom: -34%;
  left: -18%;
  width: 920px;
  height: 820px;
  background: radial-gradient(circle, rgba(147, 129, 255, 0.26) 0%, rgba(70, 46, 160, 0.1) 50%, transparent 74%);
}

.app-bg__glow--mint {
  right: -12%;
  bottom: -18%;
  width: 720px;
  height: 620px;
  background: radial-gradient(circle, rgba(19, 221, 196, 0.18) 0%, transparent 70%);
}

.app-bg__grid {
  position: absolute;
  inset: 0;
  background-image:
    linear-gradient(to right, var(--dcdr-grid) 1px, transparent 1px),
    linear-gradient(to bottom, var(--dcdr-grid) 1px, transparent 1px);
  background-size: 80px 80px;
  -webkit-mask-image: radial-gradient(ellipse 90% 72% at 50% 0%, #000 18%, transparent 76%);
  mask-image: radial-gradient(ellipse 90% 72% at 50% 0%, #000 18%, transparent 76%);
}

/* ---------- 结构 ---------- */
.app-body {
  position: relative;
  z-index: 1;
  flex: 1;
  display: flex;
  min-height: 0;
  overflow: hidden;
}

.app-main {
  flex: 1;
  display: flex;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

/* ---------- 认证加载 ---------- */
.auth-loading {
  position: relative;
  z-index: 1;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 16px;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
}

.auth-loading-spinner {
  width: 32px;
  height: 32px;
  border: 3px solid var(--dcdr-border);
  border-top-color: var(--dcdr-accent);
  border-radius: 50%;
  animation: spin 0.8s linear infinite;
  box-shadow: var(--dcdr-glow-accent);
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
