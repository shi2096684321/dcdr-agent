<template>
  <!-- 自定义模型管理（对话 / 图片 / 视频）。
       从 ModelPicker 拆出来：那里只负责"选模型"，这里负责"配模型"，
       两件事各自的表单与状态都很大，混在一个组件里会把两边都撑爆。 -->
  <div>
    <!-- 从创作页进入时直接弹新增表单，管理列表不叠在下面。
         append-to-body 是必须的：创作页左栏是 overflow-y:auto + backdrop-filter 的容器，
         弹窗留在原地会被裁切、并压在右侧预览区下面。 -->
    <el-dialog :model-value="modelValue && !createOnOpen" title="管理自定义模型" width="600px" append-to-body
               @update:model-value="close">
      <div class="um-toolbar">
        <span class="um-tip">自定义模型按类型接入不同协议：对话走 OpenAI 兼容 /chat/completions，图片走 /images/generations，视频走可灵或万相协议。</span>
        <el-button type="primary" size="small" @click="openCreate">新增</el-button>
      </div>
      <div class="um-list" v-loading="loading">
        <div v-for="m in items" :key="m.id" class="um-item">
          <div class="um-info">
            <span v-if="iconOf(m)" class="um-ico" aria-hidden="true" v-html="iconOf(m)" />
            <span class="um-name">{{ m.name || m.model }}</span>
            <el-tag size="small" effect="plain">{{ typeLabel(m.modelType) }}</el-tag>
            <el-tag size="small" :type="m.enabled ? 'success' : 'info'">{{ m.enabled ? '启用' : '禁用' }}</el-tag>
            <span class="um-model">{{ m.model }}</span>
          </div>
          <div class="um-ops">
            <el-button size="small" @click="openEdit(m)">编辑</el-button>
            <el-button size="small" type="danger" plain @click="remove(m)">删除</el-button>
          </div>
        </div>
        <div v-if="!loading && !items.length" class="um-empty">暂无自定义模型，点击「新增」配置一个</div>
      </div>
    </el-dialog>

    <el-dialog v-model="formVisible" :title="formTitle" width="520px" append-to-body @close="onFormClose">
      <el-form label-width="104px">
        <el-form-item label="模型类型">
          <!-- 类型是模型身份的一部分: 已被 Agent/定时任务引用的模型改了类型会直接失效, 编辑时不允许改 -->
          <el-radio-group v-model="form.type" :disabled="!!form.id" @change="onTypeChange">
            <el-radio-button v-for="t in TYPES" :key="t.value" :value="t.value">{{ t.label }}</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="form.type === 'CHAT'" label="选择厂商">
          <el-select v-model="preset" placeholder="内置常见厂商(自动填 endpoint)" clearable filterable style="width: 100%">
            <el-option v-for="p in PRESETS" :key="p.label" :label="p.label" :value="p.label">
              <span>{{ p.label }}</span>
              <span class="um-preset-url">{{ p.baseUrl }}</span>
            </el-option>
          </el-select>
        </el-form-item>
        <el-form-item v-if="form.type === 'VIDEO'" label="视频协议">
          <el-select v-model="form.protocol" style="width: 100%" @change="onProtocolChange">
            <el-option v-for="p in VIDEO_PROTOCOLS" :key="p.value" :label="p.label" :value="p.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称">
          <el-input v-model="form.name" placeholder="如: 我的 DeepSeek" maxlength="64" />
        </el-form-item>
        <el-form-item label="Base URL" required>
          <el-input v-model="form.baseUrl" :placeholder="baseUrlPlaceholder" />
        </el-form-item>
        <el-form-item label="API Key" :required="!form.id">
          <el-input v-model="form.apiKey" type="password" show-password :placeholder="form.id ? '留空则保留原 Key' : 'sk-xxx'" />
        </el-form-item>
        <el-form-item label="模型名" required>
          <el-input v-model="form.model" :placeholder="modelPlaceholder" />
          <div v-if="typeHint" class="um-tip">{{ typeHint }}</div>
        </el-form-item>
        <el-form-item v-if="form.type === 'VIDEO' && form.protocol === 'wan'" label="图生视频模型">
          <el-input v-model="form.i2vModel" placeholder="留空则沿用上面的模型名" />
          <div class="um-tip">万相的文生视频与图生视频是两个模型名，不能靠改字符串推导。</div>
        </el-form-item>
        <template v-if="form.type === 'CHAT'">
          <el-form-item label="采样温度">
            <el-input-number v-model="form.temperature" :min="0" :max="2" :step="0.1" />
          </el-form-item>
          <el-form-item label="单次输出上限">
            <el-select v-model="form.limitChoice" style="width: 100%">
              <el-option v-for="o in outputLimitOptions" :key="String(o.value)" :label="o.label" :value="o.value" />
            </el-select>
            <div class="um-tip">模型一次最多能写多少。思考型模型的思考与正文<b>共用</b>这份预算，选小了会「想完就没、正文空白」；拿不准就留在「自动」。</div>
          </el-form-item>
          <el-form-item label="思考档位">
            <el-select v-model="form.thinkingEfforts" style="width: 100%">
              <el-option v-for="o in THINKING_EFFORT_OPTIONS" :key="o.value" :label="o.label" :value="o.value" />
            </el-select>
            <div class="um-tip">决定这个模型在模型列表里能调哪几档（即厂商的 <code>reasoning_effort</code>）。「自动」按 Base URL 识别厂商，识别不出就不可调。</div>
          </el-form-item>
        </template>
        <el-form-item label="启用">
          <el-switch v-model="form.enabled" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="formVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submit">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { reactive, ref, computed, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { useModelStore } from '@/stores/model'
import { useModelIcons } from '@/composables/useModelIcons'
import { resolveModelBrand } from '@/utils/modelLogo'
import { getUserModels, createUserModel, updateUserModel, deleteUserModel, extractMessage } from '@/api'
import {
  MODEL_TYPES as TYPES, VIDEO_PROTOCOLS, CHAT_PRESETS as PRESETS,
  THINKING_EFFORT_OPTIONS, OUTPUT_LIMITS
} from '@/utils/userModelPresets'

const props = defineProps({
  /** 管理弹窗是否可见 */
  modelValue: { type: Boolean, default: false },
  /** 从创作页进入时预设的类型：IMAGE / VIDEO；对话入口不传 */
  defaultType: { type: String, default: 'CHAT' },
  /** 打开即进入新增表单（创作页的「＋ 新增自定义模型」用它，少点一次） */
  createOnOpen: { type: Boolean, default: false }
})
const emit = defineEmits(['update:modelValue', 'saved'])

const modelStore = useModelStore()
const modelIcons = useModelIcons()
// 管理列表行的品牌图标：DTO 没有 custom:<id>，直接按真实模型名认厂商；认不出就不显示
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.model, [
  { name: m?.model, provider: 'custom', model: m?.model, label: m?.name }
])] || ''
const loading = ref(false)
const items = ref([])
const formVisible = ref(false)
const saving = ref(false)
const preset = ref('')
const form = reactive({
  id: '', type: 'CHAT', protocol: 'kling', name: '', baseUrl: '', apiKey: '',
  model: '', i2vModel: '', temperature: 0.7, limitChoice: 'auto', thinkingEfforts: 'auto', enabled: true
})

const typeLabel = (t) => (TYPES.find((x) => x.value === (t || 'CHAT')) || TYPES[0]).label
const formTitle = computed(() => (form.id ? '编辑自定义模型' : '新增自定义模型'))
const protocolDef = computed(() => VIDEO_PROTOCOLS.find((p) => p.value === form.protocol) || VIDEO_PROTOCOLS[0])
const baseUrlPlaceholder = computed(() => {
  if (form.type === 'IMAGE') return 'https://api.openai.com/v1'
  if (form.type === 'VIDEO') return protocolDef.value.baseUrl
  return PRESETS[0].baseUrl
})
const modelPlaceholder = computed(() => {
  if (form.type === 'IMAGE') return '如: gpt-image-1'
  if (form.type === 'VIDEO') return protocolDef.value.model
  return PRESETS[0].model
})
const typeHint = computed(() => {
  if (form.type === 'IMAGE') return '按 OpenAI 兼容协议调用，框架会在 Base URL 后追加 /images/generations。'
  if (form.type === 'VIDEO') return `按${protocolDef.value.label}协议创建任务并轮询结果，不支持图生视频的模型留空即可。`
  return ''
})
// 存量数据可能存着 2000 这类自由值，单独给一项，否则下拉显示空白
const outputLimitOptions = computed(() => {
  const auto = { value: 'auto', label: '自动（交给模型决定，推荐）' }
  const cur = form.limitChoice
  if (typeof cur !== 'number' || OUTPUT_LIMITS.some((o) => o.value === cur)) return [auto, ...OUTPUT_LIMITS]
  return [auto, { value: cur, label: `${cur} · 当前值${cur < 4096 ? '（偏小，建议上调）' : ''}` }, ...OUTPUT_LIMITS]
})

watch(() => props.modelValue, (v) => {
  if (!v) return
  load()
  // 创作页从下拉直接点「新增」：跳过管理列表，直接弹新增表单
  if (props.createOnOpen) openCreate()
})
watch(preset, (val) => {
  const p = PRESETS.find((x) => x.label === val)
  if (!p) return
  if (form.baseUrl === '' || !form.id) form.baseUrl = p.baseUrl
  if (!form.name.trim()) form.name = p.label
  if (!form.id && !form.model.trim()) form.model = p.model
})

function close(v) { emit('update:modelValue', v) }

// createOnOpen 下没有管理列表兜底：表单关掉就得关整个弹窗，否则 modelValue 仍为 true，下次点入口打不开
function onFormClose() {
  if (props.createOnOpen) close(false)
}

async function load() {
  loading.value = true
  try {
    items.value = await getUserModels()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '加载失败')
  } finally {
    loading.value = false
  }
}

function resetForm() {
  Object.assign(form, {
    id: '', type: 'CHAT', protocol: 'kling', name: '', baseUrl: '', apiKey: '',
    model: '', i2vModel: '', temperature: 0.7, limitChoice: 'auto', thinkingEfforts: 'auto', enabled: true
  })
}

function openCreate() {
  preset.value = ''
  resetForm()
  if (TYPES.some((t) => t.value === props.defaultType)) form.type = props.defaultType
  if (form.type === 'VIDEO') {
    form.baseUrl = protocolDef.value.baseUrl
    form.model = protocolDef.value.model
  }
  formVisible.value = true
}

function openEdit(m) {
  preset.value = ''
  Object.assign(form, {
    id: m.id,
    type: m.modelType || 'CHAT',
    protocol: m.provider === 'wan' ? 'wan' : 'kling',
    name: m.name,
    baseUrl: m.baseUrl,
    apiKey: '',
    model: m.model,
    i2vModel: m.i2vModel || '',
    temperature: m.temperature ?? 0.7,
    limitChoice: m.maxTokens ?? 'auto',
    thinkingEfforts: m.thinkingEfforts || 'auto',
    enabled: m.enabled
  })
  formVisible.value = true
}

/** 切类型时清掉另一类型专属的残留值，避免保存时把旧参数带过去 */
function onTypeChange() {
  preset.value = ''
  form.i2vModel = ''
  form.protocol = 'kling'
  // 编辑时保留原值，用户显式改类型后再自己调整；新增时端点/模型必须跟着类型走，
  // 否则会拿对话端点去调生图接口，报错只会是上游 404
  if (form.id) return
  form.baseUrl = ''
  form.model = ''
  if (form.type === 'VIDEO') {
    form.baseUrl = protocolDef.value.baseUrl
    form.model = protocolDef.value.model
  }
}

function onProtocolChange() {
  const p = protocolDef.value
  const presetModels = VIDEO_PROTOCOLS.map((x) => x.model)
  form.baseUrl = p.baseUrl
  if (!form.id || !form.model.trim() || presetModels.includes(form.model.trim())) form.model = p.model
  form.i2vModel = p.i2v || ''
}

function buildPayload() {
  const isChat = form.type === 'CHAT'
  return {
    name: form.name.trim() || form.model.trim(),
    modelType: form.type,
    provider: form.type === 'IMAGE' ? 'openai' : (form.type === 'VIDEO' ? form.protocol : 'openai-compatible'),
    baseUrl: form.baseUrl.trim(),
    apiKey: form.apiKey.trim(),
    model: form.model.trim(),
    i2vModel: form.type === 'VIDEO' && form.protocol === 'wan' ? (form.i2vModel.trim() || null) : null,
    temperature: isChat ? form.temperature : null,
    maxTokens: isChat && form.limitChoice !== 'auto' ? form.limitChoice : null,
    thinkingEfforts: isChat ? form.thinkingEfforts : null,
    enabled: form.enabled
  }
}

async function submit() {
  if (!form.baseUrl.trim()) return ElMessage.warning('请填写 Base URL')
  if (!form.model.trim()) return ElMessage.warning('请填写模型名')
  if (!form.id && !form.apiKey.trim()) return ElMessage.warning('请填写 API Key')
  saving.value = true
  try {
    const payload = buildPayload()
    const saved = form.id
      ? await updateUserModel(form.id, payload)
      : await createUserModel(payload)
    ElMessage.success('保存成功')
    formVisible.value = false
    // 先用接口返回的 DTO 就地更新管理列表：即使后面的全局刷新失败，用户也能立刻看到改名/改配置的结果
    if (saved?.id) {
      const i = items.value.findIndex((x) => x.id === saved.id)
      if (i >= 0) items.value.splice(i, 1, saved)
      else items.value.unshift(saved)
    }
    // 等模型列表真的刷新完再通知调用方选中，否则下拉里还没有这个 custom:<id> 选项
    await modelStore.loadModels(true).catch(() => {})
    emit('saved', { id: saved?.id, modelType: payload.modelType })
    // 从创作页进入的是"加一个马上用"，保存后直接回到创作页；管理入口则留在列表里继续编辑
    if (props.createOnOpen) close(false)
    else await load()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '保存失败')
  } finally {
    saving.value = false
  }
}

function remove(m) {
  ElMessageBox.confirm(`确定删除模型「${m.name || m.model}」?`, '提示', { type: 'warning' })
    .then(async () => {
      try {
        await deleteUserModel(m.id)
        ElMessage.success('已删除')
        load()
        modelStore.loadModels(true).catch(() => {})
        emit('saved')
      } catch (e) {
        ElMessage.error(extractMessage(e) || '删除失败')
      }
    })
    .catch(() => {})
}
</script>

<style scoped>
.um-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.um-tip {
  flex: 1;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.5;
  margin-top: 4px;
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
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.um-name {
  font-weight: 500;
  font-size: var(--dcdr-fs-sm);
}

.um-ico { display: inline-flex; flex: none; width: 16px; height: 16px; }
.um-ico :deep(svg) { display: block; width: 100%; height: 100%; }

.um-model {
  overflow: hidden;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  font-family: var(--dcdr-font-mono);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.um-ops {
  display: flex;
  gap: 4px;
}

.um-empty {
  padding: 40px 0;
  color: var(--dcdr-text-3);
  text-align: center;
}

.um-preset-url {
  float: right;
  margin-left: 16px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
}
</style>
