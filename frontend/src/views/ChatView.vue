<template>
  <div class="chat-mode">
    <aside class="sidebar" :class="{collapsed: sidebarCollapsed}">
      <!-- 会话导航栏: 标题 + 会话数 + 收起。原来这里只有一颗"新建对话"按钮,
           没有"这是哪"的标题, 也没有搜索入口 —— 会话一多只能靠滚动找。
           空间模式下不显示总数: 会话已经按空间分组、每组各带计数, 标题旁再来一个
           全局数字既和分组重复, 也答不上"这些对话分别在哪" -->
      <div class="sidebar-header">
        <span class="sidebar-title">{{ isAgent ? '空间' : '对话' }}</span>
        <span v-if="sessions.length && !isAgent" class="sidebar-count">{{ sessions.length }}</span>
        <!-- 空间主页(V4.0 批 3): 只读目录与产物。刻意不做成第四个一级导航 ——
             它回答的是"这个目录里有什么", 属于「空间」内部的一个视图 -->
        <button v-if="isAgent" class="collapse-btn home-btn" @click="openSpaceHomeFor(currentWorkspaceId || '')"
                title="空间主页（只读：目录 / 产物）" aria-label="空间主页（只读：目录 / 产物）">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 9.5 12 4l8 5.5V19H4z"/><path d="M9.5 19v-5h5v5"/>
          </svg>
        </button>
        <button class="collapse-btn" @click="sidebarCollapsed = true" title="收起侧边栏" aria-label="收起侧边栏">«</button>
      </div>
      <div class="sidebar-nav">
        <!-- 空间模式：这里建的是「空间」（对话的容器），不是在容器外建一条无主对话 ——
             新建对话的入口在各空间组头的 +。对话模式仍是原来的「新建对话」。 -->
        <button v-if="isAgent" class="new-btn" @click="createWsVisible = true">
          <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
          <span>新建空间</span>
        </button>
        <button v-else class="new-btn" @click="newSession">
          <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round"><path d="M12 5v14M5 12h14"/></svg>
          <span>新建对话</span>
        </button>
        <!-- Plan 模式(V4.0 批 3): 只有部署方开启时才出现 —— 关着却显示按钮,
             点一次报一次错, 用户会以为功能坏了 -->
        <button v-if="isAgent && planEnabled" class="new-btn plan-new-btn" @click="newPlanSession"
                title="先出计划，确认后再动手">
          <svg class="new-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M6 4.5h9.5L19 8v11.5H6z"/><path d="M9 9.5h6M9 12.5h6M9 15.5h3.5"/>
          </svg>
          <span>新建计划</span>
        </button>
        <label class="session-search">
          <svg class="search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"><circle cx="11" cy="11" r="6.4"/><path d="M16 16l4 4"/></svg>
          <input v-model="sessionQuery" type="text" placeholder="搜索会话" aria-label="搜索会话"
                 @keydown.esc="sessionQuery = ''" />
          <button v-if="sessionQuery" type="button" class="search-clear" title="清除" @click.prevent="sessionQuery = ''" aria-label="清除">×</button>
        </label>
      </div>
      <div class="session-list">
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
                      @click.stop="newSessionInGroup(g.workspace)">+</button>
              <button class="ws-group-act" type="button" title="空间设置" aria-label="空间设置"
                      @click.stop="openWorkspaceSettings(g.workspace)">⋯</button>
            </span>
          </div>
          <div v-else class="session-group">{{ g.label }}</div>
        <!-- 可键盘操作(第 20 项): Tab 聚焦, Enter / 空格切换; 编辑标题时让给输入框 -->
        <div v-for="s in visibleGroupItems(g)" :key="s.id" class="session-item" :class="{active: s.id===currentSessionId}"
             role="button" :tabindex="editingId === s.id ? -1 : 0" :aria-current="s.id===currentSessionId ? 'true' : undefined"
             @click="switchSession(s.id)" @keydown.enter.self.prevent="switchSession(s.id)" @keydown.space.self.prevent="switchSession(s.id)">
          <template v-if="editingId === s.id">
            <input class="rename-input" v-model="editText" v-focus
                   @click.stop @keyup.enter="saveRename(s.id)" @keyup.esc="cancelRename" @blur="saveRename(s.id)" />
          </template>
          <template v-else>
            <span class="session-title" :title="s.title">{{ s.title }}</span>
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
          <span v-if="sessionQuery">没有匹配「{{ sessionQuery }}」的会话</span>
          <span v-else-if="isAgent">还没有空间，点上方「新建空间」开始</span>
          <span v-else>还没有对话，点上方「新建对话」开始</span>
        </div>
      </div>
    </aside>
    <button v-if="sidebarCollapsed" class="sidebar-expand" @click="sidebarCollapsed = false" title="展开侧边栏" aria-label="展开侧边栏">»</button>

    <!-- 空间主页: 不绑会话也能看目录, 因此独立于当前会话; 只是"从当前会话的空间打开"省一步选择 -->
    <SpaceHomePanel
      v-if="isAgent"
      v-model:visible="spaceHomeVisible"
      :initial-workspace-id="spaceHomeTargetId || currentWorkspaceId || ''"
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
      :session-id="currentSessionId || ''"
      @edit-summary="openSummaryEditor"
      @clear-summary="onClearSummary"
      @open-compactions="openCompactions"
    />

    <!-- 摘要编辑弹窗(V3.4): 模型漏记约束时由用户直接补上 -->
    <el-dialog v-model="summaryEditing" title="编辑历史摘要" width="620px" append-to-body>
      <div class="summary-tip">
        这段文字会作为「更早对话的压缩记录」注入上下文（标注为背景资料，不是指令）。
        修改只影响下一轮之后发给模型的内容，不会改动对话原文。
      </div>
      <el-input v-model="summaryDraft" type="textarea" :rows="12" placeholder="摘要正文" />
      <template #footer>
        <el-button @click="summaryEditing = false">取消</el-button>
        <el-button type="primary" :loading="summarySaving" @click="saveSummary">保存</el-button>
      </template>
    </el-dialog>

    <!-- 压缩记录抽屉(V4.0): 排查"这个会话为什么突然忘事"的第一现场 ——
         只列本会话, 全局视图在运维台的「压缩记录」页 -->
    <el-drawer v-model="compactionsOpen" title="压缩记录 · 当前会话" size="540px" append-to-body>
      <div v-loading="compactionsLoading" class="cmp-wrap">
        <div v-for="r in compactions" :key="r.id" class="cmp-item">
          <div class="cmp-top">
            <span class="cmp-evt" :class="'evt-' + (r.eventType || '')">{{ r.eventLabel || r.eventType }}</span>
            <span class="cmp-time mono">{{ cmpTime(r.createdAt) }}</span>
          </div>
          <div class="cmp-meta mono">
            <span v-if="r.beforeTokens != null">
              约 {{ cmpTokens(r.beforeTokens) }} → {{ cmpTokens(r.afterTokens) }} token
            </span>
            <span v-if="r.summarizedCount != null">
              {{ r.summarizedCount }} 条 → 摘要 {{ r.summaryChars || 0 }} 字
            </span>
            <span v-if="r.keptCount != null">保留 {{ r.keptCount }} 条</span>
            <span v-if="r.durationMs">{{ cmpDur(r.durationMs) }}</span>
          </div>
          <p v-if="r.reason" class="cmp-reason">{{ r.reason }}</p>
        </div>
        <div v-if="!compactionsLoading && !compactions.length" class="cmp-empty">
          本会话还没有压缩记录<br />
          历史超过触发阈值并被压缩 / 降级时会生成一条
        </div>
      </div>
    </el-drawer>

    <!-- 图片预览弹窗 -->
    <ImagePreviewModal v-model:url="previewImageUrl" />

    <!-- 代码运行预览弹窗(沙箱 iframe) -->
    <CodePreviewModal
      v-model:visible="codePreview.visible"
      :code="codePreview.code"
      :lang="codePreview.lang"
    />
  </div>
</template>

<script setup>
import { ref, computed, defineAsyncComponent, onMounted, nextTick, watch, onUnmounted } from 'vue'
import {
  getSessions, createSession, getMessages, deleteMessages,
  streamChat, streamChatImage, stopChat,
  renameSession, deleteSession, uploadFile,
  setSessionKnowledgeBases,
  buildExportUrl, getKnowledgeBases, getAgents, getSkills, rewindSession, undoOperation,
  getContextUsage, getContextLimit, updateContextLimit,
  getSessionSummary, updateSessionSummary, clearSessionSummary,
  getContextCompactions,
  getInterjectCapability, interjectChat,
  extractMessage
} from '@/api'
import { ElMessageBox, ElMessage } from 'element-plus'
import logoUrl from '@/assets/dcdr-logo.png'
import MessageBubble from '@/components/MessageBubble.vue'
import ChatContextPanel from '@/components/ChatContextPanel.vue'
import ChatInputBox from '@/components/ChatInputBox.vue'
import ThinkingTrace from '@/components/ThinkingTrace.vue'
import WidgetFrame from '@/components/WidgetFrame.vue'
import AskUserCard from '@/components/AskUserCard.vue'
import ExecApprovalCard from '@/components/ExecApprovalCard.vue'
import { pendingApprovalsOf } from '@/utils/execApproval'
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
import { useSpaceHome } from '@/composables/useSpaceHome'
import ImagePreviewModal from '@/components/ImagePreviewModal.vue'
import CodePreviewModal from '@/components/CodePreviewModal.vue'
import QuestionNav from '@/components/QuestionNav.vue'
import { buildTraceSegments } from '@/utils/toolTrace'
import { stablePrefixLength } from '@/utils/streamMarkdown'
import { useMarkdown } from '@/composables/useMarkdown'
import { useCodeBlock } from '@/composables/useCodeBlock'
import { useAuthStore } from '@/stores/auth'
import { useModelStore } from '@/stores/model'

const { renderBubbleHtml } = useMarkdown()
// 流式正文实时渲染 Markdown(含引用角标), 与最终落库的 MessageBubble 完全一致
const renderStreamBubble = (text) => renderBubbleHtml(text, streamSources.value)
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
const vFocus = { mounted: (el) => el.focus() }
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
/**
 * 草稿(输入框内容)由 ChatInputBox 持有(第 15 项): 它一变化就要重渲染整棵消息列表,
 * 放在本组件里等于把拆分的收益又还回去。这里只留三个取用口。
 */
const getDraft = () => inputBoxRef.value?.getText() ?? ''
const setDraft = (text) => inputBoxRef.value?.setText(text)
const clearDraft = () => inputBoxRef.value?.clear()
/**
 * 本轮待回答的提问 {id, questions}。
 * <p>只在「收到 user_input_request → done」这段窗口里存在, 收尾时挂到 assistant 消息上后清空;
 * 不做持久化 —— 刷新后的卡片是从消息的 toolCalls 里还原出来的。
 */
const askRound = ref(null)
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
/** 插话请求在途（防连点：连点会往队列里塞两条一模一样的话） */
const interjecting = ref(false)
/** 空间主页（只读）的开关状态：同上，抽到 useSpaceHome 后这里只解构 */
const { spaceHomeVisible, currentWorkspaceId, onOpenSessionFromHome } =
  useSpaceHome(switchSession, sessions, currentSessionId)
/**
 * 空间主页的"从哪个空间打开"。
 * <p>侧栏组头的「⋯」可以直接打开某个空间的主页（不限于当前会话绑定的那个），
 * 所以入口要能把目标空间传进去；header 的按钮传空串，退回"当前会话的空间"。
 */
const spaceHomeTargetId = ref('')
function openSpaceHomeFor(workspaceId) {
  spaceHomeTargetId.value = workspaceId || ''
  settingsVisible.value = false
  spaceHomeVisible.value = true
}
/**
 * 当前会话的计划态。
 * <p>取自己加载的会话列表（DTO 带 planState），确认计划后列表会重新拉一次，确认条随之消失。
 */
const currentPlanState = computed(() =>
  sessions.value.find((s) => s.id === currentSessionId.value)?.planState || 'none')
/** 任务清单进度（V4.0 批 2）：状态与加载在 useTodoList，组件只消费 */
const { todos, loadTodos, resetTodos } = useTodoList(isAgent, currentSessionId)
const streaming = ref(false)
// 本轮是否以「请求失败」收尾: 只用于读屏播报的措辞, 不影响界面(见模板里的 role="status")
const streamFailed = ref(false)
// 方案 B: 流式输出归属会话隔离。streamSessionId 记录当前流式输出归属的会话。
// 由于同一时刻最多只有一个流式(send/sendImage 均有 streaming 互斥), 全局流式展示变量
// 即代表该唯一活跃流; 切换会话时仅通过 streamSessionId===currentSessionId 控制显示,
// 不中断流, 切回该会话时继续展示, onDone 时只把回答写入归属会话。
const streamSessionId = ref(null)
const interruptedRef = ref(false)
const streamContent = ref('')
/**
 * 流式正文的「渲染副本」。
 * <p>
 * 后端按 token 逐块下发, 而模板里是 `v-html` + 全量 markdown 重渲染 —— 每个 chunk 都重跑一遍
 * `md.render` 并整块替换 DOM, 长回复(几千字 / 多个代码块)时会明显掉帧, 滚动也跟着卡,
 * 体感上就像"后端很慢"。
 * <p>
 * 这里把「累积」和「渲染」解耦: streamContent 仍然每个 chunk 都累加(收尾/落库用的是它),
 * 只把重渲染压到约 12 次/秒。流结束时 watch 会立刻补最后一帧, 不会留下半截内容。
 */
const streamRenderContent = ref('')
let streamRenderTimer = 0
let streamRenderAt = 0
const STREAM_RENDER_INTERVAL = 80

watch(streamContent, (v) => {
  if (!v) {
    if (streamRenderTimer) { clearTimeout(streamRenderTimer); streamRenderTimer = 0 }
    streamRenderContent.value = ''
    return
  }
  const wait = STREAM_RENDER_INTERVAL - (Date.now() - streamRenderAt)
  // 首帧必须立即渲染: 容器由 v-if="streamContent" 控制, 晚一拍会出现空白气泡
  if (wait <= 0 || !streamRenderContent.value) {
    streamRenderAt = Date.now()
    streamRenderContent.value = v
    return
  }
  if (streamRenderTimer) return
  streamRenderTimer = setTimeout(() => {
    streamRenderTimer = 0
    streamRenderAt = Date.now()
    streamRenderContent.value = streamContent.value
  }, wait)
})
onUnmounted(() => { if (streamRenderTimer) clearTimeout(streamRenderTimer) })

/**
 * 流式正文的增量渲染(第 12 项)。
 * <p>
 * 上面那个节流只解决了"每秒重渲染多少次"(12 次/秒), 没解决"每次多重" —— 每帧仍然把
 * 全文喂给 markdown-it + 高亮, 回答越长单帧越慢, 总开销 O(n²)。
 * <p>
 * 这里把正文切成「已闭合的前缀 + 未完成的尾巴」: 前缀渲染一次缓存成 HTML, 之后每帧只
 * 渲染尾巴再拼起来。切分点由 utils/streamMarkdown 给出(空行, 且不在代码块 / 公式 / 列表续行上)。
 * 流结束后落库消息会由 MessageBubble 整篇重渲染, 所以切分只是渲染优化, 不影响最终展示。
 */
let streamCache = { len: 0, html: '', sources: null }
const streamHtml = computed(() => {
  const text = streamRenderContent.value
  if (!text) {
    streamCache = { len: 0, html: '', sources: null }
    return ''
  }
  // 来源变化(引用角标的 href)或文本回退(新一轮回答)时, 前缀缓存必须作废
  if (streamCache.sources !== streamSources.value || streamCache.len > text.length) {
    streamCache = { len: 0, html: '', sources: streamSources.value }
  }
  const cut = stablePrefixLength(text)
  if (cut > streamCache.len) {
    streamCache = { ...streamCache, len: cut, html: renderStreamBubble(text.slice(0, cut)) }
  }
  const tail = text.slice(streamCache.len)
  return streamCache.html + (tail ? renderStreamBubble(tail) : '')
})
const reasoningContent = ref('')
const streamImages = ref([])
/**
 * 本轮收到的可视化组件（V4.0 批 5，后端已清洗）。
 * <p>凭什么单独存一份：{@code widget} 块不属于正文也不属于工具面板 ——
 * 它要长在回答里，且刷新后由 MessageBubble 从 toolInvocations 重建（见 utils/widget.js）。
 * 这条 ref 只在"这一刻"有用，收尾时随消息落到本地 messages 上。
 */
const streamWidgets = ref([])
const statusHint = ref('')
// 思考中计时(秒): 等待首个内容块期间显示。准备阶段(记忆召回/知识库检索/图片识别/路由)可能持续十几秒,
// 实测路由单次可达 17~22s —— 有秒数用户才能确认"仍在工作"而不是卡死。
const thinkSeconds = ref(0)
let thinkTimer = null
watch(streaming, (active) => {
  if (thinkTimer) { clearInterval(thinkTimer); thinkTimer = null }
  thinkSeconds.value = 0
  if (active) {
    thinkTimer = setInterval(() => { thinkSeconds.value += 1 }, 1000)
  }
})
onUnmounted(() => {
  if (thinkTimer) clearInterval(thinkTimer)
})
// 联网搜索三步流水线状态: null 表示非搜索; {stage:1|2|3, done:bool}
const pipeline = ref(null)
const streamSources = ref([])
// ===== 思考流(trace) =====
/**
 * 本轮的时间线段落: {kind:'reason', text} / {kind:'tool', ...} / {kind:'note', text}。
 * <p>为什么要合并成一条数组: 后端把思考 token 与 tool_call 当作两类独立事件下发,
 * 分别塞进两个 ref 就只能渲染成"思考面板 + 工具面板"两块, 读到的顺序变成
 * "所有想法 → 所有工具"。按到达顺序落到同一条数组里, 才是模型真实的"想了→做了→又想了"。
 */
const streamTrace = ref([])
/** 本轮工具调用清单(供落库与刷新后对齐): 从时间线里派生, 不再单独维护一份 */
const streamToolInvocations = computed(() =>
  streamTrace.value.filter(s => s.kind === 'tool')
    .map(s => ({ name: s.name, id: s.id, arguments: s.args })))
/** 工具执行中的实时提示会重复描述正在跑的那一步, 交给时间线自己的行状态就够了 */
const traceLiveNote = computed(() => (/^正在调用工具/.test(statusHint.value) ? '' : statusHint.value))

/** 追加思考文本: 同一次推理是逐 token 到达的, 必须追加到最后一段而不是每 token 新起一段 */
function appendReasoning(text) {
  if (!text) return
  const last = streamTrace.value[streamTrace.value.length - 1]
  if (last && last.kind === 'reason') last.text += text
  else streamTrace.value.push({ kind: 'reason', text })
}

/** 工具开始执行: 先入时间线并标记 running, 结果到达时原地翻成 done/error */
function beginToolStep(call) {
  streamTrace.value.push({
    kind: 'tool',
    name: call.tool,
    id: call.id,
    args: call.args,
    result: '',
    status: 'running',
    startedAt: Date.now(),
    ms: null
  })
}

/**
 * 工具执行结束。
 * <p>优先按后端下发的 tool_call_id 精确配对 —— 同一批里两个同名工具时，按名字回配会串位。
 * 老分块没有 id 时退回按工具名倒序找"仍在运行"的最后一步（串行执行时先入的必先出）。
 */
function finishToolStep(chunk) {
  const steps = streamTrace.value
  const result = chunk.result
  let idx = -1
  if (chunk.id) {
    idx = steps.findIndex(s => s.kind === 'tool' && s.id === chunk.id && s.status === 'running')
  }
  if (idx < 0) {
    for (let i = steps.length - 1; i >= 0; i--) {
      const s = steps[i]
      if (s.kind !== 'tool' || s.name !== chunk.tool || s.status !== 'running') continue
      idx = i
      break
    }
  }
  if (idx < 0) return
  const s = steps[idx]
  s.status = String(result || '').includes('工具执行失败') ? 'error' : 'done'
  s.result = result || ''
  s.ms = Date.now() - (s.startedAt || Date.now())
}

/** 出错收尾: 仍在 running 的步骤不会再有结果, 标成失败, 避免时间线上永远转圈 */
function failRunningTools() {
  streamTrace.value.forEach(s => { if (s.kind === 'tool' && s.status === 'running') s.status = 'error' })
}
const msgBox = ref(null)
/** 消息区外层(含右侧导航带), 用来判断"还有没有地方放导航" */
const msgWrap = ref(null)
/**
 * 消息区纵向滚动条的实际占位宽度(实测, 不猜值)。
 * 消息区有滚动条、底部输入区没有: 不把这个宽度补给输入区, 输入框右边缘就会比气泡多出这一条,
 * 左侧却仍对齐 —— 看上去就是"输入框和对话没对齐"。写到 --chat-scrollbar-w 交给 CSS。
 */
const scrollbarW = ref(0)
function measureScrollbar() {
  const el = msgBox.value
  if (!el) return
  scrollbarW.value = Math.max(0, el.offsetWidth - el.clientWidth)
}
/** 是否贴在底部: 只决定流式新内容要不要自动跟随(按钮的显示条件另算, 见 latestTurnBelow) */
const nearBottom = ref(true)
/** 距底部多少像素以内算"在底部": 留一点余量, 轻微滚动不算离开 */
const BOTTOM_THRESHOLD = 120
const editingId = ref(null)
const editText = ref('')
const contextWarning = ref(null)
const lastTokenUsage = ref(null)
const lastDurationMs = ref(null)

// ===== 上下文占用 (V3.4) =====
/** 最近一轮的分段占用(后端算, 结构见 dto.ContextUsage) */
const contextUsage = ref(null)
/** 总上下文设置: 生效值 / 个人值 / 部署默认 / 允许范围 / 是否可改 */
const contextLimitView = ref(null)
const contextLimitSaving = ref(false)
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
/** 当前会话的压缩摘要(available=false 表示还没压缩过) */
const summaryView = ref(null)
const summaryEditing = ref(false)
const summaryDraft = ref('')
const summarySaving = ref(false)
/** 卡片里只露前 120 字: 摘要动辄上千字, 全铺开会把右侧面板顶满 */
const summarySnippet = computed(() => {
  const t = summaryView.value?.text || ''
  return t.length > 120 ? t.slice(0, 120) + '…' : t
})

// ===== 压缩记录 (V4.0) =====
/** 当前会话的压缩事件; 打开抽屉时才拉取, 不跟着每轮对话刷新 */
const compactions = ref([])
const compactionsOpen = ref(false)
const compactionsLoading = ref(false)

/**
 * 打开压缩记录抽屉。
 * <p>回填前校验「回来时当前会话没变」: 与 loadSummary 同一个理由 ——
 * 快速连点两个会话时, 先发的请求可能后到, 把 A 的事件写到 B 的面板上。
 */
async function openCompactions() {
  const id = currentSessionId.value
  if (!id) return
  compactionsOpen.value = true
  compactionsLoading.value = true
  compactions.value = []
  try {
    const data = await getContextCompactions({ sessionId: id, size: 30 })
    if (currentSessionId.value !== id) return
    compactions.value = data.content || []
  } catch (e) {
    ElMessage.error(e?.message || '加载压缩记录失败')
  } finally {
    compactionsLoading.value = false
  }
}

/** 抽屉里的三个展示格式: 时间去掉 T、token 用 k 缩写、耗时 ms/s 自适应 */
function cmpTime(s) {
  return s ? String(s).replace('T', ' ').slice(0, 19) : '—'
}
function cmpTokens(n) {
  const v = Number(n) || 0
  return v >= 1000 ? (v / 1000).toFixed(1) + 'k' : String(v)
}
function cmpDur(ms) {
  const v = Number(ms) || 0
  return v >= 1000 ? (v / 1000).toFixed(1) + 's' : v + 'ms'
}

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

/* 右侧上下文面板：全部读真实状态，不造数据 */
const panelOpen = ref(true)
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

function openSummaryEditor() {
  summaryDraft.value = summaryView.value?.text || ''
  summaryEditing.value = true
}

async function saveSummary() {
  const id = currentSessionId.value
  if (!id || summarySaving.value) return
  summarySaving.value = true
  try {
    summaryView.value = await updateSessionSummary(id, summaryDraft.value)
    summaryEditing.value = false
    ElMessage.success('摘要已更新，下一轮对话生效')
  } catch (e) {
    ElMessage.error(e?.message || '保存失败')
  } finally {
    summarySaving.value = false
  }
}

/**
 * 清除摘要。这是摘要失准(漏记约束、混进错误结论)时的唯一出口:
 * 清掉之后下一轮若仍超预算, 会从完整原文重新压一份, 而不是在这份错的基础上继续滚。
 */
async function onClearSummary() {
  const id = currentSessionId.value
  if (!id) return
  try {
    await ElMessageBox.confirm(
      '清除后，下一轮对话会从完整原文重新压缩（原文一直保留，不会丢）。继续吗？',
      '清除历史摘要', { type: 'warning', confirmButtonText: '清除', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  try {
    await clearSessionSummary(id)
    ElMessage.success('摘要已清除，下一轮将重新压缩')
    loadSummary(id)
  } catch (e) {
    ElMessage.error(e?.message || '清除失败')
  }
}

/* ---------- 上下文占用 (V3.4) ---------- */

/**
 * 读某个会话的占用快照。
 * <p>
 * 切会话必须重读: 圆环展示的是"这个会话上一轮用了多少", 不重读就会把上一个会话的数字带过来,
 * 用户会以为"我刚开的新会话就已经用了 60%"。
 * <p>回填前同样校验归属, 理由见 loadSummary。
 */
async function loadContextUsage(sessionId) {
  if (!sessionId) { contextUsage.value = null; return }
  try {
    const usage = await getContextUsage(sessionId)
    if (currentSessionId.value !== sessionId) return
    contextUsage.value = usage
  } catch (e) {
    console.error('加载上下文占用失败', e)
    if (currentSessionId.value === sessionId) contextUsage.value = null
  }
}

/**
 * 拉取上下文长度的生效值。
 * <p>带上当前模型: 后端按"模型声明 → 用户设置 → 部署默认"解析, 模型声明了窗口时它就是唯一真值。
 * 拿到后立刻重算百分比 —— 换模型/改设置都只影响分母, 等下一轮对话才更新会让人以为没生效。
 */
async function loadContextLimit() {
  try {
    contextLimitView.value = await getContextLimit(props.currentModel)
    applyLimitToUsage()
  } catch (e) {
    console.error('加载总上下文设置失败', e)
  }
}

/** 换模型 = 换窗口: 上下文长度是模型层级, 分母必须跟着变 */
watch(() => props.currentModel, () => { loadContextLimit() })

/**
 * 修改总上下文(分母)。null = 恢复默认。
 * <p>
 * 返回的视图带新的生效值, 直接替换; 圈上的百分比必须<b>就地按新分母重算</b> ——
 * 否则用户改完设置要等下一轮对话才看到变化, 会以为"没生效"。
 */
async function onUpdateContextLimit(limit) {
  if (contextLimitSaving.value) return
  contextLimitSaving.value = true
  try {
    contextLimitView.value = await updateContextLimit(limit, props.currentModel)
    applyLimitToUsage()
    // 提示语带上具体档位(与 WorkBuddy 的「上下文长度已切换至 {value}」同一口径):
    // 只回一句"已更新"的话, 用户仍要自己回头去确认到底切到了哪一档
    const label = contextLimitView.value?.options?.find((o) => (o.value ?? '') === (limit ?? ''))?.label
    ElMessage.success(label ? `上下文长度已切换至 ${label}` : '上下文长度已更新')
  } catch (e) {
    ElMessage.error(e?.message || '设置失败')
  } finally {
    contextLimitSaving.value = false
  }
}

/** 分母变了 → 重算总百分比; 各分段的占比以"已用总量"为分母, 不受影响 */
function applyLimitToUsage() {
  const u = contextUsage.value
  const limit = contextLimitView.value?.limit
  if (!u || !limit) return
  u.limitTokens = limit
  u.percent = Math.round((u.totalTokens * 100 / limit) * 10) / 10
}

function isImage(file) {
  return file.file.type.startsWith('image/')
}

/**
 * 会话列表只取 source=user(用户自己开的对话)。
 * <p>
 * V4.0 起定时任务 / 工作流自动执行产生的会话会被后端排除 —— 它们归到
 * 「自动化 → 任务对话」, 这样侧边栏里每条都是"我聊过的", 不用再从一堆
 * "定时任务 · xxx"里翻自己的会话。显式传 user 而不是依赖后端默认值,
 * 是为了让这里出现"要不要改取哪些来源"的意图变得可见。
 */
/* ---------- 会话导航栏: 搜索 + 按时间分组 ---------- */

/**
 * 会话搜索词。
 * <p>只过滤左侧列表，不影响消息内容 —— 全文检索需要后端支持，
 * 这里对应的是"我记得那条对话标题里有什么"这个更常见的场景。
 */
const sessionQuery = ref('')

const filteredSessions = computed(() => {
  const q = sessionQuery.value.trim().toLowerCase()
  if (!q) return sessions.value
  return sessions.value.filter((s) => (s.title || '').toLowerCase().includes(q))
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
  if (isAgent.value) {
    const buckets = new Map()
    for (const s of filteredSessions.value) {
      const key = s.workspaceId || 'unbound'
      if (!buckets.has(key)) buckets.set(key, [])
      buckets.get(key).push(s)
    }
    const groups = []
    for (const w of workspaces.value) {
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
    return sessionQuery.value.trim() ? groups.filter((g) => g.items.length) : groups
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
  if (editingId.value) return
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
 * 撤回(V3.3 F-49): 撤回该用户消息及其之后的一切。
 * 文件会按变更日志回滚到该轮之前, 消息一并截断;
 * 撤回前被外部改过的文件会被后端跳过并在提示里说明, 不会覆盖用户手改。
 */
async function onRewind(msg) {
  const sessionId = currentSessionId.value
  if (!sessionId || !msg?.id) return
  try {
    await ElMessageBox.confirm(
      '将撤回这条消息之后的所有对话, 并把这一轮产生的文件改动一起回滚（改动会先进回收区，可再恢复）。继续吗？',
      '撤回此轮', { type: 'warning', confirmButtonText: '撤回', cancelButtonText: '取消' }
    )
  } catch (e) {
    return
  }
  try {
    const rep = await rewindSession(sessionId, msg.id, 'ALL')
    const parts = [
      `回滚 ${rep?.reverted?.length || 0} 个文件`,
      `删除 ${rep?.messagesDeleted || 0} 条消息`
    ]
    // 记忆必须一起退, 否则撤完之后模型下一轮还能"记得"这段对话 —— 用户会直接感到没撤干净
    if (rep?.memoriesArchived) parts.push(`归档 ${rep.memoriesArchived} 条记忆`)
    if (rep?.skipped?.length) parts.push(`跳过 ${rep.skipped.length} 个（撤回前被外部修改）`)
    ElMessage.success(parts.join('，'))
    messages.value = await getMessages(sessionId)
  } catch (e) {
    ElMessage.error(e?.message || '撤回失败')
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
  const s = sessions.value.find(x => x.id === id)
  if (s && s.title === title) return
  await renameSession(id, title)
  await loadSessions()
}

async function removeSession(s) {
  if (streaming.value && s.id === currentSessionId.value) return
  try {
    await ElMessageBox.confirm(
      `确定删除对话「${s.title}」吗？此操作不可恢复。`,
      '删除对话',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消', confirmButtonClass: 'el-button--danger' }
    )
  } catch { return }
  await deleteSession(s.id)
  sessions.value = sessions.value.filter(x => x.id !== s.id)
  if (s.id === currentSessionId.value) {
    currentSessionId.value = null
    messages.value = []
    contextWarning.value = null
  }
  ElMessage.success('已删除')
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

/**
 * 接一条「续跑流」（V4.0 批 3）。
 *
 * <p>审批恢复与计划确认返回的是<b>同一种块协议</b>，差别只有入口地址与首句提示，因此共用一份：
 * 复制两份的代价是"改了恢复的收尾、忘了计划的"，表现为一个入口刷新后消息对得上、另一个对不上。
 * <p>这里只处理"续跑之后会出现"的几类块（正文 / 工具 / 再挂起 / 错误）；收尾直接以后端历史为准
 * （{@code getMessages}）—— 这两轮的消息形状（assistant + 工具结果）本地拼不齐。
 *
 * @param {string} sid     归属会话
 * @param {string} hint    首个状态提示
 * @param {(onChunk, onDone, onError) => Promise} start 发起请求
 * @param {string} failText 连接失败时的提示
 */
async function runContinuation(sid, hint, start, failText) {
  streaming.value = true
  streamFailed.value = false
  streamSessionId.value = sid
  streamContent.value = ''
  reasoningContent.value = ''
  streamImages.value = []
  streamWidgets.value = []
  streamSources.value = []
  streamTrace.value = []
  statusHint.value = hint
  pipeline.value = null
  interruptedRef.value = false
  forceScrollBottom()
  await start(
    (chunk) => {
      if (chunk.type === 'status') { statusHint.value = chunk.message || ''; scrollBottom(); return }
      if (chunk.type === 'error') { streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
      if (chunk.type === 'tool_call') { beginToolStep(chunk); statusHint.value = `正在调用工具：${chunk.tool || ''}…`; scrollBottom(); return }
      if (chunk.type === 'tool_result') {
        statusHint.value = ''
        finishToolStep(chunk)
        if (chunk.tool === 'todo_write') loadTodos()
        scrollBottom()
        return
      }
      if (chunk.type === 'exec_approval_request') {
        // 续跑里模型又发起了一条需要确认的命令: 同一个通道再挂起一次
        statusHint.value = ''
        approvalRound.value = chunk.execApprovals || []
        return
      }
      if (chunk.type === 'done') {
        statusHint.value = ''
        pipeline.value = null
        lastTokenUsage.value = chunk.tokenUsage?.total ?? null
        lastDurationMs.value = chunk.durationMs ?? null
        return
      }
      if (chunk.type !== 'chunk') return
      statusHint.value = ''
      if (chunk.reasoningContent) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent) }
      if (chunk.content) streamContent.value += chunk.content
      scrollBottom()
    },
    async () => {
      const stillOnOwnerSession = streamSessionId.value === currentSessionId.value
      streamContent.value = ''
      reasoningContent.value = ''
      streamImages.value = []
      streamWidgets.value = []
      streamTrace.value = []
      statusHint.value = ''
      pipeline.value = null
      streamSessionId.value = null
      streaming.value = false
      approvalBusy.value = false
      clearRound()
      // 以后端历史为准: 这一轮真正落库的是 assistant(工具往返) + 工具结果,
      // 恢复后紧接着的生成也可能又挂起了另一条命令
      if (stillOnOwnerSession) {
        try { messages.value = await getMessages(sid) } catch (e) { /* 保持现有列表 */ }
      }
      await loadPendingApprovals(sid)
      loadSessions()
      loadTodos()
      inputBoxRef.value?.refreshPanels()
      scrollBottom()
    },
    (e) => {
      // 连接异常也要复位: 否则发送按钮会一直卡在"取消"
      statusHint.value = ''
      streaming.value = false
      streamFailed.value = true
      streamSessionId.value = null
      streamContent.value = ''
      approvalBusy.value = false
      ElMessage.error(e?.message || failText)
      loadPendingApprovals(sid)
    }
  )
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
/** 回合 key → DOM 元素, 供导航跳转与"当前在哪一条"的判断 */
const rowEls = new Map()
function setRowEl(key, el) {
  if (el) rowEls.set(key, el)
  else rowEls.delete(key)
}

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

/** 当前所处的问题下标（按"哪一条已经滚过视口上沿"算） */
const navActive = ref(0)
/** 消息区宽度：窄了就不显示导航 —— 宁可少一个便利功能，也不能压住正文 */
const navRoom = ref(0)
/** 是否被"钉住"（用户点了图标）。悬浮展开是临时态，由组件自己管理，不落在这里 */
const navPinned = ref(false)
/** 有没有条件放这个导航（问题够多 + 宽度够） */
const navVisible = computed(() => navItems.value.length > 1 && navRoom.value >= 760)

// 窗口变窄 / 切到短会话时取消钉住, 避免"钉着一个已不存在的面板"这种状态残留
watch(navVisible, (v) => { if (!v) navPinned.value = false })

let navScrollRaf = 0
function onMessagesScroll() {
  if (navScrollRaf) return
  navScrollRaf = requestAnimationFrame(() => {
    navScrollRaf = 0
    nearBottom.value = isNearBottom()
    syncLatestTurnBelow()
    syncNavActive()
  })
}

function syncNavActive() {
  const box = msgBox.value
  if (!box) return
  // 视口上沿往下 80px: 刚滚过去的那条就算"当前", 而不是要求它正好在最顶上
  const line = box.getBoundingClientRect().top + 80
  let idx = 0
  navItems.value.forEach((item, i) => {
    const el = rowEls.get(item.key)
    if (el && el.getBoundingClientRect().top <= line) idx = i
  })
  navActive.value = idx
}

function jumpTo(item) {
  const el = rowEls.get(item.key)
  if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

let navObserver = null
onMounted(() => {
  // 消息区的 scrollbar-gutter 保证滚动条始终占位, 挂载后量一次就是稳定值
  nextTick(measureScrollbar)
  // 观察外层而不是消息区本身: 导航一出现就会改消息区的 padding-right,
  // 拿被改的那个元素的宽度做判断会形成"显示→变窄→隐藏→变宽"的抖动
  const el = msgWrap.value
  if (!el) return
  navRoom.value = el.clientWidth
  if (typeof ResizeObserver === 'undefined') return
  // 侧栏折叠/窗口缩放都会改变这块区域的宽度, 用观察者而不是只监听 window resize:
  // 侧栏宽度是过渡动画, window 不会触发事件
  navObserver = new ResizeObserver((entries) => {
    navRoom.value = entries[0]?.contentRect?.width || 0
  })
  navObserver.observe(el)
})
onUnmounted(() => { navObserver?.disconnect() })

// 消息增减(加载历史 / 新的一轮)后重算"当前问题"与"最新一轮是否在视口内"
watch(() => navItems.value.length, () => nextTick(syncNavActive))
watch(() => rows.value.length, () => nextTick(syncLatestTurnBelow))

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

/** 距底部是否在阈值内(轻微滚动不算离开) */
function isNearBottom() {
  const box = msgBox.value
  if (!box) return true
  return box.scrollHeight - box.scrollTop - box.clientHeight <= BOTTOM_THRESHOLD
}

/** 强制滚到底: 发送消息、切会话这类"用户明确要看最新内容"的场景用, 不受上滚影响 */
function forceScrollBottom() {
  nextTick(() => {
    const box = msgBox.value
    if (!box) return
    box.scrollTop = box.scrollHeight
    nearBottom.value = true
  })
}

/**
 * 流式跟随: 只在用户本来就贴着底部时才滚动。
 * <p>不能无条件滚: 用户上滚查看历史时, 每个 chunk 都把视口拽回底部, 等于永远看不完 ——
 * 那样"回到最新对话"按钮也几乎不会出现。
 */
function scrollBottom() {
  if (nearBottom.value) forceScrollBottom()
}

/** 最后一轮对话的 DOM 节点(与右侧问题导航共用同一份 rowEls) */
function latestTurnEl() {
  const last = rows.value[rows.value.length - 1]
  return last ? rowEls.get(last.key) : null
}

/** 最新一轮是否还整个在视口下方(用户正在看更早的消息) */
const latestTurnBelow = ref(false)

function syncLatestTurnBelow() {
  const box = msgBox.value
  const el = latestTurnEl()
  if (!box || !el) {
    latestTurnBelow.value = false
    return
  }
  const boxRect = box.getBoundingClientRect()
  const rect = el.getBoundingClientRect()
  // 只认"这一轮还没进入视口": 只要它的顶部已经出现在视口里, 用户就算"在最新对话处"——
  // 哪怕正在读这轮回答的后半段(开头被滚过去), 也不该弹"回到最新对话"。
  latestTurnBelow.value = rect.top > boxRect.bottom - 40
}

/** 有内容、且最新一轮还整个在视口下方时才显示按钮 */
const showScrollToBottom = computed(() =>
  latestTurnBelow.value && (messages.value.length > 0 || streaming.value))

/**
 * 回到最新一次对话: 滚到最后一轮的<b>顶部</b>, 不是回答结尾。
 * <p>滚动到底部只能看到最新回答的最后几行, 用户还得自己往回找这轮的提问与开头。
 */
function jumpToLatest() {
  const box = msgBox.value
  const el = latestTurnEl()
  if (!box || !el) { jumpToBottom(); return }
  // 先离开"贴底"状态: 否则紧接着到达的流式 chunk 会立刻把视口拽回底部, 这次跳转等于没做
  nearBottom.value = false
  const delta = el.getBoundingClientRect().top - box.getBoundingClientRect().top + box.scrollTop - 8
  box.scrollTo({ top: Math.max(0, delta), behavior: 'smooth' })
}

/** 兜底: 没有任何回合 DOM 时退回滚到底 */
function jumpToBottom() {
  const box = msgBox.value
  if (!box) return
  nearBottom.value = true
  box.scrollTo({ top: box.scrollHeight, behavior: 'smooth' })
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

/** 等这一轮真正结束（插话没排上时用来退化成普通发送；超时返回，不无限等） */
function waitStreamingEnd(timeoutMs = 5000) {
  if (!streaming.value) return Promise.resolve()
  return new Promise((resolve) => {
    const timer = setTimeout(done, timeoutMs)
    const stopWatch = watch(streaming, (v) => { if (!v) done() })
    function done() { clearTimeout(timer); stopWatch(); resolve() }
  })
}

/**
 * 流式中途插话（V4.0 批 5）。
 *
 * <p><b>不是"打断再重发"</b>：那等于把已经跑完的工具全部重跑一遍 ——
 * 文件被重复写、命令被重复执行、清单从头再来，用户看到的是"它怎么又开始了"。
 * 这里只把这句话排进当前回合的队列，后端在下一个轮次边界并入上下文。
 *
 * <p>插话后立刻乐观渲染到对话里：等 HTTP 回来再显示，用户会以为"没发出去"，
 * 然后按回车再发一遍 —— 队列里就有两句一样的话了。
 */
async function interject(text) {
  const content = (text || '').trim()
  if (!content || interjecting.value || !streaming.value) return
  // 插话只能补充文字: 附件要走上传 + 多模态那条链路, 不在本批范围内 ——
  // 静默丢掉用户选的文件比直接说"不行"更糟
  if (selectedFiles.value.length) {
    ElMessage.warning('插话只能补充文字；附件请等这一轮结束后再发')
    return
  }
  // 流可能属于另一个会话(方案 B: 切走不显示但仍在跑)。往那个回合排话没问题,
  // 但乐观渲染会落到当前这个会话的列表里 —— 所以只允许在归属会话内插话
  if (streamSessionId.value && streamSessionId.value !== currentSessionId.value) {
    ElMessage.warning('当前对话正在后台生成，请先切回它再插话')
    return
  }
  const sid = currentSessionId.value
  if (!sid) return

  const optimistic = { id: Date.now(), role: 'user', content, interjected: true }
  messages.value.push(optimistic)
  clearDraft()
  forceScrollBottom()
  interjecting.value = true
  try {
    const res = await interjectChat(sid, content)
    if (res && res.accepted === false) {
      // 这一轮刚好收尾了: 这句话还没进任何上下文 —— 退化成普通发送, 不能丢
      messages.value = messages.value.filter((m) => m !== optimistic)
      await waitStreamingEnd()
      setDraft(content)
      await send()
    }
  } catch (e) {
    messages.value = messages.value.filter((m) => m !== optimistic)
    setDraft(content)
    ElMessage.error('插话失败：' + (e?.message || '网络异常'))
  } finally {
    interjecting.value = false
  }
}

async function send(opts = {}) {
  const overrideImages = opts.images || null
  // opts.text: 点选项/跳过时由卡片直接给出文案, 不必先塞进输入框再读回来(会闪一下)
  const text = (opts.text != null ? String(opts.text) : getDraft()).trim()
  // 重新生成只重跑回答: 输入框里刚选的文件属于"下一条消息", 不能混进这一次请求
  const hasFiles = !opts.regenerate && selectedFiles.value.length > 0
  // V4.1 重新生成: 提问已经在库里, 本轮只是重跑回答 —— 不重复插入用户气泡, 也不动输入框里的草稿
  const regenerate = !!opts.regenerate

  // V4.0 批 5: 流式期间"再发一句"就是插话, 不是第二条收发路径 ——
  // 两条路径共用本函数, 差别只在"排队"还是"新起一轮"。
  // 带结构化载荷的(提问卡答复 / 命令审批 / 图片重试)不走插话: 那些必须作为独立请求进来
  // 才能与上一轮的 tool_call 配对, 排进队列只会让配对永远补不上。
  const structured = !!(opts.questionAnswer || opts.execApprovals || opts.execDenials
    || overrideImages || (opts.text != null))
  if (streaming.value) {
    if (!structured) await interject(text)
    return
  }

  // 只点了选项没打字也允许发送: questionAnswer 本身就是一条完整的回答
  if (!text && !hasFiles && !overrideImages && !opts.questionAnswer) return
  if (!ensureChatModel()) return
  contextWarning.value = null
  lastTokenUsage.value = null
  lastDurationMs.value = null

  if (!currentSessionId.value) await newSession()

  // 构建用户消息
  const userMsg = { id: Date.now(), role: 'user', content: text }

  // 处理文件上传
  if (hasFiles) {
    userMsg.images = []
    userMsg.videos = []

    for (const sf of selectedFiles.value) {
      try {
        if (!sf.uploaded) {
          const result = await uploadFile(sf.file)
          sf.uploaded = true
          sf.url = result.url || result
        }
        if (isImage(sf)) {
          userMsg.images.push({ url: sf.url, name: sf.file.name })
        } else {
          userMsg.videos.push({ url: sf.url, name: sf.file.name })
        }
      } catch (err) {
        console.error('文件上传失败:', err)
        ElMessage.error(`上传 ${sf.file.name} 失败`)
      }
    }
  } else if (overrideImages) {
    // 编辑/重试时复用已上传的图片(无需重新上传)
    userMsg.images = overrideImages.map(i => typeof i === 'string' ? { url: i, name: '' } : i)
    userMsg.videos = []
  }

  // 重新生成不插本地用户气泡: 那条提问本来就在列表里, 再 push 一次就又多出一份"用户说过的话"
  if (!regenerate) {
    messages.value.push(userMsg)
    clearDraft()
    selectedFiles.value = []
  }

  streaming.value = true
  streamFailed.value = false
  streamSessionId.value = currentSessionId.value  // 记录该流归属会话(方案 B: 切走不显示、返回继续)
  streamContent.value = ''
  reasoningContent.value = ''
  streamImages.value = []
  streamWidgets.value = []
  streamSources.value = []
  streamTrace.value = []
  statusHint.value = ''
  pipeline.value = null
  interruptedRef.value = false
  askRound.value = null
  clearRound()
  // 刚发出消息: 无论之前是否上滚, 都要立刻看到这一轮
  forceScrollBottom()

  await streamChat(
    {
      sessionId: currentSessionId.value,
      message: text,
      // V4.1: 只替换回答, 后端不再重复落库这条提问(否则每次重试库里多一条相同的用户消息)
      regenerate: regenerate || undefined,
      // 对提问卡片的回答: key=questionId, value=选中值列表。
      // 后端据此把答案补成那次 ask_user 调用的工具结果(见 ToolPairingRepair)。
      questionAnswer: opts.questionAnswer,
      // V4.0 批 2 命令审批: 用户点"允许/拒绝"时带回的凭证(哈希)。
      // 服务端只认它 —— 模型在回复里写一句"用户已批准"不算数。
      execApprovals: opts.execApprovals,
      execDenials: opts.execDenials,
      model: props.currentModel,
      images: (userMsg.images || []).map(i => i.url),
      webSearch: props.webSearch,
      thinkingEnabled: props.thinkingEnabled,
      // 档位只在开启思考时有意义(后端关闭优先), 但照原样发: 用户取消再打开不该丢选择
      thinkingEffort: thinkingEffort.value || undefined,
      // 总是传数组: 空数组 = 用户明确没挂库, 后端据此把会话的挂载一起清掉;
      // 传 undefined 会让后端"沿用会话里挂的", 用户清空后仍会被强制检索
      knowledgeBaseIds: selectedKbIds.value.slice(),
      // 手动指定的技能: 后端会直接把其正文注入本轮上下文(不再等模型调 skill_load)
      skillNames: selectedSkillNames.value.length > 0 ? selectedSkillNames.value.slice() : undefined,
      agentId: selectedAgentId.value || undefined
    },
    (chunk) => {
      if (chunk.type === 'status') {
        if (pipeline.value) {
          // 三步流水线: STEP1 检索 → STEP2 提取整理 → STEP3 整合生成
          if (chunk.message.includes('抓取相关页面')) pipeline.value.stage = 1
          else if (chunk.message.includes('合并去重')) pipeline.value.stage = 2
        } else {
          statusHint.value = chunk.message || ''
        }
        scrollBottom(); return
      }
      if (chunk.type === 'error') { statusHint.value = ''; pipeline.value = null; failRunningTools(); streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
      if (chunk.type === 'interrupted') { statusHint.value = ''; pipeline.value = null; failRunningTools(); interruptedRef.value = true; return }
      if (chunk.type === 'context_warning') { statusHint.value = ''; contextWarning.value = chunk.message || '对话已较长，建议开启新对话'; return }
      if (chunk.type === 'tool_call') {
        // 工具步骤直接进时间线: 边流边出现在思考里, 不必刷新页面等历史接口的聚合结果
        beginToolStep(chunk)
        if (chunk.tool === 'image_generation') {
          statusHint.value = '正在调用工具生成图片…'
        } else if (chunk.tool === 'web_search') {
          pipeline.value = { stage: 0, done: false }
        } else {
          statusHint.value = `正在调用工具：${chunk.tool || ''}…`
        }
        scrollBottom(); return
      }
      if (chunk.type === 'tool_result') {
        statusHint.value = ''
        finishToolStep(chunk)
        // 清单刚被模型改写: 立刻刷新进度条, 别等这一轮结束(用户正盯着"还剩几步")
        if (chunk.tool === 'todo_write') loadTodos()
        if (chunk.tool === 'web_search') {
          pipeline.value = pipeline.value || { stage: 0, done: false }
          pipeline.value.stage = 3
        }
        // 联网搜索等工具回传引用来源, 累计到本次会话
        // 注意: chunk.result 是喂给模型的检索上下文(含 [[n]] 标记的来源清单),
        // 不应拼进用户可见的正文 —— 来源已通过 sources 卡片单独渲染, 重复展示会一团乱
        if (chunk.sources && chunk.sources.length) {
          streamSources.value = streamSources.value.concat(chunk.sources)
          if (chunk.tool === 'web_search' && pipeline.value) pipeline.value.done = true
        }
        scrollBottom(); return
      }
      if (chunk.type === 'image') { statusHint.value = ''; streamImages.value.push(chunk.imageUrl); scrollBottom(); return }
      if (chunk.type === 'widget') {
        // V4.0 批 5: 后端已白名单清洗; 渲染侧(WidgetFrame)还会再洗一遍并套 sandbox iframe
        statusHint.value = ''
        if (chunk.widgetHtml) { streamWidgets.value.push(chunk.widgetHtml); scrollBottom() }
        return
      }
      if (chunk.type === 'user_input_request') {
        // 模型需要确认: 本轮到此结束(紧随其后的只有 done)。先记下来, 卡片在 onDone 里挂到消息上 ——
        // 挂在临时状态里刷新就没了, 挂在消息上才能回看。
        statusHint.value = ''
        askRound.value = { id: chunk.id, questions: chunk.questions || [] }
        return
      }
      if (chunk.type === 'exec_approval_request') {
        // 同一轮的多条命令已由后端合并: 这里只做展示, 不允许前端拆分后再逐条确认
        statusHint.value = ''
        approvalRound.value = chunk.execApprovals || []
        return
      }
      if (chunk.type === 'context_usage') {
        // 后端在调用模型前下发本轮占用明细。仅归属会话当前展示时更新 ——
        // 期间切走了的话, 这个数字属于另一个会话, 写进来会把当前会话的圆环带偏
        if (streamSessionId.value === currentSessionId.value) contextUsage.value = chunk.contextUsage || null
        return
      }
      if (chunk.type === 'done') {
        statusHint.value = ''
        pipeline.value = null
        // done 块可能携带最终的引用来源
        if (chunk.sources && chunk.sources.length) streamSources.value = streamSources.value.concat(chunk.sources)
        lastTokenUsage.value = chunk.tokenUsage?.total ?? null
        lastDurationMs.value = chunk.durationMs ?? null
        return
      }
      if (chunk.type !== 'chunk') return
      statusHint.value = ''
      const ok = (v) => v != null
      if (ok(chunk.reasoningContent)) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent); scrollBottom() }
      if (ok(chunk.content)) { streamContent.value += chunk.content; scrollBottom() }
    },
    () => {
      // 方案 B: 仅当当前展示的会话就是该流归属会话时, 才把回答写入本地 messages;
      // 若期间已切到其他会话, 不污染当前列表(返回归属会话时靠 getMessages 拉取后端已落库的完整回答)
      const stillOnOwnerSession = streamSessionId.value === currentSessionId.value
      // 本轮流式累积的工具调用清单, 随回答一起落到本地消息上(与后端 getMessages 的聚合结果结构一致)
      const roundInvocations = streamToolInvocations.value.slice()
      // 提问轮: 正文可能是空的(模型直接发工具调用), 也要落一条消息, 否则卡片挂不上去;
      // toolCalls 的形状必须和后端落库的那份一致, 刷新前后才渲染成同一种卡片。
      const asked = askRound.value
      const askToolCalls = asked
        ? [{ id: asked.id, name: 'ask_user', arguments: JSON.stringify({ questions: asked.questions }) }]
        : undefined
      // 只看组件也要落一条: 模型可能一句话不说直接调 show_widget, 不落消息它刷新就没了
      if (stillOnOwnerSession && (streamContent.value || reasoningContent.value
        || streamImages.value.length || streamWidgets.value.length || asked)) {
        messages.value.push({
          id: Date.now(),
          role: 'assistant',
          content: streamContent.value,
          reasoningContent: reasoningContent.value,
          images: streamImages.value.length ? streamImages.value.map(u => ({ url: u, name: '' })) : undefined,
          widgets: streamWidgets.value.length ? streamWidgets.value.slice() : undefined,
          sources: streamSources.value.length ? streamSources.value.slice() : undefined,
          toolInvocations: roundInvocations.length ? roundInvocations : undefined,
          toolCalls: askToolCalls,
          // 待审批命令随消息留在界面上; 刷新后由 pendingApprovalsOf 从工具结果重新推导
          pendingApprovals: approvalRound.value ? approvalRound.value.slice() : undefined,
          type: streamImages.value.length ? 'image' : 'text',
          interrupted: interruptedRef.value,
          tokenUsage: lastTokenUsage.value,
          durationMs: lastDurationMs.value
        })
      }
      askRound.value = null
      clearRound()
      approvalBusy.value = false
      streamContent.value = ''
      reasoningContent.value = ''
      streamImages.value = []
      streamWidgets.value = []
      streamTrace.value = []
      statusHint.value = ''
      pipeline.value = null
      streamSessionId.value = null
      streaming.value = false
      loadSessions()
      loadTodos()
      // resume 形态: 这一轮可能刚挂起了命令, 卡片要从后端表拿(流里的 approvalRound 收尾即清空)
      loadPendingApprovals()
      scrollBottom()
      // 模型这一轮可能刚改过文件 / 刚跑过命令, 两个面板的计数要跟着走,
      // 否则用户得手动点开面板才看到(命令输出尤其: 数字不变会让人以为没留存)
      inputBoxRef.value?.refreshPanels()
      // 压缩发生在准备阶段: 这一轮结束后摘要可能刚生成/刚更新, 面板要跟上
      if (currentSessionId.value) loadSummary(currentSessionId.value)
      // 将后端 seq 回写到本地消息, 以支持编辑/重试时按 seq 截断历史(同样仅在归属会话当前展示时)
      if (stillOnOwnerSession && currentSessionId.value) {
        getMessages(currentSessionId.value)
          .then(list => {
            if (!list?.length) return
            // 按顺序对齐回写, 不再要求"条数完全相等":
            // 空回答 / 中断时本地可能比后端少一条, 老写法会整段跳过 —— 用户消息因此永远拿不到 seq,
            // 重新生成时截断位置算错, 同一问题越点越多(见 BUGS.md)。
            // role 对不上就停: 说明本地与后端已错位, 后面的 seq 不可信, 宁可留着不写。
            const n = Math.min(list.length, messages.value.length)
            for (let i = 0; i < n; i++) {
              const local = messages.value[i]
              const remote = list[i]
              if (!local || !remote || local.role !== remote.role) break
              local.seq = remote.seq
              // 一并回写 sessionId / feedback: 回答反馈以 (sessionId, seq) 定位, 缺一则无法提交
              local.sessionId = remote.sessionId
              local.feedback = remote.feedback || undefined
              // 时间线(思考↔工具顺序): 流式 chunk 不带 trace, 本地这条消息一直缺它,
              // buildTraceSegments 因而退回"整段思考 + 全部工具"的旧排法 —— 与刷新后看到的不一致。
              // 后端随落库记好了 trace, 这里回写让"刚生成"和"刷新后"是同一条时间线。
              if (remote.trace?.length) local.trace = remote.trace
              // 后端聚合的工具调用清单作为兜底: 本地流式未累积到(如期间切换过会话)时补齐
              if (!local.toolInvocations && remote.toolInvocations?.length) {
                local.toolInvocations = remote.toolInvocations
              } else if (local.toolInvocations && remote.toolInvocations?.length) {
                // 补齐 opId: 流式事件里没有它, 只有后端从工具结果里提取后才带回来。
                // 不补的话刚跑完的这一轮看不到「撤销这次改动」, 得刷新页面才出现。
                const byId = new Map(remote.toolInvocations.filter(t => t.id).map(t => [t.id, t]))
                local.toolInvocations.forEach(t => {
                  const r = t.id ? byId.get(t.id) : null
                  if (r?.opId) t.opId = r.opId
                })
              }
            }
          })
          .catch(() => {})
      }
    },
    (e) => { streaming.value = false; streamFailed.value = true; streamSessionId.value = null; streamContent.value = ''; reasoningContent.value = ''; failRunningTools(); statusHint.value = ''; ElMessage.error('对话请求失败：' + (e?.message || '网络异常')) }
  )
}

/** 文生图(按钮触发): 将输入框内容作为提示词, 调用 /api/chat/image 即时生成图片 */
async function sendImage() {
  const text = getDraft().trim()
  if (!text) { ElMessage.warning('请先在输入框填写图片描述'); return }
  if (streaming.value) return
  contextWarning.value = null
  lastTokenUsage.value = null
  lastDurationMs.value = null
  if (!currentSessionId.value) await newSession()

  const userMsg = { id: Date.now(), role: 'user', content: text }
  messages.value.push(userMsg)
  clearDraft()
  selectedFiles.value = []

  streaming.value = true
  streamFailed.value = false
  streamSessionId.value = currentSessionId.value  // 记录该流归属会话(方案 B)
  streamContent.value = ''
  reasoningContent.value = ''
  streamImages.value = []
  streamWidgets.value = []
  streamTrace.value = []
  statusHint.value = '正在生成图片，请稍候…'
  interruptedRef.value = false
  // 同上: 刚发出生成请求, 立刻回到最新位置
  forceScrollBottom()

  await streamChatImage(
    { sessionId: currentSessionId.value, prompt: text },
    (chunk) => {
      if (chunk.type === 'status') {
        if (pipeline.value) {
          if (chunk.message.includes('抓取相关页面')) pipeline.value.stage = 1
          else if (chunk.message.includes('合并去重')) pipeline.value.stage = 2
        } else {
          statusHint.value = chunk.message || ''
        }
        scrollBottom(); return
      }
      if (chunk.type === 'tool_call') {
        beginToolStep(chunk)
        if (chunk.tool === 'image_generation') {
          statusHint.value = '正在生成图片…'
        } else if (chunk.tool === 'web_search') {
          pipeline.value = { stage: 0, done: false }
        } else {
          statusHint.value = `正在调用工具：${chunk.tool || ''}…`
        }
        scrollBottom(); return
      }
      if (chunk.type === 'tool_result') {
        statusHint.value = ''
        finishToolStep(chunk)
        if (chunk.tool === 'web_search') {
          pipeline.value = pipeline.value || { stage: 0, done: false }
          pipeline.value.stage = 3
          if (chunk.sources && chunk.sources.length) pipeline.value.done = true
        }
        // 文生图场景下的 tool_result 同样不拼正文(来源已由 sources 卡片展示)
        scrollBottom(); return
      }
      if (chunk.type === 'error') { statusHint.value = ''; streamContent.value += '\n[错误] ' + (chunk.message || ''); return }
      if (chunk.type === 'interrupted') { statusHint.value = ''; interruptedRef.value = true; return }
      if (chunk.type === 'context_warning') { statusHint.value = ''; contextWarning.value = chunk.message || ''; return }
      if (chunk.type === 'image') { statusHint.value = ''; streamImages.value.push(chunk.imageUrl); scrollBottom(); return }
      if (chunk.type === 'context_usage') {
        // 后端在调用模型前下发本轮占用明细。仅归属会话当前展示时更新 ——
        // 期间切走了的话, 这个数字属于另一个会话, 写进来会把当前会话的圆环带偏
        if (streamSessionId.value === currentSessionId.value) contextUsage.value = chunk.contextUsage || null
        return
      }
      if (chunk.type === 'done') {
        statusHint.value = ''
        lastTokenUsage.value = chunk.tokenUsage?.total ?? null
        lastDurationMs.value = chunk.durationMs ?? null
        return
      }
      if (chunk.type !== 'chunk') return
      statusHint.value = ''
      if (chunk.reasoningContent) { reasoningContent.value += chunk.reasoningContent; appendReasoning(chunk.reasoningContent); scrollBottom() }
      if (chunk.content) { streamContent.value += chunk.content; scrollBottom() }
    },
    () => {
      // 方案 B: 仅当当前展示会话是该流归属会话时才写入本地 messages
      const stillOnOwnerSession = streamSessionId.value === currentSessionId.value
      const roundInvocations = streamToolInvocations.value.slice()
      if (stillOnOwnerSession && (streamImages.value.length || streamContent.value || reasoningContent.value)) {
        messages.value.push({
          id: Date.now(),
          role: 'assistant',
          content: streamContent.value,
          reasoningContent: reasoningContent.value,
          images: streamImages.value.length ? streamImages.value.map(u => ({ url: u, name: '' })) : undefined,
          toolInvocations: roundInvocations.length ? roundInvocations : undefined,
          type: streamImages.value.length ? 'image' : 'text',
          interrupted: interruptedRef.value,
          tokenUsage: lastTokenUsage.value,
          durationMs: lastDurationMs.value
        })
      }
      streamContent.value = ''
      reasoningContent.value = ''
      streamImages.value = []
      statusHint.value = ''
      pipeline.value = null
      streamSessionId.value = null
      streaming.value = false
      loadSessions()
      loadTodos()
      scrollBottom()
      // 回写后端 seq, 支持编辑/重试时按 seq 截断历史(仅在归属会话当前展示时)
      if (stillOnOwnerSession && currentSessionId.value) {
        getMessages(currentSessionId.value)
          .then(list => {
            if (list && list.length === messages.value.length) {
              list.forEach((m, i) => {
                if (!messages.value[i]) return
                messages.value[i].seq = m.seq
                // 一并回写 sessionId / feedback: 回答反馈以 (sessionId, seq) 定位, 缺一则无法提交
                messages.value[i].sessionId = m.sessionId
                messages.value[i].feedback = m.feedback || undefined
                // 时间线(思考↔工具顺序): 流式 chunk 不带 trace, 本地这条消息一直缺它,
                // buildTraceSegments 因而退回"整段思考 + 全部工具"的旧排法 —— 与刷新后看到的不一致。
                // 后端随落库记好了 trace, 这里回写让"刚生成"和"刷新后"是同一条时间线。
                if (m.trace?.length) messages.value[i].trace = m.trace
                // 后端聚合的工具调用清单作为兜底: 本地流式未累积到(如期间切换过会话)时补齐
                if (!messages.value[i].toolInvocations && m.toolInvocations?.length) {
                  messages.value[i].toolInvocations = m.toolInvocations
                } else if (messages.value[i].toolInvocations && m.toolInvocations?.length) {
                  // 补齐 opId: 流式事件里没有它, 只有后端从工具结果里提取后才带回来。
                  // 不补的话刚跑完的这一轮看不到「撤销这次改动」, 得刷新页面才出现。
                  const byId = new Map(m.toolInvocations.filter(t => t.id).map(t => [t.id, t]))
                  messages.value[i].toolInvocations.forEach(t => {
                    const remote = t.id ? byId.get(t.id) : null
                    if (remote?.opId) t.opId = remote.opId
                  })
                }
              })
            }
          })
          .catch(() => {})
      }
    },
    (e) => { streaming.value = false; streamFailed.value = true; streamSessionId.value = null; streamContent.value = ''; reasoningContent.value = ''; streamImages.value = []; failRunningTools(); statusHint.value = ''; ElMessage.error('文生图请求失败：' + (e?.message || '网络异常')) }
  )
}

/** 中断当前会话(停止生成) */
function stop() {
  if (!streaming.value || !currentSessionId.value) return
  interruptedRef.value = true
  stopChat(currentSessionId.value)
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
  editingSeq.value = null
  editBuffer.value = ''
  // 截断该消息及其后的所有消息(本地)
  if (idx >= 0) messages.value = messages.value.slice(0, idx)
  setDraft(newContent)
  await send({ images: msg.images })
}

/**
 * 重新生成助手回答(V4.1): 只替换这条回答 —— 提问留在库里, 不再删了重发。
 * <p>删不掉就中止。旧的实现是"按提问的 seq 删一整段再重发", 一旦 seq 拿不到或删除失败,
 * 就变成只发不删: 同一问题每点一次多一份, 正是"重新生成后满屏重复"的成因。
 */
async function retry(msg) {
  const idx = messages.value.indexOf(msg)
  if (idx < 0 || streaming.value) return
  // 只允许最后一条回答: 中间轮次重新生成要把后面的对话整段截掉, 与主流产品语义不符
  if (idx !== messages.value.length - 1) {
    ElMessage.warning('只能重新生成最后一条回答')
    return
  }
  const userMsg = messages.value[idx - 1]
  if (!userMsg || userMsg.role !== 'user') return
  if (!userMsg.content && !userMsg.images?.length) return
  if (!ensureChatModel()) return
  if (msg.seq == null) {
    ElMessage.error('这条回答还没有落库序号，请刷新页面后再重新生成')
    return
  }
  try {
    // 只删这条回答及其后的工具往返; 提问与它之前的历史原样保留
    const rep = await deleteMessages(currentSessionId.value, msg.seq)
    if (!rep || rep.deleted === 0) throw new Error('没有删除任何历史消息')
  } catch (e) {
    ElMessage.error('重新生成失败：' + extractMessage(e))
    return
  }
  messages.value = messages.value.slice(0, idx)
  // 提问已在库里, 后端按 regenerate 跳过落库 —— 本地也不 push 第二条用户气泡
  await send({ text: userMsg.content, images: userMsg.images, regenerate: true })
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

/* 侧边栏 */
/* 侧栏折叠仍是 width 过渡(改 transform 需要重做整套布局)。重排开销用 contain 限制:
   侧栏内部布局与外部隔离, 消息区单独成一个布局边界, 折叠动画期间不会牵连对方的子树
   (见 docs/frontend-optimization.md 第 3 项) */
.sidebar { width: 240px; flex: none; contain: layout; background: var(--dcdr-surface-glass); -webkit-backdrop-filter: blur(14px); backdrop-filter: blur(14px); border-right: 1px solid var(--dcdr-border); display: flex; flex-direction: column; transition: width 0.25s ease; }
/* 侧栏内容固定 240px 宽: 折叠过程中只裁切, 不再每帧把会话标题重新折行 */
.sidebar > * { min-width: 240px; }
.sidebar.collapsed { width: 0; min-width: 0; border-right: none; overflow: hidden; }
.sidebar-header { display: flex; align-items: center; gap: 8px; padding: 14px 12px 6px; }
.sidebar-title { font-size: 13px; font-weight: 500; color: var(--dcdr-text-1); letter-spacing: 0.2px; }
/* 会话数: 只在有会话时出现, 用小圆角 pill —— 它是"这里还有多少东西"的量感, 不是标题的一部分 */
.sidebar-count { font-family: var(--dcdr-font-mono); font-size: 10px; line-height: 16px; padding: 0 6px; border-radius: 8px; color: var(--dcdr-text-3); background: var(--dcdr-hover); }
.sidebar-header .collapse-btn { margin-left: auto; }
/* 导航区: 新建 + 搜索。与下面的列表用一条分隔线切开, 滚动时标题与入口不会跟着走 */
.sidebar-nav { display: flex; flex-direction: column; gap: 8px; padding: 0 12px 10px; border-bottom: 1px solid var(--dcdr-border); }
.collapse-btn { flex: none; width: 26px; height: 26px; border: none; border-radius: 6px; background: transparent; color: var(--dcdr-text-3); cursor: pointer; font-size: 15px; line-height: 1; transition: 0.15s; transition-property: var(--dcdr-transition-props); }
.collapse-btn:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.sidebar-expand { position: absolute; left: 0; top: 14px; z-index: 50; width: 26px; height: 36px; border: none; border-radius: 0 8px 8px 0; background: var(--dcdr-accent); color: #fff; cursor: pointer; font-size: 16px; box-shadow: 2px 0 8px rgba(0,0,0,0.15); }
.sidebar-expand:hover { filter: brightness(1.08); }


/* 压缩记录抽屉(V4.0): 每条事件挂在一条竖线上, 让"什么时候压过"有先后感 */
.cmp-wrap { padding: 4px 2px; }
.cmp-item { padding: 10px 0 10px 12px; margin-left: 3px; border-left: 2px solid var(--dcdr-border); }
.cmp-top { display: flex; align-items: center; gap: 8px; }
.cmp-evt {
  font-size: 11px; padding: 1px 7px; border-radius: 999px;
  border: 1px solid var(--dcdr-border); color: var(--dcdr-text-2);
}
.cmp-evt.evt-compacted { color: var(--dcdr-accent-soft); border-color: var(--dcdr-accent-line); }
.cmp-evt.evt-degraded { color: var(--dcdr-warning); border-color: var(--dcdr-warning); }
.cmp-evt.evt-invalidated { color: var(--dcdr-danger); border-color: var(--dcdr-danger); }
.cmp-time { font-size: 11px; color: var(--dcdr-text-3); }
.cmp-meta {
  display: flex; flex-wrap: wrap; gap: 10px; margin-top: 5px;
  font-size: 11px; color: var(--dcdr-text-2);
}
.cmp-reason { margin: 5px 0 0; font-size: 11px; line-height: 1.6; color: var(--dcdr-text-3); }
.cmp-empty { padding: 40px 0; text-align: center; font-size: 12px; line-height: 2; color: var(--dcdr-text-3); }

.new-btn { display: flex; align-items: center; justify-content: center; gap: 6px; width: 100%; height: 36px; color: var(--dcdr-accent-soft); font-size: 12px; font-weight: 500; cursor: pointer; border-radius: var(--dcdr-radius-inner); border: 1px solid var(--dcdr-accent-line); background: var(--dcdr-accent-wash); transition: background 0.2s ease, border-color 0.2s ease; }
.new-btn:hover { background: var(--dcdr-active); border-color: var(--dcdr-accent); }
.new-icon { width: 14px; height: 14px; flex: none; }
/* 搜索框: label 包 input, 点图标也能聚焦; focus-within 才亮边框, 平时保持安静 */
.session-search { display: flex; align-items: center; gap: 6px; height: 32px; padding: 0 8px; border-radius: 8px; background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border); transition: border-color 0.15s ease, background 0.15s ease; }
.session-search:focus-within { border-color: var(--dcdr-accent-line); background: var(--dcdr-surface); }
.search-icon { width: 13px; height: 13px; flex: none; color: var(--dcdr-text-3); }
.session-search input { flex: 1; min-width: 0; border: none; background: transparent; outline: none; color: var(--dcdr-text-1); font-size: 12px; font-family: inherit; }
.session-search input::placeholder { color: var(--dcdr-text-3); }
.search-clear { flex: none; width: 16px; height: 16px; padding: 0; border: none; border-radius: 50%; display: flex; align-items: center; justify-content: center; font-size: 11px; line-height: 1; cursor: pointer; color: var(--dcdr-text-2); background: var(--dcdr-hover); }
.search-clear:hover { color: var(--dcdr-text-1); }
/* 分组标签: 等宽小字, 与标题形成层级; 首个分组不留上边距, 否则列表顶部会空一块 */
.session-group { padding: 8px 6px 4px; font-family: var(--dcdr-font-mono); font-size: 10px; letter-spacing: 0.6px; color: var(--dcdr-text-3); }
.session-group:first-child { padding-top: 2px; }

/* ===== 空间组头（agent）=====
   与时间分组不同，它是"可折叠的容器标题"：用正文色而不是等宽灰字。
   操作按钮绝对不参与布局 —— 侧栏只有 ~150px，两个常驻按钮会把空间名挤成"我的..." */
.ws-group-head {
  position: relative; display: flex; align-items: center;
  padding: 6px 4px 4px; border-radius: 6px;
}
.ws-group-head:first-child { padding-top: 2px; }
.ws-group-head:hover { background: var(--dcdr-bg-subtle); }
.ws-group-toggle {
  flex: 1; min-width: 0; display: flex; align-items: center; gap: 4px;
  border: none; background: transparent; cursor: pointer; padding: 0;
  color: var(--dcdr-text-2); font-size: 13px; font-weight: 600; line-height: 1.4; text-align: left;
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
  color: var(--dcdr-text-3); border-radius: 4px; font-size: 14px; line-height: 1;
  display: inline-flex; align-items: center; justify-content: center; padding: 0;
}
.ws-group-act:hover { color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.ws-group-empty { padding: 2px 6px 8px 22px; font-size: 12px; line-height: 1.6; color: var(--dcdr-text-3); }
.session-empty { padding: 18px 10px; text-align: center; font-size: 11px; line-height: 1.7; color: var(--dcdr-text-3); }
.session-list { flex: 1; overflow-y: auto; padding: 12px 10px; }
.session-list::-webkit-scrollbar { width: 4px; }
.session-list::-webkit-scrollbar-thumb { background: var(--dcdr-bg); border-radius: 4px; }
.session-item { padding: 12px 14px; border-radius: 10px; cursor: pointer; margin-bottom: 6px; display: flex; align-items: center; gap: 8px; transition: 0.2s ease; transition-property: var(--dcdr-transition-props); position: relative; }
.session-item:hover { background: var(--dcdr-bg-subtle); }
.session-item.active { background: var(--dcdr-accent-wash); color: var(--dcdr-text-1); font-weight: 500; border: 1px solid var(--dcdr-accent-line); }
/* 标题最多两行：侧边栏只有 ~150px，操作按钮若在正常流里会固定吃掉 ~120px，
   长标题（如"生产级回归-会话A（改名）"）就会退化成"生产级回..."。 */
.session-title { font-size: 13px; flex: 1; min-width: 0; line-height: 1.4; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; word-break: break-word; }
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
.rename-input { flex: 1; font-size: 13px; border: 2px solid var(--dcdr-accent); border-radius: 8px; padding: 6px 10px; outline: none; min-width: 0; }

/* 聊天区域 */
.chat-area { flex: 1; display: flex; flex-direction: column; background: transparent; position: relative; overflow: hidden; }
/* min-height: 0 让消息区能在 flex 布局里真正收缩: 输入框长高时该被压缩的是消息区(它自己会滚动),
   而不是输入区 —— 否则长输入会被父容器的 overflow:hidden 直接裁掉 */
.messages-wrap { position: relative; flex: 1 1 0; min-height: 0; display: flex; }
.messages { flex: 1 1 0; min-height: 0; overflow-y: auto; scrollbar-gutter: stable; padding: 24px 32px; display: flex; flex-direction: column; }
.turn { width: 100%; }
.messages::-webkit-scrollbar { width: 6px; }
.messages::-webkit-scrollbar-thumb { background: var(--dcdr-bg); border-radius: 6px; }

/* 回到最新对话: 圆形悬浮按钮, 水平居中贴消息区底部(左右各留白, 不挡正文两侧) */
.to-bottom {
  position: absolute; left: 50%; bottom: 18px; z-index: 7;
  /* 居中与 hover 位移共用 transform: 位移一律写在 translateX(-50%) 之后, 否则居中会失效 */
  transform: translateX(-50%);
  width: 34px; height: 34px; padding: 0;
  display: inline-flex; align-items: center; justify-content: center;
  border-radius: 50%; border: 1px solid var(--dcdr-border-strong);
  background: var(--dcdr-surface); color: var(--dcdr-text-2);
  box-shadow: var(--dcdr-shadow-card); cursor: pointer;
  transition: color 0.15s ease, border-color 0.15s ease, transform 0.15s ease;
}
.to-bottom:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); transform: translateX(-50%) translateY(-1px); }
.to-bottom svg { width: 16px; height: 16px; }
.to-bottom-enter-active, .to-bottom-leave-active { transition: opacity 0.15s ease, transform 0.15s ease; }
.to-bottom-enter-from, .to-bottom-leave-to { opacity: 0; transform: translateX(-50%) translateY(6px); }

/* 欢迎页 */
.welcome { text-align: center; padding-top: 84px; max-width: 620px; margin: 0 auto; }
.welcome-icon { width: 64px; height: 64px; border-radius: 18px; object-fit: cover; margin-bottom: 18px; box-shadow: var(--dcdr-shadow-card), 0 0 0 1px var(--dcdr-border); }
.welcome h2 { font-size: 24px; color: var(--dcdr-text-1); margin-bottom: 8px; font-weight: 700; letter-spacing: -0.2px; }
.welcome p { color: var(--dcdr-text-2); font-size: 13px; margin-bottom: 28px; }

/* 快捷入口：线性图形 + 双行文案，不用 emoji —— emoji 在深色底上自带彩色描边，
   和整套 1.7px 线性图标不是一套语言，且各平台字形差异大。 */
.quick-actions { display: flex; gap: 10px; justify-content: center; flex-wrap: wrap; }
.quick-card {
  display: flex; align-items: center; gap: 10px; padding: 11px 14px; text-align: left;
  background: var(--dcdr-surface-faint); border: 1px solid var(--dcdr-border);
  border-radius: 12px; cursor: pointer; font-family: inherit;
  transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease;
}
.quick-card:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); transform: translateY(-1px); }
.quick-icon { width: 18px; height: 18px; flex: none; color: var(--dcdr-accent); }
.quick-text { display: flex; flex-direction: column; gap: 2px; }
.quick-text b { font-size: 12px; font-weight: 500; color: var(--dcdr-text-1); }
.quick-text i { font-size: 11px; font-style: normal; color: var(--dcdr-text-3); }
.welcome-hint { margin-top: 22px; font-family: var(--dcdr-font-mono); font-size: 10px; letter-spacing: 0.2px; color: var(--dcdr-text-3); }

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
.msg-role { font-size: 13px; color: var(--dcdr-text-3); margin-bottom: 6px; font-weight: 500; }
/* V4.0 批 5: 可视化组件容器(组件本体是 WidgetFrame 里的 sandbox iframe) */
.msg-widgets { display: flex; flex-direction: column; gap: 8px; margin: 8px 0; }
/* 思考: 由 ThinkingTrace 承载(思考文本 + 工具步骤同一条时间线) */
.msg-bubble { padding: 14px 18px; border-radius: 14px; background: var(--dcdr-surface); border: 1px solid var(--dcdr-border); font-size: 14px; line-height: 1.8; box-shadow: var(--dcdr-shadow-xs); word-break: break-word; }
/* 代码块内的 <code> 让位给语法高亮(与 MessageBubble 一致) */
/* 宽表格横向滚动容器(与 MessageBubble 一致) */
/* 代码块: 语言标签 + 复制 / 运行预览 工具条(与 MessageBubble 内的历史消息保持一致) */
.msg-status { display: inline-flex; align-items: center; gap: 8px; padding: 8px 14px; border-radius: 12px; background: var(--dcdr-accent-wash); color: var(--dcdr-accent); font-size: 14px; }
.msg-status .status-dot { width: 8px; height: 8px; border-radius: 50%; background: var(--dcdr-accent); animation: statusPulse 1s ease-in-out infinite; }
@keyframes statusPulse { 0%, 100% { opacity: 0.3; transform: scale(0.8); } 50% { opacity: 1; transform: scale(1.2); } }
/* 联网搜索三步流水线面板 */
.search-pipeline { background: linear-gradient(135deg, var(--dcdr-surface) 0%, var(--dcdr-bg-subtle) 100%); border: 1px solid var(--dcdr-border); border-radius: 14px; padding: 14px 16px; margin-bottom: 4px; }
.pipeline-head { display: flex; align-items: center; gap: 8px; margin-bottom: 12px; }
.pipeline-icon { width: 16px; height: 16px; flex: none; }
.pipeline-title { font-weight: 700; color: var(--dcdr-text-1); font-size: 14px; }
.pipeline-done { margin-left: auto; font-size: 11px; color: var(--dcdr-success); background: #2e9e6b1a; padding: 2px 10px; border-radius: 20px; font-weight: 600; }
.pipeline-steps { display: flex; flex-direction: column; gap: 10px; }
.pstep { display: flex; gap: 12px; align-items: flex-start; opacity: 0.45; transition: 0.3s ease; transition-property: var(--dcdr-transition-props); }
.pstep.active, .pstep.done { opacity: 1; }
.pstep-no { flex-shrink: 0; width: 26px; height: 26px; border-radius: 50%; background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: 13px; font-weight: 700; display: flex; align-items: center; justify-content: center; transition: 0.3s; transition-property: var(--dcdr-transition-props); }
.pstep.active .pstep-no { background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); box-shadow: 0 0 0 4px var(--dcdr-accent-wash); }
.pstep.done .pstep-no { background: linear-gradient(135deg, var(--dcdr-success) 0%, color-mix(in srgb, var(--dcdr-success) 70%, #000) 100%); }
.pstep-text { display: flex; flex-direction: column; line-height: 1.35; }
.pstep-text b { font-size: 13px; color: var(--dcdr-text-1); }
.pstep-text i { font-size: 11px; color: var(--dcdr-text-3); font-style: normal; }
/* 思考中动画: 等待首个内容块期间显示(替代原先的单个闪烁光标)。
   三个圆点依次弹跳 + 文字渐变扫光, 让"模型正在工作"这件事在长时间准备阶段(记忆召回/检索/路由)可见 */
.msg-thinking { display: inline-flex; align-items: center; gap: 10px; padding: 10px 16px; border-radius: 12px; background: var(--dcdr-accent-wash); border: 1px solid var(--dcdr-accent-wash); }
.think-dots { display: inline-flex; gap: 4px; }
.think-dots i { width: 7px; height: 7px; border-radius: 50%; background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%); animation: thinkBounce 1.2s ease-in-out infinite; }
.think-dots i:nth-child(2) { animation-delay: 0.15s; }
.think-dots i:nth-child(3) { animation-delay: 0.3s; }
@keyframes thinkBounce {
  0%, 60%, 100% { transform: translateY(0); opacity: 0.35; }
  30% { transform: translateY(-5px); opacity: 1; }
}
.think-label { font-size: 13px; background: linear-gradient(90deg, #9aa7c2 0%, var(--dcdr-accent) 50%, #9aa7c2 100%); background-size: 200% 100%; -webkit-background-clip: text; background-clip: text; color: transparent; animation: thinkShimmer 2s linear infinite; }
@keyframes thinkShimmer {
  0% { background-position: 200% 0; }
  100% { background-position: -200% 0; }
}


/* 上下文警告 */
.context-warning { max-width: 900px; margin: 12px auto 0; display: flex; align-items: center; gap: 10px; padding: 12px 16px; background: linear-gradient(135deg, var(--dcdr-surface) 0%, var(--dcdr-surface) 100%); border: 1px solid var(--dcdr-border); border-radius: 12px; font-size: 13px; color: var(--dcdr-warning); animation: fadeInUp 0.3s ease; }
.context-warning .cw-icon { width: 15px; height: 15px; flex: none; }
.context-warning .cw-text { flex: 1; line-height: 1.5; }
.context-warning .cw-new { border: none; background: linear-gradient(135deg, var(--dcdr-warning) 0%, color-mix(in srgb, var(--dcdr-warning) 78%, #fff) 100%); color: #fff; padding: 6px 14px; border-radius: 8px; cursor: pointer; font-size: 13px; font-weight: 500; flex-shrink: 0; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.context-warning .cw-new:hover { box-shadow: 0 3px 10px rgba(250,140,22,0.35); }
.context-warning .cw-close { display: inline-flex; align-items: center; justify-content: center; width: 24px; height: 24px; border: none; background: transparent; color: var(--dcdr-warning); cursor: pointer; padding: 0; border-radius: 6px; flex-shrink: 0; transition: 0.2s; transition-property: var(--dcdr-transition-props); }
.context-warning .cw-close svg { width: 13px; height: 13px; }
.context-warning .cw-close:hover { background: var(--dcdr-bg-subtle); border-radius: 6px; }

/* ---------- 窄屏(≤768px): 侧栏改浮层抽屉(见 docs/frontend-optimization.md 第 8 项) ----------
   1240px 断点已隐藏右侧面板; 这里再处理侧栏与内边距。脚本侧: 窄屏默认收起侧栏, 选中会话后自动收回。 */
@media (max-width: 768px) {
  .sidebar { position: absolute; top: 0; left: 0; bottom: 0; z-index: 60; background: var(--dcdr-surface); box-shadow: var(--dcdr-shadow-pop); }
  .sidebar.collapsed { box-shadow: none; }
  .messages { padding: 16px 14px; }
  .msg-image { max-width: 100%; }
}
</style>
