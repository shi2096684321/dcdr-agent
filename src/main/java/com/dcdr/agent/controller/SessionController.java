package com.dcdr.agent.controller;

import com.dcdr.agent.agent.feedback.FeedbackService;
import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.strategy.SessionSummaryStore;
import com.dcdr.agent.agent.memory.strategy.SummaryCompactionStrategy;
import com.dcdr.agent.agent.prompt.ContextLimitPreference;
import com.dcdr.agent.agent.prompt.ContextUsageService;
import com.dcdr.agent.agent.session.SessionManager;
import com.dcdr.agent.agent.session.SessionMode;
import com.dcdr.agent.agent.session.SessionSource;
import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.auth.SecurityContext;
import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.common.Result;
import com.dcdr.agent.dto.ContextUsage;
import com.dcdr.agent.dto.MessageDTO;
import com.dcdr.agent.dto.SessionDTO;
import com.dcdr.agent.dto.SessionSummaryView;
import com.dcdr.agent.service.ConversationExportService;
import com.dcdr.agent.service.ConversationExportService.Format;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话接口 (对话模式)。
 * <p>
 * V2.2: 接入用户认证后, 所有查询/操作按 userId 隔离,
 * 未登录用户(auth.enabled=false)退化为全局可见(V2.1 兼容)。
 * <p>
 * V2.2 权限: 读操作(list/get/messages/export)需 {@code session:read},
 * 写操作(create/delete/rename/update/deleteMessages)需 {@code session:write}。
 * <p>
 * <b>V3.1 F-41 归属校验</b>: 涉及具体会话的端点用 {@code @PreAuthorize} +
 * {@code OwnershipGuard.requireRead/requireWrite} 声明式校验归属 —— 当前用户由 Spring Security
 * 以 SpEL 变量 {@code principal} 提供, 因此方法<b>无需</b>声明 {@code ServerWebExchange} 参数,
 * 也无需任何手工判断。越权与不存在统一返回 404(越权即不存在, 防资源枚举)。
 * <p>
 * 注: {@code @EnableReactiveMethodSecurity} 要求被保护方法返回 {@code Mono}, 故本类端点统一
 * 返回 {@code Mono<Result<T>>}(对外 JSON 契约不变)。
 */
@RestController
@RequestMapping("/api/sessions")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "会话管理", description = "对话模式的会话管理：创建、查询、删除及消息历史")
public class SessionController {

    private final SessionManager sessionManager;
    private final ChatMemory memory;
    private final ConversationExportService exportService;
    /** V3.1 F-48: 截断历史时同步清理被删消息上的反馈 */
    private final FeedbackService feedbackService;
    /** 截断历史是破坏性写操作: 必须留痕(删了哪一段、实际删了几条、谁删的) */
    private final AuditService auditService;
    /** V3.1 F-41: 响应式读取当前登录用户(替代原先的 ServerWebExchange 参数) */
    private final OwnershipGuard ownershipGuard;
    /** V3.4: 上下文占用快照的读取与"按当前上限重算百分比" */
    private final ContextUsageService contextUsageService;
    /** V3.4: 用户设置的"总上下文大小"(百分比的分母) */
    private final ContextLimitPreference contextLimitPreference;
    /** V3.4: 历史摘要的读写(对应上下文策略中的摘要压缩) */
    private final SessionSummaryStore summaryStore;
    /** V3.4: 读当前上下文策略, 用于标记"这份摘要是否仍参与组上下文" */
    private final com.dcdr.agent.config.AgentProperties agentProperties;
    /** V4.0 批 2: 任务清单(落库在 todo_items, 刷新后仍可读) */
    private final com.dcdr.agent.agent.todo.TodoService todoService;
    /** V4.0 批 3: 计划确认后要接着生成, 走与对话相同的编排链路 */
    private final com.dcdr.agent.agent.AgentOrchestrator orchestrator;
    /** V4.0: 创建时直接落到某个空间(墙内建对话), 需要校验空间归属 */
    private final com.dcdr.agent.workspace.WorkspaceService workspaceService;
    /** SSE 空转保活: 计划确认后立刻是长生成, 无字节时段会被反代/前端看门狗判为空闲 */
    private final com.dcdr.agent.common.util.SseKeepAlive sseKeepAlive;

    /** Plan 模式开关(部署级), 前端据此决定是否显示「新建计划」 */
    @org.springframework.beans.factory.annotation.Value("${agent.plan.enabled:false}")
    private boolean planEnabled;

    @Operation(summary = "获取会话列表",
            description = "返回当前用户的可访问会话(认证启用时按 userId 隔离; 未登录返回全部)。"
                    + "V3.3: 默认只返回用户自己开的对话(user); 定时任务 / 工作流自动执行产生的会话"
                    + "需显式传 source=automation 才会返回。"
                    + "V4.0: mode=chat 只出对话会话(「对话」入口), mode=agent 只出工作会话(「空间」入口), "
                    + "不传则两种都返回 —— 默认不过滤是为了让不传 mode 的旧客户端在升级后列表内容不变")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionDTO.class)))
    @ApiResponse(responseCode = "400", description = "无法识别的会话来源或用途")
    @GetMapping
    public Mono<Result<List<SessionDTO>>> list(
            @Parameter(description = "会话来源: user(默认) | schedule | workflow | automation(两者合并) | all")
            @RequestParam(required = false) String source,
            @Parameter(description = "会话用途: chat(对话) | agent(工作); 不传=不过滤")
            @RequestParam(required = false) String mode) {
        List<String> sources = SessionSource.parseFilter(source);
        List<String> modes = SessionMode.parseFilter(mode);
        return ownershipGuard.currentContext()
                .map(ctx -> Result.success(sessionManager.listSessions(ctx.userId(), ctx.admin(), sources, modes)));
    }

    @Operation(summary = "创建会话",
            description = "创建新会话; V2.2 关联当前登录用户; V4.0 起 body 可选 mode=chat|agent(缺省 chat)。"
                    + "用途创建后不可改 —— 中途改会让同一会话前几轮没工具、后几轮有, 历史不可解释。"
                    + "V4.0 起 body 还可选 workspaceId(仅 mode=agent): 一次请求建好并落到某个空间, "
                    + "省掉「先建会话再 PUT 绑定」的中间态(中间态里新建会话会短暂出现在「未选空间」组)")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionDTO.class)))
    @ApiResponse(responseCode = "400", description = "无法识别的会话用途 / 对话会话试图绑定空间")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @PostMapping
    public Mono<Result<SessionDTO>> create(@RequestBody Map<String, String> body) {
        String title = body.get("title");
        String model = body.get("model");
        // 用途在响应式链外先解析: 非法值尽早 400, 不必等到取了上下文才发现参数不对
        SessionMode mode = SessionMode.of(body.get("mode"));
        // V4.0 批 3: plan=true 表示"先出计划再执行"。先建会话再置计划态(而不是给 createSession
        // 加第七个参数): 计划态是会话的一个可演进状态, 不属于"创建时必须给定"的属性。
        boolean plan = "true".equalsIgnoreCase(body.get("plan"));
        String workspaceId = body.get("workspaceId");
        boolean bindWorkspace = workspaceId != null && !workspaceId.isBlank();
        if (plan && mode != SessionMode.AGENT) {
            throw new com.dcdr.agent.common.exception.BusinessException(400,
                    "只有工作会话(mode=agent)可以先出计划");
        }
        // 与 PUT /sessions/{id}/workspace 同一口径: 对话会话绑空间会在界面上留下一个
        // "看起来在工作"的徽标, 实际却没有任何文件工具 —— 宁可 400 说清楚
        if (bindWorkspace && mode != SessionMode.AGENT) {
            throw new com.dcdr.agent.common.exception.BusinessException(400,
                    "对话会话不能绑定空间; 要在目录里干活, 请创建 mode=agent 的工作会话");
        }
        return ownershipGuard.currentContext()
                .map(ctx -> {
                    // 归属校验放在落库之前: 先建后验的话, 校验失败会留下一条无主的空白会话
                    if (bindWorkspace) {
                        workspaceService.requireOwned(workspaceId, ctx.userId(), ctx.admin());
                    }
                    SessionDTO dto = sessionManager.createSession(
                            title, model, ctx.userId(), SessionSource.USER.code(), null, mode);
                    if (bindWorkspace) {
                        sessionManager.bindWorkspace(dto.getId(), workspaceId);
                        dto.setWorkspaceId(workspaceId);
                    }
                    return Result.success(plan ? sessionManager.startPlanning(dto.getId()) : dto);
                });
    }

    @Operation(summary = "本部署是否启用 Plan 模式 (V4.0 批 3)",
            description = "前端据此决定是否显示「新建计划」入口。不返回该标志的话，"
                    + "开关关闭时用户会看到一个点了就报错的按钮")
    @GetMapping("/plan-capability")
    public Mono<Result<Map<String, Boolean>>> planCapability() {
        return Mono.just(Result.success(Map.of("enabled", planEnabled)));
    }

    /**
     * 确认计划并开始执行(V4.0 批 3)。
     *
     * <h2>为什么返回 SSE</h2>
     * 确认之后紧接着就是一次模型生成(按计划动手), 与审批恢复是同一条"落库 → 续跑"通道。
     * 返回与 chat 相同的块协议, 前端只有一套渲染器。
     *
     * <h2>为什么计划正文要落快照</h2>
     * 清单会被模型在执行中改写。存下"用户确认的那一版", 才能回答"它到底按哪个计划做的"。
     */
    @Operation(summary = "确认计划并开始执行 (V4.0 批 3)",
            description = "planned → approved(条件更新, 重复确认返回错误块)。随后按计划开始生成, 返回 SSE。"
                    + "body 可选 {plan}: 不传则用当前任务清单(`todo_write`)拼一份计划正文。")
    @ApiResponse(responseCode = "200", description = "SSE 流(与 /api/chat/stream 同一种块协议)")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @PostMapping(value = "/{id}/plan/approve", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<org.springframework.http.codec.ServerSentEvent<com.dcdr.agent.dto.ChatChunk>> approvePlan(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) Map<String, String> body) {
        String explicitPlan = body == null ? null : body.get("plan");
        return sseKeepAlive.wrap(ownershipGuard.currentContext().flatMapMany(ctx -> Mono.fromCallable(() -> {
            String planText = explicitPlan != null && !explicitPlan.isBlank()
                    ? explicitPlan : planTextFromTodos(id);
            if (!sessionManager.approvePlan(id, planText)) {
                throw new com.dcdr.agent.common.exception.BusinessException(409,
                        "计划已经确认过, 或本会话不在计划待确认状态");
            }
            return planText;
        }).subscribeOn(Schedulers.boundedElastic())
                .flatMapMany(plan -> orchestrator.resumeChat(id, ctx.userId(),
                        com.dcdr.agent.workspace.PlanMode.approvedNotice(plan))))
                .map(chunk -> org.springframework.http.codec.ServerSentEvent
                        .<com.dcdr.agent.dto.ChatChunk>builder().data(chunk).build())
                .onErrorResume(e -> Flux.just(org.springframework.http.codec.ServerSentEvent
                        .<com.dcdr.agent.dto.ChatChunk>builder()
                        .data(com.dcdr.agent.dto.ChatChunk.error(
                                e.getMessage() == null ? "确认计划失败" : e.getMessage(), "PLAN_APPROVE"))
                        .build())));
    }

    /** 把当前清单拼成计划正文(用户没传 plan 时的兜底) */
    private String planTextFromTodos(String sessionId) {
        com.dcdr.agent.agent.todo.TodoService.Summary summary = todoService.list(sessionId);
        if (summary == null || summary.items() == null || summary.items().isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (com.dcdr.agent.agent.todo.TodoService.TodoItem item : summary.items()) {
            sb.append(i++).append(". ").append(item.text()).append('\n');
        }
        return sb.toString().strip();
    }

    @Operation(summary = "获取会话详情")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionDTO.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}")
    public Mono<Result<SessionDTO>> get(@Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        SessionDTO session = sessionManager.getSession(id);
        if (session == null) return Mono.just(Result.error(404, "会话不存在"));
        return Mono.just(Result.success(session));
    }

    @Operation(summary = "获取会话任务清单 (V4.0)",
            description = "返回模型用 `todo_write` 维护的任务清单（整体覆盖式）。没有清单时 items 为空、total=0，"
                    + "前端据此隐藏进度条。清单落库在 todo_items，刷新/切会话/隔天回来都还在。")
    @ApiResponse(responseCode = "200", description = "清单概览")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}/todos")
    public Mono<Result<com.dcdr.agent.agent.todo.TodoService.Summary>> todos(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        // 查库是阻塞 IO, 必须离开 reactor 线程(项目硬约束)
        return Mono.fromCallable(() -> Result.success(todoService.list(id)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "删除会话")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @DeleteMapping("/{id}")
    public Mono<Result<Void>> delete(@Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        sessionManager.deleteSession(id);
        return Mono.just(Result.success());
    }

    @Operation(summary = "重命名会话", description = "修改会话标题，覆盖自动生成的标题")
    @ApiResponse(responseCode = "200", description = "重命名成功")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @PutMapping("/{id}/title")
    public Mono<Result<Void>> rename(@Parameter(description = "会话 ID", required = true) @PathVariable String id,
                                     @RequestBody Map<String, String> body) {
        String title = body.get("title");
        if (title == null || title.isBlank()) return Mono.just(Result.error(400, "标题不能为空"));
        sessionManager.updateTitle(id, title);
        return Mono.just(Result.success());
    }

    @Operation(summary = "设置会话挂载的知识库",
            description = "知识库挂载属于会话属性(与 model 同级): 刷新、换设备、切会话都不丢; "
                    + "挂上后该会话的每一轮都会基于这些库做强制检索。传空数组表示清空挂载。")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = String.class)))
    @PutMapping("/{id}/knowledge-bases")
    public Mono<Result<List<String>>> setKnowledgeBases(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) Map<String, Object> body) {
        Object raw = body == null ? null : body.get("knowledgeBaseIds");
        // 缺省即清空: PUT 的语义是"设置成这个值", 不传等于没挂库; 想"不表态"请用接口调用时省略整个 body
        List<String> ids = raw instanceof List<?> list
                ? list.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList()
                : List.of();
        return ownershipGuard.currentContext().map(ctx -> {
            if (sessionManager.getSession(id, ctx.userId()) == null) {
                return Result.<List<String>>error(404, "会话不存在或无权访问");
            }
            return Result.success(sessionManager.resolveKnowledgeBases(id, ids));
        });
    }

    @Operation(summary = "获取会话消息历史",
            description = "返回指定会话的全部消息记录; V3.1 F-48 起每条助手回答附带当前用户的反馈状态 (feedback: up/down/null)")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = MessageDTO.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}/messages")
    public Mono<Result<List<MessageDTO>>> messages(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        // userId 只用于回填"我是否评价过这条回答", 由响应式上下文提供
        return ownershipGuard.currentContext()
                .map(ctx -> Result.success(sessionManager.getMessages(id, ctx.userId())));
    }

    @Operation(summary = "获取上下文占用明细 (V3.4)",
            description = "返回该会话最近一轮的上下文占用快照(五段分词 + 本轮生效上限 + 百分比)。"
                    + "快照的分子是先前的实际占用, 分母按<b>当前</b>设置的上限重算, "
                    + "因此用户改过总上下文后这里立刻反映新比例。"
                    + "从未对话过的会话返回 available=false 的空结构(界面显示空态, 而不是「已用 0」)")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ContextUsage.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}/context-usage")
    public Mono<Result<ContextUsage>> contextUsage(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        // 读用户设置 + 会话快照都是阻塞 IO(两次查库), 必须离开 reactor 线程(项目硬约束)
        return ownershipGuard.currentContext()
                .flatMap(ctx -> Mono.fromCallable(() -> {
                    // 分母按"这个会话用的模型"解析(模型声明 > 用户设置 > 部署默认):
                    // 快照是历史占用, 但换模型后窗口随之变, 百分比必须按当前模型的窗口重算。
                    // 口径取 sessions.model(会话创建时写入, 中途换模型不会改写它) —— 换过模型又还没
                    // 产生新一轮时, 这里的窗口可能是旧的; 下一轮对话的 SSE 快照一定按本轮模型重算并落库。
                    com.dcdr.agent.dto.SessionDTO session = sessionManager.getSession(id);
                    int limit = contextLimitPreference.effectiveLimit(
                            ctx.userId(), session != null ? session.getModel() : null);
                    return Result.success(
                            contextUsageService.fromJson(sessionManager.findContextUsage(id), limit));
                }).subscribeOn(Schedulers.boundedElastic()));
    }

    @Operation(summary = "获取历史摘要 (V3.4)",
            description = "返回该会话当前的上下文压缩摘要(可见/可改/可删)。从未压缩过时 available=false。"
                    + "摘要直接影响模型记得什么, 因此必须对用户可见 —— 否则会话突然「忘事」时无从排查。")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionSummaryView.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}/summary")
    public Mono<Result<SessionSummaryView>> summary(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        // 读会话 + 统计条数是阻塞 IO, 离开 reactor 线程(项目硬约束)
        return Mono.fromCallable(() -> Result.success(summaryView(id)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "改写历史摘要 (V3.4)",
            description = "只改摘要正文, 不动「已压缩到第几条」的边界 —— 那是压缩策略的职责。"
                    + "用于模型漏记关键约束时由用户直接补上。会话从未压缩过时返回 400")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionSummaryView.class)))
    @ApiResponse(responseCode = "400", description = "会话尚未压缩过, 或摘要过长")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @PutMapping("/{id}/summary")
    public Mono<Result<SessionSummaryView>> updateSummary(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        return Mono.fromCallable(() -> {
            try {
                if (!summaryStore.updateText(id, body.get("text"))) {
                    return Result.<SessionSummaryView>error(400, "该会话尚未压缩过, 没有可改写的摘要");
                }
            } catch (IllegalArgumentException e) {
                return Result.<SessionSummaryView>error(400, e.getMessage());
            }
            // 回传完整视图: 界面要同步字数, 省一次 GET
            return Result.success(summaryView(id));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "清除历史摘要 (V3.4)",
            description = "作废当前摘要; 下一轮对话若仍超预算, 会从完整原文重新压缩。"
                    + "这是摘要失准(漏记约束、混进错误结论)时的唯一出口。")
    @ApiResponse(responseCode = "200", description = "已清除")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @DeleteMapping("/{id}/summary")
    public Mono<Result<Void>> clearSummary(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return Mono.fromCallable(() -> {
            // 走 clearByUser 而不是直接置空: 事件表要能区分"用户清的"与"边界失效自愈的"
            summaryStore.clearByUser(id);
            return Result.<Void>success();
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /**
     * 摘要视图 + "当前是否生效"标记。
     * <p>生效判断放在这里而不是 store 里: 那是"部署选择了哪种策略"的问题, 与摘要自身的存取无关。
     */
    private SessionSummaryView summaryView(String sessionId) {
        SessionSummaryView view = summaryStore.view(sessionId);
        view.setApplied(SummaryCompactionStrategy.NAME.equals(agentProperties.getMemory().getStrategy()));
        return view;
    }

    @Operation(summary = "删除会话中的部分消息",
            description = "删除 seq >= fromSeq 的消息，用于编辑历史或重试时截断上下文。"
                    + "返回实际删除条数 deleted：删了 0 条与删除成功必须可区分 —— "
                    + "重试/编辑靠这个数字判断截断是否真的发生")
    @ApiResponse(responseCode = "200", description = "删除成功，返回 {fromSeq, deleted}")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireWrite(#id, 'SESSION', principal)")
    @DeleteMapping("/{id}/messages")
    public Mono<Result<Map<String, Object>>> deleteMessages(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "从此序号(含)开始删除", required = true) @RequestParam int fromSeq,
            ServerWebExchange exchange) {
        String userId = SecurityContext.getUserId(exchange);
        return Mono.fromCallable(() -> {
            int deleted = memory.deleteFrom(id, fromSeq);
            // V3.1 F-48: 被截断的消息上的反馈一并清理 —— 否则重新生成后新消息复用同一 seq 会错误继承旧评价
            feedbackService.deleteFromSeq(id, fromSeq);
            // V4.0: 清单同理。它只按 sessionId 存, 不跟消息走, 截断历史不会自动失效 ——
            // 不清的话重新生成后进度条仍是上一轮的 x/y(刷新也还在), 因为前端读的是后端
            if (deleted > 0) todoService.clear(id);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("fromSeq", fromSeq);
            detail.put("deleted", deleted);
            log.info("截断会话消息: session={}, fromSeq={}, deleted={}", id, fromSeq, deleted);
            // 破坏性操作留痕: 出问题时能回答"什么时候、谁、删了哪一段、删掉几条"
            auditService.record("session_messages_delete", "session", id, detail, userId);
            return Result.success(detail);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "导出对话", description = "导出会话为 Markdown 或 JSON 文件下载; V2.1 F-27")
    @ApiResponse(responseCode = "200", description = "返回文件流, Content-Disposition 触发浏览器下载")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PreAuthorize("@ownershipGuard.requireRead(#id, 'SESSION', principal)")
    @GetMapping("/{id}/export")
    public Mono<ResponseEntity<byte[]>> export(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "导出格式: markdown | json (默认 markdown)") @RequestParam(defaultValue = "markdown") String format) {
        Format fmt = Format.from(format);
        ConversationExportService.ExportResult result = exportService.export(id, fmt);
        String disposition = "attachment; filename=\"" + result.filename()
                + "\"; filename*=UTF-8''" + java.net.URLEncoder.encode(result.filename(), StandardCharsets.UTF_8);
        return Mono.just(ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_TYPE, result.contentType() + "; charset=UTF-8")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .body(result.content()));
    }
}
