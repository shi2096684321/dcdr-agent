<template>
  <aside class="sidebar" :class="{collapsed}">
    <!-- 会话导航栏: 标题 + 会话数 + 收起。原来这里只有一颗"新建对话"按钮,
         没有"这是哪"的标题, 也没有搜索入口 —— 会话一多只能靠滚动找。
         空间模式下不显示总数: 会话已经按空间分组、每组各带计数, 标题旁再来一个
         全局数字既和分组重复, 也答不上"这些对话分别在哪" -->
    <div class="sidebar-header">
      <span class="sidebar-title">{{ isAgent ? '空间' : '对话' }}</span>
      <span v-if="sessions.length && !isAgent" class="sidebar-count">{{ sessions.length }}</span>
      <!-- 空间主页(V4.0 批 3): 只读目录与产物。刻意不做成第四个一级导航 ——
           它回答的是"这个目录里有什么", 属于「空间」内部的一个视图 -->
      <button v-if="isAgent" class="collapse-btn home-btn" @click="$emit('workspace-home', currentWorkspaceId || '')"
              title="空间主页（只读：目录 / 产物）" aria-label="空间主页（只读：目录 / 产物）">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M4 9.5 12 4l8 5.5V19H4z"/><path d="M9.5 19v-5h5v5"/>
        </svg>
      </button>
      <button class="collapse-btn" @click="$emit('update:collapsed', true)" title="收起侧边栏" aria-label="收起侧边栏">«</button>
    </div>
    <div class="sidebar-nav">
      <!-- 空间模式：这里建的是「空间」（对话的容器），不是在容器外建一条无主对话 ——
           新建对话的入口在各空间组头的 +。对话模式仍是原来的「新建对话」。 -->
      <button v-if="isAgent" class="new-btn" @click="$emit('new-workspace')">
        <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
        <span>新建空间</span>
      </button>
      <button v-else class="new-btn" @click="$emit('new')">
        <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
        <span>新建对话</span>
      </button>
      <!-- Plan 模式(V4.0 批 3): 只有部署方开启时才出现 —— 关着却显示按钮,
           点一次报一次错, 用户会以为功能坏了 -->
      <button v-if="isAgent && planEnabled" class="new-btn plan-new-btn" @click="$emit('new-plan')"
              title="先出计划，确认后再动手">
        <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path d="M6 4.5h9.5L19 8v11.5H6z"/><path d="M9 9.5h6M9 12.5h6M9 15.5h3.5"/>
        </svg>
        <span>新建计划</span>
      </button>
      <label class="session-search">
        <svg class="search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><circle cx="11" cy="11" r="6.4"/><path d="M16 16l4 4"/></svg>
        <input v-model="query" type="text" placeholder="搜索会话" aria-label="搜索会话"
               @keydown.esc="query = ''" />
        <button v-if="query" type="button" class="search-clear" title="清除" @click.prevent="query = ''" aria-label="清除">×</button>
      </label>
    </div>
    <div class="session-list" :class="{ 'is-agent': isAgent }">
      <template v-for="g in sessionGroups" :key="g.key">
        <!-- 空间组头（agent）：折叠 / 在此空间新建对话 / 空间设置。
             设置入口在这里而不在会话里 —— 空间是对话的容器，容器属性在容器上改；
             会话里再放一份就变成"每个对话都有自己的目录设置"，语义错位。 -->
        <div v-if="isAgent" class="ws-group-head" :class="{ collapsed: collapsedGroups.has(g.key) }">
          <button class="ws-group-toggle" type="button" :aria-expanded="!collapsedGroups.has(g.key)"
                  :title="g.workspace ? g.workspace.rootPath : '尚未绑定空间的会话'"
                  @click="toggleGroup(g.key)">
            <svg class="ws-caret" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 9l6 6 6-6"/></svg>
            <span class="ws-group-name">{{ g.label }}</span>
          </button>
          <span v-if="g.workspace" class="ws-group-acts">
            <button class="ws-group-act" type="button" title="在此空间新建对话" aria-label="在此空间新建对话"
                    @click.stop="$emit('new-in-workspace', g.workspace)">+</button>
            <button class="ws-group-act" type="button" title="空间设置" aria-label="空间设置"
                    @click.stop="$emit('workspace-settings', g.workspace)">⋯</button>
          </span>
        </div>
        <div v-else class="session-group">{{ g.label }}</div>
      <!-- 可键盘操作(第 20 项): Tab 聚焦, Enter / 空格切换; 编辑标题时让给输入框 -->
      <div v-for="s in visibleGroupItems(g)" :key="s.id" class="session-item" :class="{active: s.id===currentSessionId}"
           role="button" :tabindex="editingId === s.id ? -1 : 0" :aria-current="s.id===currentSessionId ? 'true' : undefined"
           @click="onSelect(s.id)" @keydown.enter.self.prevent="onSelect(s.id)" @keydown.space.self.prevent="onSelect(s.id)">
        <template v-if="editingId === s.id">
          <input class="rename-input" v-model="editText" v-focus
                 @click.stop @keyup.enter="saveRename(s.id)" @keyup.esc="cancelRename" @blur="saveRename(s.id)" />
        </template>
        <template v-else>
          <div class="session-main">
            <span class="session-title" :title="s.title">{{ s.title }}</span>
            <span v-if="s.lastMessagePreview" class="session-preview" :title="s.lastMessagePreview">{{ s.lastMessagePreview }}</span>
            <span class="session-time">{{ sessionTime(s.updatedAt || s.createdAt) }}</span>
          </div>
          <!-- 操作按钮收进绝对定位的浮层：它们在正常流里会固定吃掉 ~80px 宽度，
               侧边栏只有 150px 左右，标题因此被压成"生产级回..."。悬停才浮出，
               不参与布局，标题可以占到整行宽度。 -->
          <div class="session-actions">
          <button class="rename-btn" @click.stop="startRename(s)" title="重命名" aria-label="重命名">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M4 20h4l9.5-9.5a2.1 2.1 0 0 0-3-3L5 17v3z"/></svg>
          </button>
          <el-dropdown class="export-dropdown" trigger="click" @command="fmt => exportSession(s, fmt)" @click.stop>
            <button class="export-btn" @click.stop title="导出对话" aria-label="导出对话">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v10M8.5 11l3.5 3.5L15.5 11M5 18.5h14"/></svg>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="markdown">Markdown (.md)</el-dropdown-item>
                <el-dropdown-item command="json">JSON (.json)</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <button class="delete-btn" @click.stop="removeSession(s)" title="删除" aria-label="删除">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M5 7h14M9.5 7V5.2c0-.7.5-1.2 1.2-1.2h2.6c.7 0 1.2.5 1.2 1.2V7M7 7l.8 11.3c0 .9.8 1.7 1.7 1.7h5c.9 0 1.7-.8 1.7-1.7L17 7"/></svg>
          </button>
          </div>
        </template>
      </div>
      <!-- 空空间也要显示（组头有 +）：WorkBuddy 是空组隐藏，但他们的任务可以不进组；
           我们的对话只能落在某个空间里，新空间刚建就消失会让人以为添加失败 -->
      <div v-if="isAgent && !collapsedGroups.has(g.key) && !g.items.length" class="ws-group-empty">
        还没有对话，点组头的 + 新建
      </div>
      </template>
      <div v-if="!sessionGroups.length" class="session-empty">
        <span v-if="query">没有匹配「{{ query }}」的会话</span>
        <span v-else-if="isAgent">还没有空间，点上方「新建空间」开始</span>
        <span v-else>还没有对话，点上方「新建对话」开始</span>
      </div>
    </div>
  </aside>
  <button v-if="collapsed" class="sidebar-expand" @click="$emit('update:collapsed', false)" title="展开侧边栏" aria-label="展开侧边栏">»</button>
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { buildExportUrl, deleteSession, renameSession } from '@/api'

/**
 * 会话侧栏（从 ChatView 拆出，第 1 批）。
 * <p>这里只负责「会话列表长什么样、点了算什么」：分组、搜索、重命名、导出、删除。
 * 会话本身的增删改仍由父组件执行 —— 它还牵着 messages / 流式归属 / 知识库还原等状态，
 * 拉到子组件里会变成两边各存一份 currentSessionId。
 */
const props = defineProps({
  sessions: { type: Array, default: () => [] },
  /** 空间全量列表：agent 模式下用它当分组容器（空空间也要显示） */
  workspaces: { type: Array, default: () => [] },
  currentSessionId: { type: [String, Number], default: null },
  currentWorkspaceId: { type: String, default: '' },
  isAgent: { type: Boolean, default: false },
  planEnabled: { type: Boolean, default: false },
  collapsed: { type: Boolean, default: false },
  query: { type: String, default: '' },
  /** 流式期间不允许删除当前会话（后端还在往里写） */
  streaming: { type: Boolean, default: false }
})

const emit = defineEmits([
  'select', 'new', 'new-plan', 'new-in-workspace', 'new-workspace',
  'workspace-settings', 'workspace-home', 'removed', 'renamed',
  'update:collapsed', 'update:query'
])

const vFocus = { mounted: (el) => el.focus() }

/** 搜索词是父组件的状态（新建会话后要清空），这里只做 v-model 转发 */
const query = computed({
  get: () => props.query,
  set: (v) => emit('update:query', v)
})

/**
 * 会话搜索词。
 * <p>只过滤左侧列表，不影响消息内容 —— 全文检索需要后端支持，
 * 这里对应的是"我记得那条对话标题里有什么"这个更常见的场景。
 */
const filteredSessions = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return props.sessions
  return props.sessions.filter((s) => (s.title || '').toLowerCase().includes(q))
})

/**
 * 会话归到哪个日期桶。
 * <p>后端给的是不带时区的 {@code yyyy-MM-ddTHH:mm:ss}，{@code new Date()} 按本地时区解析，
 * 与本机时钟一致；解析失败保守归入"更早"，不让一条坏数据把分组顶乱。
 */
function dayBucket(iso) {
  if (!iso) return 'earlier'
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return 'earlier'
  const now = new Date()
  const startOfToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const startOfYesterday = new Date(startOfToday)
  startOfYesterday.setDate(startOfYesterday.getDate() - 1)
  if (d.getTime() >= startOfToday) return 'today'
  if (d.getTime() >= startOfYesterday.getTime()) return 'yesterday'
  return 'earlier'
}

/** 会话项的短时间：今天显示 HH:mm，昨天显示「昨天」，更早显示 M-D */
function sessionTime(iso) {
  if (!iso) return ''
  const d = new Date(iso)
  if (Number.isNaN(d.getTime())) return ''
  const now = new Date()
  if (d.toDateString() === now.toDateString()) {
    return `${String(d.getHours()).padStart(2, '0')}:${String(d.getMinutes()).padStart(2, '0')}`
  }
  const yesterday = new Date(now)
  yesterday.setDate(now.getDate() - 1)
  if (d.toDateString() === yesterday.toDateString()) return '昨天'
  return `${d.getMonth() + 1}-${d.getDate()}`
}

/** 组头折叠状态（key = workspaceId 或 'unbound'） */
const collapsedGroups = ref(new Set())
function toggleGroup(key) {
  const next = new Set(collapsedGroups.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  collapsedGroups.value = next
}
/** 折叠时不渲染组内会话（用函数而不是过滤 computed，模板里一个 v-for 即可） */
function visibleGroupItems(g) {
  return collapsedGroups.value.has(g.key) ? [] : g.items
}

/**
 * 分组后的会话。
 * <p>对话按"今天 / 昨天 / 更早"切分：会话一多，纯时间倒序排下来，找三天前的那条只能靠
 * 记住滚动位置。
 * <p>空间按"绑定的目录"分组（V4.0 交互重构）：组是容器、对话在容器里，
 * 因此<b>空空间也要出现</b> —— 组头的 + 是新建对话的唯一入口，组隐藏了就无从建起。
 * <p>绑着已移除空间、以及从未绑定的工作会话，统一落到末尾的「未选空间」组，
 * 那里是它们的补救入口（输入框上的选择空间徽标）。
 */
const sessionGroups = computed(() => {
  if (props.isAgent) {
    const buckets = new Map()
    for (const s of filteredSessions.value) {
      const key = s.workspaceId || 'unbound'
      if (!buckets.has(key)) buckets.set(key, [])
      buckets.get(key).push(s)
    }
    const groups = []
    for (const w of props.workspaces) {
      groups.push({
        key: w.id,
        label: w.name,
        workspaceId: w.id,
        workspace: w,
        items: buckets.get(w.id) || []
      })
      buckets.delete(w.id)
    }
    // 剩下的桶 = 未绑定 + 绑着已移除空间；合成一组，不让它们凭空消失
    const rest = [...buckets.values()].flat()
    if (rest.length) {
      groups.push({ key: 'unbound', label: '未选空间', workspaceId: '', workspace: null, items: rest })
    }
    // 搜索时只保留有命中的组：否则会列出一排"还没有对话"的空空间，把结果挤到屏幕外
    return query.value.trim() ? groups.filter((g) => g.items.length) : groups
  }
  const buckets = { today: [], yesterday: [], earlier: [] }
  for (const s of filteredSessions.value) {
    buckets[dayBucket(s.updatedAt || s.createdAt)].push(s)
  }
  return [
    { key: 'today', label: '今天', items: buckets.today },
    { key: 'yesterday', label: '昨天', items: buckets.yesterday },
    { key: 'earlier', label: '更早', items: buckets.earlier }
  ].filter((g) => g.items.length)
})

/**
 * 重命名期间不吃会话切换：输入框还在编辑，切走会把这次改名连同草稿一起丢掉。
 * 父组件的 switchSession 不再需要知道"是不是正在改名"。
 */
const editingId = ref(null)
const editText = ref('')

function onSelect(id) {
  if (editingId.value) return
  emit('select', id)
}

function startRename(s) {
  editingId.value = s.id
  editText.value = s.title
}

function cancelRename() {
  editingId.value = null
  editText.value = ''
}

async function saveRename(id) {
  if (editingId.value === null) return
  const title = editText.value.trim()
  editingId.value = null
  editText.value = ''
  if (!title) return
  const s = props.sessions.find(x => x.id === id)
  if (s && s.title === title) return
  await renameSession(id, title)
  emit('renamed')
}

async function removeSession(s) {
  // 当前会话正在流式生成: 后端还在往里写, 删了会让流无处落地
  if (props.streaming && s.id === props.currentSessionId) return
  try {
    await ElMessageBox.confirm(
      `确定删除对话「${s.title}」吗？此操作不可恢复。`,
      '删除对话',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消', confirmButtonClass: 'el-button--danger' }
    )
  } catch { return }
  await deleteSession(s.id)
  emit('removed', s.id)
  ElMessage.success('已删除')
}

/** 导出对话 (F-27): 直接触发浏览器下载, 后端返回 Content-Disposition: attachment */
function exportSession(s, format) {
  const url = buildExportUrl(s.id, format)
  // 用 a 标签触发下载(比 window.open 更可靠, 不会开新标签页)
  const a = document.createElement('a')
  a.href = url
  a.download = ''
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  ElMessage.success(`正在导出「${s.title}」为 ${format.toUpperCase()}`)
}
</script>

<style scoped>
.sidebar { width: 264px; flex: none; contain: layout; background: var(--dcdr-surface-glass); -webkit-backdrop-filter: blur(14px); backdrop-filter: blur(14px); border-right: 1px solid var(--dcdr-border); display: flex; flex-direction: column; transition: width 0.25s ease; }
/* 侧栏内容固定宽度: 折叠过程中只裁切, 不再每帧把会话标题重新折行 */
.sidebar > * { min-width: 264px; }
.sidebar.collapsed { width: 0; min-width: 0; border-right: none; overflow: hidden; }
.sidebar-header { display: flex; align-items: center; gap: 8px; padding: 14px 12px 6px; }
/* 侧栏标题要压过列表: 比条目大一档, 字号与全站页头标准对齐 */
.sidebar-title { font-size: var(--dcdr-fs-lg); font-weight: 600; line-height: 1.3; color: var(--dcdr-text-1); letter-spacing: 0.2px; }
/* 会话数: 只在有会话时出现, 用小圆角 pill —— 它是"这里还有多少东西"的量感, 不是标题的一部分 */
.sidebar-count { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); line-height: 18px; padding: 0 6px; border-radius: 9px; color: var(--dcdr-text-3); background: var(--dcdr-hover); }
.sidebar-header .collapse-btn { margin-left: auto; }
/* 导航区: 新建 + 搜索。与下面的列表用一条分隔线切开, 滚动时标题与入口不会跟着走 */
.sidebar-nav { display: flex; flex-direction: column; gap: 8px; padding: 0 12px 10px; border-bottom: 1px solid var(--dcdr-border); }
.collapse-btn { flex: none; width: 26px; height: 26px; border: none; border-radius: 6px; background: transparent; color: var(--dcdr-text-3); cursor: pointer; font-size: var(--dcdr-fs-md); line-height: 1; transition: 0.15s; transition-property: var(--dcdr-transition-props); }
.collapse-btn:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
/* 折叠后露出的宽度只有 26px，绝对定位挂在 .chat-mode 上（父级 position: relative） */
.sidebar-expand { position: absolute; left: 0; top: 14px; z-index: 50; width: 26px; height: 36px; border: none; border-radius: 0 8px 8px 0; background: var(--dcdr-accent); color: #fff; cursor: pointer; font-size: var(--dcdr-fs-lg); box-shadow: 2px 0 8px rgba(0,0,0,0.15); }
.sidebar-expand:hover { filter: brightness(1.08); }

.new-btn { display: flex; align-items: center; justify-content: center; gap: 6px; width: 100%; height: 36px; color: var(--dcdr-accent-soft); font-size: var(--dcdr-fs-sm); font-weight: 500; cursor: pointer; border-radius: var(--dcdr-radius-inner); border: 1px solid var(--dcdr-accent-line); background: var(--dcdr-accent-wash); transition: background 0.2s ease, border-color 0.2s ease; }
.new-btn:hover { background: var(--dcdr-active); border-color: var(--dcdr-accent); }
.new-icon { width: 14px; height: 14px; flex: none; }
/* 搜索框: label 包 input, 点图标也能聚焦; focus-within 才亮边框, 平时保持安静 */
.session-search { display: flex; align-items: center; gap: 6px; height: 32px; padding: 0 8px; border-radius: 8px; background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); transition: border-color 0.15s ease, background 0.15s ease; }
.session-search:focus-within { border-color: var(--dcdr-accent-line); background: var(--dcdr-surface); }
.search-icon { width: 13px; height: 13px; flex: none; color: var(--dcdr-text-3); }
.session-search input { flex: 1; min-width: 0; border: none; background: transparent; outline: none; color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm); font-family: inherit; }
.session-search input::placeholder { color: var(--dcdr-text-3); }
.search-clear { flex: none; width: 16px; height: 16px; padding: 0; border: none; border-radius: 50%; display: flex; align-items: center; justify-content: center; font-size: var(--dcdr-fs-xs); line-height: 1; cursor: pointer; color: var(--dcdr-text-2); background: var(--dcdr-hover); }
.search-clear:hover { color: var(--dcdr-text-1); }
/* 分组标签: 不用等宽字体 —— 中文走等宽会混排, 小字看着不齐。
   它是"容器层"的标签, 不是条目标题: 字号退到元信息档, 靠字重 500 + 字距撑出 label 感。
   留白是三段递进关系 —— 上一条→标签 28px > 条目之间 22px > 标签→组内首条 16px,
   标签因此紧贴自己那一组, 不会被读成前一组的尾巴。 */
.session-group { padding: 16px 8px 6px; font-size: var(--dcdr-fs-2xs); font-weight: 500; letter-spacing: 0.06em; color: var(--dcdr-text-3); }
.session-group:first-child { padding-top: 2px; }

/* ===== 空间组头（agent）=====
   与时间分组不同，它是"可折叠的容器标题"：用正文色而不是等宽灰字。
   操作按钮绝对不参与布局 —— 侧栏只有 ~150px，两个常驻按钮会把空间名挤成"我的..." */
.ws-group-head {
  position: relative; display: flex; align-items: center;
  margin-top: 10px; padding: 6px 4px 4px; border-radius: 6px;
}
.ws-group-head:first-child { margin-top: 0; padding-top: 2px; }
.ws-group-head:hover { background: var(--dcdr-bg-subtle); }
.ws-group-toggle {
  flex: 1; min-width: 0; display: flex; align-items: center; gap: 4px;
  border: none; background: transparent; cursor: pointer; padding: 0;
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); font-weight: 600; line-height: 1.4; text-align: left;
}
.ws-group-toggle:hover { color: var(--dcdr-text-1); }
.ws-caret { width: 12px; height: 12px; flex: none; color: var(--dcdr-text-3); transition: transform 0.15s ease; }
.ws-group-head.collapsed .ws-caret { transform: rotate(-90deg); }
.ws-group-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.ws-group-acts {
  display: flex; align-items: center; gap: 2px; padding-left: 6px;
  opacity: 0; pointer-events: none; transition: opacity 0.16s ease;
}
.ws-group-head:hover .ws-group-acts { opacity: 1; }
.ws-group-head:hover .ws-group-acts .ws-group-act { pointer-events: auto; }
.ws-group-act {
  width: 20px; height: 20px; border: none; background: transparent; cursor: pointer;
  color: var(--dcdr-text-3); border-radius: 4px; font-size: var(--dcdr-fs-sm); line-height: 1;
  display: inline-flex; align-items: center; justify-content: center; padding: 0;
}
.ws-group-act:hover { color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
/* 组内条目左缩进 10px: 组头是"容器名", 会话是容器里的东西 —— 零缩进时两者读起来是同级。
   留白提示与条目文字起点对齐(10 + 12 = 22px 相对列表内容区, 再叠 10px 缩进) */
.session-list.is-agent .session-item { margin-left: 10px; }
.ws-group-empty { padding: 2px 6px 8px 32px; font-size: var(--dcdr-fs-sm); line-height: 1.6; color: var(--dcdr-text-3); }
.session-empty { padding: 18px 10px; text-align: center; font-size: var(--dcdr-fs-xs); line-height: 1.7; color: var(--dcdr-text-3); }
.session-list { flex: 1; overflow-y: auto; padding: 12px 10px; }
.session-list::-webkit-scrollbar { width: 4px; }
.session-list::-webkit-scrollbar-thumb { background: var(--dcdr-bg); border-radius: 4px; }
/* 条目是"内容层": 组内密度高于组间留白, 一屏能多放一条。
   border 常驻透明色: 选中时只换颜色, 不再因为多出 1px 边框把文字挤位移 */
.session-item { padding: 10px 12px; border: 1px solid transparent; border-radius: 10px; cursor: pointer; margin-bottom: 2px; display: flex; align-items: center; gap: 8px; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); position: relative; }
.session-item:hover { background: var(--dcdr-bg-subtle); }
.session-item.active { background: var(--dcdr-accent-wash); color: var(--dcdr-text-1); font-weight: 500; border-color: var(--dcdr-accent-line); }
/* 标题最多两行：侧边栏只有 ~150px，操作按钮若在正常流里会固定吃掉 ~120px，
   长标题（如"生产级回归-会话A（改名）"）就会退化成"生产级回..."。 */
.session-title { font-size: var(--dcdr-fs-sm); width: 100%; min-width: 0; line-height: 1.4; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; word-break: break-word; }
/* 标题下方的时间：让"最近说过什么"和"什么时候说的"在同一组里，扫视时不用回到分组标题 */
.session-main { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; }
.session-preview { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-2xs); line-height: 1.45; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.session-time { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-2xs); font-weight: 400; font-variant-numeric: tabular-nums; }
/* 操作按钮：悬停才浮出，绝对定位不参与布局（见模板注释）。
   注意 pointer-events 的用法：容器**始终**不吃事件，只有悬停时按钮本身吃事件，
   否则浮层会盖住标题右半边，点标题切会话就会点不动（实测 Playwright 报 intercepts pointer events）。 */
.session-actions { position: absolute; right: 8px; top: 50%; transform: translateY(-50%); display: flex; align-items: center; gap: 2px; padding-left: 8px; border-radius: 8px; background: var(--dcdr-bg-subtle); opacity: 0; pointer-events: none; transition: opacity 0.16s ease; }
.session-item.active .session-actions { background: var(--dcdr-accent-wash); }
.session-item:hover .session-actions { opacity: 1; }
.session-item:hover .session-actions button,
.session-item:hover .session-actions .export-dropdown { pointer-events: auto; }
.rename-btn, .delete-btn, .export-btn { display: inline-flex; align-items: center; justify-content: center; width: 22px; height: 22px; border: none; background: transparent; cursor: pointer; color: var(--dcdr-text-3); padding: 0; border-radius: 6px; flex-shrink: 0; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.rename-btn svg, .delete-btn svg, .export-btn svg { width: 13px; height: 13px; }
.rename-btn:hover { color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.export-btn:hover { color: var(--dcdr-success); background: rgba(103,194,58,0.1); }
.delete-btn:hover { color: var(--dcdr-danger); background: rgba(245,108,108,0.1); }
.export-dropdown { flex-shrink: 0; }
.rename-input { flex: 1; font-size: var(--dcdr-fs-sm); border: 2px solid var(--dcdr-accent); border-radius: 8px; padding: 6px 10px; outline: none; min-width: 0; }

/* 窄桌面让出 24px 给消息区：264px 只在宽屏用，1024 左右回到 240 */
@media (max-width: 1100px) {
  .sidebar { width: 240px; }
  .sidebar > * { min-width: 240px; }
}

/* 窄屏(≤768px): 侧栏改浮层抽屉(见 docs/frontend-optimization.md 第 8 项) ——
   视觉位置由这里给, 折叠/自动收回由父组件管 */
@media (max-width: 768px) {
  .sidebar { position: absolute; top: 0; left: 0; bottom: 0; z-index: 60; background: var(--dcdr-surface); box-shadow: var(--dcdr-shadow-pop); }
  .sidebar.collapsed { box-shadow: none; }
}
</style>
