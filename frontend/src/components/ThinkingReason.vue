<template>
  <div class="tt-seg" v-html="html" @click="handleCodeClick"></div>
</template>

<script setup>
/**
 * 时间线里的一段「思考」。
 *
 * <p>为什么单独成组件：段内的排版（段落间距、代码块、标题）是这套视觉里最密的一块规则，
 * 而父组件还要管折叠、自动跟随、工具行渲染 —— 堆在一起会越过 400 行上限，
 * 且两者的变化原因不同（父组件跟的是交互，这里跟的是 markdown 排版）。
 *
 * <p>段与段的区分靠父级的时间线（每段一个本组件），这里只负责"这一段内部怎么排"。
 */
import { computed } from 'vue'
import { useMarkdown } from '@/composables/useMarkdown'
import { useCodeBlock } from '@/composables/useCodeBlock'

const props = defineProps({
  /** 本段思考原文（可能仍在流式增长） */
  text: { type: String, default: '' }
})
const emit = defineEmits(['preview-code'])

const { renderMarkdown } = useMarkdown()
// 流式期间 text 每个 token 变一次, computed 保证只在真的变化时重跑 markdown + 高亮
const html = computed(() => renderMarkdown(props.text, { codeActions: true }))
const { handleCodeClick } = useCodeBlock((payload) => emit('preview-code', payload))
</script>

<style scoped>
/*
 * 这里只负责"这一段思考内部怎么排"(markdown 的段落/列表/代码/标题)。
 * 外框(标题行、左侧竖线、段间距、字号行高)由 ReasoningBlock 的 .rb-body 提供 ——
 * 两边各留一份必然漂移，尤其是竖线长度与字号这种一眼能看出来的东西。
 */
.tt-seg { word-break: break-word; }

/* 段内：段落之间要留出真正的"段间距"，否则 1.8 行高下 4px 等于没分句 */
.tt-seg :deep(p) { margin: 0 0 10px; }
.tt-seg :deep(p:first-child) { margin-top: 0; }
.tt-seg :deep(p:last-child) { margin-bottom: 0; }

.tt-seg :deep(ul), .tt-seg :deep(ol) { margin: 0 0 10px; padding-left: 20px; }
.tt-seg :deep(ul:last-child), .tt-seg :deep(ol:last-child) { margin-bottom: 0; }
.tt-seg :deep(li) { margin: 3px 0; }
/* 列表项里的段落由 li 的行距承载, 再加 10px 会让列表炸开 */
.tt-seg :deep(li > p) { margin: 0; }

.tt-seg :deep(h1), .tt-seg :deep(h2), .tt-seg :deep(h3), .tt-seg :deep(h4) {
  margin: 14px 0 6px;
  font-size: var(--dcdr-fs-sm);
  line-height: 1.5;
  color: var(--dcdr-text-1);
}
.tt-seg :deep(h1:first-child), .tt-seg :deep(h2:first-child),
.tt-seg :deep(h3:first-child), .tt-seg :deep(h4:first-child) { margin-top: 0; }

.tt-seg :deep(blockquote) {
  margin: 0 0 10px;
  padding-left: 10px;
  border-left: 2px solid var(--dcdr-border);
  color: var(--dcdr-text-3);
}

.tt-seg :deep(code) { background: var(--dcdr-bg-subtle); padding: 1px 6px; border-radius: 4px; font-size: var(--dcdr-fs-xs); }
/* 代码块内的 <code> 让位给语法高亮 */
.tt-seg :deep(pre code) { background: transparent; padding: 0; border-radius: 0; color: inherit; }
.tt-seg :deep(a) { color: var(--dcdr-accent); }

/* 思考里的代码块：与正文统一的圆角与配色, 复制/运行预览按钮照旧可用 */
.tt-seg :deep(.code-block) { margin: 10px 0; border-radius: 10px; overflow: hidden; border: 1px solid var(--dcdr-code-border); }
.tt-seg :deep(.code-block:last-child) { margin-bottom: 0; }
.tt-seg :deep(.code-block pre) { margin: 0; padding: 12px; background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); overflow-x: auto; font-size: var(--dcdr-fs-xs); }
/* 深底代码块里的选区固定亮字, 不跟全局 ::selection 走 */
.tt-seg :deep(.code-block pre)::selection,
.tt-seg :deep(.code-block pre) ::selection { background: var(--dcdr-code-selection); color: var(--dcdr-code-fg); }
.tt-seg :deep(.code-block-bar) { display: flex; align-items: center; gap: 8px; padding: 5px 10px; background: var(--dcdr-code-bar); border-bottom: 1px solid var(--dcdr-code-border); }
.tt-seg :deep(.code-lang) { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-code-dim); font-family: var(--dcdr-font-mono); }
.tt-seg :deep(.code-actions) { margin-left: auto; display: flex; gap: 6px; }
.tt-seg :deep(.code-action) { border: 1px solid var(--dcdr-code-border); background: transparent; color: var(--dcdr-code-dim); font-size: var(--dcdr-fs-2xs); padding: 2px 9px; border-radius: 6px; cursor: pointer; }
.tt-seg :deep(.code-action:hover) { border-color: var(--dcdr-accent); color: var(--dcdr-accent-soft); background: var(--dcdr-accent-wash); }
.tt-seg :deep(.code-action.is-done) { border-color: var(--dcdr-success); color: var(--dcdr-code-ok); }
</style>
