package com.dcdr.agent.controller;

import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.common.Result;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.dto.WorkspaceDTO;
import com.dcdr.agent.workspace.WorkspaceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * 工作区接口(V3.3 F-49)。
 * <p>
 * 归属校验用 {@link OwnershipGuard#currentContext()} 显式取当前用户, 不依赖参数传入
 * (被保护方法必须返回 {@code Mono}, 这是 {@code @EnableReactiveMethodSecurity} 的限制,
 * 与 {@code ProjectController} 保持同一写法)。
 * <p>
 * <b>三处文案必须写死</b>:
 * <ol>
 *   <li>删除工作区只解除关联, 不删磁盘文件</li>
 *   <li>升到 FULL 档等于把删除权限交给模型(删除会先进回收区, 可撤销)</li>
 *   <li>降档立即生效, 当前会话里已注册的写/删工具在下一轮对话重建工具列表时消失</li>
 * </ol>
 */
@RestController
@RequestMapping("/api/workspaces")
@RequiredArgsConstructor
@Tag(name = "工作区", description = "本地工作区管理：选择目录、授权档位、目录浏览")
public class WorkspaceController {

    private final WorkspaceService workspaceService;
    private final OwnershipGuard ownershipGuard;
    /** V4.0 批 3: 空间主页(只读文件树 / 文件预览) */
    private final com.dcdr.agent.workspace.WorkspaceBrowserService browserService;
    /** V4.0 批 3: 跨会话产物聚合 */
    private final com.dcdr.agent.workspace.WorkspaceArtifactService artifactService;
    /** V4.0 批 5: 产物导出(单文件 / 打包) */
    private final com.dcdr.agent.workspace.WorkspaceExportService exportService;
    /** V4.0 批 5: 跨会话改动汇总(只读) */
    private final com.dcdr.agent.workspace.WorkspaceActivityService activityService;
    /** V4.0: 在文件管理器中打开产物所在目录 */
    private final com.dcdr.agent.workspace.WorkspaceRevealService revealService;

    /**
     * 把阻塞的业务调用切到 {@code boundedElastic} 后执行。
     * <p>
     * <b>为什么不能直接 {@code currentContext().map(...)}</b>: 取上下文是同步发出的,
     * {@code map} 里的代码就落在 reactor-http-nio 上。而本 Controller 的每个方法都要查库,
     * {@code browse} 还要枚举目录 —— 磁盘 syscall 碰上网盘 (SMB 超时可达 30s) 会把
     * Netty worker 线程占死, 期间所有 SSE 流一起卡住。这与
     * {@code NotifyConfigController} / {@code ScheduledTaskController} 的口径保持一致。
     */
    private <T> Mono<T> onBlocking(Callable<T> body) {
        return Mono.fromCallable(body).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "工作区列表", description = "管理员返回全部, 普通用户仅自己的")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorkspaceDTO.class)))
    @GetMapping
    public Mono<Result<List<WorkspaceDTO>>> list() {
        return ownershipGuard.currentContext()
                .flatMap(ctx -> onBlocking(() -> Result.success(workspaceService.list(ctx.userId(), ctx.admin()))));
    }

    @Operation(summary = "创建工作区",
            description = "把一个目录授权给模型。accessLevel: READ(默认) / WRITE / FULL")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = WorkspaceDTO.class)))
    @PostMapping
    public Mono<Result<WorkspaceDTO>> create(@RequestBody Map<String, String> body) {
        return ownershipGuard.currentContext()
                .flatMap(ctx -> onBlocking(() -> Result.success(workspaceService.create(
                        ctx.userId(), body.get("name"), body.get("rootPath"), body.get("accessLevel")))));
    }

    @Operation(summary = "获取工作区详情")
    @ApiResponse(responseCode = "404", description = "工作区不存在或无权访问")
    @GetMapping("/{id}")
    public Mono<Result<WorkspaceDTO>> get(
            @Parameter(description = "工作区 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(workspaceService.get(id));
        }));
    }

    // ===== 空间主页(V4.0 批 3): 只读 =====

    @Operation(summary = "空间文件树(只读, 按需展开)",
            description = "只列当前这一层的目录与文件名, 不返回内容。path 为空表示空间根目录。"
                    + "前端展开一级查一级 —— 递归全量遍历在真实仓库里是几万次 syscall, 首屏会被拖死")
    @ApiResponse(responseCode = "200", description = "一层目录项")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @GetMapping("/{id}/tree")
    public Mono<Result<com.dcdr.agent.workspace.WorkspaceBrowserService.Tree>> tree(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "相对空间根的目录路径; 空 = 根") @RequestParam(required = false) String path) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(browserService.list(ws, path));
        }));
    }

    @Operation(summary = "空间产物聚合(只读)",
            description = "跨会话按空间聚合 `changeType=added` 且未撤回的文件(口径同改动面板的产物分组)。"
                    + "条目带会话 ID 与时间, 前端据此跳回对应会话。**不提供撤回** —— "
                    + "跨会话撤回会遇到'谁撤谁'的归属问题(docs/03-设计与实现/03-工作区与本地文件操作设计 第 6.4 节)")
    @ApiResponse(responseCode = "200", description = "产物列表(时间倒序)")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @GetMapping("/{id}/artifacts")
    public Mono<Result<java.util.List<com.dcdr.agent.workspace.WorkspaceArtifactService.Artifact>>> artifacts(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "回看天数(默认 30, 上限 365)") @RequestParam(required = false) Integer days) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(artifactService.list(ws, days));
        }));
    }

    @Operation(summary = "空间文件预览(只读)",
            description = "返回整文件正文(不超过 max-file-size, 二进制拒绝并标注)。"
                    + "批 1 的改动面板只有 diff, 没有整文件读取端点 —— 产物点开预览需要它")
    @ApiResponse(responseCode = "200", description = "文件内容或 binary=true")
    @ApiResponse(responseCode = "404", description = "空间/文件不存在或无权访问")
    @ApiResponse(responseCode = "413", description = "文件过大, 不支持预览")
    @GetMapping("/{id}/file")
    public Mono<Result<com.dcdr.agent.workspace.WorkspaceBrowserService.FileView>> file(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "相对空间根的文件路径", required = true) @RequestParam String path) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(browserService.read(ws, path));
        }));
    }

    // ===== 产物导出 + 改动汇总(V4.0 批 5) =====

    /** 打包导出请求体: paths 为空表示"按 days 导全部产物" */
    public record ExportRequest(List<String> paths, Integer days) {
    }

    @Operation(summary = "下载空间内单个文件",
            description = "原样流式返回文件字节(二进制同样放行 —— 用户要的就是原文件), "
                    + "与预览共用同一套路径校验。上限 agent.workspace.max-download-file-size(默认 50MB)")
    @ApiResponse(responseCode = "200", description = "文件字节流(Content-Disposition: attachment)")
    @ApiResponse(responseCode = "400", description = "路径非法 / 文件过大(业务码, 响应体为 JSON)")
    @GetMapping("/{id}/download")
    public Mono<ResponseEntity<Flux<DataBuffer>>> download(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "相对空间根的文件路径", required = true) @RequestParam String path) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            com.dcdr.agent.workspace.WorkspaceExportService.Download file = exportService.forDownload(ws, path);
            return ResponseEntity.ok()
                    // 文件名可能含中文/空格: 头里必须走 RFC 5987, 否则浏览器丢掉整个头、改用 URL 末段
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            com.dcdr.agent.workspace.WorkspaceExportService.contentDisposition(file.name()))
                    .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(file.size()))
                    // 一律 octet-stream: 用户可控内容不做内联渲染(HTML/SVG 在本站源内执行会变成存储型 XSS)
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .header("X-Content-Type-Options", "nosniff")
                    .body(com.dcdr.agent.workspace.WorkspaceExportService.stream(file.file()));
        }));
    }

    @Operation(summary = "打包导出产物(zip)",
            description = "**POST 而不是 GET 带一串 path**: URL 长度在代理层只有 2KB 级, 产物一多就被截断, "
                    + "表现是'导出的压缩包缺文件'。body {paths: [...], days?: 30}; paths 为空按 days 导全部产物。"
                    + "zip 内条目用相对空间根的路径, 不允许 .. 与绝对路径, 同名去重。"
                    + "上限: 单次 500MB / 200 条目(agent.workspace.export.*)")
    @ApiResponse(responseCode = "200", description = "zip 字节流")
    @ApiResponse(responseCode = "400", description = "没有可导出内容 / 超限 / 路径非法(业务码, 响应体为 JSON)")
    @PostMapping("/{id}/artifacts/export")
    public Mono<ResponseEntity<Flux<DataBuffer>>> exportArtifacts(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @RequestBody(required = false) ExportRequest request) {
        List<String> paths = request == null ? List.of() : request.paths();
        Integer days = request == null ? null : request.days();
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            com.dcdr.agent.workspace.WorkspaceExportService.Archive archive = exportService.pack(ws, paths, days);
            // 临时文件在流结束时删除: 不删就会在系统临时目录里堆出一份完整副本
            Flux<DataBuffer> body = com.dcdr.agent.workspace.WorkspaceExportService.stream(archive.file())
                    .doFinally(signal -> com.dcdr.agent.workspace.WorkspaceExportService
                            .deleteQuietly(archive.file()));
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            com.dcdr.agent.workspace.WorkspaceExportService.contentDisposition(archive.name()))
                    .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(archive.bytes()))
                    .contentType(MediaType.parseMediaType("application/zip"))
                    .header("X-Content-Type-Options", "nosniff")
                    .body(body);
        }));
    }

    @Operation(summary = "跨会话改动汇总(只读)",
            description = "按会话聚合近 N 天的改动条目: [{sessionId, sessionTitle, at, items:[{path, changeType, opId}]}], "
                    + "时间倒序。与产物接口的区别: 产物只认 added, 这里包含 modified/deleted。"
                    + "**不提供撤回** —— 撤回是会话粒度的操作, 跨会话会遇到'谁撤谁'(docs/03-设计与实现/03-工作区与本地文件操作设计 第 6.4 节)")
    @ApiResponse(responseCode = "200", description = "会话分组列表(时间倒序)")
    @ApiResponse(responseCode = "404", description = "空间不存在或无权访问")
    @GetMapping("/{id}/activity")
    public Mono<Result<List<com.dcdr.agent.workspace.WorkspaceActivityService.SessionActivity>>> activity(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @Parameter(description = "回看天数(默认 7, 超过 365 按 365)")
            @RequestParam(required = false) Integer days) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws = workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(activityService.list(ws, days));
        }));
    }

    @Operation(summary = "修改工作区",
            description = "改名 / 升降档位 / 开关命令执行(V4.0); 降档与关命令都立即生效。"
                    + "execEnabled 只接受 true / false; 只读档上开命令会被拒绝(命令等效于写权限)")
    @ApiResponse(responseCode = "404", description = "工作区不存在或无权访问")
    @ApiResponse(responseCode = "400", description = "档位非法 / execEnabled 非 true|false / 只读档开命令")
    @PatchMapping("/{id}")
    public Mono<Result<WorkspaceDTO>> update(
            @Parameter(description = "工作区 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        // 在进响应式链之前解析: 非法值尽早 400, 不必等查完库才发现参数不对
        Boolean execEnabled = parseExecEnabled(body.get("execEnabled"));
        Boolean execRequireApproval = parseExecEnabled(body.get("execRequireApproval"));
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            return Result.success(workspaceService.update(
                    id, body.get("name"), body.get("accessLevel"), execEnabled, execRequireApproval));
        }));
    }

    /**
     * 严格解析 {@code execEnabled}。
     * <p>
     * <b>为什么不用 {@code Boolean.parseBoolean}</b>: 它把任何非法值都静默当成 {@code false} ——
     * 表现为"用户打开了开关、实际没开", 而这种失效在界面上没有任何提示。
     * 这里只认 {@code true} / {@code false}, 其余一律 400; 不传(null/空) 表示"本轮不改这一项"。
     */
    static Boolean parseExecEnabled(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        throw new BusinessException(400, "execEnabled 只能是 true 或 false");
    }

    @Operation(summary = "删除工作区",
            description = "只解除关联并删除记录, 不会删除磁盘上的任何文件")
    @ApiResponse(responseCode = "404", description = "工作区不存在或无权访问")
    @DeleteMapping("/{id}")
    public Mono<Result<Void>> delete(
            @Parameter(description = "工作区 ID", required = true) @PathVariable String id) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            workspaceService.delete(id);
            return Result.<Void>success();
        }));
    }

    @Operation(summary = "目录浏览",
            description = "返回当前目录的子目录 + 上一级 + 本机盘符列表, 供前端逐级下钻选工作区根。"
                    + "仅管理员可用, 只返回目录不返回文件; 服务器部署形态整体禁用")
    @GetMapping("/browse")
    public Mono<Result<Map<String, Object>>> browse(
            @Parameter(description = "要展开的目录绝对路径, 不传则从用户主目录开始")
            @RequestParam(required = false) String path) {
        return ownershipGuard.currentContext()
                .flatMap(ctx -> onBlocking(() -> Result.success(workspaceService.browse(path, ctx.admin()))));
    }

    @Operation(summary = "在文件管理器中打开产物所在目录",
            description = "只打开目录, 不打开文件本身 —— 产物可能是 .exe/.bat, 直接打开等于代用户执行程序。"
                    + "受 local-mode 与 reveal-enabled 约束: 服务器/容器部署没有本机文件管理器, 直接拒绝。"
                    + "文件已被删除时仍能打开它原来所在的目录")
    @ApiResponse(responseCode = "200", description = "已打开, 返回目录绝对路径")
    @ApiResponse(responseCode = "403", description = "该能力已关闭")
    @ApiResponse(responseCode = "404", description = "空间不存在、无权访问, 或文件所在目录已不存在")
    @PostMapping("/{id}/reveal")
    public Mono<Result<Map<String, String>>> reveal(
            @Parameter(description = "空间 ID", required = true) @PathVariable String id,
            @RequestBody Map<String, String> body) {
        return ownershipGuard.currentContext().flatMap(ctx -> onBlocking(() -> {
            com.dcdr.agent.entity.WorkspaceEntity ws =
                    workspaceService.requireOwned(id, ctx.userId(), ctx.admin());
            String dir = revealService.revealFolder(ws, body == null ? null : body.get("path"));
            return Result.success(Map.of("path", dir));
        }));
    }
}
