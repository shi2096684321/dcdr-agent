import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import {
  downloadWorkspaceFile,
  getSessionArtifacts,
  undoSessionPath
} from '@/api/workspaces'
import { downloadBlob } from '@/utils/zip'
import { splitArtifactId } from '@/utils/artifact'

/**
 * 产物面板的共享状态。
 *
 * <h2>为什么放在 store 而不是 ChatView</h2>
 * 同一条数据要喂两个互不相邻的地方：对话流里的产物卡区（ArtifactSlot）和输入框上方的
 * 抽屉（ArtifactPanel）。它们中间隔着整棵消息列表，props 上下传会逼着 ChatView 做中转，
 * 而 ChatView 已经超过 4.1 的行数上限 —— 那里每加一行都是负债。
 *
 * <h2>为什么按 sessionId 分桶</h2>
 * 切会话时旧会话的清单要立刻不显示（否则会看到上一个会话的产物）。分桶后
 * {@link currentItems} 天然只反映当前会话，切回来也不用重拉。
 */
export const useArtifactStore = defineStore('artifacts', () => {
  /** sessionId → { items, loading, error, loaded } */
  const bySession = ref({})

  /** 打开的 tab（全局一个池：切会话不清空，用户可能还要对着看） */
  const tabs = ref([])
  const activeId = ref(null)

  /** 抽屉是否展开 / 展示的是预览还是完整清单 */
  const open = ref(false)
  const mode = ref('preview')
  /** 预览的两个视图维度：改动 / 全文 */
  const contentView = ref('full')
  /** diff 排版：单列 / 左右对照 */
  const diffMode = ref('inline')

  /** 已撤销的产物 id —— 撤销成功后卡片变灰划线留在原地，不能直接消失 */
  const reverted = ref([])

  /** 当前会话 id，由 ChatView 在切换会话时写入 */
  const sessionId = ref('')

  const bucket = computed(() => bySession.value[sessionId.value] || null)
  const currentItems = computed(() => bucket.value?.items || [])
  const loading = computed(() => !!bucket.value?.loading)
  const error = computed(() => bucket.value?.error || '')
  const activeItem = computed(
    () => currentItems.value.find((a) => a.id === activeId.value) || null
  )

  function ensureBucket(id) {
    if (!bySession.value[id]) {
      bySession.value[id] = { items: [], loading: false, error: '', loaded: false }
    }
    return bySession.value[id]
  }

  /**
   * 拉取某个会话的产物清单。
   * @param {string} id 会话 id
   * @param {{force?: boolean}} opts force=true 时忽略已加载标记（流式结束后必须强制刷新）
   */
  async function load(id, opts = {}) {
    if (!id) return
    const b = ensureBucket(id)
    if (b.loading) return
    if (b.loaded && !opts.force) return
    b.loading = true
    b.error = ''
    try {
      const list = await getSessionArtifacts(id)
      b.items = Array.isArray(list) ? list : []
      b.loaded = true
    } catch (e) {
      // 产物面板挂掉不该影响对话本身：只记录错误，卡片区自行隐藏
      b.error = e?.message || '读取产物失败'
      b.items = []
    } finally {
      b.loading = false
    }
  }

  function setSession(id) {
    if (sessionId.value === id) return
    sessionId.value = id || ''
    if (id) load(id)
  }

  /** 打开某个产物：同 id 复用 tab，不重复开 */
  function openArtifact(item) {
    if (!item) return
    if (!tabs.value.includes(item.id)) tabs.value.push(item.id)
    activeId.value = item.id
    // 改过的文件先看"改了什么"，新建的先看"是什么"
    contentView.value = item.changeType === 'added' ? 'full' : 'diff'
    mode.value = 'preview'
    open.value = true
  }

  function closeTab(id) {
    const i = tabs.value.indexOf(id)
    if (i < 0) return
    tabs.value.splice(i, 1)
    if (activeId.value === id) {
      activeId.value = tabs.value[Math.min(i, tabs.value.length - 1)] || null
    }
  }

  function closeAll() {
    tabs.value = []
    activeId.value = null
  }

  function showPanel() {
    open.value = true
  }

  function showList() {
    mode.value = 'list'
    open.value = true
  }

  function markReverted(id) {
    if (id && !reverted.value.includes(id)) reverted.value.push(id)
  }

  function isReverted(id) {
    return reverted.value.includes(id)
  }

  /** 产物 id 拆出所在空间与相对路径，供读取文件/下载复用 */
  function locate(id) {
    return splitArtifactId(id)
  }

  /**
   * 撤销某个文件的全部改动。
   * <p>撤销成功后卡片变灰划线留在清单里，不直接消失 —— 用「按钮好像没生效」换来的
   * "干净列表"是最糟的取舍（见 BUGS/2026-10 那次）。清单要不要重拉由调用方决定：
   * 重拉会拿到 active=false 的新数据，配合 {@link markReverted} 才完整。
   */
  async function undo(item) {
    if (!item || !sessionId.value) return
    await undoSessionPath(sessionId.value, item.path)
    markReverted(item.id)
    await load(sessionId.value, { force: true })
  }

  /** 下载原文件（二进制同样放行：用户要的就是原文件） */
  async function download(item) {
    if (!item) return
    const { workspaceId, path } = locate(item.id)
    if (!workspaceId) return
    const { blob, filename } = await downloadWorkspaceFile(workspaceId, path)
    downloadBlob(blob, filename || item.name)
  }

  return {
    bySession, tabs, activeId, open, mode, contentView, diffMode, reverted, sessionId,
    currentItems, loading, error, activeItem,
    load, setSession, openArtifact, closeTab, closeAll, showPanel, showList,
    markReverted, isReverted, locate, undo, download
  }
})
