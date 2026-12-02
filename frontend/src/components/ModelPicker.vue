<template>
  <!-- 模型选择器 + 自定义模型管理(原在顶栏 AppHeader, 现挪到对话输入区)。
       自带两个弹窗: 下拉末尾的「管理自定义模型」是唯一入口, 所以这个组件必须
       同时持有下拉和管理入口 —— 拆成两处会出现"下拉在这、弹窗在那"的耦合。
       行内不再挂思考强度条与编辑图标: 悬停模型名一行会展开详情卡片。 -->
  <div class="model-picker" @blur.capture="onRootBlur">
    <!-- fit-input-width=false: 触发区只有 172px, 而模型名常带日期后缀 + 类型徽章,
         下拉面板跟触发器同宽会把选项撑成省略号; 让面板按内容展开 -->
    <el-select :model-value="model" placeholder="选择模型" class="model-select"
               :fit-input-width="false" @change="onModelChange" @visible-change="onDropdownVisible">
      <!-- 收起状态也带模型图标: 与下拉项一致, 一眼看出当前在跟哪个厂商的模型对话 -->
      <template #prefix>
        <span v-if="currentIcon" class="model-logo trigger-logo" aria-hidden="true" v-html="currentIcon" />
      </template>
      <el-option-group label="内置模型">
        <el-option v-for="m in platformChatModels" :key="m.name" :label="m.label" :value="m.name">
          <!-- 不再挂「对话」徽章: 分组标题已经写了「内置模型」, 徽章是重复信息, 还会和文字基线打架 -->
          <span class="model-opt-row">
            <!-- 悬停这一行看模型详情（简介 / 思考强度 / 上下文大小）；右侧不再挂三格强度图标 -->
            <ModelDetailPopover :model="m" :disabled="!dropdownOpen">
              <span class="model-opt">
                <span v-if="iconOf(m)" class="model-logo" aria-hidden="true" v-html="iconOf(m)" />
                <span class="model-label">{{ m.label }}</span>
                <span v-if="ctxOf(m)" class="model-ctx" :class="{ overridden: ctxOverridden(m) }"
                      :title="ctxTitle(m)">{{ ctxOf(m) }}</span>
              </span>
            </ModelDetailPopover>
          </span>
        </el-option>
      </el-option-group>
      <el-option-group v-if="customModels.length" label="我的自定义模型">
        <el-option v-for="m in customModels" :key="m.name" :label="m.label" :value="m.name">
          <!-- 名称与右侧控件同处一条 flex 轴线: li 是 34px 行盒, 靠 inline 布局时控件会贴到行盒顶边。
               分组标题已写明「我的自定义模型」, 不再挂「自定义」徽章。
               行内编辑图标已去掉: 编辑入口统一留在「管理自定义模型」弹窗, 行上只保留模型名作为悬浮点 -->
          <span class="model-opt-row">
            <ModelDetailPopover :model="m" :disabled="!dropdownOpen">
              <span class="model-opt">
                <span v-if="iconOf(m)" class="model-logo" aria-hidden="true" v-html="iconOf(m)" />
                <span class="model-label">{{ m.label }}</span>
              </span>
            </ModelDetailPopover>
          </span>
        </el-option>
      </el-option-group>
      <el-option :value="MANAGE_MODELS" label="管理自定义模型">
        <span class="manage-models">＋ 管理自定义模型</span>
      </el-option>
    </el-select>

    <!-- 自定义模型管理 -->
    <el-dialog v-model="umVisible" title="管理自定义模型" width="560px">
      <div class="um-toolbar">
        <span class="um-tip">自定义 OpenAI 兼容 LLM（base-url + API Key + 模型名），保存后即可在下拉中选择</span>
        <el-button type="primary" size="small" @click="openUmCreate">新增</el-button>
      </div>
      <div class="um-list" v-loading="umLoading">
        <div v-for="m in umItems" :key="m.id" class="um-item">
          <div class="um-info">
            <span class="um-name">{{ m.name || m.model }}</span>
            <el-tag size="small" :type="m.enabled ? 'success' : 'info'">{{ m.enabled ? '启用' : '禁用' }}</el-tag>
            <span class="um-model">{{ m.model }}</span>
          </div>
          <div class="um-ops">
            <el-button size="small" @click="openUmEdit(m)">编辑</el-button>
            <el-button size="small" type="danger" plain @click="deleteUm(m)">删除</el-button>
          </div>
        </div>
        <div v-if="!umLoading && !umItems.length" class="um-empty">暂无自定义模型，点击「新增」配置一个</div>
      </div>
    </el-dialog>

    <!-- 自定义模型新增/编辑表单 -->
    <el-dialog v-model="umFormVisible" :title="umTitle" width="500px">
      <el-form label-width="92px">
        <el-form-item label="选择厂商">
          <el-select v-model="umPreset" placeholder="内置常见厂商(自动填 endpoint)" clearable filterable style="width: 100%">
            <el-option v-for="p in PRESETS" :key="p.label" :label="p.label" :value="p.label">
              <span>{{ p.label }}</span>
              <span class="um-preset-url">{{ p.baseUrl }}</span>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="umForm.name" placeholder="如: 我的 DeepSeek" maxlength="64" />
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="umForm.baseUrl" placeholder="https://api.deepseek.com" />
        </el-form-item>
        <el-form-item label="API Key" :required="!umForm.id">
          <el-input v-model="umForm.apiKey" type="password" show-password :placeholder="umForm.id ? '留空则保留原 Key' : 'sk-xxx'" />
        </el-form-item>
        <el-form-item label="模型名" required>
          <el-input v-model="umForm.model" :placeholder="defaultModelPlaceholder" />
        </el-form-item>
        <el-form-item label="采样温度">
          <el-input-number v-model="umForm.temperature" :min="0" :max="2" :step="0.1" />
        </el-form-item>
        <el-form-item label="单次输出上限">
          <el-select v-model="umForm.limitChoice" style="width: 100%">
            <el-option v-for="o in outputLimitOptions" :key="String(o.value)" :label="o.label" :value="o.value" />
          </el-select>
          <div class="um-tip">模型一次最多能写多少。思考型模型的思考与正文<b>共用</b>这份预算，选小了会「想完就没、正文空白」；拿不准就留在「自动」。</div>
        </el-form-item>
        <el-form-item label="思考档位">
          <el-select v-model="umForm.thinkingEfforts" style="width: 100%">
            <el-option v-for="o in THINKING_EFFORT_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
          </el-select>
          <div class="um-tip">决定这个模型在模型列表里能调哪几档（即厂商的 <code>reasoning_effort</code>）。「自动」按 Base URL 识别厂商，识别不出就不可调；明确知道型号支持哪些档位时再手选。</div>
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="umForm.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="umFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="umSaving" @click="submitUm">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { reactive, ref, computed, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useModelStore } from '@/stores/model'
import ModelDetailPopover from '@/components/ModelDetailPopover.vue'
import { useModelIcons } from '@/composables/useModelIcons'
import { formatWindow } from '@/utils/modelMeta'
import { resolveModelBrand } from '@/utils/modelLogo'
import { getUserModels, createUserModel, updateUserModel, deleteUserModel, extractMessage } from '@/api'

const props = defineProps({
  /** 当前选中的模型名 */
  model: { type: String, default: '' },
  /** 全量模型列表(含对话 / 图片 / 视频 / 自定义) */
  models: { type: Array, default: () => [] }
})
const emit = defineEmits(['update:model'])

// 模型下拉中的"管理自定义模型"哨兵选项值
const MANAGE_MODELS = '__manage_models__'

/**
 * 详情卡片里的滑块会抢焦点（Element Plus 的 slider 在自己的 mousedown 里主动 focus），
 * el-select 的 input 一失焦就收起下拉 —— 表现是"按住滑块，下拉和卡片立刻消失，根本没法调"。
 * <p>卡片是 teleport 到 body 的，el-select 的 focus 控制器只认自己 tooltip 内的元素，
 * 所以这里在根节点用捕获阶段拦掉这次 blur：新焦点落在详情卡片里时不把失焦交给 el-select。
 */
function onRootBlur(e) {
  const next = e.relatedTarget
  if (next instanceof Element && next.closest('.model-detail-popper')) e.stopPropagation()
}

/**
 * 下拉是否展开。只用来给行的详情卡片做开关。
 * <p>为什么需要：卡片是 teleport 到 body 的浮层，选择模型时下拉一收起，它的参照元素被
 * display:none 掉、尺寸归零，浮动定位会把卡片重算到视口 (0,0)；而卡片本身要等 hide-after
 * 160ms 才关 —— 表现就是"切换模型时左上角闪一下"。下关闭的同一帧把卡片禁用，这个中间态不存在。
 */
const dropdownOpen = ref(false)
function onDropdownVisible(visible) {
  dropdownOpen.value = visible
}

const isCustom = (m) => typeof m.name === 'string' && m.name.startsWith('custom:')

// 内置常见 OpenAI 兼容厂商 (V3.1)
const PRESETS = [
  { label: 'DeepSeek', baseUrl: 'https://api.deepseek.com', model: 'deepseek-chat' },
  { label: '通义千问 (DashScope)', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode/v1', model: 'qwen-plus' },
  { label: '智谱 GLM', baseUrl: 'https://open.bigmodel.cn/api/paas/v4', model: 'glm-4-plus' },
  { label: 'Kimi (Moonshot)', baseUrl: 'https://api.moonshot.cn/v1', model: 'moonshot-v1-8k' },
  { label: '百度文心 (千帆)', baseUrl: 'https://qianfan.baidubce.com/v2', model: 'ernie-5.1' },
  { label: '腾讯混元 (TokenHub)', baseUrl: 'https://tokenhub.tencentmaas.com/v1', model: 'hy4' },
  { label: 'MiniMax', baseUrl: 'https://api.minimax.cn/v1', model: 'MiniMax-M3.1-Flash' },
  { label: 'Ollama (本地)', baseUrl: 'http://localhost:11434/v1', model: 'llama3' },
  { label: 'SiliconFlow', baseUrl: 'https://api.siliconflow.cn/v1', model: 'deepseek-ai/DeepSeek-V3' }
]

const modelStore = useModelStore()
const modelIcons = useModelIcons()

/**
 * 下拉项前面的厂商图标（单色内联 SVG，随选项文字色走）。
 * <p>认不出厂商（自定义模型的模型名里没有品牌线索）时返回空串，只显示名称。
 * 图标包是异步分包，到货前返回空串，到货后 ref 变化会带动下拉重渲染。
 */
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.name, props.models)] || ''

/** 收起状态（触发区）显示的图标：只判当前选中的模型 */
const currentIcon = computed(() => modelIcons.value[resolveModelBrand(props.model, props.models)] || '')

/**
 * 模型窗口的生效值: 本机悬浮卡片里改过就用改后的值, 否则是模型声明的窗口。
 * <p>后端只在 yaml 里显式声明了 {@code max-input-tokens} 的内置模型才带这个字段;
 * 没声明（或自定义模型）一律不显示 —— 标一个猜出来的数字，用户会当成真值去规划长文档。
 */
function effectiveCtx(m) {
  const override = modelStore.contextWindowOf(m?.name)
  if (override > 0) return override
  const n = Number(m?.maxInputTokens)
  return Number.isFinite(n) && n > 0 ? n : 0
}

/** 上下文窗口的紧凑写法（1048576 → "1M"），与悬浮卡片同源 */
const ctxOf = (m) => formatWindow(effectiveCtx(m))
const ctxOverridden = (m) => modelStore.contextWindowOf(m?.name) > 0
function ctxTitle(m) {
  const n = effectiveCtx(m)
  if (!n) return ''
  return ctxOverridden(m) ? `上下文窗口 ${n} token（本机自定义）` : `上下文窗口 ${n} token`
}

/**
 * 下拉项排序：默认模型置顶，其余按显示名升序。
 * <p>为什么前端排：/api/models 的顺序不是契约 —— 内置模型来自
 * {@code ConcurrentHashMap.values()}（迭代顺序不保证），自定义模型按创建时间倒序返回；
 * 不排的话同一个部署两次启动看到的顺序都可能不同。
 * <p>numeric: true 让 GLM-5.3 / GLM-5.10 按版本号而非字典序排。
 */
function byLabel(a, b) {
  const da = a.isDefault ? 0 : 1
  const db = b.isDefault ? 0 : 1
  if (da !== db) return da - db
  const la = String(a.label || a.name || '')
  const lb = String(b.label || b.name || '')
  return la.localeCompare(lb, 'zh-CN', { numeric: true, sensitivity: 'base' })
}

/** 下拉只列对话模型: 图片 / 视频生成模型去「创作」页选, 混在对话模型里只会让人选错 */
const platformChatModels = computed(() => props.models.filter((m) => m.type === 'CHAT' && !isCustom(m)).sort(byLabel))
const customModels = computed(() => props.models.filter((m) => m.type === 'CHAT' && isCustom(m)).sort(byLabel))

/**
 * 切换模型只改选择, <b>不再跳转页面</b>。
 * <p>
 * 早先按 uiMode 自动切对话/创作: 在写文档时顺手选个图片模型就会被踢到创作页, 回来还得重新找回原页面;
 * 反过来在创作页改回对话模型又会被弹走 —— 一次"想看看有哪些模型"的浏览变成了两次页面跳转。
 * <p>
 * 现在下拉里只有对话模型, 切过去必然是能用的; 发送前的模型校验仍保留在 ChatView,
 * 用来兜住"会话里存着旧的图片/视频模型"这种存量数据。
 */
function onModelChange(val) {
  if (val === MANAGE_MODELS) {
    openUmDialog()
    return
  }
  emit('update:model', val)
}

// ===== 自定义模型管理 (V3.1) =====
const umVisible = ref(false)
const umLoading = ref(false)
const umItems = ref([])
const umFormVisible = ref(false)
const umSaving = ref(false)
const umPreset = ref('')
const anyPreset = computed(() => PRESETS.find((p) => p.label === umPreset.value))
const defaultModelPlaceholder = computed(() => (anyPreset.value ? `如: ${anyPreset.value.model}` : 'deepseek-chat'))
const umForm = reactive({ id: '', name: '', baseUrl: '', apiKey: '', model: '', temperature: 0.7, limitChoice: 'auto', thinkingEfforts: 'auto', enabled: true })
// 思考档位声明: 与后端 UserModelConfigDTO.thinkingEfforts 同口径('auto' / 'none' / 逗号分隔档位名)。
// 做成预设项而不是让用户手填逗号串: 档位名是厂商词表, 写错一个字母就等于没配。
const THINKING_EFFORT_OPTIONS = [
  { value: 'auto', label: '自动（按 Base URL 识别厂商）' },
  { value: 'none', label: '不支持（该模型没有思考档位）' },
  { value: 'low,medium,high', label: '低 / 中 / 高' },
  { value: 'low,medium,xhigh', label: '低 / 中 / 极高（Qwen3.8）' },
  { value: 'low,high,max', label: '低 / 高 / 最大（DeepSeek）' }
]
// 单次输出上限(max_tokens): 刻意不让用户填数字 —— 这是"模型的输出能力", 不是业务参数,
// 而填错的后果(正文空白)与那个数字之间没有任何直观联系。做成档位, 与「总上下文」下拉同构。
const OUTPUT_LIMITS = [
  { value: 8192, label: '8K · 日常对话' },
  { value: 16384, label: '16K · 长回答 / 代码' },
  { value: 32768, label: '32K · 长文分析' },
  { value: 65536, label: '64K · 超长输出（部分模型不支持）' }
]
// 'auto' = 不传 max_tokens, 由模型自己决定(最不容易报错, 推荐默认);
// 历史数据里可能存着 2000 这类自由填写的值, 单独抽一项出来显示, 否则下拉框会显示成空白
const outputLimitOptions = computed(() => {
  const cur = umForm.limitChoice
  const auto = { value: 'auto', label: '自动（交给模型决定，推荐）' }
  if (typeof cur !== 'number' || OUTPUT_LIMITS.some((o) => o.value === cur)) return [auto, ...OUTPUT_LIMITS]
  return [auto, { value: cur, label: `${cur} · 当前值${cur < 4096 ? '（偏小，建议上调）' : ''}` }, ...OUTPUT_LIMITS]
})
const umTitle = computed(() => (umForm.id ? '编辑自定义模型' : '新增自定义模型'))

// 选中内置厂商后自动填 endpoint, 名称留空则带上厂商名
watch(umPreset, (val) => {
  const p = PRESETS.find((x) => x.label === val)
  if (!p) return
  if (umForm.baseUrl === '' || !umForm.id) umForm.baseUrl = p.baseUrl
  if (!umForm.name.trim()) umForm.name = p.label
  if (!umForm.id && !umForm.model.trim()) umForm.model = p.model
})

function emptyUm() {
  umForm.id = ''
  umForm.name = ''
  umForm.baseUrl = ''
  umForm.apiKey = ''
  umForm.model = ''
  umForm.temperature = 0.7
  umForm.limitChoice = 'auto'
  umForm.thinkingEfforts = 'auto'
  umForm.enabled = true
}

function openUmDialog() {
  umVisible.value = true
  loadUm()
}

async function loadUm() {
  umLoading.value = true
  try {
    umItems.value = await getUserModels()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '加载失败')
  } finally {
    umLoading.value = false
  }
}

function openUmCreate() {
  umPreset.value = ''
  emptyUm()
  umFormVisible.value = true
}

function openUmEdit(m) {
  umPreset.value = ''
  Object.assign(umForm, {
    id: m.id,
    name: m.name,
    baseUrl: m.baseUrl,
    apiKey: '',
    model: m.model,
    temperature: m.temperature,
    limitChoice: m.maxTokens ?? 'auto',
    // 存量数据没有该字段(null=自动), 回填成 'auto' 才不会出现空白下拉
    thinkingEfforts: m.thinkingEfforts || 'auto',
    enabled: m.enabled
  })
  umFormVisible.value = true
}

async function submitUm() {
  if (!umForm.baseUrl.trim()) return ElMessage.warning('请填写 Base URL')
  if (!umForm.model.trim()) return ElMessage.warning('请填写模型名')
  if (!umForm.id && !umForm.apiKey.trim()) return ElMessage.warning('请填写 API Key')
  umSaving.value = true
  try {
    const payload = {
      name: umForm.name.trim() || umForm.model.trim(),
      provider: 'openai-compatible',
      baseUrl: umForm.baseUrl.trim(),
      apiKey: umForm.apiKey.trim(),
      model: umForm.model.trim(),
      temperature: umForm.temperature,
      maxTokens: umForm.limitChoice === 'auto' ? null : umForm.limitChoice,
      thinkingEfforts: umForm.thinkingEfforts,
      enabled: umForm.enabled
    }
    if (umForm.id) await updateUserModel(umForm.id, payload)
    else await createUserModel(payload)
    ElMessage.success('保存成功')
    umFormVisible.value = false
    loadUm()
    // 刷新模型下拉
    modelStore.loadModels(true).catch(() => {})
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存失败')
  } finally {
    umSaving.value = false
  }
}

function deleteUm(m) {
  ElMessageBox.confirm(`确定删除模型「${m.name || m.model}」?`, '提示', { type: 'warning' })
    .then(async () => {
      try {
        await deleteUserModel(m.id)
        ElMessage.success('已删除')
        loadUm()
        modelStore.loadModels(true).catch(() => {})
      } catch (e) {
        ElMessage.error(extractMessage(e) || '删除失败')
      }
    })
    .catch(() => {})
}
</script>

<style scoped>
.model-picker {
  flex: none;
  display: flex;
  align-items: center;
  min-width: 0;
}

/* 顶栏时是 212px、带完整外框。挪进输入区后要和旁边 36x36 的动作按钮同一档视觉:
   同高、无外框、悬停才亮底色 —— 否则一行里"一个输入框 + 五个圆按钮"看着就是乱的。
   Element Plus 的下拉是用 box-shadow 画边框的, 所以"去边框"= 去掉 box-shadow。 */
.model-select {
  width: 172px;
}

.model-select :deep(.el-select__wrapper) {
  min-height: 36px;
  padding: 0 6px 0 10px;
  border-radius: 10px;
  background: var(--dcdr-bg-subtle);
  box-shadow: none;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  transition: background var(--dcdr-dur) var(--dcdr-ease), color var(--dcdr-dur) var(--dcdr-ease);
}

.model-select :deep(.el-select__wrapper:hover) {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
}

.model-select :deep(.el-select__wrapper.is-focused) {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
  box-shadow: inset 0 0 0 1px var(--dcdr-accent-line);
}

/* 模型名常带日期/版本后缀, 一律单行省略, 不许把动作栏撑开 */
.model-select :deep(.el-select__placeholder) {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--dcdr-fs-xs);
}

.model-select :deep(.el-select__caret) {
  color: currentColor;
}

/* 窄屏: 右下角这一组(轮次 / 圆环 / 模型 / 发送)本来就挤, 模型名让位, 别把发送键挤出去 */
@media (max-width: 768px) {
  .model-select {
    width: 128px;
  }
}

.manage-models {
  color: var(--dcdr-accent);
}

/* 下拉项：图标 + 名称作为一组，图标继承选项的 currentColor（悬停/选中时跟着变色）。
   flex: 1 让整行（含右侧空白）都是悬浮触发区，不必精准压中那几个字 */
.model-opt {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  gap: 6px;
}

/* 模型名: 版本号/日期后缀很长时单行省略, 不把下拉面板撑开 */
.model-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* 下拉项的整行容器: 名称与右侧控件共用一条垂直中线。
   li 自身是 34px 高的行盒, 元素按 inline 基线摆放时名称在中间、控件却会贴到行盒顶边;
   height: 100% 让这行撑满 li, align-items: center 才能真正居中 */
.model-opt-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  height: 100%;
}

.model-logo {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  flex: none;
}

/* 上下文窗口徽标: 与模型名同一行, 用弱化灰底 —— 它是参考信息, 不该抢模型名的注意力。
   本机在悬浮卡片里改过窗口时换成强调色, 否则用户看不出"这个数已经不是我配的默认值了" */
.model-ctx {
  flex: none;
  padding: 0 4px;
  border-radius: 4px;
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  line-height: 16px;
}

.model-ctx.overridden {
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
}

/* 图标是 v-html 注入的 SVG，拿不到 scoped 属性，必须 :deep */
.model-logo :deep(svg) {
  width: 100%;
  height: 100%;
  display: block;
}

/* 触发区前缀槽里的图标: Element Plus 已给 .el-select__prefix 留了间距, 这里只补一点 */
.trigger-logo {
  margin-right: 2px;
}

/* ---------- 自定义模型管理对话框 ---------- */
.um-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.um-tip {
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
  flex: 1;
}

.um-list {
  max-height: 420px;
  overflow-y: auto;
}

.um-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 0;
  border-bottom: 1px solid var(--dcdr-border);
}

.um-item:last-child {
  border-bottom: none;
}

.um-info {
  flex: 1;
}

.um-name {
  font-weight: 500;
  font-size: var(--dcdr-fs-sm);
  margin-right: 8px;
}

.um-model {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  font-family: var(--dcdr-font-mono);
}

.um-ops {
  display: flex;
  gap: 4px;
}

.um-empty {
  text-align: center;
  padding: 40px 0;
  color: var(--dcdr-text-3);
}

.um-preset-url {
  float: right;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  margin-left: 16px;
}

/* 表单内的说明文字: 比 placeholder 更"该被读到"的告警(如输出上限过小的后果)。
   注意 .um-tip 在工具栏与表单里都用到, 后者靠这条覆盖字号与上边距 —— 两条都要保留 */
.um-tip {
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.5;
  margin-top: 4px;
}
</style>
