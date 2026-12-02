<template>
  <div class="widget-frame">
    <div class="widget-head">
      <span class="widget-title">可视化组件</span>
      <span class="widget-tip">沙箱渲染 · 不执行脚本 · 不加载外部资源</span>
    </div>
    <!--
      V4.0 批 5: 为什么是 iframe + srcdoc 而不是 v-html ——
        v-html 等于把模型输出当代码执行: 一次提示注入就能读走页面上下文(登录态/token)。
      sandbox 里刻意**不给** allow-scripts、allow-same-origin、allow-top-navigation:
        · 不给 allow-scripts   → 组件里的脚本一行都不会跑;
        · 不给 allow-same-origin → iframe 是 opaque origin, 读不到父页面 window / cookie;
          给了它, 隔离就只剩一个标签名;
        · 不给 allow-top-navigation → 组件不能把整个页面跳走(钓鱼页的常见手法)。
      referrerpolicy=no-referrer: 万一有漏网的外链请求, 至少不带来源信息。
    -->
    <iframe
      v-if="sanitized.ok"
      class="widget-body"
      :srcdoc="srcdoc"
      sandbox=""
      referrerpolicy="no-referrer"
      loading="lazy"
      title="可视化组件"
    ></iframe>
    <div v-else class="widget-error">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M12 4.5l8.4 15H3.6l8.4-15z" />
        <path d="M12 10v4.2M12 17.2h.01" />
      </svg>
      <span>图表无法渲染<template v-if="sanitized.reason">（{{ sanitized.reason }}）</template></span>
    </div>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { sanitizeWidgetHtml, buildWidgetSrcdoc } from '@/utils/widget'

const props = defineProps({
  /** 组件 HTML/SVG（后端已清洗，这里再洗一遍 —— 见 utils/widget.js 的说明） */
  html: { type: String, default: '' }
})

const sanitized = computed(() => sanitizeWidgetHtml(props.html))
const srcdoc = computed(() => (sanitized.value.ok ? buildWidgetSrcdoc(sanitized.value.html) : ''))
</script>

<style scoped>
.widget-frame { margin: 10px 0; border: 1px solid var(--dcdr-border); border-radius: 12px; overflow: hidden; background: var(--dcdr-surface); }
.widget-head { display: flex; align-items: center; gap: 8px; padding: 6px 10px; background: var(--dcdr-bg-subtle); border-bottom: 1px solid var(--dcdr-border); }
.widget-title { font-size: var(--dcdr-fs-xs); font-weight: 600; color: var(--dcdr-text-2); }
.widget-tip { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin-left: auto; }
/* 高度给一个够看一屏的默认值, 允许用户纵向拖拽 —— 组件自己撑不出高度(iframe 不会自动长) */
.widget-body { display: block; width: 100%; height: 240px; border: 0; background: #fff; resize: vertical; overflow: auto; }
.widget-error { display: flex; align-items: center; gap: 8px; padding: 14px 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.widget-error svg { width: 15px; height: 15px; flex: none; color: var(--dcdr-warning); }
</style>
