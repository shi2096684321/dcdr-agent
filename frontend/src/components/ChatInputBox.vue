<template>
  <!-- 输入区域(第 15 项从 ChatView 拆出)。
       拆出来的目的不是"文件变小", 而是把「打字」这个高频状态关在这一层:
       原来 input 每变一个字符, ChatView 的整个渲染函数(含 200+ 条消息的 v-for)都要重跑一遍。
       约定: 状态一律留在 ChatView, 这里只做 props 进 / emit 出;
       只有输入框自适应高度、文件选择这类纯局部的事自己做。 -->
  <div class="input-area">
    <!-- 输入列与消息列同一套几何: 消息行外层是 max-width:900px 居中, 头像 40px + gap 14px = 54px,
         气泡与用户消息的右边缘都从这 54px 起算。这里若不缩进、各条再各自 max-width(原来 780/844 混用),
         输入框就会和气泡列左右各错开一截 —— 上下两块看着像两个没对上的列。 -->
    <div class="input-col">
    <!-- 已选图片预览 -->
    <div v-if="selectedFiles.length" class="selected-files">
      <div v-for="(file, idx) in selectedFiles" :key="idx" class="selected-file">
        <div class="file-preview">
          <img v-if="isImage(file)" :src="file.preview" alt="preview" />
          <svg v-else class="file-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M13.5 3.8H7.2c-.9 0-1.6.7-1.6 1.6v13.2c0 .9.7 1.6 1.6 1.6h9.6c.9 0 1.6-.7 1.6-1.6V8.6l-4.9-4.8z"/><path d="M13.4 3.9v4.7h5"/></svg>
          <button class="remove-file tap-44" @click="$emit('remove-file', idx)" title="移除" aria-label="移除">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
          </button>
        </div>
        <span class="file-name">{{ file.file.name }}</span>
      </div>
    </div>

    <!-- 任务清单进度(V4.0 批 2): 回答"还剩几步"。只在空间模式显示 ——
         对话页输入区已经有知识库/技能 chips, 再加一条进度只会更挤 -->
    <div v-if="isAgent && todos.total" class="todo-line">
      <TodoProgress :items="todos.items" :done="todos.done" :total="todos.total" />
    </div>

    <!-- 模型不支持工具调用时, 空间模式就是"看起来能干活、实际只能聊天" —— 必须当场说明,
         否则用户只会觉得工作模式变傻了 -->
    <div v-if="isAgent && !toolCapable" class="mode-warning">
      当前模型不支持工具调用，无法读写文件或执行命令。请在上方切换到支持 function calling 的模型。
    </div>

    <div class="input-box">
      <!-- V3.3 F-49 工作区: 绑定在会话上, 徽标常驻显示当前授权目录与档位。
           V3.4 起放进输入框内部 —— 它和"这轮带什么上下文"是同一类信息(知识库/技能/工作区),
           摆在框外会让人以为它是页面级设置, 而不是本会话的授权状态 -->
      <!-- Plan 模式(V4.0 批 3): 计划待确认时, 输入框上方常驻确认条 ——
           确认门必须一直在视野里, 否则用户会以为模型卡住了(它只是被禁止动手) -->
      <div v-if="isAgent && currentPlanState === 'planned'" class="plan-bar">
        <span class="plan-tag">计划待确认</span>
        <span class="plan-text">模型已给出计划。确认后它才会修改文件、执行命令。</span>
        <button class="plan-approve" type="button" :disabled="approvalBusy" @click="$emit('approve-plan')">
          {{ approvalBusy ? '提交中…' : '确认计划并开始执行' }}
        </button>
      </div>
      <div v-if="isAgent" class="ws-toolbar">
        <!-- 空间徽标：已绑定只读显示；未绑定才给出"选择空间"入口（存量会话的落点）。
             设置类操作一律不在这里 —— 空间是对话的容器，设置在侧栏组头「⋯」里 -->
        <WorkspaceBadge :session-id="sessionId" :refresh-key="workspaceRev"
                        @bound="$emit('workspace-bound', $event)"
                        @created="$emit('workspace-created', $event)" />
        <!-- 变更面板: 模型改完文件后, 用户必须能看清"改了什么"并一键退回 -->
        <WorkspaceChangePanel ref="changePanelRef" :session-id="sessionId" @changed="$emit('changed')" />
        <!-- 产物面板: 看"产出了什么"。与变更面板分工 —— 那边管撤不撤, 这边管长什么样 -->
        <ArtifactPanel ref="artifactPanelRef" :session-id="sessionId" />
        <!-- 命令输出留存(V4.0 批 2): 回灌给模型的输出是截断的, 完整版在这里查 -->
        <ExecOutputPanel ref="execOutputRef" :session-id="sessionId" />
      </div>
      <textarea ref="inputEl" v-model="draft"
                :placeholder="streaming && interjectEnabled
                  ? '回答生成中，可直接补充（Enter 插话，不打断它）'
                  : '输入消息，Enter 发送，Shift + Enter 换行'"
                @keydown.enter.exact.prevent="$emit('send')" rows="1"
                :class="{ 'has-files': selectedFiles.length > 0 }"></textarea>
      <!-- 已选上下文: 加号面板收起后必须还看得见 —— 否则用户会忘记这轮带了哪几个库/技能,
           要么重复添加, 要么以为没生效 -->
      <div v-if="pickedCount" class="picked-chips">
        <span v-if="currentAgentName" class="pchip expert">
          <span class="pchip-k">专家</span>{{ currentAgentName }}
          <button class="pchip-x tap-44" title="取消选择专家" @click="agentId = ''" aria-label="取消选择专家">×</button>
        </span>
        <span v-for="kb in pickedKbs" :key="kb.id" class="pchip">
          <span class="pchip-k">库</span>{{ kb.name }}
          <button class="pchip-x tap-44" title="移出本轮" @click="$emit('remove-kb', kb.id)" aria-label="移出本轮">×</button>
        </span>
        <span v-for="s in pickedSkills" :key="s.name" class="pchip">
          <span class="pchip-k">技能</span>{{ s.displayName || s.name }}
          <button class="pchip-x tap-44" title="移出本轮" @click="$emit('remove-skill', s.name)" aria-label="移出本轮">×</button>
        </span>
      </div>
      <div class="input-foot">
        <div class="input-actions">
        <!-- V3.4 统一「+」入口: 专家 / 知识库 / 技能收在一个面板里, 取代原先并排的三个下拉
             (三者本就是同一件事"这轮带什么", 并排会吃掉 300+px, 窄屏时动作按钮被挤成两行) -->
        <AgentContextPicker
          v-model:agent-id="agentId"
          v-model:kb-ids="kbIds"
          v-model:skill-names="skillNames"
          :agents="agents" :knowledge-bases="knowledgeBases" :skills="skills"
          :loading="contextLoading"
          :disabled="streaming" :logged-in="loggedIn"
          @open="$emit('picker-open')" />
        <!-- 文生图按钮 -->
        <button class="action-btn" title="文生图（AI 绘图）：请先在输入框填写图片描述" @click="$emit('send-image')"
                :disabled="streaming" aria-label="文生图（AI 绘图）：请先在输入框填写图片描述"><svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3.6L13.7 9.2L19.3 10.9L13.7 12.6L12 18.2L10.3 12.6L4.7 10.9L10.3 9.2L12 3.6Z"/><path d="M18.6 16.2L19.3 18.3L21.4 19L19.3 19.7L18.6 21.8L17.9 19.7L15.8 19L17.9 18.3L18.6 16.2Z"/></svg></button>
        <!-- 联网搜索开关 -->
        <button class="action-btn" :class="{active: webSearch}" title="联网搜索：开启后优先调用联网检索获取实时/权威信息"
                @click="webSearch = !webSearch" :disabled="streaming" aria-label="联网搜索：开启后优先调用联网检索获取实时/权威信息"><svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><circle cx="12" cy="12" r="8.2"/><path d="M3.8 12H20.2"/><path d="M12 3.8C14.6 6.3 16.2 9 16.2 12C16.2 15 14.6 17.7 12 20.2C9.4 17.7 7.8 15 7.8 12C7.8 9 9.4 6.3 12 3.8Z"/></svg></button>
        <!-- 深度思考开关(仅思考型模型生效): 关闭时跳过思考直接作答, 更快更省 -->
        <button class="action-btn" :class="{active: thinkingEnabled}" title="深度思考：开启后模型先思考再作答（仅思考型模型生效），关闭更快更省"
                @click="thinkingEnabled = !thinkingEnabled" :disabled="streaming" aria-label="深度思考：开启后模型先思考再作答（仅思考型模型生效），关闭更快更省"><svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M9.6 4.4C7 4.4 5 6.4 5 9C5 9.7 5.2 10.4 5.4 11C4.5 11.7 4 12.8 4 14C4 15.9 5.5 17.4 7.4 17.4H8.4V19.6"/><path d="M14.4 4.4C17 4.4 19 6.4 19 9C19 9.7 18.8 10.4 18.6 11C19.5 11.7 20 12.8 20 14C20 15.9 18.5 17.4 16.6 17.4H15.6V19.6"/><path d="M9.6 4.4V8M14.4 4.4V8"/></svg></button>
        <!-- 图片上传按钮 -->
        <label class="action-btn" title="上传图片/视频">
          <input type="file" ref="fileInput" @change="$emit('files-selected', $event)" accept="image/*,video/*" multiple hidden />
          <svg class="ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M16.4 8.2L9.2 15.4C8 16.6 6.1 16.6 4.9 15.4C3.7 14.2 3.7 12.3 4.9 11.1L12.1 3.9C13.7 2.3 16.3 2.3 17.9 3.9C19.5 5.5 19.5 8.1 17.9 9.7L10.7 16.9C9.7 17.9 8.1 17.9 7.1 16.9C6.1 15.9 6.1 14.3 7.1 13.3L13.7 6.7"/></svg>
        </label>
      </div>
        <!-- 上下文占用圆环(V3.4): 常驻显示本轮已用 / 总上下文, 点击展开五段明细并调整分母。
             margin-left:auto 挂在它身上, 把右侧这一组(圆环 / 模型 / 发送)整体推到右边 -->
        <ContextUsageRing :usage="contextUsage" :limit-view="contextLimitView"
                          :session-total="sessionTotalTokens" :saving="contextLimitSaving"
                          @update-limit="$emit('update-limit', $event)" />
        <!-- 模型选择器(原在顶栏): 放在右下角这一组里, 紧挨停止/发送 ——
             切模型和"发这一条"是同一件事的两半。它不放进左下的 .input-actions:
             那组是 36x36 图标按钮且允许换行, 带文字的控件塞进去会跟着一起折行。 -->
        <ModelPicker v-model:model="model" :models="models" />
        <!-- V4.0 批 5 中途插话: 流式期间「插话」与「停止」是两个不同动作,
             必须长得不一样 —— 停止是终止(已完成的步骤就此定格), 插话是继续(下一轮边界并入)。
             同一个按钮兼两种语义时, 把"继续"点成"终止"只是时间问题。 -->
        <button v-if="streaming && interjectEnabled" class="stop-btn" type="button"
                @click="$emit('stop')" title="停止生成（终止本轮，已完成的步骤保留）" aria-label="停止生成（终止本轮，已完成的步骤保留）">
          <svg viewBox="0 0 24 24" fill="currentColor"><rect x="7.2" y="7.2" width="9.6" height="9.6" rx="1.6"/></svg>
        </button>
        <button class="send-btn" :class="{ 'with-label': streaming && interjectEnabled }"
                @click="$emit('send')" :disabled="sendDisabled"
                :title="streaming && interjectEnabled ? '插话：不打断当前回答，等它到下一个轮次边界时并入' : ''">
          <span v-if="streaming && interjectEnabled" class="send-label">插话</span>
          <svg v-if="streaming && !interjectEnabled" class="ic-send" viewBox="0 0 24 24" fill="currentColor"><rect x="7.2" y="7.2" width="9.6" height="9.6" rx="1.6"/></svg>
          <svg v-else class="ic-send" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 19.4V5"/><path d="M5.6 11.4L12 5L18.4 11.4"/></svg>
        </button>
      </div>
    </div>
    <div class="input-hint">支持上传图片、视频进行对话分析</div>
    </div>
  </div>
</template>

<script setup>
import { ref, computed, watch, nextTick, onMounted, onUnmounted } from 'vue'
import AgentContextPicker from '@/components/AgentContextPicker.vue'
import ModelPicker from '@/components/ModelPicker.vue'
import WorkspaceBadge from '@/components/WorkspaceBadge.vue'
import WorkspaceChangePanel from '@/components/WorkspaceChangePanel.vue'
import ArtifactPanel from '@/components/ArtifactPanel.vue'
import ExecOutputPanel from '@/components/ExecOutputPanel.vue'
import ContextUsageRing from '@/components/ContextUsageRing.vue'
import TodoProgress from '@/components/TodoProgress.vue'

/**
 * 草稿(输入框内容)**归本组件所有**, 这是拆分的核心:
 * 若还由 ChatView 持有并 :model-value 传下来, 父组件的渲染函数就会依赖它,
 * 每敲一个字仍然要重跑整棵消息列表 —— 等于没拆。ChatView 只在发送/回填时通过
 * 暴露的 getText / setText / clear 取用。
 */
const draft = ref('')

// 双向绑定的部分用 defineModel(Vue 3.4+), 免得每个都写一遍 prop + update 事件
/** 联网搜索 / 深度思考: 开关状态由 ChatView 持有(它还要随请求发给后端) */
const webSearch = defineModel('webSearch', { type: Boolean, default: false })
const thinkingEnabled = defineModel('thinkingEnabled', { type: Boolean, default: true })
/** 当前模型(下拉切换后向上冒泡到 App.vue, 对话与创作页共用这一个) */
const model = defineModel('model', { type: String, default: '' })
/** 「+」面板选中的专家 / 知识库 / 技能 */
const agentId = defineModel('agentId', { type: String, default: '' })
const kbIds = defineModel('kbIds', { type: Array, default: () => [] })
const skillNames = defineModel('skillNames', { type: Array, default: () => [] })

const props = defineProps({
  /** 已选附件(含 preview / file), 由 ChatView 维护 */
  selectedFiles: { type: Array, default: () => [] },
  /* ---- 空间 / 工作区相关 ---- */
  isAgent: { type: Boolean, default: false },
  toolCapable: { type: Boolean, default: true },
  currentPlanState: { type: String, default: '' },
  approvalBusy: { type: Boolean, default: false },
  sessionId: { type: String, default: '' },
  /** 空间容器改动版本号：组头改档位/开关后 +1，会话内徽标据此刷新 */
  workspaceRev: { type: Number, default: 0 },
  todos: { type: Object, default: () => ({ total: 0, items: [], done: 0 }) },
  /* ---- 流式状态 ---- */
  streaming: { type: Boolean, default: false },
  interjectEnabled: { type: Boolean, default: false },
  /** 插话请求在途: 期间发送键要灰掉, 避免连点排多条 */
  interjecting: { type: Boolean, default: false },
  /* ---- 模型下拉 ---- */
  models: { type: Array, default: () => [] },
  /* ---- 「+」面板的数据源 ---- */
  agents: { type: Array, default: () => [] },
  knowledgeBases: { type: Array, default: () => [] },
  skills: { type: Array, default: () => [] },
  contextLoading: { type: Boolean, default: false },
  loggedIn: { type: Boolean, default: false },
  /* ---- 已选上下文 chips ---- */
  pickedCount: { type: Number, default: 0 },
  currentAgentName: { type: String, default: '' },
  pickedKbs: { type: Array, default: () => [] },
  pickedSkills: { type: Array, default: () => [] },
  /* ---- 底栏信息 ---- */
  contextUsage: { type: Object, default: null },
  contextLimitView: { type: [Object, Number], default: null },
  sessionTotalTokens: { type: Number, default: 0 },
  contextLimitSaving: { type: Boolean, default: false }
})

defineEmits([
  'send', 'stop', 'send-image', 'remove-file', 'files-selected',
  'approve-plan', 'workspace-bound', 'workspace-created', 'changed', 'picker-open',
  'remove-kb', 'remove-skill', 'update-limit'
])

const inputEl = ref(null)
const fileInput = ref(null)
const changePanelRef = ref(null)
const execOutputRef = ref(null)
const artifactPanelRef = ref(null)

/** 附件预览只需判断是不是图片(视频走默认图标) */
const isImage = (file) => !!file?.file?.type?.startsWith('image/')

/**
 * 输入框随内容长高(上限由 CSS 的 max-height 决定)。
 * <p>
 * 原生 textarea 不会自己长高: 多行内容或粘贴长文时, 超出 one-row 高度的部分被内部滚动条吃掉,
 * 用户只能看到一行, 写完还得上下翻。这里每次内容变化都把高度重置为 auto 再按 scrollHeight 收起,
 * 上限 240px(带附件预览时 120px, 因为预览区本身要占高度), 超过才出现内部滚动。
 * <p>
 * 「先归零再量」是必须的: 直接读 scrollHeight 时它只会取"当前高度与内容高度的较大者",
 * 于是删除文本时永远缩不回去, 输入框会一路只增不减。
 */
function autoGrowInput() {
  const el = inputEl.value
  if (!el) return
  el.style.height = 'auto'
  const cssMax = parseFloat(window.getComputedStyle(el).maxHeight)
  const cap = Number.isFinite(cssMax) && cssMax > 0 ? cssMax : 240
  el.style.height = Math.min(el.scrollHeight, cap) + 'px'
  el.style.overflowY = el.scrollHeight > cap ? 'auto' : 'hidden'
  // 超过上限进入内部滚动时贴底, 保证最新一行/光标可见
  if (el.scrollHeight > cap) el.scrollTop = el.scrollHeight
}

/**
 * 发送键的禁用条件。
 * <p>流式期间（且开了插话）不置灰 —— 能插话的前提是"输入框还能用"，
 * 灰掉的按钮等于告诉用户"这轮结束前你什么都做不了"，而那正是插话要解决的问题。
 * <p>以前这个 computed 在 ChatView 里，因为它要读草稿；草稿搬过来之后一并搬过来，
 * 否则父组件又会因为读草稿而重新渲染。
 */
const sendDisabled = computed(() => {
  const hasText = !!draft.value.trim()
  if (props.streaming && props.interjectEnabled) return !hasText || props.interjecting
  return (!hasText && !props.selectedFiles.length) && !props.streaming
})

watch(draft, () => nextTick(autoGrowInput))
// 附件预览会顶掉一部分可用高度, 上限随 CSS 类切换后重新量一次
watch(() => props.selectedFiles.length, () => nextTick(autoGrowInput))

onMounted(() => {
  autoGrowInput()
  // 窗口变窄时同样的文字要占更多行, 变宽时应收回去 —— 否则拖一下窗口高度就和内容对不上了
  window.addEventListener('resize', autoGrowInput)
})
onUnmounted(() => window.removeEventListener('resize', autoGrowInput))

defineExpose({
  /** 取草稿(发送 / 插话 / 文生图时由 ChatView 调用) */
  getText: () => draft.value,
  /** 回填草稿(编辑消息、发送失败还原、失败重试时用) */
  setText: (text) => { draft.value = text || '' },
  /** 清空草稿(发送后) */
  clear: () => { draft.value = '' },
  /** 聚焦输入框: 点追问建议填入后调用 —— 否则光标还在别处, 用户按 Enter 以为没反应 */
  focus: () => inputEl.value?.focus(),
  /** 流式结束后由 ChatView 调用: 变更 / 命令输出面板的计数要跟着刷新 */
  refreshPanels() {
    changePanelRef.value?.refresh()
    execOutputRef.value?.refresh()
    artifactPanelRef.value?.refresh()
  }
})
</script>

<style scoped>
/* 输入列 = 消息列: 宽度上限与消息行一致(900), 左缩进 54px 让出头像+间距,
   于是输入框左右边缘正好压在气泡/用户消息的左右边缘上 */
.input-col { width: 100%; max-width: 900px; margin: 0 auto; padding-left: 54px; box-sizing: border-box; }

/* 任务清单进度: 与输入框同宽, 不参与消息滚动 */
.todo-line { margin: 0 0 8px; padding: 0 4px; }

/* 输入区域 */
/* flex: none: 输入区高度由内容(含自适应高度的 textarea)决定, 不参与压缩 */
/* 工作区徽标 + 变更入口: 现在位于输入框内部的第一行, 缩进由 .input-box 的内边距承担,
   因此这里不再给横向内边距; 徽标自身的内边距同样去掉, 避免双倍 */
.ws-toolbar { display: flex; align-items: center; gap: 8px; min-width: 0; }

/* Plan 模式确认条(V4.0 批 3): 与审批卡同一套提示语——它是一次"授权", 不是一条通知 */
.plan-bar {
  display: flex; align-items: center; gap: 8px; flex-wrap: wrap;
  margin-bottom: 8px; padding: 7px 10px;
  border: 1px solid var(--dcdr-border); border-left: 2px solid var(--dcdr-warning);
  border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-faint);
}
.plan-tag { flex: none; font-size: var(--dcdr-fs-xs); font-weight: 600; color: var(--dcdr-warning); }
.plan-text { flex: 1; min-width: 180px; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-text-2); }
.plan-approve {
  flex: none; height: 28px; padding: 0 12px; border-radius: 6px; border: none; cursor: pointer;
  background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse); font-size: var(--dcdr-fs-sm); font-weight: 600;
}
.plan-approve:disabled { opacity: .55; cursor: default; }
.plan-new-btn { margin-top: 6px; }
.ws-toolbar :deep(.ws-bar) { padding: 0; min-width: 0; }

/* 模型不支持工具调用时的持续提示: 不做成可关闭的 —— 它是状态而不是一次性通知 */
.mode-warning {
  margin: 0 0 8px; padding: 6px 12px;
  border: 1px solid var(--dcdr-border); border-left: 2px solid var(--dcdr-warning);
  border-radius: 8px; background: var(--dcdr-surface-faint);
  font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2);
}

/* 右侧多留出消息区滚动条的宽度(由 ChatView 实测写到 --chat-scrollbar-w):
   输入区自己没有滚动条, 不补这一条, 输入框右边缘就会比气泡多出约 10px, 看着像没对齐 */
.input-area { flex: none; padding: 16px calc(32px + var(--chat-scrollbar-w, 0px)) 20px 32px; background: linear-gradient(180deg, transparent 0%, var(--dcdr-bg) 70%); }

/* 已选文件预览 */
.selected-files { display: flex; gap: 10px; margin-bottom: 12px; flex-wrap: wrap; }
.selected-file { display: flex; flex-direction: column; align-items: center; gap: 4px; }
.file-preview { position: relative; width: 72px; height: 72px; border-radius: 10px; overflow: hidden; border: 2px solid var(--dcdr-accent-wash); background: var(--dcdr-bg-subtle); }
.file-preview img { width: 100%; height: 100%; object-fit: cover; }
.file-icon { width: 100%; height: 100%; display: flex; align-items: center; justify-content: center; color: var(--dcdr-text-3); }
.file-icon svg { width: 26px; height: 26px; }
.remove-file { position: absolute; top: 2px; right: 2px; width: 18px; height: 18px; border-radius: 50%; border: none; background: rgba(0,0,0,0.5); color: #fff; cursor: pointer; display: flex; align-items: center; justify-content: center; padding: 0; }
.remove-file svg { width: 9px; height: 9px; }
.remove-file:hover { background: var(--dcdr-danger); }
.file-name { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); max-width: 72px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; text-align: center; }

/* 输入框: 宽度由 .input-col 决定(它与气泡列同宽), 这里不再自己收窄 */
.input-box { width: 100%; background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-card); padding: 12px 14px 10px; display: flex; flex-direction: column; gap: 10px; box-shadow: var(--dcdr-shadow-card); transition: border-color 0.2s ease, box-shadow 0.2s ease; box-sizing: border-box; }
.input-box:focus-within { border-color: var(--dcdr-accent-line); box-shadow: 0 4px 25px var(--dcdr-accent-wash); }
.input-foot { display: flex; align-items: center; gap: 8px; }
.input-actions { display: flex; flex-wrap: nowrap; gap: 4px; min-width: 0; }
/* 子组件根元素会带上本组件的 scope 属性, 这条能直接命中 .ctx-usage */
.ctx-usage { margin-left: auto; }
.action-btn { display: flex; align-items: center; justify-content: center; width: 32px; height: 32px; border-radius: 9px; cursor: pointer; font-size: var(--dcdr-fs-xl); transition: 0.2s; transition-property: var(--dcdr-transition-props); color: var(--dcdr-text-2); background: var(--dcdr-bg-subtle); border: none; }
.action-btn:hover { background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.action-btn .ic { width: 16px; height: 16px; }
.send-btn .ic-send { width: 15px; height: 15px; }
.send-btn { display: inline-flex; align-items: center; justify-content: center; }
.action-btn.active { background: var(--dcdr-accent-wash); color: var(--dcdr-accent); box-shadow: inset 0 0 0 1px var(--dcdr-accent-line); }
/* 已选上下文 chips(V3.4): 加号面板收起后, "这轮带了什么"仍要可见 */
.picked-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.pchip {
  display: inline-flex; align-items: center; gap: 4px; max-width: 220px;
  padding: 3px 4px 3px 8px; border-radius: 999px;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1);
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
}
.pchip.expert { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.pchip-k { flex: none; font-size: var(--dcdr-fs-xs); letter-spacing: 0.02em; color: var(--dcdr-text-3); }
.pchip-x {
  flex: none; width: 16px; height: 16px; padding: 0; border: none; border-radius: 50%;
  background: transparent; color: var(--dcdr-text-3); cursor: pointer; font-size: var(--dcdr-fs-xs); line-height: 1;
  display: inline-flex; align-items: center; justify-content: center; transition: 0.15s ease; transition-property: var(--dcdr-transition-props);
}
.pchip-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
/* 字号跟正文对齐：输入的内容与上方消息正文必须一样大，
   否则"我打的字"和"它显示的字"看起来像两个尺寸 */
.input-box textarea { flex: none; width: 100%; border: none; outline: none; resize: none; font-size: var(--dcdr-fs-md); line-height: 1.65; max-height: 240px; font-family: inherit; padding: 2px 2px 0; background: transparent; color: var(--dcdr-text-1); }
/* 有附件预览时收窄上限: 预览区 + 超长输入框会把消息区挤没 */
.input-box textarea.has-files { max-height: 120px; }
.send-btn { flex: none; width: 34px; height: 34px; border: none; border-radius: var(--dcdr-radius-pill); color: #fff; cursor: pointer; font-size: var(--dcdr-fs-lg); display: flex; align-items: center; justify-content: center; transition: 0.25s ease; transition-property: var(--dcdr-transition-props); background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); box-shadow: var(--dcdr-glow-accent); }
.send-btn:hover:not(:disabled) { filter: brightness(1.08); }
.send-btn:disabled { opacity: 0.4; cursor: not-allowed; transform: none; }
/* V4.0 批 5: 流式期间的「插话」是继续, 「停止」是终止 —— 两个动作必须一眼分得开:
   插话保留强调色 + 文字, 停止用中性方框(不带发光、不带渐变) */
.send-btn.with-label { width: auto; padding: 0 13px; gap: 5px; }
.send-label { font-size: var(--dcdr-fs-sm); font-weight: 600; letter-spacing: 0.5px; }
.stop-btn {
  flex: none; width: 34px; height: 34px; border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill); background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-2); cursor: pointer; display: flex; align-items: center;
  justify-content: center; transition: 0.2s ease; transition-property: var(--dcdr-transition-props);
}
.stop-btn svg { width: 13px; height: 13px; }
.stop-btn:hover { border-color: var(--dcdr-warning); color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 12%, transparent); }

.input-hint { text-align: center; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); margin-top: 8px; }

@media (max-width: 1100px) {
  /* 紧凑宽度下先让位给"发什么"：用量圆环是辅助信息，模型 / 发送必须留在同一行 */
  .ctx-usage { display: none; }
}

@media (max-width: 768px) {
  /* 左右内边距与 .messages 一致(14), 否则输入列会跟着整体偏移 */
  .input-area { padding: 10px calc(14px + var(--chat-scrollbar-w, 0px)) 14px 14px; }
}
</style>
