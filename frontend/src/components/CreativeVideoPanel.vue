<template>
  <div class="model-card">
    <div class="model-avatar"><img :src="logoUrl" class="avatar-img" alt="DCDR" /></div>
    <div class="model-select-wrap">
      <el-select :model-value="selectedVideoModel" @update:model-value="onModelChange" placeholder="选择视频模型" size="default" style="width:100%">
        <template #prefix>
          <span v-if="currentIcon" class="cm-ico trigger-ico" aria-hidden="true" v-html="currentIcon" />
        </template>
        <el-option-group label="内置模型">
          <el-option v-for="m in builtinModels" :key="m.name" :label="m.label" :value="m.name">
            <span class="cm-opt">
              <span v-if="iconOf(m)" class="cm-ico" aria-hidden="true" v-html="iconOf(m)" />
              <span class="cm-label">{{ m.label }}</span>
              <span v-if="descOf(m)" class="cm-desc" :title="descOf(m)">{{ descOf(m) }}</span>
            </span>
          </el-option>
        </el-option-group>
        <el-option-group v-if="customModels.length" label="我的自定义模型">
          <el-option v-for="m in customModels" :key="m.name" :label="m.label" :value="m.name">
            <span class="cm-opt">
              <span v-if="iconOf(m)" class="cm-ico" aria-hidden="true" v-html="iconOf(m)" />
              <span class="cm-label">{{ m.label }}</span>
              <span v-if="descOf(m)" class="cm-desc" :title="descOf(m)">{{ descOf(m) }}</span>
            </span>
          </el-option>
        </el-option-group>
        <el-option :value="CUSTOM_NEW" label="＋ 新增自定义视频模型" />
      </el-select>
    </div>
  </div>
  <UserModelDialog v-model="dialogVisible" default-type="VIDEO" create-on-open @saved="onModelSaved" />
  <div class="section-title">提示词</div>
  <textarea :value="videoPrompt" @input="$emit('update:videoPrompt', $event.target.value)" class="prompt-input" placeholder="描述你想要生成的视频画面..." rows="5"></textarea>
  <div class="section-title">首帧参考图 (可选)</div>
  <div class="upload-zone" @click="videoFileInput?.click()">
    <span v-if="!videoReferImage" class="placeholder">点击上传首帧参考图（图生视频）</span>
    <img v-else :src="videoReferImage" class="refer-preview" />
    <input type="file" ref="videoFileInput" accept="image/*" style="display:none" @change="onVideoUpload" />
  </div>
  <template v-if="capEndImage">
    <div class="section-title">尾帧参考图 (首尾帧模式, 可选)</div>
    <div class="upload-zone" @click="videoEndFileInput?.click()">
      <span v-if="!videoEndImage" class="placeholder">点击上传尾帧参考图（需配合首帧）</span>
      <img v-else :src="videoEndImage" class="refer-preview" />
      <input type="file" ref="videoEndFileInput" accept="image/*" style="display:none" @change="onVideoEndUpload" />
    </div>
    <p v-if="!videoReferImage" class="param-hint">尾帧需配合首帧参考图一起使用</p>
  </template>
  <template v-if="capNegativePrompt">
    <div class="section-title">反向提示词 (可选)</div>
    <textarea :value="videoNegativePrompt" @input="$emit('update:videoNegativePrompt', $event.target.value)" class="prompt-input" placeholder="描述不希望出现的画面，例如：模糊、变形、文字..." rows="2"></textarea>
  </template>
  <template v-if="capSeed">
    <div class="param-row"><span>随机种子</span>
      <input :value="videoSeed ?? ''" @input="$emit('update:videoSeed', $event.target.value === '' ? null : Number($event.target.value))" type="number" class="num-input" placeholder="留空随机" />
    </div>
  </template>
  <div class="section-title">参数</div>
  <div class="param-row"><span>时长</span>
    <select :value="videoDuration" @change="$emit('update:videoDuration', Number($event.target.value))" class="select"><option :value="5">5 秒</option><option :value="10">10 秒</option></select>
  </div>
  <div class="param-row"><span>比例</span>
    <select :value="videoAspect" @change="$emit('update:videoAspect', $event.target.value)" class="select"><option value="16:9">16:9 横版</option><option value="9:16">9:16 竖版</option><option value="1:1">1:1 方形</option></select>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import logoUrl from '@/assets/dcdr-logo.png'
import UserModelDialog from '@/components/UserModelDialog.vue'
import { useModelIcons } from '@/composables/useModelIcons'
import { resolveModelBrand } from '@/utils/modelLogo'
import { creativeModelDesc } from '@/utils/modelMeta'

/**
 * 创作页「视频生成」控制面板（从 CreativeView 拆出，第 5 批）。
 *
 * <p>能力开关（尾帧 / 反向词 / 种子）由后端 ModelInfo.capabilities 下发，父组件算好传进来 ——
 * 子组件不猜模型能力，只按开关决定显不显示这几项。
 */
const props = defineProps({
  videoModels: { type: Array, default: () => [] },
  selectedVideoModel: { type: String, default: '' },
  videoPrompt: { type: String, default: '' },
  videoDuration: { type: Number, default: 5 },
  videoAspect: { type: String, default: '16:9' },
  videoReferImage: { type: String, default: '' },
  videoEndImage: { type: String, default: '' },
  videoNegativePrompt: { type: String, default: '' },
  videoSeed: { type: Number, default: null },
  capEndImage: { type: Boolean, default: false },
  capNegativePrompt: { type: Boolean, default: false },
  capSeed: { type: Boolean, default: false }
})
const emit = defineEmits([
  'update:selectedVideoModel', 'update:videoPrompt', 'update:videoDuration',
  'update:videoAspect', 'update:videoReferImage', 'update:videoEndImage',
  'update:videoNegativePrompt', 'update:videoSeed'
])

const videoFileInput = ref(null)
const videoEndFileInput = ref(null)
const dialogVisible = ref(false)
/** 下拉末尾的「新增」哨兵值：不参与模型选择，只用来打开配置弹窗 */
const CUSTOM_NEW = '__custom_new__'

// 与对话模型下拉同构：内置/自定义分组 + 品牌图标 + 一行说明
const modelIcons = useModelIcons()
const isCustom = (m) => typeof m.name === 'string' && m.name.startsWith('custom:')
const builtinModels = computed(() => (props.videoModels || []).filter((m) => !isCustom(m)))
const customModels = computed(() => (props.videoModels || []).filter(isCustom))
const iconOf = (m) => modelIcons.value[resolveModelBrand(m?.name, props.videoModels)] || ''
const descOf = (m) => creativeModelDesc(m)
/** 收起状态的触发区也带图标：与下拉项一致，一眼看出当前选的是哪家模型 */
const currentIcon = computed(() => {
  const hit = (props.videoModels || []).find((m) => m.name === props.selectedVideoModel)
  return hit ? iconOf(hit) : ''
})

function onModelChange(val) {
  if (val === CUSTOM_NEW) {
    dialogVisible.value = true
    return
  }
  emit('update:selectedVideoModel', val)
}

/** 新增成功且类型匹配时直接选中新模型，省去用户再翻一次下拉 */
function onModelSaved(payload) {
  if (payload?.id && payload.modelType === 'VIDEO') {
    emit('update:selectedVideoModel', `custom:${payload.id}`)
  }
}


function readAsDataUrl(file, key) {
  if (!file) return
  const r = new FileReader()
  r.onload = ev => emit(key, ev.target.result)
  r.readAsDataURL(file)
}
function onVideoUpload(e) { readAsDataUrl(e.target.files[0], 'update:videoReferImage') }
function onVideoEndUpload(e) { readAsDataUrl(e.target.files[0], 'update:videoEndImage') }
</script>

<style scoped src="@/styles/creative-form.css"></style>
