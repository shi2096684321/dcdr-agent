<template>
  <div class="am-wrap">
    <!-- 不设闸门的话，一张 200MB 的 PDF 会整块进内存再转 blob。文本预览后面有后端的
         2MB 限制挡着，二进制走 /download 是一路放行的，得在这边自己拦 -->
    <div v-if="tooLarge" class="am-state">
      <p>文件较大（{{ sizeText }}），不适合内联预览。<br />可用上方「新窗口打开」查看。</p>
    </div>

    <div v-else-if="loading" class="am-state">读取中…</div>

    <div v-else-if="error" class="am-state am-error">
      <p>{{ error }}</p>
      <button type="button" class="am-btn" @click="reload">重试</button>
    </div>

    <template v-else-if="url">
      <!-- 尺寸回传给父级：图片正文下方那行「1200 × 630 · 1.2 MB」只有加载完才知道 -->
      <img v-if="kind === 'image'" class="am-img" :src="url" :alt="path" @load="onImgLoad" />
      <iframe v-else class="am-frame" :src="url" :title="path"></iframe>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { downloadWorkspaceFile } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import { fmtBytes } from '@/utils/format'
import { mimeOf } from '@/utils/artifact'

/**
 * 图片 / PDF 的字节预览。
 *
 * <h2>为什么必须先 fetch 再转 blob URL</h2>
 * 后端的 `/download` 是刻意设成 `application/octet-stream + nosniff` 的（防存储型 XSS），
 * 而且需要 Bearer token —— `<img src="/api/...">` 这种写法既带不上 Authorization，
 * 也不会被当成图片渲染。所以这里带 token 取字节，再 `createObjectURL`。
 *
 * <h2>为什么拿到 blob 还要再包一层</h2>
 * 光换 blob URL 不够：blob 的 type 仍是后端给的 `application/octet-stream`。
 * `<img>` 靠内容嗅探碰巧能显示，`<iframe>` 不会 —— 浏览器把它当下载请求，
 * **PDF 直接白屏**。所以按扩展名重新贴一次真实 MIME。
 *
 * <h2>为什么要 revoke</h2>
 * objectURL 的字节会一直被持有到页面关闭。切 tab 十几次就能明显看到内存涨；
 * 卸载与换文件时必须释放，否则长会话会越用越卡。
 */
const props = defineProps({
  workspaceId: { type: String, required: true },
  path: { type: String, required: true },
  /** image | pdf */
  kind: { type: String, default: 'image' },
  /** 后端给的文件字节数，超过闸门就不取内容 */
  bytes: { type: Number, default: 0 }
})

const emit = defineEmits(['meta'])

function onImgLoad(e) {
  const el = e.target
  if (!el || !el.naturalWidth) return
  emit('meta', { width: el.naturalWidth, height: el.naturalHeight })
}

/** 内联预览的体积上限。超过它，取进内存的代价已经大过"看一眼"的收益 */
const MAX_INLINE_BYTES = 32 * 1024 * 1024

const url = ref('')
const loading = ref(false)
const error = ref('')
let serial = 0

const tooLarge = computed(() => props.bytes > MAX_INLINE_BYTES)
const sizeText = computed(() => fmtBytes(props.bytes) || '未知大小')

function release() {
  if (url.value) {
    URL.revokeObjectURL(url.value)
    url.value = ''
  }
}

async function load() {
  release()
  error.value = ''
  if (!props.workspaceId || !props.path || tooLarge.value) return
  const mine = ++serial
  loading.value = true
  try {
    const { blob } = await downloadWorkspaceFile(props.workspaceId, props.path)
    // 并发保护：快速切 tab 时，后发起的请求可能先回来，旧结果不能覆盖新结果
    if (mine !== serial) return
    const type = mimeOf(props.path) || blob.type
    url.value = URL.createObjectURL(new Blob([blob], { type }))
  } catch (e) {
    if (mine !== serial) return
    error.value = extractMessage(e) || '读取文件失败'
  } finally {
    if (mine === serial) loading.value = false
  }
}

function reload() {
  load()
}

watch(() => [props.workspaceId, props.path, props.kind, props.bytes], load, { immediate: true })

onBeforeUnmount(() => {
  serial++
  release()
})
</script>

<style scoped>
.am-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  background: var(--dcdr-bg-subtle);
}

.am-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 40px;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-sm);
  text-align: center;
}

.am-error { color: var(--dcdr-danger); }

/* 与 ArtifactPreview 的 .ap-btn 同一套口径：同一个面板里「重试 / 下载原文件」
   不该有两种按钮长相 */
.am-btn {
  height: 30px;
  padding: 0 14px;
  border: 1px solid var(--dcdr-accent-line);
  border-radius: 8px;
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-sm);
  font-family: inherit;
  cursor: pointer;
}

.am-btn:hover { background: var(--dcdr-active); }

.am-img {
  max-width: 100%;
  /* 百分比高度在这里解析不出确定值（父链高度由内容撑开），大图会按原始像素铺开、
     正文变成滚不到头的长图。直接按面板可视角扣掉头部/标签条/工具条/底栏约 180px。 */
  max-height: calc(100vh - 180px);
  margin: auto;
  padding: 20px;
  object-fit: contain;
}

/* PDF 由浏览器内置阅读器自己滚，iframe 高度就必须钉死 —— 否则外层 .ap-body
   和 iframe 各出一条滚动条，滚轮到底了才发现还能继续滚 */
.am-frame {
  flex: 1;
  width: 100%;
  border: 0;
  height: calc(100vh - 180px);
  min-height: 320px;
  background: #fff;
}
</style>
