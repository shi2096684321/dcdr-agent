<template>
  <Teleport to="body">
    <div v-if="detailGen" class="img-viewer" @click.self="$emit('close')">
      <button class="viewer-close" @click="$emit('close')">&times;</button>
      <div class="viewer-stage">
        <!-- 视频类型用 video 播放, 图片类型用 img -->
        <video v-if="isVideo" :src="detailGen.resultUrl" class="viewer-img" controls autoplay loop></video>
        <img v-else :src="detailGen.resultUrl" class="viewer-img" />
      </div>
      <div class="viewer-panel">
        <div class="vp-head">
          <p class="vp-title">{{ detailGen.prompt || '无提示词' }}</p>
          <span class="vp-tag">{{ detailGen.status === 'completed' ? '已完成' : detailGen.status }}</span>
        </div>
        <div class="vp-section">
          <span class="vp-label">提示词</span>
          <pre class="vp-prompt">{{ detailGen.prompt }}</pre>
        </div>
        <!-- 视频参数 -->
        <div v-if="isVideo && detailGen.paramsJson" class="vp-section">
          <span class="vp-label">生成参数</span>
          <div class="vp-grid">
            <div class="vp-cell"><span>时长</span><b>{{ parseParam('duration') || '-' }}</b></div>
            <div class="vp-cell"><span>比例</span><b>{{ parseParam('aspectRatio') || '-' }}</b></div>
            <div class="vp-cell"><span>首帧参考</span><b>{{ parseParam('hasReferImage') ? '有' : '无' }}</b></div>
            <div class="vp-cell"><span>尾帧参考</span><b>{{ parseParam('hasEndImage') ? '有' : '无' }}</b></div>
            <div class="vp-cell"><span>模型</span><b>{{ detailGen.model || '-' }}</b></div>
            <div class="vp-cell"><span>随机种子</span><b>{{ parseParam('seed') != null ? parseParam('seed') : '-' }}</b></div>
          </div>
        </div>
        <!-- 图片参数 -->
        <div v-else-if="!isVideo && detailGen.paramsJson" class="vp-section">
          <span class="vp-label">生成参数</span>
          <div class="vp-grid">
            <div class="vp-cell"><span>尺寸</span><b>{{ detailGen.size || '-' }}</b></div>
            <div class="vp-cell"><span>风格</span><b>{{ styleLabel(parseParam('style')) }}</b></div>
            <div class="vp-cell"><span>数量</span><b>{{ parseParam('n') || 1 }}</b></div>
            <div class="vp-cell"><span>随机种子</span><b>{{ parseParam('seed') != null ? parseParam('seed') : '-' }}</b></div>
            <div class="vp-cell"><span>模型</span><b>{{ detailGen.model || '-' }}</b></div>
            <div class="vp-cell"><span>智能改写</span><b>{{ parseParam('promptExtend') ? '开' : '关' }}</b></div>
            <div class="vp-cell"><span>水印</span><b>{{ parseParam('watermark') ? '开' : '关' }}</b></div>
            <div class="vp-cell"><span>参考图</span><b>{{ parseParam('hasReferImage') ? '有' : '无' }}</b></div>
          </div>
        </div>
        <div v-if="parseParam('negativePrompt')" class="vp-section">
          <span class="vp-label">反向提示词</span>
          <pre class="vp-prompt">{{ parseParam('negativePrompt') }}</pre>
        </div>
        <div class="vp-section">
          <span class="vp-label">元信息</span>
          <div class="vp-grid">
            <div class="vp-cell"><span>耗时</span><b>{{ fmtDuration(detailGen.durationMs) }}</b></div>
            <div class="vp-cell"><span>创建时间</span><b>{{ fmtDateTime(detailGen.createdAt) }}</b></div>
          </div>
        </div>
        <div class="vp-actions">
          <button class="vp-btn ghost" @click="onApplyParams">套用参数</button>
        </div>
        <a class="vp-download" :href="detailGen.resultUrl" :download="isVideo ? 'video.mp4' : 'image.png'">⬇ {{ isVideo ? '下载视频' : '下载图片' }}</a>
      </div>
    </div>
  </Teleport>
</template>

<script setup>
import { computed } from 'vue'
import { fmtDuration, fmtDateTime, styleLabel } from '@/utils/format'

const props = defineProps({
  detailGen: { type: Object, default: null }
})
const emit = defineEmits(['close', 'apply-params', 'apply-video-params'])

const isVideo = computed(() => (props.detailGen?.type || 'image') === 'video')

/** 从 paramsJson 中解析参数 */
function parseParam(key) {
  if (!props.detailGen?.paramsJson) return null
  try {
    const params = JSON.parse(props.detailGen.paramsJson)
    return params[key] ?? null
  } catch { return null }
}

/** 套用参数: 解析后按类型回传给父组件 */
function onApplyParams() {
  const gen = props.detailGen
  if (!gen) return
  try {
    const params = gen.paramsJson ? JSON.parse(gen.paramsJson) : {}
    if (isVideo.value) emit('apply-video-params', { gen, params })
    else emit('apply-params', { gen, params })
  } catch (e) {
    console.error('解析参数失败', e)
  }
}
</script>

<style scoped>
/* 颜色全部取自 theme.css 的 --dcdr-viewer-* 令牌: 深色取值等于原硬编码值(外观不变),
   浅色下右侧信息面板变浅; 左侧看图舞台两套主题都保持偏暗(见 docs/frontend-optimization.md 第 5 项) */
.img-viewer {
  position: fixed; inset: 0; z-index: var(--dcdr-z-viewer);
  background: var(--dcdr-viewer-backdrop); display: flex;
  -webkit-backdrop-filter: blur(12px); backdrop-filter: blur(12px);
  animation: fadein 0.25s ease;
}
@keyframes fadein { from { opacity: 0; } to { opacity: 1; } }
/* 关闭按钮压在暗色舞台上, 两套主题都用白色 */
.viewer-close {
  position: absolute; top: 18px; right: 18px; z-index: calc(var(--dcdr-z-viewer) + 10);
  width: 42px; height: 42px; border-radius: 50%;
  background: rgba(255, 255, 255, 0.1); border: 1px solid rgba(255,255,255,0.08);
  color: #fff; font-size: var(--dcdr-fs-2xl); cursor: pointer;
  display: flex; align-items: center; justify-content: center;
  transition: 0.2s ease; transition-property: var(--dcdr-transition-props);
}
.viewer-close:hover { background: rgba(255, 255, 255, 0.2); transform: rotate(90deg); }
.viewer-stage { flex: 1; display: flex; align-items: center; justify-content: center; overflow: hidden; cursor: zoom-out; padding: 24px; }
.viewer-img {
  max-width: 90%; max-height: 90%; object-fit: contain; border-radius: 12px;
  box-shadow: var(--dcdr-viewer-img-shadow);
  transition: transform 0.12s ease-out;
  animation: fadein 0.3s ease;
}
.viewer-panel {
  width: 372px; display: flex; flex-direction: column; padding: 24px;
  overflow-y: auto; gap: 20px;
  background: var(--dcdr-viewer-panel); -webkit-backdrop-filter: blur(24px); backdrop-filter: blur(24px);
  border-left: 1px solid var(--dcdr-viewer-line);
  box-shadow: var(--dcdr-viewer-shadow);
}
.vp-head { display: flex; flex-direction: column; gap: 10px; }
.vp-title { font-size: var(--dcdr-fs-lg); font-weight: 600; line-height: 1.45; margin: 0; word-break: break-word; color: var(--dcdr-viewer-text); }
.vp-tag {
  align-self: flex-start; font-size: var(--dcdr-fs-2xs); padding: 3px 10px; border-radius: 999px;
  background: rgba(52, 211, 153, 0.18); color: var(--dcdr-viewer-ok-fg);
  border: 1px solid rgba(52, 211, 153, 0.35); font-weight: 600; letter-spacing: 0.02em;
}
.vp-section { display: flex; flex-direction: column; gap: 8px; }
.vp-label { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-viewer-text-3); text-transform: uppercase; letter-spacing: 0.08em; font-weight: 700; }
.vp-prompt {
  background: var(--dcdr-viewer-well); border: 1px solid var(--dcdr-viewer-line); border-radius: 14px;
  padding: 13px; font-size: var(--dcdr-fs-sm); line-height: 1.65; color: var(--dcdr-viewer-text-2);
  white-space: pre-wrap; word-break: break-word; max-height: 160px; overflow-y: auto;
}
.vp-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
.vp-cell {
  background: var(--dcdr-viewer-cell); border: 1px solid var(--dcdr-viewer-line-soft); border-radius: 10px;
  padding: 11px; display: flex; flex-direction: column; gap: 4px;
  transition: 0.18s ease; transition-property: var(--dcdr-transition-props);
}
.vp-cell:hover { border-color: var(--dcdr-viewer-line-strong); background: var(--dcdr-viewer-cell-hover); }
.vp-cell span { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-viewer-text-4); font-weight: 500; }
.vp-cell b { font-size: var(--dcdr-fs-sm); font-weight: 600; color: var(--dcdr-viewer-text); font-family: var(--dcdr-font-mono); }
.vp-actions { display: flex; gap: 10px; }
.vp-btn {
  flex: 1; padding: 11px; border: 1px solid var(--dcdr-viewer-line); border-radius: 14px;
  font-size: var(--dcdr-fs-sm); font-weight: 600; cursor: pointer; background: var(--dcdr-viewer-btn); color: var(--dcdr-viewer-text);
  transition: 0.2s ease; transition-property: var(--dcdr-transition-props);
}
.vp-btn:hover { background: var(--dcdr-viewer-btn-hover); }
.vp-btn.ghost { background: rgba(139, 127, 245, 0.12); color: var(--dcdr-viewer-violet-fg); border-color: rgba(139, 127, 245, 0.25); }
.vp-btn.ghost:hover { background: rgba(139, 127, 245, 0.22); border-color: var(--dcdr-viewer-violet); }
.vp-download {
  display: flex; align-items: center; justify-content: center; gap: 7px; padding: 13px;
  border-radius: 14px; background: rgba(139, 127, 245, 0.12);
  color: var(--dcdr-viewer-text); font-weight: 700; text-decoration: none; font-size: var(--dcdr-fs-sm);
  border: 1px solid rgba(139, 127, 245, 0.25);
  transition: 0.2s ease; transition-property: var(--dcdr-transition-props);
}
.vp-download:hover { background: rgba(139, 127, 245, 0.22); border-color: var(--dcdr-viewer-violet); }
</style>
