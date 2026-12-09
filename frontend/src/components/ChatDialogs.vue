<template>
  <!-- 图片预览弹窗 -->
  <ImagePreviewModal v-model:url="imageUrlModel" />

  <!-- 代码运行预览弹窗(沙箱 iframe) -->
  <CodePreviewModal
    v-model:visible="codePreviewModel.visible"
    :code="codePreviewModel.code"
    :lang="codePreviewModel.lang"
  />
</template>

<script setup>
import { computed } from 'vue'
import ImagePreviewModal from '@/components/ImagePreviewModal.vue'
import CodePreviewModal from '@/components/CodePreviewModal.vue'

/**
 * 对话页的页面级弹窗组。
 * <p>只剩图片与代码预览：两者都由消息区之外的动作打开，状态互不依赖。
 */
const props = defineProps({
  imageUrl: { type: String, default: null },
  codePreview: { type: Object, default: () => ({ visible: false, code: '', lang: '' }) }
})

const emit = defineEmits(['update:imageUrl', 'update:codePreview'])

const imageUrlModel = computed({
  get: () => props.imageUrl,
  set: (v) => emit('update:imageUrl', v)
})
const codePreviewModel = computed({
  get: () => props.codePreview,
  set: (v) => emit('update:codePreview', v)
})
</script>
