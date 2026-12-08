<template>
  <!-- 右侧上下文面板(第 15 项从 ChatView 拆出)。
       纯展示 + 4 个动作, 状态全在 ChatView, 这里只负责画和抛事件。 -->
  <template v-if="open">
    <!-- 抽屉模式的遮罩：宽屏隐藏，≤1240px 才出现。用 button 让键盘也能关闭 -->
    <button class="ctx-scrim" type="button" aria-label="关闭上下文面板" @click="close" />
    <aside class="context-panel">
      <div class="ctx-head">
        <h3 class="ctx-title">上下文</h3>
        <button class="ctx-collapse tap-44" @click="close" title="收起面板" aria-label="收起面板">»</button>
      </div>

      <!-- 占用概览：输入框里的圆环在 ≤1100 被隐藏，这里把真实用量抬到面板顶部。
           清理动作复用已有的「清除历史摘要」——没有真实的清上下文接口就不造一个。 -->
      <div class="ctx-card ctx-usage-card">
        <div class="ctx-card-title">上下文占用</div>
        <div v-if="usageAvailable" class="ctx-usage-value">
          <strong class="mono">{{ usagePercent }}%</strong>
          <span class="mono">{{ usageTokens }}</span>
        </div>
        <div v-else class="ctx-row"><span class="ctx-v">暂无用量数据</span></div>
        <div class="ctx-usage-bar" aria-hidden="true">
          <span :style="{ width: Math.min(100, usagePercent || 0) + '%' }" />
        </div>
        <div v-if="summaryView?.applied" class="ctx-actions">
          <button class="ctx-act danger tap-44" @click="$emit('clear-summary')">清除历史摘要</button>
        </div>
      </div>

      <div class="ctx-card">
        <div class="ctx-card-title">运行参数</div>
        <div class="ctx-row">
          <span class="ctx-k">模型</span>
          <span class="ctx-v mono">{{ modelLabel || '未选择' }}</span>
        </div>
        <div class="ctx-row">
          <span class="ctx-k">联网搜索</span>
          <span class="ctx-v" :class="{ on: webSearch }">{{ webSearch ? '已开启' : '关闭' }}</span>
        </div>
        <div class="ctx-row">
          <span class="ctx-k">深度思考</span>
          <span class="ctx-v" :class="{ on: thinkingEnabled }">{{ thinkingEnabled ? (effortLabel ? '已开启 · ' + effortLabel : '已开启') : '关闭' }}</span>
        </div>
        <div class="ctx-row">
          <span class="ctx-k">对话消息</span>
          <span class="ctx-v mono">{{ turns }} 轮</span>
        </div>
      </div>

    <div class="ctx-card">
      <div class="ctx-card-title">本轮增强</div>
      <div class="ctx-row">
        <span class="ctx-k">专家</span>
        <span class="ctx-v">{{ agentName || '默认' }}</span>
      </div>
      <div class="ctx-row">
        <span class="ctx-k">知识库</span>
        <span class="ctx-v mono">{{ kbIds.length ? kbIds.length + ' 库' : '未选择' }}</span>
      </div>
      <div v-if="kbNames.length" class="ctx-list">
        <span v-for="n in kbNames" :key="n" class="ctx-chip">{{ n }}</span>
      </div>
      <div class="ctx-row">
        <span class="ctx-k">技能</span>
        <span class="ctx-v mono">{{ skillNames.length ? skillNames.length + ' 个' : '未选择' }}</span>
      </div>
      <div v-if="skillNames.length" class="ctx-list">
        <span v-for="n in skillNames" :key="n" class="ctx-chip">{{ n }}</span>
      </div>
    </div>

    <!-- 历史摘要(V3.4): 压缩掉的旧对话变成了这一段, 必须能看见 ——
         否则会话突然"忘事"时, 用户没有任何地方能查到它当前记住的是哪一版 -->
    <div v-if="summaryView?.available" class="ctx-card">
      <div class="ctx-card-title">历史摘要</div>
      <details class="ctx-summary">
        <summary>
          <span class="summary-snippet">{{ summarySnippet }}</span>
          <span class="summary-count mono">{{ summaryView.chars }} 字</span>
        </summary>
        <div class="summary-body">{{ summaryView.text }}</div>
      </details>
      <div class="ctx-row">
        <span class="ctx-k">已压缩</span>
        <span class="ctx-v mono">{{ summaryView.coveredMessages }} 条</span>
      </div>
      <div v-if="!summaryView.applied" class="summary-tip">
        当前上下文策略未使用摘要，这段内容不会发给模型。
      </div>
      <div class="ctx-actions">
        <button v-if="summaryView.applied" class="ctx-act tap-44" @click="$emit('edit-summary')">编辑</button>
      </div>
    </div>

    <!-- 压缩记录(V4.0): 摘要卡片只说"现在记得什么", 表达不了"什么时候压过、哪次没压成"。
         入口放在面板里而不是弹提示: 压缩是背景事件, 不该每轮打断对话 -->
    <div v-if="sessionId" class="ctx-card">
      <div class="ctx-card-title">压缩记录</div>
      <div class="ctx-row">
        <span class="ctx-k">范围</span>
        <span class="ctx-v">本会话的压缩 / 降级 / 作废</span>
      </div>
      <div class="ctx-actions">
        <button class="ctx-act" @click="$emit('open-compactions')">查看记录</button>
      </div>
    </div>

    <div class="ctx-foot mono">
      {{ sessionId ? '会话 #' + sessionId : '新会话 · 尚未保存' }}
    </div>
    </aside>
  </template>
  <button v-else class="panel-expand" @click="$emit('update:open', true)" title="展开上下文面板" aria-label="展开上下文面板">«</button>
</template>

<script setup>
import { computed, onBeforeUnmount, watch } from 'vue'

const props = defineProps({
  /** 面板是否展开; 用 v-model:open 双向绑定 */
  open: { type: Boolean, default: true },
  /** 模型展示名(label), 不是模型 id —— id 只在请求体里用, 面板给用户看名字 */
  modelLabel: { type: String, default: '' },
  webSearch: { type: Boolean, default: false },
  thinkingEnabled: { type: Boolean, default: false },
  /** 思考强度档位 low/medium/high; 空串=模型默认 */
  thinkingEffort: { type: String, default: '' },
  turns: { type: Number, default: 0 },
  agentName: { type: String, default: '' },
  kbIds: { type: Array, default: () => [] },
  kbNames: { type: Array, default: () => [] },
  skillNames: { type: Array, default: () => [] },
  /** 历史摘要视图(父组件拉到的 summaryView), 为 null 时不显示这张卡片 */
  summaryView: { type: Object, default: null },
  summarySnippet: { type: String, default: '' },
  /** 真实上下文用量：available/totalTokens/limitTokens/percent */
  contextUsage: { type: Object, default: null },
  sessionId: { type: String, default: '' }
})

const emit = defineEmits(['update:open', 'edit-summary', 'clear-summary', 'open-compactions'])

/** 关闭时把焦点还给会话头的开关；抽屉模式下焦点掉回 document 会让键盘用户失去位置 */
function close() {
  emit('update:open', false)
  if (window.matchMedia('(max-width: 1240px)').matches) {
    requestAnimationFrame(() => document.querySelector('.chead-panel')?.focus())
  }
}

function onKeydown(e) {
  if (e.key === 'Escape' && props.open) close()
}
watch(() => props.open, (open) => {
  if (open) window.addEventListener('keydown', onKeydown)
  else window.removeEventListener('keydown', onKeydown)
}, { immediate: true })

// 宽屏开着面板再缩到窄屏时自动收起，避免抽屉带着遮罩突然盖住对话
const narrowMedia = window.matchMedia('(max-width: 1240px)')
function onNarrowChange(e) { if (e.matches && props.open) emit('update:open', false) }
narrowMedia.addEventListener('change', onNarrowChange)
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKeydown)
  narrowMedia.removeEventListener('change', onNarrowChange)
})

/** 档位中文名; 未选档时为空串, 面板只显示"已开启"。取值由模型决定, 认不出的原样显示 */
const effortLabel = computed(() => {
  const text = { low: '低', medium: '中', high: '高', xhigh: '极高', minimal: '极简', max: '最大' }[props.thinkingEffort]
  return text || props.thinkingEffort || ''
})

/** 占用概览只展示后端真算出来的值；没有数据时明说，不用占位数字冒充 */
const usageAvailable = computed(() => props.contextUsage?.available === true)
const usagePercent = computed(() => (usageAvailable.value ? props.contextUsage.percent : null))
const usageTokens = computed(() => {
  const u = props.contextUsage
  if (!usageAvailable.value || !u?.totalTokens) return ''
  const fmt = (n) => n >= 1024 ? (n / 1024).toFixed(1) + 'k' : String(n)
  return `${fmt(u.totalTokens)} / ${fmt(u.limitTokens || u.totalTokens)} tokens`
})
</script>

<style scoped>
/* ---------- 右侧上下文面板 ----------
   尺寸按设计稿：轨道 64 + 侧栏 240 + 对话 836 + 面板 300 = 1440。 */
.context-panel {
  width: 300px; flex: none; display: flex; flex-direction: column; gap: 14px;
  padding: 16px; background: var(--dcdr-surface-faint);
  border-left: 1px solid var(--dcdr-border); -webkit-backdrop-filter: blur(14px); backdrop-filter: blur(14px);
  overflow-y: auto;
}
.ctx-head { display: flex; align-items: center; justify-content: space-between; height: 20px; }
.ctx-title { font-size: var(--dcdr-fs-xs); font-weight: 500; letter-spacing: 0.02em; color: var(--dcdr-text-3); }
.ctx-collapse {
  border: none; background: transparent; color: var(--dcdr-text-3); cursor: pointer;
  font-size: var(--dcdr-fs-sm); line-height: 1; padding: 3px 5px; border-radius: 6px; transition: 0.15s; transition-property: var(--dcdr-transition-props);
}
.ctx-collapse:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.ctx-card {
  display: flex; flex-direction: column; gap: 9px; padding: 13px;
  border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-faint);
  border: 1px solid var(--dcdr-border);
}
.ctx-card-title { font-size: var(--dcdr-fs-xs); font-weight: 500; letter-spacing: 0.02em; color: var(--dcdr-text-3); }
.ctx-usage-value { display: flex; align-items: baseline; gap: 8px; }
.ctx-usage-value strong { font-size: var(--dcdr-fs-3xl); font-weight: 600; color: var(--dcdr-accent); }
.ctx-usage-value span { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.ctx-usage-bar { height: 4px; border-radius: var(--dcdr-radius-pill); background: var(--dcdr-border); overflow: hidden; }
.ctx-usage-bar span { display: block; height: 100%; background: var(--dcdr-accent-grad); }
.ctx-row { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; }
.ctx-k { flex: none; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.ctx-v { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); text-align: right; word-break: break-all; }
.ctx-v.mono { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); }
.ctx-v.on { color: var(--dcdr-success); }
.ctx-list { display: flex; flex-wrap: wrap; gap: 5px; }
.ctx-chip {
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2);
  background: var(--dcdr-hover); border: 1px solid var(--dcdr-border);
  border-radius: 999px; padding: 3px 8px;
}
/* 历史摘要卡片(V3.4): 默认只露前三行, 展开才铺全文 —— 摘要动辄上千字, 全铺会把面板顶满 */
.ctx-summary { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.ctx-summary summary { display: flex; align-items: flex-start; gap: 6px; cursor: pointer; list-style: none; }
.ctx-summary summary::-webkit-details-marker { display: none; }
.summary-snippet {
  flex: 1; min-width: 0; line-height: 1.55;
  display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden;
}
.summary-count { flex: none; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.summary-body {
  margin-top: 6px; padding: 8px; max-height: 220px; overflow-y: auto; white-space: pre-wrap;
  line-height: 1.6; border-radius: 8px;
  background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border);
}
.ctx-actions { display: flex; gap: 6px; }
.ctx-act {
  height: 28px; padding: 0 11px; font-size: var(--dcdr-fs-sm); cursor: pointer; border-radius: 6px;
  border: 1px solid var(--dcdr-border); background: transparent; color: var(--dcdr-text-2);
  transition: 0.15s ease; transition-property: var(--dcdr-transition-props);
}
.ctx-act:hover { border-color: var(--dcdr-accent-line); color: var(--dcdr-text-1); }
.ctx-act.danger:hover { border-color: var(--dcdr-danger); color: var(--dcdr-danger); }
.summary-tip { margin-bottom: 10px; font-size: var(--dcdr-fs-sm); line-height: 1.6; color: var(--dcdr-text-3); }

.ctx-foot { margin-top: auto; padding-top: 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }

.panel-expand {
  position: absolute; right: 0; top: 14px; z-index: 50; width: 26px; height: 36px;
  border: none; border-radius: 8px 0 0 8px; background: var(--dcdr-accent); color: #fff;
  cursor: pointer; font-size: var(--dcdr-fs-sm); box-shadow: 0 0 12px var(--dcdr-accent-wash);
}
.panel-expand:hover { filter: brightness(1.08); }

.ctx-scrim { display: none; }

/* 1240 以下主区再让 300 给面板，消息会被挤成一条。
   原来直接 display:none，等于这个宽度下彻底失去上下文与历史摘要入口；改成右抽屉。 */
@media (max-width: 1240px) {
  .ctx-scrim {
    display: block;
    position: fixed;
    inset: 0;
    z-index: var(--dcdr-z-modal);
    background: var(--dcdr-mask);
    border: 0;
    cursor: default;
  }
  .context-panel {
    position: fixed;
    top: 0;
    right: 0;
    bottom: 0;
    z-index: calc(var(--dcdr-z-modal) + 1);
    width: min(320px, 88vw);
    border-left: 1px solid var(--dcdr-border);
    box-shadow: var(--dcdr-shadow-pop);
  }
  .panel-expand { display: none; }
}
</style>
