<template>
  <!-- 产物正文下方的那一条状态栏：左边写"这条内容有多少"，右边放本视图专属的操作。
       为什么单独成组件：代码 / diff / 图片 / PDF 各写一份的话，四个组件的内边距、字号、
       吸底行为会各漂各的，同一屏里换一个 tab 底栏就跳一下。 -->
  <div class="af-bar" :class="{ 'is-code': tone === 'code' }">
    <slot />
  </div>
</template>

<script setup>
defineProps({
  /** '' = 浅底（图片 / PDF / Markdown）；'code' = 深底（代码 / diff，正文本身恒深底） */
  tone: { type: String, default: '' }
})
</script>

<style scoped>
.af-bar {
  /* 吸底：长文件滚到一半时，"已显示 2000 行 / 共 8600 行"这类信息必须还在眼前，
     否则用户要滚到最底部才知道自己看到的不是全部 */
  position: sticky;
  bottom: 0;
  z-index: 1;
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 32px;
  padding: 5px 14px;
  border-top: 1px solid var(--dcdr-border);
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  /* 底栏里的按钮（内联/并排、复制）由父组件的 slot 渲染，配色只能靠变量传下去：
     scoped 样式跨不过组件边界，父组件也不该知道自己站在深底还是浅底上 */
  --af-line: var(--dcdr-border);
  --af-dim: var(--dcdr-text-2);
  --af-fg: var(--dcdr-text-1);
  --af-strong: var(--dcdr-border-strong);
  --af-on: var(--dcdr-active);
}

.af-bar.is-code {
  border-top-color: var(--dcdr-code-border);
  background: var(--dcdr-code-bar);
  color: var(--dcdr-code-dim);
  --af-line: var(--dcdr-code-border);
  --af-dim: var(--dcdr-code-dim);
  --af-fg: var(--dcdr-code-fg);
  --af-strong: var(--dcdr-code-dim);
  --af-on: rgba(255, 255, 255, 0.1);
}
</style>
