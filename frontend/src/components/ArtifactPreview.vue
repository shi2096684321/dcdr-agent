<template>
  <div class="ap-host">
    <div class="ap-content">
      <div v-if="loading" class="ap-state">读取中…</div>

      <div v-else-if="error" class="ap-state ap-error">
        <p>{{ error }}</p>
        <div class="ap-actions">
          <button v-if="canDownload" type="button" class="ap-btn" @click="$emit('download', item)">下载原文件</button>
          <button v-if="canRetry" type="button" class="ap-btn" @click="reload">重试</button>
        </div>
      </div>

      <!-- 改动视图。空 diff 不画一张空表格: 说清"为什么没有"比一整屏空白诚实 -->
      <template v-else-if="contentView === 'diff'">
        <ArtifactDiff
          v-if="change && change.diff && change.diff.length"
          :lines="change.diff"
          :mode="diffMode"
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
          @meta="onMediaMeta"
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

    <!-- 正文下方：左边写"这条内容有多少"，右边放本视图专属的操作。
         加载中 / 出错 / 已删除 / 空文件都不出 —— 它们自己的说明已经占住正文，
         再挂一条底栏只会让人以为下面还有内容 -->
    <ArtifactFoot v-if="foot" :tone="foot.tone">
      <template v-if="foot.diff">
        <span class="ap-f-add">+{{ foot.diff.added }}</span>
        <span class="ap-f-del">−{{ foot.diff.removed }}</span>
        <span class="ap-f-note">{{ foot.diff.note }}</span>
      </template>
      <span v-else class="ap-f-note">{{ foot.text }}</span>

      <span class="ap-f-grow"></span>

      <!-- diff 的排版切换放在这里：它调的是"这一屏怎么排"，与顶部"改动 / 全文"
           （看哪份内容）是两条轴，不该挤进同一个工具条 -->
      <div v-if="foot.diff" class="ap-f-seg">
        <button type="button" :class="{ on: diffMode === 'inline' }" @click="$emit('update:diffMode', 'inline')">内联</button>
        <button type="button" :class="{ on: diffMode === 'side' }" @click="$emit('update:diffMode', 'side')">并排</button>
      </div>
      <button v-else-if="foot.copyable" type="button" class="ap-f-btn" @click="copyAll">
        {{ copied ? '已复制' : '复制' }}
      </button>
    </ArtifactFoot>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import ArtifactDiff from '@/components/ArtifactDiff.vue'
import ArtifactFoot from '@/components/ArtifactFoot.vue'
import ArtifactMedia from '@/components/ArtifactMedia.vue'
import ArtifactText from '@/components/ArtifactText.vue'
import { readWorkspaceFile, getSessionChanges } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import { useMarkdown } from '@/composables/useMarkdown'
import { copyText } from '@/composables/useCodeBlock'
import { fmtBytes, fmtNumber } from '@/utils/format'
import {
  countDiffLines, kindOf, MAX_PREVIEW_LINES, metaOf, previewOf, splitArtifactId
} from '@/utils/artifact'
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
/** 图片的原始像素尺寸：由 ArtifactMedia 的 img onload 回传，底栏用它写 "1200 × 630" */
const imgSize = ref(null)
const copied = ref(false)
let copyTimer = null
/** 错误分类：决定给什么补救动作（下载 / 重试），不是只换一句文案 */
const errorKind = ref('')
const text = ref(null)
/** `/changes` 返回的单个 FileChange: diff 行在 `diff` 字段, 增删数在顶层(不要包成 {lines}) */
const change = ref(null)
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
  const c = change.value
  if (props.item.binary || c?.binary) return '这是二进制文件，按字节存储，没有按行对比。'
  if (props.item.snapshotMissing || c?.snapshotMissing) return '改动前的快照已被回收区清理，无法对比。'
  return c?.note || '这次改动没有可比对的内容。'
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

const sizeText = computed(() => (props.item.bytes ? fmtBytes(props.item.bytes) : ''))

/**
 * 正文下方那条底栏的数据。null = 不显示。
 * <p>各类型报各自"这条内容有多少"，因为用户在每种预览里问的问题不同：代码问"是不是全文"，
 * 图片问"多大、清不清楚"，diff 问"一共改了多少"。统一成一句"共 N 字节"等于什么都没说。
 */
const foot = computed(() => {
  if (loading.value || error.value) return null
  if (props.item.changeType === 'deleted') return null

  if (props.contentView === 'diff') {
    if (!change.value || !(change.value.diff || []).length) return null
    const shown = countDiffLines(change.value.diff)
    const totalAdd = change.value.added || 0
    const totalDel = change.value.removed || 0
    // 截断时必须把全量写出来：底栏这两个数是"已渲染片段"，卡片与变更面板上的 +N −M
    // 是全量（后端先统计后截断）。不解释，用户只会以为其中一处算错了
    const note = change.value.diffTruncated
      ? `已显示片段（全文 +${totalAdd} −${totalDel}）`
      : change.value.note || '与改动前对比'
    return { tone: 'code', diff: { added: shown.added, removed: shown.removed, note } }
  }

  if (mediaKind.value === 'image') {
    const dim = imgSize.value ? `${imgSize.value.width} × ${imgSize.value.height}` : ''
    const line = [dim, sizeText.value].filter(Boolean).join(' · ')
    return line ? { tone: '', text: line } : null
  }

  // PDF 页数要 pdf.js 才拿得到，本面板没装 —— 只报大小，不编一个页码出来
  if (mediaKind.value === 'pdf') return sizeText.value ? { tone: '', text: sizeText.value } : null
  if (previewType.value === 'html') return sizeText.value ? { tone: '', text: sizeText.value } : null

  if (previewType.value === 'markdown') {
    if (!text.value) return null
    return { tone: '', text: `共 ${fmtNumber(text.value.length)} 字`, copyable: true }
  }

  if (previewType.value === 'text') {
    if (!text.value) return null
    const total = text.value.split('\n').length
    const shown = Math.min(total, MAX_PREVIEW_LINES)
    // 没截断也报：否则用户分不清"文件就 40 行"和"只加载了 40 行"
    return { tone: 'code', text: `已显示 ${shown} 行 / 共 ${total} 行`, copyable: true }
  }

  return null
})

function onMediaMeta(size) {
  imgSize.value = size
}

/** 复制的是完整原文，不是正文里渲染的前 2000 行 —— 用户要的是文件本身 */
async function copyAll() {
  if (text.value == null) return
  const ok = await copyText(text.value)
  if (!ok) {
    ElMessage.error('复制失败，请手动选择正文')
    return
  }
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copied.value = false }, 1600)
}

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
  change.value = null
  imgSize.value = null
  try {
    if (props.contentView === 'diff') {
      if (!hasDiff.value) return
      const changes = await getSessionChanges(props.sessionId, { path: props.item.path })
      if (mine !== serial) return
      // 直接就是 FileChange: diff 行在 change.diff, 增删数/截断标记在顶层
      change.value = (changes?.files || [])[0] || null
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

onBeforeUnmount(() => clearTimeout(copyTimer))

// 供父组件在撤销后强制重取
defineExpose({ reload })
</script>

<style scoped>
.ap-host {
  display: flex;
  flex-direction: column;
  min-height: 100%;
}

/* 正文与底栏分两层：底栏 sticky 在滚动容器底部，正文自己撑满剩余高度 */
.ap-content {
  flex: 1 0 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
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

/* 620 是阅读宽度而不是"能放下多少字"：面板最宽 760px，正文再宽每行就超过 80 个汉字，
   视线回行会丢行；底部 60px 给足，滚到底时不会紧贴面板边缘 */
.ap-md {
  padding: 26px 32px 60px;
  max-width: 620px;
  color: var(--dcdr-text-1);
}

.ap-html {
  flex: 0 0 auto;
  width: 100%;
  border: 0;
  /* 与 PDF 同理：iframe 内部自己滚，高度必须钉死，否则外层 .ap-body 再出一条滚动条 */
  height: calc(100vh - 180px);
  min-height: 320px;
  background: #fff;
}

/* ---------------- 正文下方底栏（底色由 ArtifactFoot 给，这里只管文字与操作） ---------------- */
.ap-f-add { color: var(--dcdr-success); }
.ap-f-del { color: var(--dcdr-danger); }

.ap-f-note {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ap-f-grow { flex: 1; }

/* 深浅底色各一套：变量由 ArtifactFoot 按 tone 注入，避免在这里写两份配色 */
.ap-f-seg {
  display: inline-flex;
  flex: 0 0 auto;
  height: 22px;
  border: 1px solid var(--af-line, var(--dcdr-border));
  border-radius: 7px;
  overflow: hidden;
}

.ap-f-seg button {
  border: 0;
  background: transparent;
  color: var(--af-dim, var(--dcdr-text-3));
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  padding: 0 9px;
  cursor: pointer;
}

.ap-f-seg button.on {
  background: var(--af-on, var(--dcdr-active));
  color: var(--af-fg, var(--dcdr-accent));
}

.ap-f-btn {
  flex: 0 0 auto;
  height: 22px;
  padding: 0 9px;
  border: 1px solid var(--af-line, var(--dcdr-border));
  border-radius: 6px;
  background: transparent;
  color: var(--af-dim, var(--dcdr-text-2));
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
}

.ap-f-btn:hover {
  color: var(--af-fg, var(--dcdr-text-1));
  border-color: var(--af-strong, var(--dcdr-border-strong));
}
</style>
