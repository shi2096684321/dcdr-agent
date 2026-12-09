<template>
  <!-- 模型选择器（对话模型下拉）。
       自定义模型的增删改在 UserModelDialog 中，入口保留下拉末尾 —— 一个入口、两处职责，
       表单状态不会污染这里的选择逻辑。 -->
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

    <!-- 自定义模型管理拆到独立组件: 这里只保留入口，避免表单状态把模型选择器撑大 -->
    <UserModelDialog v-model="umVisible" />
  </div>
</template>

<script setup>
import { ref, computed } from 'vue'
import { useModelStore } from '@/stores/model'
import ModelDetailPopover from '@/components/ModelDetailPopover.vue'
import UserModelDialog from '@/components/UserModelDialog.vue'
import { useModelIcons } from '@/composables/useModelIcons'
import { formatWindow } from '@/utils/modelMeta'
import { resolveModelBrand } from '@/utils/modelLogo'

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

// ===== 自定义模型管理入口 =====
// 弹窗与表单都在 UserModelDialog 里；这里只保留"打开"这一个动作
const umVisible = ref(false)

function openUmDialog() {
  umVisible.value = true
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
</style>
