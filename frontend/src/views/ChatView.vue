<template>
  <div class="chat-mode">
    <!-- 会话侧栏(第 1 批拆出): 分组 / 搜索 / 重命名 / 导出 / 删除都在子组件里,
         会话本身的增删仍走本组件的 newSession / switchSession —— 它们牵着消息与流式归属 -->
    <ChatSessionSidebar
      v-model:collapsed="sidebarCollapsed"
      v-model:query="sessionQuery"
      :sessions="sessions"
      :workspaces="workspaces"
      :current-session-id="currentSessionId"
      :current-workspace-id="currentWorkspaceId"
      :is-agent="isAgent"
      :plan-enabled="planEnabled"
      :streaming="streaming"
      @select="switchSession"
      @new="newSession()"
      @new-plan="newPlanSession"
      @new-in-workspace="newSessionInGroup"
      @new-workspace="createWsVisible = true"
      @workspace-settings="openWorkspaceSettings"
      @workspace-home="openSpaceHomeFor"
      @removed="onSessionRemoved"
      @renamed="loadSessions"
    />


    <!-- 空间主页: 不绑会话也能看目录, 因此独立于当前会话; 只是"从当前会话的空间打开"省一步选择 -->
    <SpaceHomePanel
      v-if="isAgent"
      v-model:visible="spaceHomeVisible"
      :initial-workspace-id="spaceHomeTargetId || currentWorkspaceId || ''"
      :initial-path="spaceHomeFocusPath"
      @open-session="onOpenSessionFromHome"
    />

    <!-- 容器级弹窗：新建空间 / 空间设置。挂在视图层而不是输入区 ——
         它们操作的是"容器"，与当前在哪个对话里无关 -->
    <WorkspaceCreateDialog v-if="isAgent" v-model:visible="createWsVisible" @created="onWorkspaceCreated" />
    <WorkspaceSettingsDialog
      v-if="isAgent"
      v-model:visible="settingsVisible"
      :workspace="settingsWorkspace"
      :session-count="settingsWorkspace ? sessionCountOf(settingsWorkspace.id) : 0"
      @updated="onWorkspaceUpdated"
      @removed="onWorkspaceRemoved"
      @open-home="openSpaceHomeFor"
    />

    <div class="chat-area" :style="{ '--chat-scrollbar-w': scrollbarW + 'px' }">
      <!-- 会话头（UI Demo）：标题 / 状态 / 模型 / 上下文开关。
           空会话不占这一行，欢迎页仍然是整屏的；发出第一条消息后才出现 -->
      <div v-if="currentSessionId || messages.length" class="chead">
        <!-- 窄屏侧栏入口：侧栏自动收成图标轨，这里给一个明确的展开按钮 -->
        <button class="chead-icon chead__menu" type="button" :aria-expanded="!sidebarCollapsed"
                :aria-label="sidebarCollapsed ? '展开会话列表' : '收起会话列表'"
                :title="sidebarCollapsed ? '展开会话列表' : '收起会话列表'"
                @click="sidebarCollapsed = !sidebarCollapsed">
          <svg viewBox="0 0 24 24" fill="none" aria-hidden="true"><path d="M4 7h16M4 12h16M4 17h16" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" /></svg>
        </button>
        <div class="chead-main">
          <h2 class="chead-title">{{ chatTitle }}</h2>
          <span class="chead-state" :class="{ 'is-live': streaming }">{{ streaming ? '生成中' : '就绪' }}</span>
          <span v-if="selectedKbIds.length" class="chead-tag">知识库 {{ selectedKbIds.length }}</span>
        </div>
        <div class="chead-acts">
          <span class="chead-model">{{ chatModelLabel }}</span>
          <button
            class="chead-icon chead-panel"
            type="button"
            :aria-label="panelOpen ? '收起上下文' : '展开上下文'"
            :aria-pressed="panelOpen"
            :title="panelOpen ? '收起上下文' : '展开上下文'"
            @click="panelOpen = !panelOpen"
          >
            <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
              <rect x="3.6" y="4.4" width="16.8" height="15.2" rx="2.4" stroke="currentColor" stroke-width="1.7" />
              <path d="M14.6 4.6v14.8" stroke="currentColor" stroke-width="1.7" />
            </svg>
          </button>
          <el-dropdown trigger="click" @command="onSessionCommand">
            <button class="chead-icon chead-more" type="button" aria-label="更多会话操作" title="更多">
              <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
                <circle cx="5.5" cy="12" r="1.4" />
                <circle cx="12" cy="12" r="1.4" />
                <circle cx="18.5" cy="12" r="1.4" />
              </svg>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="rename">重命名</el-dropdown-item>
                <el-dropdown-item command="export">导出 Markdown</el-dropdown-item>
                <el-dropdown-item command="delete" divided>删除会话</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>

      <!-- 上下文警告 -->
      <div v-if="contextWarning" class="context-warning">
        <svg class="cw-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4.5l8.2 14.5H3.8L12 4.5z"/><path d="M12 10v4M12 17h.01"/></svg>
        <span class="cw-text">{{ contextWarning }}</span>
        <button class="cw-new" @click="newSessionLikeCurrent">{{ isAgent ? '新建对话' : '开启新对话' }}</button>
        <button class="cw-close" @click="contextWarning = null" title="忽略" aria-label="忽略">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M6 6l12 12M18 6L6 18"/></svg>
        </button>
      </div>

      <!-- 消息列表 -->
      <!-- 外层只负责给右侧问题导航提供一个定位基准: 导航要贴在消息区(而不是整个对话区)的垂直中线上 -->
      <div class="messages-wrap" ref="msgWrap">
      <!-- 读屏播报(第 20 项): 只在回答开始 / 结束时说一句, 不把流式正文逐字读出来。
           live 区域只播报"变化", 页面初次渲染与切换会话时文本不变, 不会误报 -->
      <div class="sr-only" role="status" aria-live="polite">{{ streaming ? 'DCDR 正在回答' : (streamFailed ? '回答失败，请查看提示' : (messages.length ? '回答完成' : '')) }}</div>
      <div class="messages" ref="msgBox" @scroll.passive="onMessagesScroll">
        <div v-if="messages.length === 0 && !streaming" class="welcome">
          <div class="welcome-badge">
            <img :src="logoUrl" class="welcome-icon" alt="DCDR" />
          </div>
          <!-- 两种模式的欢迎页不只是文案不同: 快捷入口代表"这个入口默认能干什么",
               对话给看/画, 空间给读/改/跑。混用会让用户第一眼就误判这个页面能做什么 -->
          <template v-if="isAgent">
            <h2>在空间里干活</h2>
            <p>在左侧空间组头点 <b>+</b> 新建一个对话，然后让我读代码、改文件、跑构建</p>
            <div class="quick-actions">
              <button class="quick-card" @click="quickSend('讲讲这个目录的结构和主要模块')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <path d="M3.6 7.4C3.6 6.2 4.6 5.2 5.8 5.2H9.4L11.2 7.2H18.2C19.4 7.2 20.4 8.2 20.4 9.4V17.4C20.4 18.6 19.4 19.6 18.2 19.6H5.8C4.6 19.6 3.6 18.6 3.6 17.4V7.4Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
                  <path d="M7.4 12.2L9.6 14L7.4 15.8" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
                  <path d="M11.4 15.8H15.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
                </svg>
                <span class="quick-text">
                  <b>讲讲这个目录</b>
                  <i>先看结构再动手</i>
                </span>
              </button>
              <button class="quick-card" @click="quickSend('改好这个脚本并跑通构建')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <rect x="3.2" y="4.6" width="17.6" height="14.8" rx="2.4" stroke="currentColor" stroke-width="1.7"/>
                  <path d="M7 9.6L9.6 11.8L7 14" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
                  <path d="M11.6 14H16" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
                </svg>
                <span class="quick-text">
                  <b>改好并跑通构建</b>
                  <i>改文件 + 跑命令验证</i>
                </span>
              </button>
              <button class="quick-card" @click="quickSend('把 README 补一下')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <path d="M5.4 5.2C5.4 4.1 6.3 3.2 7.4 3.2H18.4V17.6H7.4C6.3 17.6 5.4 18.5 5.4 19.6V5.2Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
                  <path d="M18.4 17.6V20.8H7.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
                  <path d="M9 7.8H14.6M9 11H13" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
                </svg>
                <span class="quick-text">
                  <b>补 README</b>
                  <i>读代码写文档</i>
                </span>
              </button>
            </div>
            <div class="welcome-hint mono">Enter 发送 · Shift + Enter 换行 · 文件改动可撤回，命令不可撤回</div>
          </template>
          <template v-else>
            <h2>你好，我是 DCDR</h2>
            <p>文字对话、图片理解、视频分析，也可以直接让我画</p>
            <div class="quick-actions">
              <button class="quick-card" @click="quickSend('帮我分析这张图片')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <rect x="3.2" y="4.4" width="17.6" height="15.2" rx="2.6" stroke="currentColor" stroke-width="1.7"/>
                  <circle cx="8.8" cy="9.8" r="1.7" stroke="currentColor" stroke-width="1.7"/>
                  <path d="M3.6 16.8L8.4 12.6L13 16.8L16.4 14L20.4 17.4" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"/>
                </svg>
                <span class="quick-text">
                  <b>图片理解</b>
                  <i>上传截图或照片</i>
                </span>
              </button>
              <button class="quick-card" @click="quickSend('描述这个视频的内容')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <rect x="3.2" y="5.4" width="13.4" height="13.2" rx="2.4" stroke="currentColor" stroke-width="1.7"/>
                  <path d="M16.6 10.4L20.4 8.2V15.8L16.6 13.6" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
                  <path d="M6.8 9.4H11.4M6.8 12.2H10" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"/>
                </svg>
                <span class="quick-text">
                  <b>视频分析</b>
                  <i>逐帧理解与摘要</i>
                </span>
              </button>
              <button class="quick-card" @click="quickSend('帮我创作一张图片')">
                <svg class="quick-icon" viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">
                  <path d="M12 3.4L13.6 8.8L19 10.4L13.6 12L12 17.4L10.4 12L5 10.4L10.4 8.8L12 3.4Z" stroke="currentColor" stroke-width="1.7" stroke-linejoin="round"/>
                  <path d="M18.2 15.6L18.9 17.7L21 18.4L18.9 19.1L18.2 21.2L17.5 19.1L15.4 18.4L17.5 17.7L18.2 15.6Z" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round"/>
                </svg>
                <span class="quick-text">
                  <b>AI 绘图</b>
                  <i>用一句话生成图片</i>
                </span>
              </button>
            </div>
            <div class="welcome-hint mono">Enter 发送 · Shift + Enter 换行 · 支持图片与视频附件</div>
          </template>
        </div>

        <!-- 已持久化消息项 -->
        <!-- 按"回合"而不是按会话里的每条记录渲染: 提问轮(assistant 问 + 用户答 + assistant 接着做)
             在库里是三条消息、两次模型调用, 但在用户眼里就是一轮 —— 合并成一个块,
             只留一个头像、一个思考块、一份操作按钮。 -->
        <template v-for="row in rows" :key="row.key">
          <div class="turn" :ref="el => setRowEl(row.key, el)">
          <MessageBubble
            :msg="rowMessage(row)"
            :streaming="streaming"
            :retryable="row === rows[rows.length - 1]"
            :editing="editingSeq === rowMessage(row).seq"
            :hide-body="row.type === 'ask' && !row.follow"
            :merged-trace="row.type === 'ask' ? askRowTrace(row) : null"
            v-model:editBuffer="editBuffer"
            @start-edit="startEdit"
            @save-edit="saveEdit"
            @cancel-edit="cancelEdit"
            @retry="retry"
            @rewind="onRewind"
            @undo-op="onUndoOp"
            @preview-image="previewImage"
            @preview-code="openCodePreview"
            @feedback="onFeedbackChange"
          >
            <!-- 提问卡片与命令审批卡片插在思考与正文之间: 阅读顺序是"想 → 问你 → 给答案", 同一条时间线 -->
            <template #after-trace>
              <div v-if="row.type === 'ask' && editingSeq !== rowMessage(row).seq" class="ask-slot">
                <AskUserCard
                  :questions="row.questions"
                  :answered="!!row.answer"
                  :answer-text="row.answer ? (row.answer.content || '') : ''"
                  @submit="onAskSubmit"
                  @skip="onAskSkip"
                />
              </div>
              <div v-else-if="row.type === 'approval' && editingSeq !== rowMessage(row).seq" class="ask-slot">
                <ExecApprovalCard
                  :items="row.approvals"
                  :busy="approvalBusy"
                  @allow="onApprovalAllow"
                  @deny="onApprovalDeny"
                />
              </div>
            </template>
          </MessageBubble>
          </div>
        </template>

        <!-- 本轮产出：挂列表末尾而非某条消息上 —— 一轮可能由多次工具调用拼成，按消息挂会把同一轮拆成几组 -->
        <ArtifactSlot
          v-if="!streaming && currentSessionId && rows.length"
          :session-id="currentSessionId"
          :turn-messages="turnMessages"
          @locate="onLocateArtifact"
        />

        <!-- 命令审批卡片(流式期间就显示): 审批要用户当场决策, 不能等收尾后再出现 -->
        <div v-if="streaming && approvalRound && streamSessionId === currentSessionId" class="approval-live">
          <ExecApprovalCard
            :items="approvalRound"
            :busy="approvalBusy"
            @allow="onApprovalAllow"
            @deny="onApprovalDeny"
          />
        </div>

        <!-- 挂起中的命令(resume 形态): 来自后端的审批表, 刷新 / 重启 / 换设备都还在。
             inline 形态不会走到这里 —— 那时后端根本不留挂起记录, 卡片只活在流式里。 -->
        <div v-if="approvalMode === 'resume' && pendingApprovals.length && !streaming" class="approval-live">
          <ExecApprovalCard
            :items="pendingApprovals"
            :busy="approvalBusy"
            @allow="onApprovalAllow"
            @deny="onApprovalDeny"
          />
        </div>

        <!-- 流式输出中(仅当当前会话正是该流归属会话时展示; 切走则不显示, 返回继续) -->
        <div v-if="streaming && streamSessionId === currentSessionId"
             class="msg-item msg-assistant" :class="{ 'msg-continuation': streamContinuation }">
          <div v-if="!streamContinuation" class="msg-avatar"><img :src="logoUrl" class="avatar-img" alt="DCDR" /></div>
          <div class="msg-content">
            <div v-if="!streamContinuation" class="msg-role">DCDR</div>
            <!-- 思考流: 思考文本与工具步骤按发生顺序排在同一条时间线上, 边流边跟在最新一步
                 提问已回答的续写轮不在这里重复开一个思考块 —— 它接在上一块的合并时间线后面 -->
            <ThinkingTrace
              v-if="streamTrace.length && !streamContinuation"
              :segments="streamTrace"
              live
              :elapsed="thinkSeconds"
              :has-answer="!!streamContent"
              :live-note="traceLiveNote"
              @undo-op="onUndoOp"
              @preview-code="openCodePreview"
            />
            <div v-if="streamImages.length" class="msg-images">
              <div v-for="(img, idx) in streamImages" :key="idx" class="msg-image-wrapper">
                <img :src="img" :alt="'生成的图片'" class="msg-image"
                     @click="previewImage(img)" loading="lazy" decoding="async" />
              </div>
            </div>
            <!-- V4.0 批 5 可视化组件: 边流边出现在回答里(sandbox iframe, 不执行脚本) -->
            <div v-if="streamWidgets.length" class="msg-widgets">
              <WidgetFrame v-for="(w, i) in streamWidgets" :key="'sw-' + i" :html="w" />
            </div>
            <div v-if="pipeline" class="search-pipeline">
              <div class="pipeline-head">
                <svg class="pipeline-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><circle cx="12" cy="12" r="8.4"/><path d="M3.6 12h16.8M12 3.6c2.3 2.4 3.5 5.3 3.5 8.4s-1.2 6-3.5 8.4c-2.3-2.4-3.5-5.3-3.5-8.4s1.2-6 3.5-8.4z"/></svg>
                <span class="pipeline-title">联网搜索流水线</span>
                <span v-if="pipeline.done" class="pipeline-done">完成</span>
              </div>
              <div class="pipeline-steps">
                <div class="pstep" :class="{ active: pipeline.stage >= 1, done: pipeline.stage > 1 }">
                  <span class="pstep-no">1</span>
                  <span class="pstep-text"><b>搜索与抓取</b><i>实时检索多个资讯源并抓取页面</i></span>
                </div>
                <div class="pstep" :class="{ active: pipeline.stage >= 2, done: pipeline.stage > 2 }">
                  <span class="pstep-no">2</span>
                  <span class="pstep-text"><b>内容筛选与提取</b><i>提取正文、剔除广告噪音、合并去重</i></span>
                </div>
                <div class="pstep" :class="{ active: pipeline.stage >= 3, done: pipeline.stage >= 3 && pipeline.done }">
                  <span class="pstep-no">3</span>
                  <span class="pstep-text"><b>多源整合与生成</b><i>按主题重新编排，生成结构化回答</i></span>
                </div>
              </div>
            </div>
            <!-- 没有时间线可展示时(准备阶段), 状态提示单独一行; 已有时间线时提示跟在时间线末尾 -->
            <div v-else-if="statusHint && !streamTrace.length" class="msg-status">
              <span class="status-dot"></span>{{ statusHint }}
            </div>
            <!-- 等待首个内容块期间的思考动画: 覆盖准备阶段(记忆召回/知识库检索/图片识别/路由)与首 token 等待 -->
            <div v-if="streamContent" class="msg-bubble streaming" v-html="streamHtml" @click="onStreamClick"></div>
            <div v-else-if="!statusHint && !pipeline && !streamTrace.length" class="msg-thinking">
              <span class="think-dots"><i></i><i></i><i></i></span>
              <span class="think-label">思考中<template v-if="thinkSeconds > 0">（{{ thinkSeconds }}s）</template></span>
            </div>
          </div>
        </div>
      </div>

      <!-- 会话内问题导航: 悬浮/点图标展开的浮层, 不占正文宽度 -->
      <QuestionNav
        v-if="navVisible"
        :items="navItems"
        :active="navActive"
        :pinned="navPinned"
        @toggle="navPinned = !navPinned"
        @jump="jumpTo"
      />

      <!-- 回到最新对话: 滚到最后一轮的顶部(而不是回答结尾)。只有最新一轮的开头被滚出视口时才出现,
           所以它回答的是"我在看旧消息, 带我回刚才那轮", 而不是"一直拽我到最底" -->
      <transition name="to-bottom">
        <button v-if="showScrollToBottom" type="button" class="to-bottom"
                title="回到最新对话" aria-label="回到最新对话" @click="jumpToLatest">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M12 4.5v14.2" />
            <path d="M5.6 12.6L12 19.2l6.4-6.6" />
          </svg>
        </button>
      </transition>
      </div>

      <!-- 输入区域(第 15 项拆到 ChatInputBox): 打字只重渲染这一层, 不再带着整棵消息列表 -->
      <ChatInputBox
        ref="inputBoxRef"
        :model="currentModel"
        :models="models"
        @update:model="$emit('update:currentModel', $event)"
        v-model:agent-id="selectedAgentId"
        v-model:kb-ids="selectedKbIds"
        v-model:skill-names="selectedSkillNames"
        :web-search="webSearch"
        :thinking-enabled="thinkingEnabled"
        @update:web-search="$emit('update:webSearch', $event)"
        @update:thinking-enabled="$emit('update:thinkingEnabled', $event)"
        :selected-files="selectedFiles"
        :is-agent="isAgent"
        :tool-capable="toolCapable"
        :current-plan-state="currentPlanState"
        :approval-busy="approvalBusy"
        :session-id="currentSessionId || ''"
        :workspace-rev="workspaceRev"
        :todos="todos"
        :streaming="streaming"
        :interject-enabled="interjectEnabled"
        :interjecting="interjecting"
        :agents="agents"
        :knowledge-bases="selectableKnowledgeBases"
        :skills="availableSkills"
        :context-loading="kbLoading || skillLoading || agentLoading"
        :logged-in="authStore.isLoggedIn"
        :picked-count="pickedCount"
        :current-agent-name="currentAgentName"
        :picked-kbs="pickedKbs"
        :picked-skills="pickedSkills"
        :context-usage="contextUsage"
        :context-limit-view="contextLimitView"
        :session-total-tokens="sessionTotalTokens"
        :context-limit-saving="contextLimitSaving"
        @send="onSendClick"
        @stop="stop()"
        @send-image="sendImage"
        @remove-file="removeFile"
        @files-selected="handleFileSelect"
        @approve-plan="approvePlanNow"
        @workspace-bound="onWorkspaceBound"
        @workspace-created="onWorkspaceCreated"
        @changed="onChangesReverted"
        @picker-open="onPickerOpen"
        @remove-kb="removeKb"
        @remove-skill="removeSkill"
        @update-limit="onUpdateContextLimit"
      />
    </div>

    <!-- 右侧上下文面板(第 15 项从本组件拆出): 只呈现真实状态，不放占位内容。
         「工具 / 链路追踪」需要接 ToolRegistry 与 trace 数据，属下一阶段（B），不做假 tab。
         状态全部留在本组件，子组件只负责画 + 抛事件。 -->
    <ChatContextPanel
      v-model:open="panelOpen"
      :model="currentModel"
      :web-search="webSearch"
      :thinking-enabled="thinkingEnabled"
      :thinking-effort="thinkingEffort"
      :turns="turns"
      :agent-name="currentAgentName"
      :kb-ids="selectedKbIds"
      :kb-names="selectedKbNames"
      :skill-names="selectedSkillNames"
      :summary-view="summaryView"
      :summary-snippet="summarySnippet"
      :context-usage="contextUsage"
      :session-id="currentSessionId || ''"
      @edit-summary="openSummaryEditor"
      @clear-summary="onClearSummary"
      @open-compactions="openCompactions"
    />

    <!-- 页面级弹窗组(第 1 批拆出): 摘要编辑 / 压缩记录 / 图片预览 / 代码预览。
         共同点是与消息区无耦合, 打开它们的动作都在消息区之外 -->
    <ChatDialogs
      ref="dialogsRef"
      v-model:image-url="previewImageUrl"
      v-model:code-preview="codePreview"
      :session-id="currentSessionId"
      :summary-text="summaryView?.text || ''"
      @summary-updated="onSummaryUpdated"
      @summary-cleared="onSummaryCleared"
    />
  </div>
</template>

<script setup>
import { ref, computed, defineAsyncComponent, onMounted, nextTick, watch, onUnmounted } from 'vue'
import {
  getSessions, createSession, getMessages, deleteMessages,
  setSessionKnowledgeBases, renameSession, deleteSession, buildExportUrl,
  getKnowledgeBases, getAgents, getSkills, rewindSession, undoOperation,
  getSessionSummary,
  getInterjectCapability,
  extractMessage
} from '@/api'
import { ElMessageBox, ElMessage } from 'element-plus'
import logoUrl from '@/assets/dcdr-logo.png'
import ChatSessionSidebar from '@/components/ChatSessionSidebar.vue'
import ChatDialogs from '@/components/ChatDialogs.vue'
import MessageBubble from '@/components/MessageBubble.vue'
import ChatContextPanel from '@/components/ChatContextPanel.vue'
import ChatInputBox from '@/components/ChatInputBox.vue'
import ArtifactSlot from '@/components/ArtifactSlot.vue'
import ThinkingTrace from '@/components/ThinkingTrace.vue'
import WidgetFrame from '@/components/WidgetFrame.vue'
import AskUserCard from '@/components/AskUserCard.vue'
import ExecApprovalCard from '@/components/ExecApprovalCard.vue'
import { pendingApprovalsOf } from '@/utils/execApproval'
import { splitArtifactId, turnMessagesOf } from '@/utils/artifact'
import { resumeExecApproval } from '@/api/execApprovals'
import { getPlanCapability, approvePlanStream } from '@/api/chat'
import SpaceHomePanel from '@/components/SpaceHomePanel.vue'
// 空间的两个弹窗按需加载：它们只在点击「新建空间 / 空间设置」时出现，
// 静态引入会把目录下钻面板（几十 KB）塞进入口 chunk，首屏用不到
const WorkspaceCreateDialog = defineAsyncComponent(() => import('@/components/WorkspaceCreateDialog.vue'))
const WorkspaceSettingsDialog = defineAsyncComponent(() => import('@/components/WorkspaceSettingsDialog.vue'))
import { listWorkspaces } from '@/api/workspaces'
import { useExecApproval } from '@/composables/useExecApproval'
import { useTodoList } from '@/composables/useTodoList'
import { useContextUsage } from '@/composables/useContextUsage'
import { useMessageScroll } from '@/composables/useMessageScroll'
import { useChatStream } from '@/composables/useChatStream'
import { useSpaceHome } from '@/composables/useSpaceHome'
import QuestionNav from '@/components/QuestionNav.vue'
import { buildTraceSegments } from '@/utils/toolTrace'
import { useCodeBlock } from '@/composables/useCodeBlock'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'

// 代码块「复制 / 运行预览」: 复制就地完成, 预览弹窗由本组件统一承载
// (思考里的代码块同理, 由 ThinkingTrace 内部转发 preview-code 到 openCodePreview)
const codePreview = ref({ visible: false, code: '', lang: '' })
function openCodePreview({ code, lang }) {
  codePreview.value = { visible: true, code: code || '', lang: lang || '' }
}
const { handleCodeClick: onCodeClick } = useCodeBlock(openCodePreview)
// 流式正文: 代码块按钮交给 useCodeBlock, 正文里的图片点击放大
function onStreamClick(e) {
  onCodeClick(e)
  const img = e.target instanceof Element ? e.target.closest('.msg-bubble img') : null
  if (img) previewImage(img.src)
}
/** 页面级弹窗组(摘要 / 压缩记录 / 两张预览)的句柄: 打开动作来自右侧面板与消息区 */
const dialogsRef = ref(null)
const props = defineProps({
  currentModel: String,
  webSearch: { type: Boolean, default: false },
  thinkingEnabled: { type: Boolean, default: true },
  // 顶栏模型分组数据: 用于发送前判断"当前选中的是不是对话模型"(切换模型已不再自动跳页)
  models: { type: Array, default: () => [] },
  /**
   * V4.0 会话用途: 'chat'(对话) | 'agent'(空间/工作)。
   * <p>同一个组件承担两种页面: 消息渲染、流式、撤回是这里最复杂的部分, 复制一份代价最大;
   * 而模式差异集中在侧栏文案、分组方式、输入区的工作区徽标与欢迎页。App.vue 用两个 key
   * 各挂一个实例, 两边的流式状态互不干扰(见 App.vue 的 key 注释)。
   */
  sessionMode: { type: String, default: 'chat' }
})

/** 是不是「空间」(工作模式)。页面里所有模式差异都以它为准, 不再散落字符串比较 */
const isAgent = computed(() => props.sessionMode === 'agent')

/**
 * 当前模型是否支持工具调用。
 * <p>能力来自后端 ModelInfo.capabilities(`function_calling`)。列表未加载、或配置里没写能力时
 * 一律当作"支持": 与 ensureChatModel 同一口径 —— 宁可让后端给出准确报错, 也不在前端误伤正常模型。
 */
const toolCapable = computed(() => {
  const m = (props.models || []).find((x) => x.name === props.currentModel)
  if (!m || !Array.isArray(m.capabilities) || !m.capabilities.length) return true
  return m.capabilities.includes('function_calling')
})

const authStore = useAuthStore()
const modelStore = useModelStore()
/**
 * 当前模型可调的思考档位(后端按模型声明: Qwen3.8 是 low/medium/xhigh, OpenAI o 系是 low/medium/high)。
 * 空数组 = 该模型不支持调档。
 */
const currentReasoningEfforts = computed(() => {
  const m = (props.models || []).find((x) => x.name === props.currentModel)
  return Array.isArray(m?.reasoningEfforts) ? m.reasoningEfforts : []
})
/**
 * 当前模型的思考强度(在模型列表里按模型设置, 见 ModelPicker)。
 * <p>不再由父组件传进来: 档位是"模型属性", 换模型就该跟着变; 走 store 能让输入区、
 * 右侧面板与请求体读到同一份值, 不会出现"面板显示中、实际发的是低"。
 * <p>换模型后残留的旧档位(如 Qwen 的 xhigh 切到 OpenAI)不属于当前模型, 这里按未设置处理,
 * 后端也会忽略这种值 —— 两边口径一致, 不会出现"界面显示已设置、实际没发"。
 */
const thinkingEffort = computed(() => {
  const v = modelStore.thinkingEffortOf(props.currentModel)
  return currentReasoningEfforts.value.includes(v) ? v : ''
})

const sessions = ref([])
const currentSessionId = ref(null)
const messages = ref([])

/** 会话头（UI Demo）：标题 / 状态 / 模型 / 上下文开关 —— 这些数据原本分散在侧栏与输入区 */
const currentSession = computed(() => sessions.value.find((s) => s.id === currentSessionId.value) || null)
const chatTitle = computed(() => currentSession.value?.title || '新对话')
const chatModelLabel = computed(() => {
  const m = (props.models || []).find((x) => x.name === props.currentModel)
  return m?.label || props.currentModel || '未选择模型'
})

/** 会话头「更多」：重命名 / 导出 / 删除，复用侧栏同一套 API 与确认口径 */
async function renameCurrentSession() {
  if (!currentSessionId.value) return
  try {
    const { value } = await ElMessageBox.prompt('给这个会话起个名字', '重命名会话', {
      inputValue: currentSession.value?.title || '',
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValidator: (v) => (v && v.trim() ? true : '名称不能为空')
    })
    await renameSession(currentSessionId.value, value.trim())
    await loadSessions()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error(extractMessage(e) || '重命名失败')
  }
}

function exportCurrentSession() {
  if (!currentSessionId.value) return
  window.open(buildExportUrl(currentSessionId.value, 'markdown'), '_blank')
}

async function deleteCurrentSession() {
  if (!currentSessionId.value) return
  try {
    await ElMessageBox.confirm('删除后消息不可恢复，确定删除这个会话？', '删除会话', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    })
    await deleteSession(currentSessionId.value)
    ElMessage.success('会话已删除')
    await loadSessions()
    newSession()
  } catch (e) {
    if (e !== 'cancel') ElMessage.error(extractMessage(e) || '删除失败')
  }
}

function onSessionCommand(cmd) {
  if (cmd === 'rename') renameCurrentSession()
  else if (cmd === 'export') exportCurrentSession()
  else if (cmd === 'delete') deleteCurrentSession()
}
/**
 * 草稿(输入框内容)由 ChatInputBox 持有(第 15 项): 它一变化就要重渲染整棵消息列表,
 * 放在本组件里等于把拆分的收益又还回去。这里只留三个取用口。
 */
const getDraft = () => inputBoxRef.value?.getText() ?? ''
const setDraft = (text) => inputBoxRef.value?.setText(text)
const clearDraft = () => inputBoxRef.value?.clear()
/**
 * 审批状态（V4.0 批 2/3）抽到 useExecApproval。
 * 这里只解构：模板与其余逻辑仍用同名变量，行为不变。真正的"走哪条通道"（发消息 / 调恢复）
 * 留在本组件 —— 它要拿 send / messages / streaming，那些是对话管线，不属于审批。
 */
const {
  approvalMode, pendingApprovals, approvalRound, approvalBusy,
  loadPendingApprovals, clearRound
} = useExecApproval(currentSessionId)
/** 本部署是否启用 Plan 模式（V4.0 批 3）：关着时不显示「新建计划」入口 */
const planEnabled = ref(false)
/**
 * 本部署是否启用「中途插话」（V4.0 批 5）：关着时流式期间仍只有「停止」一个按钮。
 * 前端不自己猜 —— 开关关闭时后端接口直接 400，猜错的代价是用户点一次就挨一次报错。
 */
const interjectEnabled = ref(false)
/** 空间主页（只读）的开关状态：同上，抽到 useSpaceHome 后这里只解构 */
const { spaceHomeVisible, currentWorkspaceId, onOpenSessionFromHome } =
  useSpaceHome(switchSession, sessions, currentSessionId)
/**
 * 空间主页的"从哪个空间打开"。
 * <p>侧栏组头的「⋯」可以直接打开某个空间的主页（不限于当前会话绑定的那个），
 * 所以入口要能把目标空间传进去；header 的按钮传空串，退回"当前会话的空间"。
 */
const spaceHomeTargetId = ref('')
/** 从产物卡「在空间中查看」进来时要高亮的文件；其它入口传空 */
const spaceHomeFocusPath = ref('')
function openSpaceHomeFor(workspaceId, focusPath = '') {
  spaceHomeTargetId.value = workspaceId || ''
  spaceHomeFocusPath.value = focusPath
  settingsVisible.value = false
  spaceHomeVisible.value = true
}
/** 产物卡的「在空间中查看」：打开该文件所在空间，并在清单里高亮它 */
function onLocateArtifact(item) {
  openSpaceHomeFor(splitArtifactId(item.id).workspaceId, item.path)
}
/**
 * 当前会话的计划态。
 * <p>取自己加载的会话列表（DTO 带 planState），确认计划后列表会重新拉一次，确认条随之消失。
 */
const currentPlanState = computed(() =>
  sessions.value.find((s) => s.id === currentSessionId.value)?.planState || 'none')
/** 任务清单进度（V4.0 批 2）：状态与加载在 useTodoList，组件只消费 */
const { todos, loadTodos, resetTodos } = useTodoList(isAgent, currentSessionId)
const contextWarning = ref(null)

// ===== 上下文占用 / 容量 (V3.4) =====
// 占用快照与分母解析都在 useContextUsage: 它自己 watch 模型换窗口, 本组件只消费
const {
  contextUsage, contextLimitView, contextLimitSaving,
  loadContextUsage, loadContextLimit, onUpdateContextLimit
} = useContextUsage(currentSessionId, () => props.currentModel)
/**
 * 本会话累计消耗: 每轮助手消息落库的 tokenUsage 之和。
 * <p>
 * 与圆环的"已使用"是两笔账: 后者是"当前窗口还占着多少"(下一轮要重发的量, 压缩后会下降),
 * 这里是"这个会话一共烧了多少"(只增不减)。用户问"两轮 12K + 13K 为什么显示 12K",
 * 问的就是后者 —— 只显示窗口占用时, 累计消耗在界面上根本不存在。
 * <p>
 * 口径是"每轮最后一模型调用的 usage"(落库值), 因此比多轮工具任务的真实总消耗略低;
 * 要做精确账单应查 llm_usage_logs, 但这里回答的是"我聊了这么多花了多少"。
 */
const sessionTotalTokens = computed(() =>
  messages.value.reduce(
    (sum, m) => sum + (m.role === 'assistant' && m.tokenUsage != null ? Number(m.tokenUsage) || 0 : 0),
    0))

// ===== 历史摘要 (V3.4) =====
/** 当前会话的压缩摘要(available=false 表示还没压缩过)。弹窗本体在 ChatDialogs, 这里留视图给右侧面板 */
const summaryView = ref(null)
/** 卡片里只露前 120 字: 摘要动辄上千字, 全铺开会把右侧面板顶满 */
const summarySnippet = computed(() => {
  const t = summaryView.value?.text || ''
  return t.length > 120 ? t.slice(0, 120) + '…' : t
})

/**
 * 摘要 / 压缩记录的打开动作由右侧面板发起, 弹窗内部状态在 ChatDialogs ——
 * 这里只做转发, 免得父组件为了两个动作去持有整套弹窗状态。
 */
function openSummaryEditor() { dialogsRef.value?.openSummaryEditor() }
function openCompactions() { dialogsRef.value?.openCompactions() }
function onClearSummary() { dialogsRef.value?.onClearSummary() }
function onSummaryUpdated(view) { summaryView.value = view }
function onSummaryCleared() { loadSummary(currentSessionId.value) }

// 消息编辑/重试
const editingSeq = ref(null)
const editBuffer = ref('')

// 文件相关
const selectedFiles = ref([])
const previewImageUrl = ref(null)
// 窄屏(≤768px)下侧栏是浮层抽屉: 默认收起, 选中会话后自动收回(见 docs/frontend-optimization.md 第 8 项)
const isNarrow = () => typeof window !== 'undefined' && window.matchMedia('(max-width: 768px)').matches
const sidebarCollapsed = ref(isNarrow())
// 窗口被拖进窄屏时自动收起, 否则展开着的侧栏会直接糊在消息区上;
// 拖回宽屏时不动它 —— 折叠是用户的选择, 不替他展开
const narrowQuery = typeof window !== 'undefined' ? window.matchMedia('(max-width: 768px)') : null
const onNarrowChange = (e) => { if (e.matches) sidebarCollapsed.value = true }
if (narrowQuery) narrowQuery.addEventListener('change', onNarrowChange)
onUnmounted(() => { if (narrowQuery) narrowQuery.removeEventListener('change', onNarrowChange) })

// 输入区(含工作区徽标 / 变更面板 / 命令输出面板)已拆到 ChatInputBox(第 15 项),
// 自适应高度也跟着搬走了。这里只留一个句柄: 流式结束时调 refreshPanels() 刷新两个面板的计数
const inputBoxRef = ref(null)

// 知识库选择(RAG 检索增强)
const knowledgeBases = ref([])
const selectedKbIds = ref([])
const kbLoading = ref(false)
/** 正在按会话还原选择: 期间不要回写, 否则每次切会话都会把"还原"当成"用户改选"再存一遍 */
let kbRestoring = false

/**
 * 知识库属于会话属性(与 model 同级): 选择变化即存到会话。
 * <p>存服务端而不是留在组件里, 才能做到刷新不丢、切会话各自独立 —— 组件状态会随刷新清零,
 * 且会从会话 A 串到会话 B。
 */
watch(selectedKbIds, async (ids) => {
  if (kbRestoring || !currentSessionId.value) return
  try {
    await setSessionKnowledgeBases(currentSessionId.value, [...ids])
  } catch (e) {
    // 保存失败不阻断对话: 本轮请求仍会带上选择, 只是这一会话下次打开可能拿不到
    console.error('保存会话知识库失败', e)
  }
}, { deep: true })

/** 按会话还原知识库选择(切换/进入会话时调用) */
async function restoreSessionKbs(session) {
  // 列表里查不到(刚创建、或列表尚未刷新)时保持现状: 空数组会把用户刚选的库误清掉
  if (!session) return
  const ids = session.knowledgeBaseIds || []
  const same = ids.length === selectedKbIds.value.length && ids.every((id) => selectedKbIds.value.includes(id))
  if (same) return
  kbRestoring = true
  selectedKbIds.value = [...ids]
  await nextTick()
  kbRestoring = false
}

// 选择器可选列表: 普通用户过滤掉 PLATFORM 级(平台库走后端无感 Agentic 注入, 不应被显式选择);
// admin 可见全部(可显式选平台库触发强制检索)
const selectableKnowledgeBases = computed(() =>
  authStore.isAdmin ? knowledgeBases.value : knowledgeBases.value.filter(kb => kb.visibility !== 'PLATFORM')
)

async function loadKnowledgeBases() {
  kbLoading.value = true
  try {
    knowledgeBases.value = await getKnowledgeBases()
  } catch (e) {
    console.error('加载知识库列表失败', e)
  } finally {
    kbLoading.value = false
  }
}

// V3.1 技能(手动指定执行): 选中的技能正文会被后端直接注入本轮上下文, 强制模型按其流程执行
const skills = ref([])
const selectedSkillNames = ref([])
const skillLoading = ref(false)

// 只列"已启用"的技能: 停用/不可见的技能后端一律拒绝注入, 列出来只会让人以为选中就生效了
const availableSkills = computed(() => skills.value.filter((s) => s.enabled))

async function loadSkills() {
  skillLoading.value = true
  try {
    skills.value = await getSkills()
  } catch (e) {
    console.error('加载技能列表失败', e)
  } finally {
    skillLoading.value = false
  }
}

// V2.3 自定义 Agent 选择
const agents = ref([])
const selectedAgentId = ref('')
const agentLoading = ref(false)

/* 全部读真实状态；≤1240px 转右抽屉，默认收起避免一进对话就被遮罩盖住 */
const panelOpen = ref(!window.matchMedia('(max-width: 1240px)').matches)
const currentAgentName = computed(() => agents.value.find((a) => a.id === selectedAgentId.value)?.name || '')
const selectedKbNames = computed(() =>
  selectableKnowledgeBases.value.filter((k) => selectedKbIds.value.includes(k.id)).map((k) => k.name)
)

async function loadAgents() {
  agentLoading.value = true
  try {
    agents.value = await getAgents()
  } catch (e) {
    console.error('加载 Agent 列表失败', e)
  } finally {
    agentLoading.value = false
  }
}

/* ---------- V3.4 统一「+」入口: 已选上下文的 chips ---------- */

/** 已选知识库(取名称用于 chips, 同时保证只展示当前可见的库) */
const pickedKbs = computed(() =>
  selectableKnowledgeBases.value.filter((k) => selectedKbIds.value.includes(k.id))
)
const pickedSkills = computed(() =>
  availableSkills.value.filter((s) => selectedSkillNames.value.includes(s.name))
)
const pickedCount = computed(() =>
  (selectedAgentId.value ? 1 : 0) + pickedKbs.value.length + pickedSkills.value.length
)

/* chips 上的 × 直接改状态: 就不必为了删一个技能再点开面板找一遍 */
function removeKb(id) {
  selectedKbIds.value = selectedKbIds.value.filter((x) => x !== id)
}
function removeSkill(name) {
  selectedSkillNames.value = selectedSkillNames.value.filter((x) => x !== name)
}

/**
 * 加号面板展开时按需加载三份列表(此前是三个下拉各自的 visible-change 回调)。
 * <p>
 * 懒加载的策略照旧不变: 知识库/专家只加载一次(变化少), 技能每次展开都刷新 ——
 * 技能的启用/停用改得很频繁, 拿一份过期列表会让人选到已停用的技能, 然后困惑"为什么没生效"。
 */
function onPickerOpen() {
  if (knowledgeBases.value.length === 0) loadKnowledgeBases()
  loadSkills()
  if (agents.value.length === 0) loadAgents()
}

/* ---------- 历史摘要 (V3.4) ---------- */

/**
 * 读某个会话的摘要。
 * <p>回填前必须校验「回来时这个 id 还是当前会话」: 快速连点两个会话时, 先发的请求可能后到,
 * 把 A 的摘要写到 B 的卡片上 —— 而这个错误的摘要用户会当成真的(它决定模型记得什么)。
 * 与流式输出用 streamSessionId 做归属判断是同一个道理。
 */
async function loadSummary(sessionId) {
  if (!sessionId) { summaryView.value = null; return }
  try {
    const view = await getSessionSummary(sessionId)
    if (currentSessionId.value !== sessionId) return
    summaryView.value = view
  } catch (e) {
    // 摘要读不到不影响对话: 面板那块直接不显示即可
    console.error('加载历史摘要失败', e)
    if (currentSessionId.value === sessionId) summaryView.value = null
  }
}

/**
 * 会话列表只取 source=user(用户自己开的对话)。
 * <p>
 * V4.0 起定时任务 / 工作流自动执行产生的会话会被后端排除 —— 它们归到
 * 「自动化 → 任务对话」, 这样侧边栏里每条都是"我聊过的", 不用再从一堆
 * "定时任务 · xxx"里翻自己的会话。显式传 user 而不是依赖后端默认值,
 * 是为了让这里出现"要不要改取哪些来源"的意图变得可见。
 */
/* ---------- 会话导航栏: 搜索词 ---------- */

/**
 * 会话搜索词。
 * <p>只过滤左侧列表，不影响消息内容 —— 全文检索需要后端支持，
 * 这里对应的是"我记得那条对话标题里有什么"这个更常见的场景。
 * <p>过滤与分组已随列表一起搬进 ChatSessionSidebar；这里留着是因为"新建会话要清空搜索词"
 * 这个动作属于会话本身（清不掉会让新会话被旧的过滤条件挡住，用户会以为没建成功）。
 */
const sessionQuery = ref('')

/**
 * 空间全量列表（agent 模式）。侧栏分组、组头设置、新建空间都以它为准。
 * <p>以前只存 id→name 映射，因为分组标题只需要名字；现在组头要拿档位/命令开关/路径，
 * 必须保留完整 DTO。空间数量是个位到十位级，一次全量拉取足够。
 */
const workspaces = ref([])
/** 空间容器改动版本号：传给输入区的徽标，让它在组头改档位后立刻反映，而不必切会话 */
const workspaceRev = ref(0)

async function loadWorkspaces() {
  if (!isAgent.value) return
  try {
    workspaces.value = (await listWorkspaces()) || []
  } catch {
    workspaces.value = []
  }
}

async function loadSessions() {
  // 会话列表按用途过滤: 「对话」只出对话会话, 「空间」只出工作会话 —— 不传后端就两种都返回,
  // 两个入口会看到同一锅会话, "这是两个模式"这件事就不成立
  const [list] = await Promise.all([
    getSessions('user', props.sessionMode),
    loadWorkspaces()
  ])
  sessions.value = list
}

/**
 * 新建会话。
 *
 * @param {boolean} plan        计划模式（先出计划再执行）
 * @param {string}  workspaceId 在哪个空间下新建；只在「空间组头的 +」传，
 *                              一次请求建好并绑定，避免先落到「未选空间」再跳组的中间态
 */
async function newSession(plan = false, workspaceId = '') {
  // 用途必须显式传: 后端缺省是 chat, 走默认会在「空间」里建出一条对话会话,
  // 表现为"文件工具突然都没了"(见 docs/24 第 10.2 节)
  const s = await createSession({
    title: plan === true ? '新计划' : (isAgent.value ? '新工作' : 'New Chat'),
    model: props.currentModel,
    mode: props.sessionMode,
    // Plan 模式(V4.0 批 3): 先出计划再执行。计划态不是用途, 所以仍传 mode=agent
    plan: plan === true ? true : undefined,
    ...(workspaceId ? { workspaceId } : {})
  })
  sessions.value.unshift(s)
  // 清掉搜索词: 否则新建的会话被上一轮的过滤条件挡住, 用户会以为"新建没成功"
  sessionQuery.value = ''
  currentSessionId.value = s.id
  messages.value = []
  // 新会话没有清单: 不重置的话会短暂显示上一个会话的进度
  resetTodos()
  // 新会话继承当前的知识库选择: 用户的心智是"我在用这批资料工作", 不该每开一个对话重勾一遍
  // (对齐 ChatGPT / Claude 的"项目内新对话自动继承项目知识库")
  if (selectedKbIds.value.length) {
    setSessionKnowledgeBases(s.id, [...selectedKbIds.value]).catch(() => {})
  }
  // 新会话没有快照与摘要: 清空而不是沿用上一个会话的
  contextUsage.value = null
  summaryView.value = null
}

/** 新建计划会话: 建完直接进会话, 提示用户先说需求(模型只会出计划) */
async function newPlanSession() {
  try {
    // 计划会话同样落在当前空间里：计划是"在这个目录里先想后做"，不在容器外
    await newSessionLikeCurrent(true)
  } catch (e) {
    ElMessage.error(e?.message || '新建计划会话失败')
  }
}

// ===== 空间容器（V4.0 交互重构）=====
/** 新建空间弹窗 */
const createWsVisible = ref(false)
/** 空间设置弹窗 + 正在设置的那个空间 */
const settingsVisible = ref(false)
const settingsWorkspace = ref(null)

/** 组头 +：在这个空间里新建对话（一次请求建好并绑定，不经过「未选空间」） */
async function newSessionInGroup(w) {
  if (!w) return
  try {
    await newSession(false, w.id)
  } catch (e) {
    ElMessage.error(e?.message || '新建对话失败')
  }
}

function openWorkspaceSettings(w) {
  if (!w) return
  settingsWorkspace.value = w
  settingsVisible.value = true
}

/** 该空间下有多少个会话：移除空间前用于把影响说清楚 */
function sessionCountOf(workspaceId) {
  return sessions.value.filter((s) => s.workspaceId === workspaceId).length
}

/** 新建空间成功：插到列表最前（后端按 updatedAt 排序，新建即最新） */
function onWorkspaceCreated(w) {
  if (!w) return
  workspaces.value = [w, ...workspaces.value]
  workspaceRev.value++
}

/** 设置弹窗改档位/开关后，用返回的 DTO 就地更新，避免整列表重拉导致闪动 */
function onWorkspaceUpdated(updated) {
  if (!updated) return
  const i = workspaces.value.findIndex((w) => w.id === updated.id)
  if (i >= 0) workspaces.value[i] = updated
  if (settingsWorkspace.value?.id === updated.id) settingsWorkspace.value = updated
  workspaceRev.value++
}

/** 移除空间：只删记录。会话仍绑着那个 id，会自然落到「未选空间」组 */
async function onWorkspaceRemoved(id) {
  workspaces.value = workspaces.value.filter((w) => w.id !== id)
  settingsWorkspace.value = null
  workspaceRev.value++
  await loadSessions()
}

/** 输入框徽标绑定成功后，同步会话列表里的 workspaceId —— 侧栏分组依赖它 */
function onWorkspaceBound({ sessionId, workspaceId }) {
  const s = sessions.value.find((x) => x.id === sessionId)
  if (s) s.workspaceId = workspaceId
}

/**
 * 在当前会话所属的空间里新建一个对话（上下文快满时的「新建」、以及计划会话都走这里）。
 * <p>不带空间新建会掉进「未选空间」组 —— 用户明明在同一目录里干活，
 * 却要重新选一次目录，等于把"容器"这件事又拆散了。
 */
function newSessionLikeCurrent(plan = false) {
  const s = sessions.value.find((x) => x.id === currentSessionId.value)
  return newSession(plan === true, s?.workspaceId || '')
}

async function switchSession(id) {
  if (isNarrow()) sidebarCollapsed.value = true
  currentSessionId.value = id
  messages.value = await getMessages(id)
  // 占用与摘要都按会话独立, 切过去就要换成这个会话的
  loadContextUsage(id)
  loadSummary(id)
  loadTodos()
  // 挂起中的命令属于会话: 切过来就要看到(可能是十分钟前挂起的)
  loadPendingApprovals(id)
  // 知识库同理: 各会话挂了哪些库是独立事实, 不能沿用上一个会话的选择
  restoreSessionKbs(sessions.value.find((s) => s.id === id))
  forceScrollBottom()
}

/**
 * 撤回一轮(V3.3 F-49): 回滚文件 + 截断消息 + 归档记忆; 被外部改过的文件后端会跳过。
 * @param opts 文案覆盖 —— 「重新生成」复用本流程但用自己的确认/提示口径
 * @returns {boolean} 是否真撤回(取消/失败都是 false, 调用方据此决定是否继续生成)
 */
async function onRewind(msg, opts = {}) {
  const sessionId = currentSessionId.value
  if (!sessionId || msg?.seq == null) return false
  try {
    await ElMessageBox.confirm(
      opts.confirm || '将撤回这条消息之后的所有对话, 并把这一轮产生的文件改动一起回滚（改动会先进回收区，可再恢复）。继续吗？',
      opts.title || '撤回此轮',
      { type: 'warning', confirmButtonText: opts.okText || '撤回', cancelButtonText: '取消' }
    )
  } catch (e) {
    return false
  }
  try {
    const rep = await rewindSession(sessionId, msg.id, 'ALL', msg.seq)
    const parts = [
      `回滚 ${rep?.reverted?.length || 0} 个文件`,
      `删除 ${rep?.messagesDeleted || 0} 条消息`
    ]
    // 记忆必须一起退, 否则撤完之后模型下一轮还能"记得"这段对话 —— 用户会直接感到没撤干净
    if (rep?.memoriesArchived) parts.push(`归档 ${rep.memoriesArchived} 条记忆`)
    if (rep?.skipped?.length) parts.push(`跳过 ${rep.skipped.length} 个（撤回前被外部修改）`)
    ElMessage.success(opts.successPrefix ? `${opts.successPrefix}：${parts.join('，')}` : parts.join('，'))
    messages.value = await getMessages(sessionId)
    resetTodos()
    return true
  } catch (e) {
    ElMessage.error(e?.message || '撤回失败')
    return false
  }
}

/**
 * L1 单操作撤销: 只回滚某一次工具调用造成的文件改动。
 * 与整轮撤回的区别是不动对话 —— 用户想收回的只是那一次写/删。
 */
async function onUndoOp(opId) {
  const sessionId = currentSessionId.value
  if (!sessionId || !opId) return
  try {
    const rep = await undoOperation(sessionId, opId)
    const reverted = rep?.reverted?.length || 0
    if (!reverted) {
      const reason = rep?.skipped?.[0]?.reason || '没有可回滚的改动'
      ElMessage.warning(reason)
      return
    }
    const parts = [`已回滚 ${reverted} 个文件`]
    if (rep?.skipped?.length) parts.push(`跳过 ${rep.skipped.length} 个（${rep.skipped[0].reason}）`)
    ElMessage.success(parts.join('，'))
    messages.value = await getMessages(sessionId)
  } catch (e) {
    ElMessage.error(e?.message || '撤销失败')
  }
}

/**
 * 变更面板里撤销之后: 消息气泡上「撤销这次改动」的可用状态已经变了, 重新拉一次消息列表。
 * 面板自己负责提示结果, 这里只做同步, 不再重复弹提示。
 */
async function onChangesReverted() {
  const sessionId = currentSessionId.value
  if (!sessionId) return
  try {
    messages.value = await getMessages(sessionId)
  } catch (e) {
    // 同步失败不影响撤销本身已完成的事实, 静默即可
  }
}

/**
 * 侧栏删掉了一个会话(确认框与接口都在 ChatSessionSidebar 里)。
 * <p>这里只清"当前正在看的就是它"那份状态: 消息、上下文警告、任务清单、占用与摘要一起清,
 * 否则界面会停在一条已经不存在的会话上 —— 要么下一轮发送直接 404, 要么空态里还挂着它的进度条。
 */
function onSessionRemoved(id) {
  sessions.value = sessions.value.filter(x => x.id !== id)
  if (id === currentSessionId.value) {
    currentSessionId.value = null
    messages.value = []
    contextWarning.value = null
    // 会话级派生状态必须一起清: 清单/占用/摘要都不是全局的。
    // 漏掉清单时, 删掉最后一个对话后空态页面仍挂着上一个会话的任务进度条
    resetTodos()
    contextUsage.value = null
    summaryView.value = null
  }
}

// 文件选择处理
function handleFileSelect(e) {
  const files = Array.from(e.target.files)
  files.forEach(file => {
    if (file.type.startsWith('image/') || file.type.startsWith('video/')) {
      const reader = new FileReader()
      reader.onload = (ev) => {
        selectedFiles.value.push({
          file,
          preview: ev.target.result,
          uploaded: false,
          url: null
        })
      }
      reader.readAsDataURL(file)
    }
  })
  e.target.value = '' // 重置以便重复选择同一文件
}

function removeFile(idx) {
  selectedFiles.value.splice(idx, 1)
}

function previewImage(url) {
  previewImageUrl.value = url
}

/**
 * 命令审批(V4.0 批 2)。
 * <p>允许: 把后端下发的哈希作为凭证随下一条消息送回 —— 服务端只认凭证, 模型自己在回复里写
 * "用户已批准"不算数。拒绝: 送回拒绝哈希, 同一命令再发一次会被直接拒绝。
 */
function onApprovalAllow(hashes) {
  submitApproval(hashes, true)
}

function onApprovalDeny(hashes) {
  submitApproval(hashes, false)
}

function submitApproval(items, allowed) {
  const list = Array.isArray(items) ? items : []
  if (!list.length || streaming.value) return

  // resume 形态(V4.0 批 3): 卡片项带主键, 走恢复接口 —— 服务端直接执行并续跑,
  // 不再发一条"允许执行"的用户消息(那条消息在 B 形态里没有意义, 只会污染历史)。
  if (approvalMode.value === 'resume' && list[0].id) {
    resumeApproval(list[0].id, allowed)
    return
  }

  // inline 形态(批 2): 凭证是哈希, 随下一条消息回传; 服务端只认它
  const hashes = list.map((it) => it.hash).filter(Boolean)
  if (!hashes.length) return
  approvalBusy.value = true
  // 先把这张卡片收起: 用户已经做过选择, 再显示"允许执行"会让人以为没生效
  for (const m of messages.value) {
    const pending = Array.isArray(m.pendingApprovals) ? m.pendingApprovals : []
    if (pending.some((it) => hashes.includes(it.hash))) {
      m.approvalDismissed = true
      m.pendingApprovals = []
    }
  }
  const opts = allowed
    ? { text: '允许执行上述命令', execApprovals: hashes }
    : { text: '拒绝执行上述命令', execDenials: hashes }
  Promise.resolve(send(opts)).finally(() => { approvalBusy.value = false })
}

/** 恢复一条挂起的命令(resume 形态) */
async function resumeApproval(approvalId, allow) {
  const sid = currentSessionId.value
  if (!sid || streaming.value) return
  approvalBusy.value = true
  pendingApprovals.value = []
  await runContinuation(
    sid,
    allow ? '正在执行已批准的命令…' : '正在处理拒绝…',
    (onChunk, onDone, onError) =>
      resumeExecApproval(sid, approvalId, allow ? 'allow' : 'deny', onChunk, onDone, onError),
    '恢复命令失败'
  )
}

/**
 * 确认计划并开始执行(Plan 模式)。
 * <p>计划正文传空: 后端用当前任务清单(`todo_write`)拼一份并落快照 —— 用户确认的就是清单上那份,
 * 没必要让前端再从页面上抓一遍文本, 抓错了还会变成"确认的和执行的不是同一个计划"。
 */
async function approvePlanNow() {
  const sid = currentSessionId.value
  if (!sid || streaming.value) return
  approvalBusy.value = true
  await runContinuation(
    sid,
    '正在按计划开始执行…',
    (onChunk, onDone, onError) => approvePlanStream(sid, '', onChunk, onDone, onError),
    '确认计划失败'
  )
}

function quickSend(text) {
  setDraft(text)
  send()
}

/**
 * 从消息的 toolCalls 里取出提问问题列表; 不是提问消息则返回 null。
 * <p>后端落库的 arguments 是模型原样给的 JSON, 不含服务端生成的 id, 而卡片组件依赖 id 做 key
 * 和答案配对, 所以这里补齐一遍(id 按顺序生成, 与流式下发时同规则, 前后一致)。
 */
function askOf(msg) {
  if (!msg || !Array.isArray(msg.toolCalls)) return null
  const call = msg.toolCalls.find(tc => tc && ((tc.name || tc.function?.name) === 'ask_user'))
  if (!call) return null
  const rawArgs = call.arguments ?? call.function?.arguments
  if (!rawArgs) return null
  try {
    const parsed = typeof rawArgs === 'string' ? JSON.parse(rawArgs) : rawArgs
    const questions = Array.isArray(parsed?.questions) ? parsed.questions : []
    if (!questions.length) return null
    return questions.slice(0, 4).map((q, i) => ({
      id: q.id || `q${i + 1}`,
      header: q.header || '',
      question: q.question || '',
      multiSelect: q.multiSelect === true,
      options: (Array.isArray(q.options) ? q.options : []).slice(0, 4).map(o => {
        if (typeof o === 'string') return { value: o, label: o }
        const label = o.label || o.text || o.value || ''
        return { value: o.value || label, label, description: o.description || '' }
      }).filter(o => o.label)
    }))
  } catch (e) {
    console.warn('解析提问参数失败', e)
    return null
  }
}

/**
 * 该条消息是不是「对提问的回答」：它前面最近的一条非工具消息是带 ask_user 的助手消息。
 * <p>判定靠位置（不是在消息上存标记）：刷新后重放历史也能得到同样结果，不必新增字段。
 * <p>为什么不只认"紧邻的前一条"：落库顺序可能错乱、中间也可能夹着被隐藏的工具消息，
 * 只看 {@code idx - 1} 会漏判，于是"回答"被当成新一轮提问。
 */
function isAskAnswerIn(list, idx) {
  if (idx <= 0) return false
  if (list[idx]?.role !== 'user') return false
  for (let j = idx - 1; j >= 0; j--) {
    const prev = list[j]
    if (!prev) continue
    if (prev.role === 'tool') continue
    if (prev.role === 'assistant') return !!askOf(prev)
    if (prev.role === 'user') return false
  }
  return false
}

function isAskAnswerAt(idx) {
  // 流式续写判定看的是本地列表（此刻还没有 seq，orderedMessages 会原样返回），
  // 用 messages 直接判即可 —— 也避免在它前面引用后定义的 orderedMessages。
  return isAskAnswerIn(messages.value, idx)
}

/** 正在流式生成的这一条，是不是"答完提问之后的续写"（上一轮刚问过） */
const streamContinuation = computed(() =>
  messages.value.length > 0 && isAskAnswerAt(messages.value.length - 1))

/**
 * 按 seq 排好的消息列表（折叠与计数都以它为准）。
 * <p>只在<b>每条消息都有 seq</b> 时排序：本地刚 push、还没回写 seq 的消息不参与，
 * 否则 undefined 会把新消息排到最前面，流式输出看起来像"跳到顶部"。
 */
const orderedMessages = computed(() => {
  const list = messages.value
  if (!list.length || list.some((m) => !m || m.seq == null)) return list
  return [...list].sort((a, b) => a.seq - b.seq)
})

/**
 * 把消息列表折成「回合」。
 * <p>提问一轮在库里是三条：assistant(问, 正文是占位文案) → user(答) → assistant(接着做)。
 * 用户视角是一轮，所以这里合成一条 row：
 * <ul>
 *   <li>ask 轮：渲染成同一个气泡，卡片插在思考与正文之间，只保留一个头像与一份操作；</li>
 *   <li>其余消息：原样一条 row。</li>
 * </ul>
 * <p><b>为什么不要求"答案紧邻提问"</b>：后端落库是异步的，曾出现 user(答) 先于
 * assistant(问) 拿到 seq 的情况，紧邻判定会让整轮退化成两块（界面上看着像两轮）。
 * 这里改为向后找第一条 user 当答案、遇到下一条 assistant 才放弃，并按 seq 排序兜底。
 * 合并只影响展示 —— 会话上下文、seq、反馈键都还是原来的条目，模型看到的历史不受影响。
 */
const rows = computed(() => {
  const list = orderedMessages.value
  const out = []
  for (let i = 0; i < list.length; i++) {
    const m = list[i]
    // 待审批命令优先于普通消息: 同一条 assistant 既可能有正文解释, 也要显示审批卡片。
    // 用 pendingApprovals(本地刚收尾)或从工具结果推导(刷新后)都能命中。
    // approvalDismissed: 用户已经对这张卡片做过选择, 本地不再重复显示。
    // 刷新后会重新出现(状态没落库) —— 这是已知限制, 见 TODO; 但它只会多问一次, 不会误放行。
    const approvals = m.role === 'assistant' && !m.approvalDismissed
      ? (Array.isArray(m.pendingApprovals) && m.pendingApprovals.length
        ? m.pendingApprovals
        : pendingApprovalsOf(m))
      : []
    if (approvals.length) {
      out.push({ type: 'approval', key: m.id, msg: m, approvals })
      continue
    }
    const questions = askOf(m)
    if (!questions) {
      out.push({ type: 'msg', key: m.id, msg: m })
      continue
    }
    // 答案：提问之后的第一条 user。中间若又出现 assistant，说明这次提问没人回答
    // （用户直接开了新话题，或那条回答没落库）—— 卡片照样展示，但不硬凑一个答案。
    let ansIdx = -1
    for (let j = i + 1; j < list.length; j++) {
      const role = list[j]?.role
      if (role === 'user') { ansIdx = j; break }
      if (role === 'assistant') break
    }
    const answer = ansIdx > 0 ? list[ansIdx] : null
    // 续写：答案之后的第一条 assistant；若又是一次提问就不并进来 ——
    // 否则两轮提问会缠成一块，卡片也没法各归各位
    let follow = null
    let followIdx = -1
    if (answer) {
      for (let j = ansIdx + 1; j < list.length; j++) {
        const nm = list[j]
        if (nm?.role === 'user') break
        if (nm?.role === 'assistant') {
          if (!askOf(nm)) { follow = nm; followIdx = j }
          break
        }
      }
    }
    out.push({ type: 'ask', key: m.id, ask: m, questions, answer, follow })
    i = followIdx > 0 ? followIdx : (answer ? ansIdx : i)
  }
  return out
})

/**
 * 本轮 = 最后一条用户提问之后的所有消息（不是"最后一条"）。
 * <p>工具消息被后端滤掉后，opId 只挂在它之后的第一条可见消息上，所以
 * 「写 → 看结果 → 再写」会落成两条 assistant，只取末条会漏掉前半轮的文件。
 * 切片本身放在 utils 里，那边有单测。
 */
const turnMessages = computed(() => turnMessagesOf(orderedMessages.value))

/**
 * 轮次 = 用户<b>真正发起</b>的提问次数。
 * <p>
 * 不按 user 消息条数算：回答提问卡片（"邵阳"）也是一条 user 消息，但它属于上一轮的追问，
 * 按条数就会把一次交互算成两轮。反过来，也不按消息区的块数（{@code rows.length}）算 ——
 * 一次交互本来就是"用户气泡 + AI 块"两块，块数天然是轮次的两倍。
 * <p>
 * 口径：user 消息里，凡是紧跟在 ask 之后的（{@link isAskAnswerIn}）都不计，
 * 于是"问天气 → 卡片问城市 → 答邵阳 → 多云"= 1 轮。
 */
const turns = computed(() => {
  const list = orderedMessages.value
  let n = 0
  for (let i = 0; i < list.length; i++) {
    if (list[i]?.role !== 'user') continue
    if (isAskAnswerIn(list, i)) continue
    n++
  }
  return n
})

/** row 的主消息：提问轮有后续回答时用回答那条（操作/反馈/seq 都该落在它身上） */
function rowMessage(row) {
  return row.type === 'ask' ? (row.follow || row.ask) : row.msg
}

/**
 * 提问轮的合并时间线：提问那次调用的"想 + 问"，接上回答之后的"想 + 做"。
 * <p>回答还没落库（正在生成）时把实时时间线接上 —— 生成过程中也是一轮，不会先出现两个思考块再合并。
 */
function askRowTrace(row) {
  const segs = buildTraceSegments(row.ask)
  if (row.follow) return segs.concat(buildTraceSegments(row.follow))
  // 只有"正在续写的就是这次提问"才接实时时间线。历史里若有"已回答但无后续回答"的提问轮
  // (续写被中断/失败), 它同样没有 follow, 不按答案身份过滤就会把本轮的实时思考接到旧卡片上。
  const isCurrentContinuation = streaming.value && streamContinuation.value
    && row.answer === messages.value[messages.value.length - 1]
  if (isCurrentContinuation) return segs.concat(streamTrace.value)
  return segs.length ? segs : null
}

// ===== 右侧问题导航 =====
/**
 * 导航条目：只列用户真的问过的问题。
 * <p>不列助手回答（它可能很长，列进去就变成第二份正文），也不列提问卡片的回答
 * （那条已被折进卡片，不是独立问题）。
 */
const navItems = computed(() => {
  const out = []
  rows.value.forEach((row) => {
    const m = row.type === 'msg' ? row.msg : null
    if (!m || m.role !== 'user') return
    const text = (m.content || '').replace(/\s+/g, ' ').trim()
    if (!text) return
    out.push({ key: row.key, text })
  })
  return out
})

/**
 * 一轮对话的流式状态机（发起 / chunk / 收尾）在 useChatStream。
 * <p>本组件只交依赖、拿状态：会话增删与审批通道仍留在上面 —— 那是业务，不是流。
 *
 * <p><b>顺序有讲究</b>：useChatStream 要用滚动能力，而 useMessageScroll 要用 streaming，
 * 两个 const 互相直接引用会在 setup 期触发 TDZ（Cannot access 'streaming' before
 * initialization），表现是整个对话页白屏、一条消息都看不到。所以先建流式状态机，
 * 滚动函数以"调用时才取值"的箭头函数传进去（它们只在发送/收尾等回调里被调用）。
 */
const {
  streaming, streamFailed, streamSessionId, streamContent, streamHtml,
  streamImages, streamWidgets, statusHint, thinkSeconds,
  pipeline, streamTrace, traceLiveNote,
  interjecting, send, sendImage, stop, interject, runContinuation
} = useChatStream({
  currentSessionId,
  messages,
  contextUsage,
  contextWarning,
  model: () => props.currentModel,
  webSearch: () => props.webSearch,
  thinkingEnabled: () => props.thinkingEnabled,
  thinkingEffort: () => thinkingEffort.value,
  selectedKbIds,
  selectedSkillNames,
  selectedAgentId,
  selectedFiles,
  getDraft,
  clearDraft,
  setDraft,
  ensureSession: () => newSession(),
  ensureChatModel,
  approval: { approvalRound, approvalBusy, clearRound },
  refreshPanels: () => inputBoxRef.value?.refreshPanels(),
  forceScrollBottom: () => forceScrollBottom(),
  scrollBottom: () => scrollBottom(),
  loadTodos,
  loadSessions,
  loadSummary,
  loadPendingApprovals
})

/**
 * 滚动度量、"回到最新"、导航高亮与跳转都在 useMessageScroll。
 * <p>它们和 navItems / rows / messages 是一组循环依赖（导航看回合、滚动看导航条数），
 * 留在本组件只会让两边互相引用；composable 里同时接管 ResizeObserver 与 rAF 的清理。
 */
const {
  msgBox, msgWrap, scrollbarW,
  setRowEl, navActive, navPinned, navVisible, onMessagesScroll, jumpTo,
  forceScrollBottom, scrollBottom, showScrollToBottom, jumpToLatest
} = useMessageScroll({ navItems, rows, messages, streaming })

/**
 * 卡片提交: 答案结构化回传, 气泡文案用可读文本(用户能看懂自己在回什么)。
 * <p>会话必须已经存在 —— 这里刻意不落回 {@code send()} 的"无会话就新建"分支:
 * 提问的回答属于当前这条对话, 一旦新建会话, 用户会看到"问题在一个对话、回答在另一个对话"。
 */
function onAskSubmit({ answers, text }) {
  if (!requireAskSession()) return
  send({ questionAnswer: answers, text })
}

/** 跳过: 仍然发一条消息 —— 让模型明确"用户不想回答", 而不是以为自己在干等 */
function onAskSkip() {
  if (!requireAskSession()) return
  send({ questionAnswer: {}, text: '跳过这些问题，请按你的判断继续' })
}

/**
 * 回答提问前校验会话确实还在: 只判断 id 非空不够 —— 会话被删后 id 可能还没清,
 * 那时 send() 会走"无会话就新建"的分支, 回答就落到另一条对话里了。
 */
function requireAskSession() {
  const id = currentSessionId.value
  if (id && sessions.value.some(s => s.id === id)) return true
  ElMessage.warning('当前会话已失效，请刷新页面后重新提问')
  return false
}

/** 模型类型 → 中文名(仅用于提示文案) */
const MODEL_TYPE_LABEL = { CHAT: '对话', IMAGE: '图片生成', VIDEO: '视频生成', AUDIO: '语音' }

/**
 * 发送前的模型校验。
 * <p>
 * 切换模型已不再自动跳页(F-09-004 调整), 于是可能出现"停在对话页、顶栏却选着图片/视频模型"的状态。
 * 这种不匹配只在<b>真正要发消息时</b>提示 —— 浏览模型列表本身是无害的, 不该被打断。
 * 提示里带上"去哪儿用它", 免得用户只知道"用不了"却不知道该怎么继续。
 *
 * @returns true 表示可以发送; false 表示已给出提示并拦下本次发送
 */
function ensureChatModel() {
  if (!props.currentModel) {
    ElMessage.warning('请先在顶部选择一个对话模型')
    return false
  }
  const m = (props.models || []).find(x => x.name === props.currentModel)
  // 列表未加载完、或是后端新增的模型时查不到 → 不做前端拦截, 让后端给出准确错误(避免误伤正常对话)
  if (!m || m.type === 'CHAT') return true
  const typeLabel = MODEL_TYPE_LABEL[m.type] || m.type
  ElMessage.warning(`当前选中的「${m.label || m.name}」是${typeLabel}模型, 不能用于对话。`
    + '请在顶部切换到对话模型; 若要使用它, 请到左侧「创作」页。')
  return false
}

/** 发送键点击: 流式期 → 插话; 流式期但没开插话 → 停止(旧行为); 空闲 → 普通发送 */
function onSendClick() {
  if (streaming.value && interjectEnabled.value) { interject(getDraft()); return }
  if (streaming.value) { stop(); return }
  send()
}

/** 进入编辑态 */
function startEdit(msg) {
  editingSeq.value = msg.seq
  editBuffer.value = msg.content || ''
}

/** 取消编辑 */
function cancelEdit() {
  editingSeq.value = null
  editBuffer.value = ''
}

/**
 * 保存编辑后的消息: 截断该消息之后的历史并重新生成。
 * <p>先删后发不可颠倒, 也不能"删失败还继续发": 删不掉就会出现"旧问答 + 新问答"两份,
 * 用户看到的是同一句话反复出现(见 BUGS.md)。所以删除返回 0 条也按失败处理。
 */
async function saveEdit(msg) {
  const newContent = (editBuffer.value || '').trim()
  if (!newContent) return
  if (streaming.value) return
  // 确认能发再删: send() 里没选模型会直接 return, 而那时历史已经删了 —— 会话会被删空
  if (!ensureChatModel()) return
  const idx = messages.value.indexOf(msg)
  if (msg.seq == null) {
    ElMessage.error('这条消息还没有落库序号，请刷新页面后再编辑')
    return
  }
  try {
    const rep = await deleteMessages(currentSessionId.value, msg.seq)
    if (!rep || rep.deleted === 0) throw new Error('没有删除任何历史消息')
  } catch (e) {
    ElMessage.error('编辑失败：' + extractMessage(e))
    return
  }
  // 清单随被截断的那轮一起作废(后端已清库): 本地立刻收起, 不等下一轮 GET 才发现是旧的
  resetTodos()
  editingSeq.value = null
  editBuffer.value = ''
  // 截断该消息及其后的所有消息(本地)
  if (idx >= 0) messages.value = messages.value.slice(0, idx)
  setDraft(newContent)
  await send({ images: msg.images })
}

/**
 * 重新生成 = 撤回这一轮 + 重新发送。
 * 撤回会回滚文件改动并删掉提问与回答, 因此生成时必须让提问重新落库 —— 不能带 regenerate;
 * 撤销失败(取消 / 接口报错)就中止, 绝不"没撤成就又生成一份"。
 */
async function retry(msg) {
  const idx = messages.value.indexOf(msg)
  if (idx < 0 || streaming.value) return
  // 只允许最后一条回答: 中间轮次撤回会把后面的对话整段截掉, 与主流产品语义不符
  if (idx !== messages.value.length - 1) {
    ElMessage.warning('只能重新生成最后一条回答')
    return
  }
  const userMsg = messages.value[idx - 1]
  if (!userMsg || userMsg.role !== 'user') return
  if (!userMsg.content && !userMsg.images?.length) return
  if (!ensureChatModel()) return
  if (userMsg.seq == null) {
    ElMessage.error('这条消息还没有落库，请刷新页面后再重新生成')
    return
  }
  const ok = await onRewind(userMsg, {
    confirm: '重新生成将先撤回这一轮对话，回滚它产生的文件改动（改动会先进回收区，可再恢复），再按原提问重新生成。继续吗？',
    title: '重新生成',
    okText: '撤回并生成',
    successPrefix: '已撤回上一轮'
  })
  if (!ok) return
  // 提问已随撤回删除, 普通发送让它重新落库; 输入框里刚选的文件属于下一条消息, 不混进来
  await send({ text: userMsg.content, images: userMsg.images, reuseImages: true })
}

/**
 * V3.1 F-48: 回答反馈提交成功后的状态回写。
 * 反馈按钮的选中态以 messages 里的 feedback 字段为准 (刷新后由后端 getMessages 回填);
 * 撤销时 rating 为 null, 写回 undefined 表示未反馈。
 */
function onFeedbackChange({ seq, rating }) {
  const m = messages.value.find(x => x.role === 'assistant' && x.seq === seq)
  if (m) m.feedback = rating || undefined
}

onMounted(() => {
  loadSessions()
  loadContextLimit()
  loadTodos()
  // Plan 模式开关随部署配置: 拿不到就当作关闭(不显示入口比显示一个必错的入口好)
  getPlanCapability().then((r) => { planEnabled.value = !!r?.enabled }).catch(() => { planEnabled.value = false })
  // 中途插话开关同上: 关着时流式中仍只有「停止」一个按钮(行为等于批 4)
  getInterjectCapability().then((r) => { interjectEnabled.value = !!r?.enabled }).catch(() => { interjectEnabled.value = false })
})

// 会话切换(含首次自动选中)都重新拉一次挂起中的命令: 它挂在会话上, 与消息列表同生命周期。
// 用 watch 而不是只在 switchSession 里调: 首屏自动选中不经过 switchSession,
// 漏了那一次表现为"刷新后挂起十分钟的命令看不到, 只能靠翻消息记录想起来"。
watch(currentSessionId, (id) => { loadPendingApprovals(id) })
</script>

<!-- 气泡正文公共样式(与 ChatView / MessageBubble 共用), 必须放在本组件样式之前: 下方规则可覆盖它 -->
<style scoped src="@/styles/bubble.css"></style>

<style scoped>
.chat-mode { flex: 1; display: flex; overflow: hidden; height: 100%; position: relative; }

/* 侧栏与弹窗的样式随组件搬走: 见 components/ChatSessionSidebar.vue / ChatDialogs.vue。
   scoped 样式不会穿透子组件内部元素, 所以这些规则必须住在各自的 .vue 里 */

/* 聊天区域 */
.chat-area { flex: 1; display: flex; flex-direction: column; background: transparent; position: relative; overflow: hidden; }

/* 会话头（UI Demo）：比侧栏标题更靠前的一层上下文，滚动消息时不跟着走 */
.chead {
  flex: none;
  height: 56px;
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 20px;
  border-bottom: 1px solid var(--dcdr-border);
  background: color-mix(in srgb, var(--dcdr-surface) 72%, transparent);
}
.chead-main { flex: 1; display: flex; align-items: center; gap: 10px; min-width: 0; }
.chead-title {
  margin: 0;
  flex: 1;
  min-width: 0;
  max-width: none;
  font-size: var(--dcdr-fs-lg);
  font-weight: 600;
  line-height: 1.3;
  color: var(--dcdr-text-1);
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.chead-state {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 22px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-2xs);
  white-space: nowrap;
}
.chead-state::before { content: ''; width: 6px; height: 6px; border-radius: 50%; background: var(--dcdr-text-3); }
.chead-state.is-live {
  color: var(--dcdr-accent-soft);
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}
.chead-state.is-live::before { background: var(--dcdr-accent); box-shadow: 0 0 0 3px var(--dcdr-accent-wash); }
.chead-tag {
  flex: none;
  display: inline-flex;
  align-items: center;
  height: 22px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  white-space: nowrap;
}
.chead-acts { margin-left: auto; display: flex; align-items: center; gap: 8px; flex: none; }
.chead-model {
  display: inline-flex;
  align-items: center;
  height: 24px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  white-space: nowrap;
}
.chead-icon {
  width: 30px; height: 30px; display: grid; place-items: center;
  border: 1px solid transparent; border-radius: 8px; background: transparent;
  color: var(--dcdr-text-3); cursor: pointer;
  transition: background var(--dcdr-dur) var(--dcdr-ease), color var(--dcdr-dur) var(--dcdr-ease);
}
.chead-icon:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.chead-icon:active { transform: scale(0.94); }
.chead-icon svg { width: 16px; height: 16px; }
.chead-more { margin-left: 0; }

/* ≤1240px 面板转抽屉，上下文开关必须保留；侧栏按钮只在窄屏出现 */
.chead__menu { display: none; }
@media (max-width: 960px) { .chead__menu { display: grid; } }

@media (max-width: 860px) {
  .chead-model { display: none; }
}

@media (max-width: 768px) {
  .chead { padding: 0 14px; gap: 8px; }
  .chead-tag { display: none; }
  .chead-title { max-width: 52vw; }
}
/* min-height: 0 让消息区能在 flex 布局里真正收缩: 输入框长高时该被压缩的是消息区(它自己会滚动),
   而不是输入区 —— 否则长输入会被父容器的 overflow:hidden 直接裁掉 */
.messages-wrap { position: relative; flex: 1 1 0; min-height: 0; display: flex; }
.messages { flex: 1 1 0; min-height: 0; overflow-y: auto; scrollbar-gutter: stable; padding: 24px 32px; display: flex; flex-direction: column; }
.turn { width: 100%; }
.messages::-webkit-scrollbar { width: 6px; }
.messages::-webkit-scrollbar-thumb { background: var(--dcdr-bg); border-radius: 6px; }

/* 回到最新对话: 圆形悬浮按钮, 水平居中贴消息区底部(左右各留白, 不挡正文两侧) */
.to-bottom {
  position: absolute; left: 50%; bottom: 18px; z-index: 7; transform: translateX(-50%);
  /* 居中与 hover 位移共用 transform: 位移一律写在 translateX(-50%) 之后, 否则居中会失效 */
  width: 34px; height: 34px; padding: 0; display: inline-flex; align-items: center; justify-content: center;
  border-radius: 50%; border: 1px solid var(--dcdr-border-strong);
  background: var(--dcdr-surface); color: var(--dcdr-text-2); box-shadow: var(--dcdr-shadow-card);
  cursor: pointer; transition: color 0.15s ease, border-color 0.15s ease, transform 0.15s ease;
}
.to-bottom:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); transform: translateX(-50%) translateY(-1px); }
.to-bottom:active { transform: translateX(-50%) translateY(0) scale(0.96); }
.to-bottom svg { width: 16px; height: 16px; }
.to-bottom-enter-active, .to-bottom-leave-active { transition: opacity 0.15s ease, transform 0.15s ease; }
.to-bottom-enter-from, .to-bottom-leave-to { opacity: 0; transform: translateX(-50%) translateY(6px); }

/* 欢迎页 */
.welcome { text-align: center; padding-top: 84px; max-width: 620px; margin: 0 auto; }
.welcome-icon { width: 64px; height: 64px; border-radius: var(--dcdr-radius-card); object-fit: cover; margin-bottom: 18px; box-shadow: var(--dcdr-shadow-card), 0 0 0 1px var(--dcdr-border); }
.welcome h2 { font-size: var(--dcdr-fs-4xl); color: var(--dcdr-text-1); margin-bottom: 8px; font-weight: 700; letter-spacing: -0.2px; }
.welcome p { color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); margin-bottom: 28px; }

/* 快捷入口：线性图形 + 双行文案，不用 emoji —— emoji 在深色底上自带彩色描边，
   和整套 1.7px 线性图标不是一套语言，且各平台字形差异大。 */
.quick-actions { display: flex; gap: 8px; justify-content: center; flex-wrap: wrap; }
.quick-card {
  display: flex; align-items: center; gap: 8px; padding: 10px 12px; text-align: left;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  cursor: pointer; font-family: inherit; transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease;
}
.quick-card:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); transform: translateY(-1px); }
.quick-card:active { transform: translateY(0) scale(0.99); }
.quick-icon { width: 18px; height: 18px; flex: none; color: var(--dcdr-accent); }
.quick-text { display: flex; flex-direction: column; gap: 2px; }
.quick-text b { font-size: var(--dcdr-fs-sm); font-weight: 500; color: var(--dcdr-text-1); }
.quick-text i { font-size: var(--dcdr-fs-xs); font-style: normal; color: var(--dcdr-text-3); }
.welcome-hint { margin-top: 22px; font-size: var(--dcdr-fs-xs); letter-spacing: 0.02em; color: var(--dcdr-text-3); }

/* 提问卡片: 已并入消息正文列(由 MessageBubble 的插槽渲染), 只负责与上下文的间距 */
.ask-slot { margin: 4px 0 12px; }
.ask-slot :deep(.ask-card) { margin-left: 0; max-width: 100%; }

/* 流式期间的审批卡片: 与消息区同宽居中 —— 它要用户在流还没结束时就做决定 */
.approval-live { max-width: 844px; margin: 8px auto 0; padding: 0 4px; }


/* 续接块(提问已回答之后继续生成的这一条): 不重复头像, 与上一块贴紧 —— 视觉上是一轮回答的继续 */
.msg-item.msg-continuation { margin-top: -16px; }
.msg-item.msg-continuation .msg-content { padding-left: 54px; }

/* 流式输出项(复用消息项样式) */
.msg-item { display: flex; gap: 14px; margin-bottom: 28px; max-width: 900px; margin-left: auto; margin-right: auto; width: 100%; animation: fadeInUp 0.3s ease; }
@keyframes fadeInUp { from { opacity: 0; transform: translateY(10px); } to { opacity: 1; transform: translateY(0); } }
.msg-content { flex: 1; min-width: 0; }
.msg-role { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); margin-bottom: 6px; font-weight: 500; }
/* V4.0 批 5: 可视化组件容器(组件本体是 WidgetFrame 里的 sandbox iframe) */
.msg-widgets { display: flex; flex-direction: column; gap: 8px; margin: 8px 0; }
/* 思考: 由 ThinkingTrace 承载(思考文本 + 工具步骤同一条时间线) */
.msg-bubble { padding: 14px 18px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); font-size: var(--dcdr-fs-md); line-height: 1.8; box-shadow: var(--dcdr-shadow-xs); word-break: break-word; }
/* 代码块内的 <code> 让位给语法高亮(与 MessageBubble 一致) */
/* 宽表格横向滚动容器(与 MessageBubble 一致) */
/* 代码块: 语言标签 + 复制 / 运行预览 工具条(与 MessageBubble 内的历史消息保持一致) */
.msg-status { display: inline-flex; align-items: center; gap: 8px; padding: 8px 14px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-accent-wash); color: var(--dcdr-accent); font-size: var(--dcdr-fs-md); }
.msg-status .status-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--dcdr-accent); animation: statusPulse 1s ease-in-out infinite; }
@keyframes statusPulse { 0%, 100% { opacity: 0.3; transform: scale(0.8); } 50% { opacity: 1; transform: scale(1.2); } }
/* 联网搜索三步流水线面板 */
.search-pipeline { background: linear-gradient(135deg, var(--dcdr-surface) 0%, var(--dcdr-bg-subtle) 100%); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); padding: 14px 16px; margin-bottom: 4px; }
.pipeline-head { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; }
.pipeline-icon { width: 16px; height: 16px; flex: none; }
.pipeline-title { font-weight: 700; color: var(--dcdr-text-1); font-size: var(--dcdr-fs-md); }
.pipeline-done { margin-left: auto; font-size: var(--dcdr-fs-xs); color: var(--dcdr-success); background: #2e9e6b1a; padding: 2px 10px; border-radius: 20px; font-weight: 600; }
.pipeline-steps { display: flex; flex-direction: column; gap: 10px; }
.pstep { display: flex; gap: 12px; align-items: flex-start; opacity: 0.45; transition: 0.3s ease; transition-property: var(--dcdr-transition-props); }
.pstep.active, .pstep.done { opacity: 1; }
.pstep-no { flex-shrink: 0; width: 26px; height: 26px; border-radius: 50%; background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm); font-weight: 700; display: flex; align-items: center; justify-content: center; transition: 0.3s; transition-property: var(--dcdr-transition-props); }
.pstep.active .pstep-no { background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); box-shadow: 0 0 0 4px var(--dcdr-accent-wash); }
.pstep.done .pstep-no { background: linear-gradient(135deg, var(--dcdr-success) 0%, color-mix(in srgb, var(--dcdr-success) 70%, #000) 100%); }
.pstep-text { display: flex; flex-direction: column; line-height: 1.35; }
.pstep-text b { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.pstep-text i { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); font-style: normal; }
/* 思考中动画: 等待首个内容块期间显示(替代原先的单个闪烁光标)。
   三个圆点依次弹跳 + 文字渐变扫光, 让"模型正在工作"这件事在长时间准备阶段(记忆召回/检索/路由)可见 */
.msg-thinking { display: inline-flex; align-items: center; gap: 10px; padding: 10px 16px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-accent-wash); border: 1px solid var(--dcdr-accent-wash); }
.think-dots { display: inline-flex; gap: 4px; }
.think-dots i { width: 7px; height: 7px; border-radius: 50%; background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); animation: thinkBounce 1.2s ease-in-out infinite; }
.think-dots i:nth-child(2) { animation-delay: 0.15s; }
.think-dots i:nth-child(3) { animation-delay: 0.3s; }
@keyframes thinkBounce {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.35; }
  30% { transform: translateY(-5px); opacity: 1; }
}
.think-label { font-size: var(--dcdr-fs-sm); background: linear-gradient(90deg, #9aa7c2 0%, var(--dcdr-accent) 50%, #9aa7c2 100%); background-size: 200% 100%; -webkit-background-clip: text; background-clip: text; color: transparent; animation: thinkShimmer 2s linear infinite; }
@keyframes thinkShimmer {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}


/* 上下文警告 */
.context-warning { max-width: 900px; margin: 12px auto 0; display: flex; align-items: center; gap: 10px; padding: 12px 16px; background: linear-gradient(135deg, var(--dcdr-surface) 0%, var(--dcdr-surface) 100%); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); font-size: var(--dcdr-fs-sm); color: var(--dcdr-warning); animation: fadeInUp 0.3s ease; }
.context-warning .cw-icon { width: 15px; height: 15px; flex: none; }
.context-warning .cw-text { flex: 1; line-height: 1.5; }
.context-warning .cw-new { border: none; background: linear-gradient(135deg, var(--dcdr-warning) 0%, color-mix(in srgb, var(--dcdr-warning) 78%, #fff) 100%); color: #fff; padding: 6px 14px; border-radius: 8px; cursor: pointer; font-size: var(--dcdr-fs-sm); font-weight: 500; flex-shrink: 0; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.context-warning .cw-new:hover { box-shadow: 0 3px 10px rgba(250,140,22,0.35); }
.context-warning .cw-close { display: inline-flex; align-items: center; justify-content: center; width: 24px; height: 24px; border: none; background: transparent; color: var(--dcdr-warning); cursor: pointer; padding: 0; border-radius: 6px; flex-shrink: 0; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.context-warning .cw-close svg { width: 13px; height: 13px; }
.context-warning .cw-close:hover { background: var(--dcdr-bg-subtle); border-radius: 6px; }

/* ---------- 窄屏(≤768px): 侧栏改浮层抽屉(见 docs/frontend-optimization.md 第 8 项) ----------
   1240px 断点已隐藏右侧面板; 这里再处理侧栏与内边距。脚本侧: 窄屏默认收起侧栏, 选中会话后自动收回。 */
@media (max-width: 768px) {
  .messages { padding: 16px 14px; }
  .msg-image { max-width: 100%; }
}
</style>
