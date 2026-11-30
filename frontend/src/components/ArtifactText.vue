<template>
  <div class="at-wrap">
    <div class="at-body">
      <div class="at-gutter" aria-hidden="true">
        <span v-for="n in lineCount" :key="n">{{ n }}</span>
      </div>
      <pre class="at-code"><code v-html="html"></code></pre>
    </div>
    <div v-if="cut" class="at-foot">文件较长，只显示前 {{ maxLines }} 行</div>
  </div>
</template>

<script>
/**
 * 高亮依赖：语言注册发生在 useMarkdown 模块加载时（它已在主包里，MessageBubble 用到）。
 * 这里 import 同一个 core 实例即可复用那些注册；<b>拿不到语言就降级成纯文本</b>，
 * 不能因为一个 `.gradle` 文件就让整个预览空白。
 */
import hljs from 'highlight.js/lib/core'

/** 单次最多渲染的行数：2MB 的文件可能几万行，全塞进 DOM 会直接卡死面板 */
const MAX_LINES = 2000
</script>

<script setup>
import { computed } from 'vue'
import { extOf } from '@/utils/artifact'

const props = defineProps({
  text: { type: String, default: '' },
  path: { type: String, default: '' }
})

/** 模板里要用到上限值；普通 <script> 块里的常量不会暴露给模板 */
const maxLines = MAX_LINES

const allLines = computed(() => String(props.text || '').split('\n'))
const cut = computed(() => allLines.value.length > MAX_LINES)
const visible = computed(() => (cut.value ? allLines.value.slice(0, MAX_LINES) : allLines.value))
const lineCount = computed(() => visible.value.length)

/** 扩展名 → highlight.js 语言名。只登记有歧义的几个，其余同名 */
const LANG_ALIAS = {
  py: 'python', js: 'javascript', mjs: 'javascript', cjs: 'javascript',
  ts: 'typescript', jsx: 'javascript', tsx: 'typescript',
  sh: 'bash', yml: 'yaml', htm: 'xml', vue: 'xml', svg: 'xml'
}

const html = computed(() => {
  const text = visible.value.join('\n')
  const ext = extOf(props.path)
  const lang = LANG_ALIAS[ext] || ext
  if (lang && hljs.getLanguage(lang)) {
    try {
      return hljs.highlight(text, { language: lang, ignoreIllegals: true }).value
    } catch (e) {
      // 高亮失败不能挡住阅读，退到纯文本
    }
  }
  return escapeHtml(text)
})

function escapeHtml(s) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}
</script>

<style scoped>
.at-wrap {
  display: flex;
  flex-direction: column;
  /* 代码块恒为深底（浅色主题也一样），与 styles/theme.css 的 --dcdr-code-* 同口径 */
  background: var(--dcdr-code-bg);
  color: var(--dcdr-code-fg);
  min-height: 100%;
}

.at-body { display: flex; flex: 1; min-height: 0; }

.at-gutter {
  flex: 0 0 46px;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  padding: 14px 8px 24px 0;
  color: var(--dcdr-code-dim);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.75;
  user-select: none;
  border-right: 1px solid var(--dcdr-code-border);
}

.at-code {
  flex: 1;
  margin: 0;
  padding: 14px 18px 24px;
  overflow: auto;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.75;
  white-space: pre;
}

.at-code code { font-family: inherit; }

.at-foot {
  padding: 6px 14px;
  border-top: 1px solid var(--dcdr-code-border);
  background: var(--dcdr-code-bar);
  color: var(--dcdr-code-dim);
  font-size: var(--dcdr-fs-xs);
}
</style>
