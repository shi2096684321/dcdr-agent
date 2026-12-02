<script setup>
defineProps({
  label: { type: String, default: '该页面' }
})

const emit = defineEmits(['navigate'])

const entries = [
  { value: 'chat', label: '对话工作台' },
  { value: 'knowledge', label: '知识库' },
  { value: 'expert', label: '专家' },
  { value: 'design', label: '设计系统' }
]
</script>

<template>
  <section class="empty-screen">
    <div class="card">
      <span class="card__icon" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none">
          <rect x="3.6" y="4.6" width="16.8" height="14.8" rx="2.4" stroke="currentColor" stroke-width="1.6" />
          <path d="M3.8 9.4h16.4M8 14h8M8 16.6h5" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
        </svg>
      </span>
      <h2>「{{ label }}」未包含在本次 UI Demo</h2>
      <p>这次只重构了四个代表性页面，用来说明令牌、布局与组件的落地方式。其余入口在主站中照常可用，业务逻辑没有改动。</p>
      <div class="links">
        <button v-for="entry in entries" :key="entry.value" class="u-btn u-btn--sm" type="button" @click="emit('navigate', entry.value)">
          {{ entry.label }}
        </button>
      </div>
    </div>
  </section>
</template>

<style scoped>
.empty-screen {
  flex: 1;
  display: grid;
  place-items: center;
  padding: 24px;
  overflow-y: auto;
}

.card {
  width: min(460px, 100%);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 32px 28px;
  border: 1px dashed var(--dcdr-border-strong);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-glass);
  text-align: center;
}

.card__icon {
  width: 44px;
  height: 44px;
  display: grid;
  place-items: center;
  border-radius: 12px;
  border: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-2);
  color: var(--dcdr-accent-soft);
}

.card__icon svg {
  width: 22px;
  height: 22px;
}

h2 {
  font-size: var(--dcdr-fs-xl);
  font-weight: 600;
}

p {
  max-width: 42ch;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
  line-height: 1.7;
}

.links {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 8px;
  margin-top: 8px;
}
</style>
