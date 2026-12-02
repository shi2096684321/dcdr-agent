<template>
  <div class="error-state" role="alert">
    <div class="es-icon" aria-hidden="true">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
           stroke-linecap="round" stroke-linejoin="round">
        <circle cx="12" cy="12" r="8.5" />
        <path d="M12 7.8v5" />
        <path d="M12 16.2v.1" />
      </svg>
    </div>
    <div class="es-title">{{ title }}</div>
    <p v-if="message" class="es-message" :title="message">{{ message }}</p>
    <div class="es-actions">
      <slot name="actions">
        <el-button v-if="retryable" size="small" type="primary" plain @click="$emit('retry')">重试</el-button>
      </slot>
    </div>
  </div>
</template>

<script setup>
/**
 * 列表 / 主数据加载失败的占位。
 * <p>
 * 以前接口失败只弹一条提示, 页面继续停在「暂无 XX」—— 加载失败看起来和库是空的一样,
 * 用户会以为数据没了。配合 composables/useLoadError 使用: 失败时用它顶替空态, 并给出重试。
 * 它和 el-empty 的分工: 这里是「出错了, 可以重试」, el-empty 是「没数据, 去创建」。
 */
defineProps({
  /** 标题, 默认「加载失败」 */
  title: { type: String, default: '加载失败' },
  /** 具体原因(接口返回的 message 或网络提示), 最多显示两行, 完整内容在 title 里 */
  message: { type: String, default: '' },
  /** 是否显示「重试」按钮; 不显示时可用 actions 插槽放自己的按钮 */
  retryable: { type: Boolean, default: true }
})
defineEmits(['retry'])
</script>

<style scoped>
.error-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 40px 16px;
  text-align: center;
  color: var(--dcdr-text-2);
}
.es-icon {
  width: 36px;
  height: 36px;
  display: grid;
  place-items: center;
  margin-bottom: 4px;
  border-radius: 50%;
  color: var(--dcdr-danger);
  background: color-mix(in srgb, var(--dcdr-danger) 10%, transparent);
}
.es-icon svg { width: 22px; height: 22px; }
.es-title { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-text-1); }
/* 后端的 message 可能带堆栈或很长: 限两行, 鼠标悬停看完整 */
.es-message {
  margin: 0;
  max-width: 420px;
  font-size: var(--dcdr-fs-xs);
  line-height: 1.6;
  color: var(--dcdr-text-3);
  word-break: break-all;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.es-actions { margin-top: 8px; }
</style>
