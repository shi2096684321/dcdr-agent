<template>
  <div class="stream-state" :class="{ compact }" role="status" aria-live="polite" aria-busy="true">
    <span class="dots" aria-hidden="true"><i></i><i></i><i></i></span>
    <span class="label">{{ label }}</span>
  </div>
</template>

<script setup>
import { computed } from 'vue'
import { describeStreamingState } from '@/utils/streamingState'

const props = defineProps({
  hint: { type: String, default: '' },
  seconds: { type: Number, default: 0 },
  hasTrace: { type: Boolean, default: false },
  hasContent: { type: Boolean, default: false }
})

const label = computed(() => describeStreamingState({
  hint: props.hint,
  seconds: props.seconds,
  hasTrace: props.hasTrace,
  hasContent: props.hasContent
}))
// 已有时间线或正文时收成一行，避免与 ThinkingTrace 的标题重复、也不遮挡正文
const compact = computed(() => props.hasTrace || props.hasContent)
</script>

<style scoped>
.stream-state { display: inline-flex; align-items: center; gap: 10px; margin-bottom: 8px;
  padding: 10px 16px; border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-accent-wash); border: 1px solid var(--dcdr-accent-wash); }
.stream-state.compact { gap: 8px; padding: 5px 11px; font-size: var(--dcdr-fs-xs);
  background: transparent; border-color: var(--dcdr-border); }
.dots { display: inline-flex; gap: 4px; }
.dots i { width: 7px; height: 7px; border-radius: 50%;
  background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%);
  animation: thinkBounce 1.2s ease-in-out infinite; }
.compact .dots i { width: 5px; height: 5px; }
.dots i:nth-child(2) { animation-delay: 0.15s; }
.dots i:nth-child(3) { animation-delay: 0.3s; }
.label { font-size: var(--dcdr-fs-sm); color: var(--dcdr-accent);
  background: linear-gradient(90deg, var(--dcdr-text-3) 0%, var(--dcdr-accent) 50%, var(--dcdr-text-3) 100%);
  background-size: 200% 100%; -webkit-background-clip: text; background-clip: text;
  color: transparent; animation: thinkShimmer 2s linear infinite; }
.compact .label { font-size: var(--dcdr-fs-xs); }
@keyframes thinkBounce {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.35; }
  30% { transform: translateY(-5px); opacity: 1; }
}
@keyframes thinkShimmer {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}
@media (prefers-reduced-motion: reduce) {
  .dots i, .label { animation: none; }
  .dots i { opacity: 1; }
  .label { background: none; color: var(--dcdr-accent); }
}
</style>
