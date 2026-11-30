<template>
  <div class="ap-host">
    <div v-if="loading" class="ap-state">读取中…</div>

    <div v-else-if="error" class="ap-state ap-error">
      <p>{{ error }}</p>
      <div class="ap-actions">
        <button v-if="canDownload" type="button" class="ap-btn" @click="$emit('download', item)">下载原文件</button>
        <button v-if="canRetry" type="button" class="ap-btn" @click="reload">重试</button>
      </div>
    </div>

    <!-- 改动视图 -->
    <template v-else-if="contentView === 'diff'">
      <ArtifactDiff
        v-if="diff"
        :lines="diff.lines || []"
        :mode="diffMode"
        :stats="{ added: diff.added, removed: diff.removed, truncated: diff.diffTruncated }"
        :note="diff.note"
        @update:mode="$emit('update:diffMode', $event)"
      />
      <div v-else class="ap-state">
        <p>{{ diffBlocked }}</p>
        <button type="button" class="ap-btn" @click="$emit('update:contentView', 'full')">看全文</button>
      </div>
    </template>

    <!-- 全文视图 -->
    <template v-else>
      <div v-if="item.changeType === 'deleted'" class="ap-state">
        <p>文件已删除，没有内容可看。切到「改动」能看到删除前长什么样。</p>
        <button type="button" class="ap-btn" @click="$emit('update:contentView', 'diff')">查看删除的内容</button>
      </div>

      <!-- 空文件要单独说一句：否则 markdown 是空白页、代码是空行号栏，看起来像加载失败 -->
      <div v-else-if="emptyText" class="ap-state"><p>这个文件是空的（0 字节）。</p></div>

      <ArtifactMedia
        v-else-if="mediaKind"
        :workspace-id="workspaceId"
        :path="item.path"
        :kind="mediaKind"
        :bytes="item.bytes || 0"
      />

      <!-- HTML：srcdoc + sandbox，不给 allow-same-origin，脚本跑在 opaque origin 里。
           代价是相对路径的 css/图片加载不到 —— 换来的是它无法读本站的 token 与 DOM -->
      <iframe
        v-else-if="previewType === 'html' && text !== null"
        class="ap-html"
        :srcdoc="text"
        sandbox="allow-scripts allow-forms allow-popups"
        :title="item.name"
      ></iframe>

      <div v-else-if="previewType === 'markdown'" class="ap-md markdown-body" v-html="mdHtml"></div>

      <ArtifactText v-else-if="previewType === 'text'" :text="text || ''" :path="item.path" />

      <div v-else-if="previewType === 'fallback'" class="ap-state">
        <p>{{ meta.label }} 暂不支持内联预览。下载原文件用本机应用打开，体验一样。</p>
        <button type="button" class="ap-btn" @click="$emit('download', item)">下载原文件</button>
      </div>

      <div v-else class="ap-state"><p>这个文件没有可预览的内容。</p></div>
    </template>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import ArtifactDiff from '@/components/ArtifactDiff.vue'
import ArtifactMedia from '@/components/ArtifactMedia.vue'
import ArtifactText from '@/components/ArtifactText.vue'
import { readWorkspaceFile, getSessionChanges } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import { useMarkdown } from '@/composables/useMarkdown'
import { kindOf, metaOf, previewOf, splitArtifactId } from '@/utils/artifact'
const props = defineProps({
  item: { type: Object, required: true },
  sessionId: { type: String, default: '' },
  /** diff | full */
  contentView: { type: String, default: 'full' },
  /** inline | side */
  diffMode: { type: String, default: 'inline' }
})

defineEmits(['update:diffMode', 'update:contentView', 'download'])

const { renderMarkdown } = useMarkdown()

const loading = ref(false)
const error = ref('')
/** 错误分类：决定给什么补救动作（下载 / 重试），不是只换一句文案 */
const errorKind = ref('')
const text = ref(null)
const diff = ref(null)
let serial = 0

const workspaceId = computed(() => splitArtifactId(props.item.id).workspaceId)
const kind = computed(() => kindOf(props.item.path))
const meta = computed(() => metaOf(kind.value))
const previewType = computed(() => previewOf(props.item.path))
const mediaKind = computed(() => (kind.value === 'image' ? 'image' : kind.value === 'pdf' ? 'pdf' : ''))

/** 新增文件没有"改动前"，也就没有 diff 可看 */
const hasDiff = computed(
  () => props.item.changeType !== 'added' && !props.item.binary
)

const diffBlocked = computed(() => {
  if (props.item.binary) return '这是二进制文件，按字节存储，没有按行对比。'
  if (props.item.snapshotMissing) return '改动前的快照已被回收区清理，无法对比。'
  return '这次改动没有可比对的内容。'
})

const mdHtml = computed(() => (text.value ? renderMarkdown(text.value) : ''))

/** 空文件：文本类才判定（图片/PDF 的 0 字节没有"空"这个说法） */
const emptyText = computed(
  () => text.value === '' && previewType.value !== 'fallback' && !mediaKind.value
)

/** 只有"文件本身没问题、只是这里看不了"的错误才值得给下载入口 */
const canDownload = computed(() => errorKind.value === 'tooLarge' || errorKind.value === 'binary')

/** 过大 / 二进制重试一百次也是同一个结果，不给这个按钮 */
const canRetry = computed(
  () => ['notFound', 'denied', 'failed'].includes(errorKind.value)
)

/**
 * 把后端错误翻译成"用户下一步能做什么"。
 * <p>后端业务异常的约定是 HTTP 200 + body.code，所以按 code 判，不按 HTTP 状态：
 * 413 过大、404 不存在（越权也走 404，不泄露存在性）、401/403 登录或权限。
 */
function classify(e) {
  const code = e?.code
  const msg = e?.message || ''
  if (code === 413 || msg.includes('过大')) {
    return { kind: 'tooLarge', text: '文件超过预览上限（默认 2MB），下载后用本机应用打开。' }
  }
  if (code === 404 || msg.includes('不存在')) {
    return { kind: 'notFound', text: '文件不存在或已被移走（可能刚被删除、重命名）。' }
  }
  if (code === 401 || code === 403) {
    return { kind: 'denied', text: '登录状态已失效或没有访问权限，重新登录后再试。' }
  }
  return { kind: 'failed', text: extractMessage(e) || '读取文件失败' }
}

async function load() {
  const mine = ++serial
  loading.value = true
  error.value = ''
  errorKind.value = ''
  text.value = null
  diff.value = null
  try {
    if (props.contentView === 'diff') {
      if (!hasDiff.value) return
      const changes = await getSessionChanges(props.sessionId, { path: props.item.path })
      if (mine !== serial) return
      diff.value = (changes?.files || [])[0] || null
    } else if (mediaKind.value) {
      // 图片 / PDF 由 ArtifactMedia 自己取字节并管 objectURL，这里不发请求
      return
    } else if (previewType.value === 'fallback') {
      return
    } else {
      const view = await readWorkspaceFile(workspaceId.value, props.item.path)
      if (mine !== serial) return
      if (view?.binary) {
        // 后端判定为二进制却不属于已知媒体类型：不给半个乱码屏幕
        errorKind.value = 'binary'
        error.value = '这是二进制文件，无法作为文本显示。'
        return
      }
      text.value = view?.text ?? ''
    }
  } catch (e) {
    if (mine !== serial) return
    const c = classify(e)
    errorKind.value = c.kind
    error.value = c.text
  } finally {
    if (mine === serial) loading.value = false
  }
}

function reload() {
  load()
}

watch(
  () => [props.item.id, props.item.changeType, props.contentView],
  load,
  { immediate: true }
)

// 供父组件在撤销后强制重取
defineExpose({ reload })
</script>

<style scoped>
.ap-host {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}

.ap-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 40px;
  text-align: center;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-sm);
}

.ap-state p { margin: 0; max-width: 360px; line-height: 1.7; }
.ap-error { color: var(--dcdr-danger); }
.ap-actions { display: flex; gap: 8px; }

.ap-btn {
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

.ap-btn:hover { background: var(--dcdr-active); }

.ap-md {
  padding: 24px 30px 48px;
  max-width: 680px;
  color: var(--dcdr-text-1);
}

.ap-html {
  flex: 1;
  width: 100%;
  border: 0;
  min-height: 560px;
  background: #fff;
}
</style>
