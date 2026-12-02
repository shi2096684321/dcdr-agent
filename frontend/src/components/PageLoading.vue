<template>
  <div class="page-loading" role="status" aria-live="polite" aria-label="正在加载页面">
    <div class="pl-spinner" aria-hidden="true" />
    <p class="pl-text">正在加载…</p>
  </div>
</template>

<script setup>
/**
 * 一级入口切换时的加载画面。
 * <p>
 * 除对话页外，其余视图都是按需拆包（`defineAsyncComponent`）。切过去要先把 chunk 下载下来，
 * 这段时间内容区是空的 —— 看起来像点了没反应。这里作为 async 组件的 `loadingComponent`，
 * 只在下载超过 120ms 时出现（见 App.vue 的 asyncView）。
 * <p>
 * 它只管"组件还没到"这一段；组件挂载后各页自己的首屏骨架（SkeletonState）接上接口那段等待。
 */
</script>

<style scoped>
.page-loading {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  color: var(--dcdr-text-3);
  animation: pl-in 140ms var(--dcdr-ease);
}
.pl-spinner {
  width: 26px;
  height: 26px;
  border: 2.5px solid var(--dcdr-border);
  border-top-color: var(--dcdr-accent);
  border-radius: 50%;
  animation: pl-spin 0.8s linear infinite;
}
.pl-text {
  margin: 0;
  font-size: var(--dcdr-fs-xs);
  letter-spacing: 0.02em;
}
@keyframes pl-spin {
  to { transform: rotate(360deg); }
}
@keyframes pl-in {
  from { opacity: 0; }
  to { opacity: 1; }
}
@media (prefers-reduced-motion: reduce) {
  .pl-spinner { animation-duration: 2s; }
  .page-loading { animation: none; }
}
</style>
