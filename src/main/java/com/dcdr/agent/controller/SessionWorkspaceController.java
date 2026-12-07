package com.dcdr.agent.controller;

import com.dcdr.agent.agent.session.SessionMode;
import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.common.Result;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import com.dcdr.agent.dto.FileVersionDtos.VersionList;
import com.dcdr.agent.workspace.ArtifactRegistryService;
import com.dcdr.agent.workspace.FileVersionService;
import com.dcdr.agent.workspace.SessionRewindService;
import com.dcdr.agent.workspace.WorkspaceArtifactService;
import com.dcdr.agent.workspace.WorkspaceChangeService;
import com.dcdr.agent.workspace.WorkspaceIntent;
import com.dcdr.agent.workspace.WorkspacePathResolver;
import com.dcdr.agent.workspace.WorkspaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 会话与工作区的绑定 + 撤回接口(V3.3 F-49)。
 * <p>
 * 独立成 Controller 而不塞进 {@code SessionController}: 那块是老代码, 改动面越小越好,
 * 而且这里的权限语义是 session:write(绑定) + 工作区归属校验(使用)两层。
 */
@RestController
@RequestMapping("/api/sessions/{id}")
@RequiredArgsConstructor
@Tag(name = "会话工作区", description = "会话绑定工作区、查看可撤回点、撤回")
public class SessionWorkspaceController {

    private final SessionRepository sessionRepository;
    /** V4.0: 绑定/解绑统一走 SessionManager.bindWorkspace, 与「创建时直接落到空间」同一实现 */
    private final com.dcdr.agent.agent.session.SessionManager sessionManager;
    private final WorkspaceService workspaceService;
    private final SessionRewindService rewindService;
    private final WorkspaceChangeService changeService;
    /** version-inspect: 按文件列版本历史(只读) */
    private final FileVersionService fileVersionService;
    private final WorkspacePathResolver pathResolver;
    /** V4.0 产物卡: 会话内产出清单(不含 diff 正文) */
    private final WorkspaceArtifactService artifactService;
    /** V4.0 产物声明: 撤回入口 */
    private final ArtifactRegistryService artifactRegistryService;
    /** V4.0 批 2: 命令输出留存(读) */
    private final com.dcdr.agent.workspace.ExecOutputService execOutputService;
    /** V4.0 批 3: 挂起中的命令审批(B 形态) */
    private final com.dcdr.agent.workspace.ExecApprovalRequestService execApprovalService;
    /** V4.0 批 3: 恢复后要接着生成, 走与对话相同的编排链路 */
    private final com.dcdr.agent.agent.AgentOrchestrator orchestrator;
    private final OwnershipGuard ownershipGuard;
    /** SSE 空转保活: 恢复后立刻是长命令 + 长生成, 没有字节的时段会被反代/前端看门狗判为空闲 */
    private final com.dcdr.agent.common.util.SseKeepAlive sseKeepAlive;

    /**
     * 把阻塞的业务调用切到 {@code boundedElastic} 后执行。
     * <p>
     * <b>为什么不能直接 {@code currentContext().map(...)}</b>: 上下文是同步发出的,
     * {@code map} 里的代码就落在 reactor-http-nio 上 —— 而这些方法全都要查库, 撤回/变更列表
     * 还要读回收区快照与磁盘上的当前文件(见 {@code WorkspaceChangeService})。
     * 在 event loop 上做 JDBC + 文件 IO 会占死 Netty worker 线程, 期间所有 SSE 流一起卡住。
     * 与 {@code NotifyConfigController} / {@code ScheduledTaskController} 保持同一口径。
     */
    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "绑定工作区",
            description = "把某个工作区授权给本会话使用; 传空 workspaceId 表示解绑。"
                    + "V4.0: 对话会话(chat)不能绑定空间 —— 会话用途创建后不可改, 请新建工作会话")
    @ApiResponse(responseCode = "404", description = "会话或工作区不存在/无权访问")
    @ApiResponse(responseCode = "409", description = "对话会话不能绑定空间")
    @PutMapping("/workspace")
    public Mono<Result<Map<String, String>>> bind(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            SessionEntity session = requireSession(id, ctx.userId(), ctx.admin());
            String raw = body.get("workspaceId");
            // 空串与 null 同义(解绑); 统一成一个值, 后面不用再判两次
            String workspaceId = (raw == null || raw.isBlank()) ? null : raw;
            if (workspaceId != null) {
                requireAgentSession(session);
                // 只允许绑定自己的(或 admin 绑定任意)工作区, 且要求工作区本身存在
                workspaceService.requireOwned(workspaceId, ctx.userId(), ctx.admin());
            }
            sessionManager.bindWorkspace(id, workspaceId);
            return Result.success(Map.of("sessionId", id,
                    "workspaceId", workspaceId == null ? "" : workspaceId));
        }));
    }

    /**
     * 对话会话不能绑定空间(V4.0)。
     * <p>
     * <b>为什么用 409 而不是静默忽略</b>: 绑上也不会注入任何文件工具(工具过滤按用途裁),
     * 用户却会在输入框上方看到一个空间徽标 —— 那正是本次要消除的"看起来在工作"的状态。
     * 409 是"当前状态不允许这个操作", 比 400(参数错)更准确, 且能带上"新建工作会话"的引导。
     * <p>解绑不受限: 解绑是往"能力更少"的方向走, 脏数据也需要留一条清理通道。
     */
    static void requireAgentSession(SessionEntity session) {
        if (SessionMode.ofStored(session.getMode()) != SessionMode.AGENT) {
            throw new BusinessException(409,
                    "对话会话不能绑定空间; 要在目录里干活, 请新建一个工作会话(空间)");
        }
    }

    @Operation(summary = "解绑工作区", description = "解除本会话与工作区的关联, 不删除工作区, 也不动磁盘文件")
    @DeleteMapping("/workspace")
    public Mono<Result<Void>> unbind(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            sessionManager.bindWorkspace(id, null);
            return Result.<Void>success();
        }));
    }

    @Operation(summary = "查看可撤回点", description = "返回会话内的用户消息列表, 供前端在消息旁显示「撤回此轮」")
    @GetMapping("/checkpoints")
    public Mono<Result<List<SessionRewindService.Checkpoint>>> checkpoints(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() ->
                Result.success(rewindService.checkpoints(id, ctx.userId(), ctx.admin()))));
    }

    @Operation(summary = "撤回",
            description = "撤回该消息及其之后的一切。scope=FILES 只回滚文件, scope=ALL 同时删除消息。"
                    + "撤回前被外部改过的文件会被跳过并单独报告, 不会覆盖你的改动")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionRewindService.Report.class)))
    @PostMapping("/rewind")
    public Mono<Result<SessionRewindService.Report>> rewind(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            String messageId = body.get("messageId");
            if (messageId == null || messageId.isBlank()) {
                throw new BusinessException(400, "请提供 messageId(要撤回的那条用户消息)");
            }
            SessionRewindService.Scope scope = "FILES".equalsIgnoreCase(body.get("scope"))
                    ? SessionRewindService.Scope.FILES
                    : SessionRewindService.Scope.ALL;
            // 对话页传 seq(消息列表的 id 是 sessionId_seq 合成值, 不是数据库主键);
            // 文件版本列表等仍传 messageId, 二者取其一
            String seqText = body.get("seq");
            Integer seq = null;
            if (seqText != null && !seqText.isBlank()) {
                try {
                    seq = Integer.valueOf(seqText);
                } catch (NumberFormatException e) {
                    throw new BusinessException(400, "非法的 seq: " + seqText);
                }
            }
            return Result.success(rewindService.rewind(id, messageId, scope, seq));
        }));
    }

    @Operation(summary = "撤销单次文件操作",
            description = "把某一次工具调用造成的文件改动单独回滚, 不动对话与其它操作。"
                    + "opId 由工具结果携带, 前端从该次工具调用项上发起。文件在撤销前被外部改过则跳过并报告")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionRewindService.Report.class)))
    @PostMapping("/journal/{opId}/undo")
    public Mono<Result<SessionRewindService.Report>> undoOperation(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "操作 ID, 形如 op_20261026_174912_331", required = true) @PathVariable String opId) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(rewindService.undoOperation(id, opId, ctx.userId(), ctx.admin()));
        }));
    }

    @Operation(summary = "查看本会话的命令输出 (V4.0)",
            description = "返回本会话执行过的命令及输出摘要（时间倒序），供事后查报错原文。"
                    + "q 会同时匹配命令与输出正文；列表不返回完整正文，点某一条走详情接口。")
    @ApiResponse(responseCode = "200", description = "命令输出列表")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @GetMapping("/exec-outputs")
    public Mono<Result<List<com.dcdr.agent.workspace.ExecOutputService.ExecOutputView>>> execOutputs(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "搜索词: 匹配命令或输出正文") @RequestParam(required = false) String q,
            @Parameter(description = "返回条数(默认 50, 上限 200)") @RequestParam(required = false, defaultValue = "50") int limit) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(execOutputService.list(id, q, limit));
        }));
    }

    @Operation(summary = "查看某次命令的完整输出 (V4.0)",
            description = "返回留存正文（比回灌给模型的 8000 字符更长）。跨会话读不到。")
    @ApiResponse(responseCode = "200", description = "命令输出详情")
    @ApiResponse(responseCode = "404", description = "会话或输出不存在/无权访问")
    @GetMapping("/exec-outputs/{outputId}")
    public Mono<Result<com.dcdr.agent.workspace.ExecOutputService.ExecOutputDetail>> execOutput(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "留存记录 ID", required = true) @PathVariable Long outputId) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(execOutputService.get(id, outputId));
        }));
    }

    @Operation(summary = "查看本会话待确认的命令 (V4.0 批 3)",
            description = "命令审批 B 形态下发用: 返回当前审批形态(inline / resume)与挂起中的命令。"
                    + "inline 形态恒为空(卡片走 SSE + 消息回放); resume 形态下刷新、重启后靠它把卡片画回来。")
    @ApiResponse(responseCode = "200", description = "审批形态与待确认列表")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @GetMapping("/exec-approvals")
    public Mono<Result<com.dcdr.agent.workspace.ExecApprovalRequestService.PendingList>> execApprovals(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(execApprovalService.pending(id));
        }));
    }

    /**
     * 确认/拒绝一条挂起的命令, 并从落库点续跑。
     *
     * <h2>为什么返回 SSE 而不是普通 JSON</h2>
     * 恢复之后要接着生成的是模型输出(流式的), 前端也只有一套渲染器。返回同一个块协议,
     * 前端就能把这段流直接接在现有渲染里 —— 不引入"恢复专用"的第二条渲染路径。
     *
     * <h2>为什么命令参数不从前端拿</h2>
     * 执行用的是落库的命令与 cwd, 并且重算哈希与库里比对(见 {@code ExecApprovalRequestService})。
     * 前端只决定"允许还是拒绝", 决定不了"执行什么"。
     */
    @Operation(summary = "确认/拒绝挂起的命令并继续 (V4.0 批 3)",
            description = "body: {decision: \"allow\"|\"deny\"}。允许则服务端按落库的原始参数执行一次, "
                    + "把结果补进历史后返回 SSE; 拒绝则把「用户拒绝」作为结果补进历史后让模型收尾。"
                    + "同一请求只能被处理一次(重复提交返回冲突)。")
    @ApiResponse(responseCode = "200", description = "SSE 流(与 /api/chat/stream 同一种块协议)")
    @PostMapping(value = "/exec-approvals/{approvalId}/resume", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<org.springframework.http.codec.ServerSentEvent<com.dcdr.agent.dto.ChatChunk>> resumeExecApproval(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "挂起请求 ID", required = true) @PathVariable Long approvalId,
            @RequestBody Map<String, String> body) {
        return sseKeepAlive.wrap(ownershipGuard.currentContext()
                .flatMapMany(ctx -> {
                    String decision = body.get("decision");
                    // 恢复的第一件事是执行命令(可能几十秒, 最长 max-timeout 5 分钟)。若等它跑完才发首字节,
                    // 网关/反代的空闲超时会先把连接掐掉 —— 用户看到"连接异常", 而命令其实已经执行完了。
                    // 先推一块 status: 首字节立刻出去, 前端也有"正在执行"的过渡态。
                    com.dcdr.agent.dto.ChatChunk head = com.dcdr.agent.dto.ChatChunk.status(
                            "allow".equalsIgnoreCase(decision == null ? "" : decision.strip())
                                    ? "正在执行已批准的命令…" : "正在处理你的决定…");
                    return Flux.concat(
                            Flux.just(head),
                            onBlocking(() -> {
                                requireSession(id, ctx.userId(), ctx.admin());
                                return execApprovalService.decide(id, approvalId, decision,
                                        ctx.userId(), ctx.admin());
                            }).flatMapMany(res -> orchestrator.resumeChat(id, ctx.userId())));
                })
                .map(chunk -> org.springframework.http.codec.ServerSentEvent
                        .<com.dcdr.agent.dto.ChatChunk>builder().data(chunk).build())
                // 失败也要走 SSE: 前端在读流, 回一个 JSON 错误体它只会看到"连接异常", 拿不到原因
                .onErrorResume(e -> Flux.just(org.springframework.http.codec.ServerSentEvent
                        .<com.dcdr.agent.dto.ChatChunk>builder()
                        .data(com.dcdr.agent.dto.ChatChunk.error(
                                e.getMessage() == null ? "恢复命令失败" : e.getMessage(), "EXEC_APPROVAL_RESUME"))
                        .build())));
    }

    @Operation(summary = "查看本会话的文件变更",
            description = "按文件聚合变更日志, 返回改前/改后的行级 diff。未绑定工作区时返回空清单。"
                    + "改前内容取自回收区快照, 改后内容直接读磁盘 —— 因此用户在编辑器里又改过的痕迹也能看到。"
                    + "path 只看单个文件; context=full 展开整个文件(默认只给改动块前后 3 行)")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorkspaceChangeService.Changes.class)))
    @GetMapping("/changes")
    public Mono<Result<WorkspaceChangeService.Changes>> changes(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "只看这个文件(相对路径); 不传则返回全部")
            @RequestParam(required = false) String path,
            @Parameter(description = "3(默认) 或 full")
            @RequestParam(required = false, defaultValue = "3") String context) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            SessionEntity session = requireSession(id, ctx.userId(), ctx.admin());
            if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
                return Result.success(new WorkspaceChangeService.Changes(List.of(), false, 0));
            }
            WorkspaceEntity workspace = workspaceService.requireOwned(
                    session.getWorkspaceId(), session.getUserId(), true);
            boolean full = "full".equalsIgnoreCase(context);
            int ctxLines = full ? Integer.MAX_VALUE / 4 : WorkspaceChangeService.DEFAULT_CONTEXT;
            int maxLines = full ? WorkspaceChangeService.maxLinesForFull() : 200;
            String onlyPath = path == null || path.isBlank() ? null : path;
            return Result.success(changeService.list(workspace, id, onlyPath, ctxLines, maxLines));
        }));
    }

    @Operation(summary = "查看某个文件的版本历史(version-inspect)",
            description = "按会话 + 相对路径列出该文件改过哪几版(按 journal seq 升序, 同一 opId 合并)。"
                    + "传 version=<opId> 时额外返回该版相对上一版的 diff; 快照已清理则标注内容不可用。"
                    + "纯只读: 不改动文件、journal 或回收区。"
                    + "未绑定工作区时返回空清单")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = VersionList.class)))
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @GetMapping("/files/versions")
    public Mono<Result<VersionList>> fileVersions(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "工作区内的相对路径", required = true) @RequestParam String path,
            @Parameter(description = "要看 diff 的版本 opId; 不传则只返回列表") @RequestParam(required = false) String version) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            SessionEntity session = requireSession(id, ctx.userId(), ctx.admin());
            VersionList empty = new VersionList(path, List.of(), null, null);
            if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
                return Result.success(empty);
            }
            WorkspaceEntity workspace = workspaceService.requireOwned(
                    session.getWorkspaceId(), session.getUserId(), true);
            // 路径校验必须先于读 journal: 越界/.. 统一 400, 沿用既有文案
            pathResolver.resolve(workspace, path, WorkspaceIntent.READ);
            return Result.success(fileVersionService.versions(workspace, id, path, version));
        }));
    }

    @Operation(summary = "本会话的产出清单(产物卡)",
            description = "开关开启时只返回模型显式声明的交付物; 关闭时回退为 journal 推导"
                    + "(changeType=added && active), 与升级前一致。"
                    + "增删行数仍取自 /changes 的同一份统计, 只是不带 diff 正文 —— "
                    + "对话框里的产物卡一次要渲染十几张, 每条都捎上 diff 会让首屏多背几百 KB。"
                    + "`exists` 是磁盘现状(实时), `reverted` 是声明状态, 两者独立。"
                    + "未绑定工作区时返回空清单")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorkspaceArtifactService.ArtifactList.class)))
    @GetMapping("/artifacts")
    public Mono<Result<WorkspaceArtifactService.ArtifactList>> artifacts(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @Parameter(description = "回看天数(默认 30, 上限 365)") @RequestParam(required = false) Integer days) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            SessionEntity session = requireSession(id, ctx.userId(), ctx.admin());
            if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
                return Result.success(new WorkspaceArtifactService.ArtifactList(List.of(), false));
            }
            WorkspaceEntity workspace = workspaceService.requireOwned(
                    session.getWorkspaceId(), session.getUserId(), true);
            return Result.success(artifactService.listForSession(workspace, id, days));
        }));
    }

    @Operation(summary = "撤回产物声明(幂等)",
            description = "把本次交付里的某些路径标记为已撤回。**不动文件、不动改动记录** —— "
                    + "只影响产物列表里的显示状态; 要回滚内容请走 /changes/undo。"
                    + "未匹配的路径放进 notFound, 不区分'从未声明'与'已删', 避免探测。")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = ArtifactRegistryService.WithdrawResult.class)))
    @ApiResponse(responseCode = "400", description = "paths 为空或超过 200 条")
    @ApiResponse(responseCode = "404", description = "会话不存在或无权访问")
    @PostMapping("/artifacts/withdraw")
    public Mono<Result<ArtifactRegistryService.WithdrawResult>> withdrawArtifacts(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, Object> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            SessionEntity session = requireSession(id, ctx.userId(), ctx.admin());
            if (session.getWorkspaceId() == null || session.getWorkspaceId().isBlank()) {
                throw new BusinessException(400, "会话未绑定空间");
            }
            WorkspaceEntity workspace = workspaceService.requireOwned(
                    session.getWorkspaceId(), session.getUserId(), true);
            return Result.success(artifactRegistryService.withdraw(workspace, id, readPaths(body)));
        }));
    }

    /** paths 只接受字符串数组; 类型不对时给出明确文案, 不静默当空处理 */
    private static List<String> readPaths(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("paths");
        if (!(raw instanceof List<?> list)) {
            throw new BusinessException(400, "paths 必须是字符串数组");
        }
        List<String> out = new java.util.ArrayList<>(list.size());
        for (Object item : list) {
            if (item == null) continue;
            out.add(item.toString());
        }
        return out;
    }

    @Operation(summary = "按文件撤销改动",
            description = "把某个文件在本会话里的全部未撤销改动一次性退回它最早被改动之前的状态。"
                    + "文件在撤销前被外部改过则跳过并报告")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionRewindService.Report.class)))
    @PostMapping("/changes/undo")
    public Mono<Result<SessionRewindService.Report>> undoPath(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            return Result.success(rewindService.undoPath(id, body.get("path"), ctx.userId(), ctx.admin()));
        }));
    }

    @Operation(summary = "清空本会话的全部改动",
            description = "L3 会话级撤回: 以最早一条用户消息为锚点执行撤回。"
                    + "scope=FILES(默认) 只回滚文件、保留对话; scope=ALL 同时清空消息。"
                    + "撤回前被外部改过的文件会被跳过并单独报告")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SessionRewindService.Report.class)))
    @PostMapping("/rewind-all")
    public Mono<Result<SessionRewindService.Report>> rewindAll(
            @Parameter(description = "会话 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) Map<String, String> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            requireSession(id, ctx.userId(), ctx.admin());
            SessionRewindService.Scope scope = body != null && "ALL".equalsIgnoreCase(body.get("scope"))
                    ? SessionRewindService.Scope.ALL
                    : SessionRewindService.Scope.FILES;
            return Result.success(rewindService.rewindAll(id, ctx.userId(), ctx.admin(), scope));
        }));
    }

    private SessionEntity requireSession(String id, String userId, boolean isAdmin) {
        SessionEntity session = sessionRepository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "会话不存在: " + id));
        if (!isAdmin && userId != null && !userId.equals(session.getUserId())) {
            throw new BusinessException(404, "会话不存在: " + id);
        }
        return session;
    }
}
