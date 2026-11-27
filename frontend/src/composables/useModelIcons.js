import { ref } from 'vue'
import { loadModelIcons } from '@/assets/models'

/**
 * 模型图标表（模块级共享，只加载一次）。
 * <p>
 * 返回的 ref 初始为空对象，图标分包到货后自动更新 —— 用到它的 computed 与模板会跟着重渲染，
 * 调用方不需要关心中间态。
 */
const icons = ref({})
let started = false

export function useModelIcons() {
  if (!started) {
    started = true
    loadModelIcons().then((m) => { icons.value = m })
  }
  return icons
}
