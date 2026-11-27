<template>
  <ErrorState
    class="page-load-error"
    title="页面加载失败"
    message="可能是版本已更新或网络中断，刷新后重试"
    :retryable="false"
  >
    <template #actions>
      <el-button size="small" type="primary" plain @click="reload">刷新页面</el-button>
    </template>
  </ErrorState>
</template>

<script setup>
import ErrorState from '@/components/ErrorState.vue'

/**
 * async 视图 chunk 下载失败时的占位。
 * 典型场景：发版后旧页面标签还开着，点了某个没访问过的入口，旧 chunk 已在服务器上被替换 → 404。
 * 这种情况重试同一个 chunk 没有意义（URL 没变），只能整页刷新拿新的 index.html。
 */
const reload = () => window.location.reload()
</script>

<style scoped>
.page-load-error { flex: 1; }
</style>
