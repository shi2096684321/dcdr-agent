<template>
  <header class="ph" :class="{ 'is-block': block }">
    <div class="ph__main">
      <div class="ph__line">
        <h2 class="ph__title">{{ title }}</h2>
        <slot name="title-suffix" />
        <p v-if="subtitle" class="ph__sub">{{ subtitle }}</p>
      </div>
      <slot name="subtitle" />
      <slot />
    </div>
    <div v-if="$slots.actions" class="ph__actions">
      <slot name="actions" />
    </div>
  </header>
</template>

<script setup>
/**
 * 页头：标题 + 一句说明 + 右侧操作区。
 *
 * <p>抽出来的原因：全站 12 个页面的页头各写了一份，标题 15px/600、副标题 11px/text-3
 * 本来是一致的，但内联与换行两种写法混用（有的副标题和标题同一行，有的另起一段），
 * 而且每份都带一套 `.tb-title / .tb-sub / .tb-actions` 样式，改动要改十几处。
 *
 * <ul>
 *   <li>默认：标题与说明同一行（适合一句短语）；</li>
 *   <li>{@code block}：说明另起一行（适合成段解释，如「长期记忆」页的解释性文字）。</li>
 * </ul>
 */
defineProps({
  /** 页标题 */
  title: { type: String, required: true },
  /** 一句话说明；成段文字请用 block + subtitle 插槽 */
  subtitle: { type: String, default: '' },
  /** 说明另起一行，不再与标题基线对齐 */
  block: { type: Boolean, default: false }
})
</script>

<style scoped>
.ph {
  display: flex;
  align-items: flex-start;
  gap: var(--dcdr-space-6);
  margin-bottom: var(--dcdr-space-5);
}

.ph__main {
  min-width: 0;
}

.ph__line {
  display: flex;
  align-items: baseline;
  gap: var(--dcdr-space-3);
  flex-wrap: wrap;
}

.ph__title {
  font-size: var(--dcdr-fs-lg);
  font-weight: 600;
  line-height: 1.3;
  color: var(--dcdr-text-1);
}

.ph__sub {
  font-size: var(--dcdr-fs-2xs);
  font-weight: 400;
  color: var(--dcdr-text-3);
  line-height: 1.6;
}

/* 块级：标题独占一行，说明与补充内容依次往下排 */
.ph.is-block .ph__line {
  display: block;
}

.ph.is-block .ph__sub {
  margin-top: var(--dcdr-space-1);
}

/* 右侧操作区不参与收缩，窄屏时按钮换行而不是把标题挤没 */
.ph__actions {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: var(--dcdr-space-2);
  flex: none;
  flex-wrap: wrap;
  justify-content: flex-end;
}

@media (max-width: 860px) {
  .ph {
    flex-direction: column;
    gap: var(--dcdr-space-3);
  }

  .ph__actions {
    margin-left: 0;
  }
}
</style>
