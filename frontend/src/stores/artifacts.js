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
  /** sessionId → { items, loading, error, loaded, pendingForce } */
  const bySession = ref({})

  /** 当前会话 id，由 ChatView 在切换会话时写入 */
  const sessionId = ref('')

  /**
   * 打开的 tab。存 `{ id, sessionId }` 而不是纯 id。
   *
   * <h2>为什么不能只存 id</h2>
   * 产物 id 是 `workspaceId::相对路径`，**不含会话**。同一空间里 A、B 两个会话都改过
   * `a.md` 时，只存 id 就分不清这是谁的 tab —— 切到 B 之后 tab 条上还挂着它，
   * 而 B 的清单里当然找不到，点它没反应、预览区空着。
   * 对外仍只给当前会话的 id 列表（{@link tabs}），组件侧用法不变。
   */
  const allTabs = ref([])
  const activeId = ref(null)

  /** 抽屉是否展开 / 展示的是预览还是完整清单 */
  const open = ref(false)
  const mode = ref('preview')
  /** 预览的两个视图维度：改动 / 全文 */
  const contentView = ref('full')
  /** diff 排版：单列 / 左右对照 */
  const diffMode = ref('inline')

  /**
   * 已撤销的产物 id，**按会话分桶**。
   * <p>理由同 tab：id 跨会话可重复。共用一个数组时，A 撤销 `a.md` 会让 B 里同一个文件
   * 也划线标「已撤销」—— 而 B 的改动其实还生效着，界面在撒谎。
   */
  const revertedBySession = ref({})

  /** 当前会话可见的 tab id 列表 */
  const tabs = computed(() =>
    allTabs.value.filter((t) => t.sessionId === sessionId.value).map((t) => t.id)
  )
  const reverted = computed(() => revertedBySession.value[sessionId.value] || [])

  const bucket = computed(() => bySession.value[sessionId.value] || null)
  const currentItems = computed(() => bucket.value?.items || [])
  const loading = computed(() => !!bucket.value?.loading)
  const error = computed(() => bucket.value?.error || '')
  const activeItem = computed(
    () => currentItems.value.find((a) => a.id === activeId.value) || null
  )

  function ensureBucket(id) {
    if (!bySession.value[id]) {
      bySession.value[id] = {
        items: [], loading: false, error: '', loaded: false, pendingForce: false
      }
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
    if (b.loading) {
      // 在飞的首次加载还没回来，此刻的 force 不能直接丢 —— 丢了之后 loaded 变 true，
      // 卡片会一直停在旧数据直到下次触发。先记下来，收尾时补一次。
      if (opts.force) b.pendingForce = true
      return
    }
    if (b.loaded && !opts.force) return
    b.loading = true
    b.error = ''
    try {
      const res = await getSessionArtifacts(id)
      // 后端 V4.0 起返回 {items, truncated}; 兼容纯数组的老响应(缓存/灰度期)
      b.items = Array.isArray(res) ? res : (res?.items || [])
      b.truncated = Boolean(res?.truncated)
      b.loaded = true
    } catch (e) {
      // 产物面板挂掉不该影响对话本身：只记录错误，卡片区自行隐藏
      b.error = e?.message || '读取产物失败'
      b.items = []
    } finally {
      b.loading = false
      if (b.pendingForce) {
        b.pendingForce = false
        load(id, { force: true })
      }
    }
  }

  function setSession(id) {
    const next = id || ''
    if (sessionId.value === next) return
    sessionId.value = next
    // 选中的文件若不属于新会话，tab 条与预览区会各说各话：落到本会话最后一个 tab
    if (!tabs.value.includes(activeId.value)) {
      activeId.value = tabs.value[tabs.value.length - 1] || null
    }
    if (next) load(next)
  }

  /** 打开某个产物：同会话内同 id 复用 tab，不重复开 */
  function openArtifact(item) {
    if (!item) return
    const sid = sessionId.value
    if (!allTabs.value.some((t) => t.id === item.id && t.sessionId === sid)) {
      allTabs.value.push({ id: item.id, sessionId: sid })
    }
    activeId.value = item.id
    // 改过的文件先看"改了什么"，新建的先看"是什么"
    contentView.value = item.changeType === 'added' ? 'full' : 'diff'
    mode.value = 'preview'
    open.value = true
  }

  function closeTab(id) {
    const i = allTabs.value.findIndex((t) => t.id === id && t.sessionId === sessionId.value)
    if (i < 0) return
    // 下标要分开算：allTabs 里混着别的会话的 tab，拿它的下标去索引"本会话列表"会错位
    const pos = tabs.value.indexOf(id)
    allTabs.value.splice(i, 1)
    if (activeId.value === id) {
      const rest = tabs.value
      activeId.value = rest[Math.min(pos, rest.length - 1)] || null
    }
    // 最后一个 tab 关掉后面板没有可预览的内容，直接收起而不是留一张空预览
    if (!tabs.value.length) open.value = false
  }

  function closeAll() {
    // 只关当前会话的：别的会话的 tab 还在那儿开着，关掉等于替用户做主
    allTabs.value = allTabs.value.filter((t) => t.sessionId !== sessionId.value)
    activeId.value = null
    // 全部关闭 = 当前会话已经没有 tab，面板一起收起
    if (!tabs.value.length) open.value = false
  }

  function showPanel() {
    open.value = true
  }

  function showList() {
    mode.value = 'list'
    open.value = true
  }

  function markReverted(id) {
    if (!id) return
    const sid = sessionId.value
    const list = revertedBySession.value[sid] || []
    if (!list.includes(id)) {
      revertedBySession.value[sid] = [...list, id]
    }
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
