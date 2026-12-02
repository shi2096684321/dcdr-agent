<template>
  <div class="filmstrip">
    <div class="film-head">
      <span class="film-title">{{ generating ? '正在生成' : '本次生成' }}</span>
      <span v-if="generating" class="film-count">{{ doneCount }} / {{ totalCount }}</span>
      <div class="film-nav" v-else>
        <button class="hist-nav" :disabled="page<=1" @click="$emit('go', page-1)" title="上一页">‹</button>
        <span class="hist-meta">{{ page }} / {{ totalPages }} · 共 {{ total }} {{ genType === 'image' ? '张' : '个' }}</span>
        <button class="hist-nav" :disabled="page>=totalPages" @click="$emit('go', page+1)" title="下一页">›</button>
      </div>
    </div>
    <div class="film-grid">
      <div v-for="cell in cells" :key="cell.key" class="film-cell"
           :class="{active: cell.idx>=0 && cell.idx===selIdx, failed: cell.failed, video: cell.video}"
           @click="cell.idx>=0 && $emit('select', cell)">
        <img v-if="cell.url && !cell.video" :src="cell.url" class="cell-img" alt="" loading="lazy" decoding="async" />
        <video v-else-if="cell.url && cell.video" :src="cell.url" class="cell-img" muted preload="metadata"></video>
        <div v-else class="cell-shimmer"></div>
        <span v-if="cell.label" class="cell-label">{{ cell.label }}</span>
        <div v-if="cell.busy" class="cell-bar"><i></i></div>
        <button v-else-if="cell.idx>=0" class="cell-detail" title="查看详情" @click.stop="$emit('detail', cell)">ⓘ</button>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 创作页底部胶片条（从 CreativeView 拆出，第 5 批）。
 *
 * <p>"生成中的实时占位格"与"历史分页格"被父组件统一折算成同一种 cell 结构，
 * 这里只管画格子、翻页和抛事件 —— 判断哪一格是图片、哪一格失败、哪一格还在跑，
 * 都是父组件的状态，塞进来会让组件变成第二个流水线。
 */
defineProps({
  /** [{ key, url, video, failed, busy, label, idx }]，idx<0 表示不可点（生成中的占位格） */
  cells: { type: Array, default: () => [] },
  generating: { type: Boolean, default: false },
  doneCount: { type: Number, default: 0 },
  totalCount: { type: Number, default: 0 },
  page: { type: Number, default: 1 },
  totalPages: { type: Number, default: 1 },
  total: { type: Number, default: 0 },
  genType: { type: String, default: 'image' },
  selIdx: { type: Number, default: -1 }
})
defineEmits(['select', 'go', 'detail'])
</script>

<style scoped>
.filmstrip { flex: none; padding: 14px 20px 18px; border-top: 1px solid var(--dcdr-border); }
.film-head { display: flex; align-items: center; gap: 12px; margin-bottom: 10px; }
.film-title { font-size: var(--dcdr-fs-xs); font-weight: 600; color: var(--dcdr-text-2); }
.film-count { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent); font-variant-numeric: tabular-nums; }
.film-nav { margin-left: auto; display: flex; align-items: center; gap: 8px; }
.hist-nav {
  width: 26px; height: 26px; flex-shrink: 0; border: 1px solid var(--dcdr-border);
  border-radius: 8px; background: var(--cv-surface); color: var(--dcdr-text-2);
  cursor: pointer; font-size: var(--dcdr-fs-lg); line-height: 1;
  display: flex; align-items: center; justify-content: center;
  transition: 0.18s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.hist-nav:hover:not(:disabled) { background: var(--cv-accent-glow); color: var(--dcdr-accent); border-color: var(--dcdr-accent); }
.hist-nav:disabled { opacity: 0.3; cursor: not-allowed; }
.hist-meta { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.film-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.film-cell {
  position: relative; aspect-ratio: 1 / 1; border-radius: 12px; overflow: hidden;
  background: rgba(255, 255, 255, 0.03); border: 1px solid var(--dcdr-border);
  cursor: pointer; transition: 0.18s var(--cv-ease); transition-property: var(--dcdr-transition-props);
}
.film-cell.video { aspect-ratio: 16 / 9; }
.film-cell .cell-img { width: 100%; height: 100%; object-fit: cover; display: block; }
.film-cell:hover { border-color: var(--dcdr-border-strong); }
.film-cell.active { border-color: var(--dcdr-accent); box-shadow: 0 0 0 3px var(--cv-accent-glow); }
.film-cell.failed { border-color: rgba(248, 113, 113, 0.35); }
.film-cell .cell-label {
  position: absolute; left: 0; right: 0; bottom: 0; padding: 5px 0; text-align: center;
  font-size: var(--dcdr-fs-2xs); color: #fff; background: rgba(0, 0, 0, 0.55); -webkit-backdrop-filter: blur(4px); backdrop-filter: blur(4px);
}
.film-cell.failed .cell-label { background: rgba(248, 113, 113, 0.85); }
.film-cell .cell-shimmer {
  position: absolute; inset: 0;
  background: linear-gradient(100deg, rgba(255, 255, 255, 0.02) 30%, rgba(255, 255, 255, 0.08) 50%, rgba(255, 255, 255, 0.02) 70%);
  background-size: 200% 100%; animation: shimmer 1.4s ease-in-out infinite;
}
.film-cell .cell-bar { position: absolute; left: 0; right: 0; bottom: 0; height: 3px; background: rgba(0, 0, 0, 0.3); overflow: hidden; }
.film-cell .cell-bar > i {
  display: block; height: 100%; width: 40%;
  background: linear-gradient(90deg, var(--dcdr-accent), var(--dcdr-success));
  animation: tile-indeterminate 1.3s ease-in-out infinite;
}
.film-cell .cell-detail {
  position: absolute; right: 5px; top: 5px; z-index: 2;
  width: 20px; height: 20px; border-radius: 50%; line-height: 18px; text-align: center;
  background: rgba(0, 0, 0, 0.6); color: #fff; font-size: var(--dcdr-fs-2xs); border: none; cursor: pointer;
  opacity: 0; transition: opacity 0.15s ease;
}
.film-cell:hover .cell-detail { opacity: 1; }
@keyframes shimmer { 0% { background-position: 200% 0; } 100% { background-position: -200% 0; } }
@keyframes tile-indeterminate { 0% { transform: translateX(-110%); } 100% { transform: translateX(260%); } }
</style>
