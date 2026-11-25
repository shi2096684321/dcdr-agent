package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.sandbox.SandboxExecutor;
import com.dcdr.agent.workspace.sandbox.SandboxUnavailableException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 空间内命令执行(V4.0, 第 7 节) —— {@code workspace_exec} 的执行体。
 *
 * <h2>六道执行侧的闸(顺序固定)</h2>
 * <ol>
 *   <li><b>三层授权</b>: 部署级 {@code agent.workspace.exec.enabled} + 空间级 {@code workspaces.exec_enabled}
 *       + 档位 {@code >= WRITE}。注入期已经过滤过一遍, 这里再校一次 —— holder 里的空间值可能是
 *       别处塞进来的(定时任务 / 工作流路径不经过 Controller)。</li>
 *   <li><b>工作目录锁定</b>: cwd 固定为空间的 {@code root_path}(创建时已 toRealPath), 不接受模型传目录。</li>
 *   <li><b>破坏性命令拒绝</b>: 见 {@link WorkspaceExecGuard}。</li>
 *   <li><b>超时</b>: 默认 60s, 上限 300s; 超时 {@code destroyForcibly}。</li>
 *   <li><b>输出编码</b>: 见 {@link #decode(byte[], Charset)} —— Windows 中文系统的控制台输出是 GBK,
 *       按 UTF-8 读会整段乱码, 模型拿到乱码只会重试。</li>
 *   <li><b>审计</b>: 只记命令摘要(SHA-256 前 16 位 + 前 200 字符), 与 {@code sandbox_exec} 同口径 ——
 *       命令里可能带 token。</li>
 * </ol>
 *
 * <h2>为什么用壳层执行</h2>
 * Windows 上 {@code npm} / {@code git} 是 {@code .cmd}, 不走 {@code cmd /c} 连启动都做不到;
 * {@code &&} / 管道也只有壳层能表达 —— 用户说"跑一下构建"时指的就是这些。壳层不构成额外权力:
 * 命令本来就是用户在已授权目录里允许模型发的。对应的提示词约束是另一边 ——
 * <b>模型不要自己再套一层</b> {@code cmd /c} 或 {@code powershell -Command}。
 *
 * <h2>命令在哪跑(V4.0 批 5④)</h2>
 * 上面六道闸之后, 真正的"起进程"交给 {@link SandboxExecutor}:
 * 默认宿主进程({@code backend=host}, 与批 4 逐字一致); 可切成容器({@code container})
 * 或"有容器就用容器、没有就退回宿主"( {@code auto}, 退回时结果首行会写明)。
 * <b>抽这层不是为了弱化任何一道闸</b> —— 闸全部留在这里, 后端只负责"跑"。
 *
 * <h2>边界(必须说清)</h2>
 * <b>宿主后端不是沙箱</b>: 命令里写绝对路径、起子进程、访问网络都不在覆盖范围内。
 * 容器后端降低的是"误伤宿主"的风险, <b>不是</b>"命令做错事"的风险 —— 挂进来的空间根被
 * {@code rm -rf} 一样没救, 所以审批门不因容器而取消。
 * 无论如何, <b>命令造成的改动都不进回收区、无法撤回</b>, 界面与提示词都必须写明。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceExecService {

    /** 审计动作名(与 chat / sandbox_exec 同一命名风格) */
    private static final String AUDIT_ACTION = "workspace_exec";

    /** 审计中命令摘要的长度 / 命令哈希的截断长度 */
    private static final int SNIPPET_MAX_LEN = 200;
    private static final int HASH_MAX_LEN = 16;

    /** 输出读取的字节上界(与执行后端同源: 触顶即视为截断) */
    private static final int MAX_READ_BYTES = SandboxExecutor.MAX_OUTPUT_BYTES;

    private final WorkspaceProperties properties;
    private final AuditService auditService;
    /** 命令输出留存(V4.0 批 2): 给用户事后查, 口径比回灌给模型的那份更长 */
    private final ExecOutputService outputService;
    /** 执行后端(V4.0 批 5④): host / container / auto, 由配置决定注入哪个实现 */
    private final SandboxExecutor executor;

    /**
     * 一次命令执行的结果; {@code timedOut} 与 {@code truncated} 都要如实回给模型。
     * <p>{@code outputId} 是留存记录的 ID(未开启留存或保存失败时为 null), 工具结果里会带上,
     * 用户据此在「命令」面板里查完整输出。
     * <p>{@code venue} 是实际执行位置(host/container), 只进审计; {@code notice} 非空时作为工具结果首行 ——
     * 用于"你以为是容器, 其实是宿主"这种必须当面说清的情况。
     */
    public record ExecResult(String output, int exitCode, boolean timedOut, boolean truncated,
                             long durationMs, int timeoutSeconds, Long outputId,
                             String venue, String notice) {
    }

    /**
     * 在工作区根目录内执行一条命令。
     *
     * @param workspace              已通过归属校验的空间(来自 {@link WorkspaceContextResolver#current()})
     * @param command                模型给出的原始命令
     * @param requestedTimeoutSeconds 模型请求的超时(可空); 超过配置上限时按上限执行
     * @throws BusinessException 任一闸拒绝时抛出, 文案面向模型(它需要知道为什么不行)
     */
    public ExecResult execute(WorkspaceEntity workspace, String command, Integer requestedTimeoutSeconds) {
        // V4.0 批 3 计划模式: 计划未确认时一条命令都不跑(注入期已裁掉工具, 这里是不变量的兜底)
        PlanMode.requireNotPlanning();
        WorkspaceProperties.ExecConfig config = properties.getExec();

        // 闸1: 三层授权(与注入期的判定同源, 见 WorkspaceCapability#execAllowed)
        requireAuthorized(workspace, config);

        // 闸2: 命令本身
        String cmd = command == null ? "" : command.strip();
        if (cmd.isEmpty()) {
            throw new BusinessException(400, "请提供要执行的命令");
        }
        if (cmd.length() > config.getMaxCommandChars()) {
            throw new BusinessException(400, "命令过长(" + cmd.length() + " 字符 > 上限 "
                    + config.getMaxCommandChars() + ")");
        }
        Path cwd = resolveCwd(workspace);

        int timeoutSeconds = resolveTimeout(requestedTimeoutSeconds, config);

        // 闸3: 破坏性命令 / 个人目录(拒绝也要留痕: "有人尝试过"本身是审计要回答的问题)
        String denied = WorkspaceExecGuard.rejection(cmd, config.getDenyPatterns());
        if (denied != null) {
            log.warn("空间 {} 的命令被拒绝: {}", workspace.getId(), denied);
            audit(workspace, cmd, null, denied, timeoutSeconds);
            throw new BusinessException(403, denied);
        }

        // 闸3.5: 审批凭证(执行期复核)。
        // 工具侧已经拦过一遍, 这里再校一次是为了挡住不经过工具的调用路径(workflow / 定时任务):
        // 自动链路不例外 —— 那恰恰是最不该获得额外权限的路径。凭证一次性, 取走即失效。
        if (ExecApprovalGate.requiresApproval(config.isRequireApproval(),
                !Boolean.FALSE.equals(workspace.getExecRequireApproval()))) {
            String hash = ExecApprovalGate.hash(cmd, workspace.getRootPath());
            if (!ExecApprovalHolder.consume(hash)) {
                throw new BusinessException(403,
                        "该命令需要用户先确认（命令造成的改动不可撤回）。请在会话里由用户批准后再执行");
            }
        }

        SandboxExecutor.ExecOutcome outcome;
        try {
            outcome = executor.exec(cwd, cmd, timeoutSeconds);
        } catch (SandboxUnavailableException e) {
            // 只有 backend=container 会走到这里(auto 已在 AutoSandboxExecutor 里降级)。
            // 此时命令一个字都没跑过。不静默改跑宿主 —— 部署方显式要求了强隔离, 悄悄降级比失败更糟。
            log.error("空间 {} 的命令未执行: 容器后端不可用({})", workspace.getId(), e.getMessage());
            audit(workspace, cmd, null, "容器后端不可用: " + e.getMessage(), timeoutSeconds);
            throw new BusinessException(503, "容器执行后端不可用: " + e.getMessage()
                    + "。请先启动 opensandbox-server, 或把 agent.workspace.exec.backend 改回 host / auto");
        }

        long durationMs = outcome.durationMs();
        byte[] rawBytes = outcome.output() == null ? new byte[0] : outcome.output();
        String raw = decode(rawBytes, resolveCharset(config));
        // 截断判定按"字符"而不是字节: max-output-chars 的单位是字符, 拿字节数比会误报(中文 3 字节/字)。
        // 读缓冲触顶也算截断 —— 那说明真实输出比我们能读到的更长。
        boolean truncated = rawBytes.length >= MAX_READ_BYTES
                || (config.getMaxOutputChars() > 0 && raw.strip().length() > config.getMaxOutputChars());
        String output = truncate(raw, config.getMaxOutputChars(), config.getKeepTailRatio());

        // 留存"给用户查"的那份: 用截断前的完整文本, 口径与回灌给模型的不同(见 ExecOutputService)
        Long outputId = outputService.save(WorkspaceContextHolder.sessionId(), workspace.getId(),
                cmd, outcome.exitCode(), outcome.timedOut(), durationMs, raw);
        ExecResult result = new ExecResult(output, outcome.exitCode(), outcome.timedOut(), truncated,
                durationMs, timeoutSeconds, outputId, outcome.venue(), outcome.notice());
        // 闸6: 审计(只留摘要)
        audit(workspace, cmd, result, null, timeoutSeconds);
        log.info("空间 {} 执行命令完成: backend={}, exit={}, {}ms",
                workspace.getId(), outcome.venue(), outcome.exitCode(), durationMs);
        return result;
    }

    /**
     * 工具结果文案: 退出码与耗时放在最前, 输出原样跟在后面。
     *
     * <p><b>为什么放在这里而不是工具类里</b>: A 形态(B 形态也一样)有两处会产出命令结果 ——
     * 模型调工具时的 {@code WorkspaceExecTool}, 以及用户点允许后服务端直接执行的恢复路径。
     * 两份文案一旦分叉, 用户会在"模型跑的"和"我点的"里看到两种格式, 排查时看不出是同一条命令。
     * 放到执行体旁边, 两个调用方共用同一份。
     *
     * <p>为什么要把"不可撤回"再写一遍: 工具描述只在决策前可见, 结果这里才是模型写总结时读到的内容 ——
     * 它决定最终回复里会不会提醒用户"这些是命令改的, 撤不回"。
     *
     * <p><b>首行留给"在哪跑的"</b>({@link ExecResult#notice()}): 只有降级发生时才有这一行 ——
     * {@code backend=host} 的输出与批 4 逐字一致, 不会凭空多出一行。
     */
    public static String renderResult(String command, ExecResult result) {
        StringBuilder sb = new StringBuilder(512);
        if (result.notice() != null && !result.notice().isBlank()) {
            sb.append(result.notice()).append('\n');
        }
        sb.append("命令: ").append(command == null ? "" : command.strip()).append('\n');
        if (result.timedOut()) {
            sb.append("状态: 超时(").append(result.timeoutSeconds()).append(" 秒)已强制终止, 输出可能不完整\n");
        } else {
            sb.append("退出码: ").append(result.exitCode())
                    .append(result.exitCode() == 0 ? " (成功)\n" : " (失败)\n");
        }
        sb.append("耗时: ").append(result.durationMs()).append(" ms\n");
        if (result.truncated()) {
            sb.append("（输出过长, 已按头尾保留截断）\n");
        }
        sb.append("输出:\n").append(result.output() == null || result.output().isEmpty()
                ? "(无输出)" : result.output());
        if (result.outputId() != null) {
            // 回灌给模型的输出是截断过的; 完整版在「命令」面板里, 用户查报错原文时用得上
            sb.append("\n\n(完整输出已留存, 记录 #").append(result.outputId())
                    .append("; 用户可在输入框上方的「命令」里查看)");
        }
        sb.append("\n\n提示: 命令造成的改动不进改动记录、无法撤回; 需要可撤回的文件修改请用 workspace_* 工具。");
        return sb.toString();
    }

    // ===== 闸1 =====

    private void requireAuthorized(WorkspaceEntity workspace, WorkspaceProperties.ExecConfig config) {
        if (!config.isEnabled()) {
            throw new BusinessException(403,
                    "命令执行未启用(部署级 agent.workspace.exec.enabled=false), 当前部署不允许执行任何命令");
        }
        if (!Boolean.TRUE.equals(workspace.getExecEnabled())) {
            throw new BusinessException(403,
                    "该空间未开启命令执行。需要构建/测试时, 请用户先在空间设置里打开「允许执行命令」");
        }
        if (WorkspaceCapability.of(workspace).access() == WorkspaceAccess.READ) {
            // 命令能在目录里写任意文件, READ + 可执行等于假的只读
            throw new BusinessException(403,
                    "命令执行要求空间授权至少为可写档, 当前是只读档");
        }
    }

    // ===== 闸2 / 闸4 =====

    private static Path resolveCwd(WorkspaceEntity workspace) {
        Path cwd = Paths.get(workspace.getRootPath());
        if (!Files.isDirectory(cwd)) {
            throw new BusinessException(400, "工作区目录不存在或不可访问: " + workspace.getRootPath());
        }
        return cwd;
    }

    private static int resolveTimeout(Integer requested, WorkspaceProperties.ExecConfig config) {
        int max = Math.max(1, config.getMaxTimeoutSeconds());
        int value = requested == null ? config.getTimeoutSeconds() : requested;
        if (value <= 0) value = config.getTimeoutSeconds();
        return Math.min(Math.max(1, value), max);
    }

    // ===== 闸5: 输出编码 =====

    /**
     * 输出编码解析: 配置优先, 否则按平台推断。
     * <p>Windows 中文系统的控制台输出是系统 ANSI 代码页(GBK/cp936), 按 UTF-8 读会整段乱码。
     * JDK 17 没有 {@code native.encoding}(JDK 18+ 才有), 但它有 {@code sun.jnu.encoding},
     * 在 zh_CN Windows 上同样是 GBK。
     */
    static Charset resolveCharset(WorkspaceProperties.ExecConfig config) {
        String configured = config.getCharset();
        if (configured != null && !configured.isBlank()) {
            try {
                return Charset.forName(configured.strip());
            } catch (Exception e) {
                log.warn("配置的输出编码不可用({}), 回退平台检测", configured);
            }
        }
        if (!isWindows()) return StandardCharsets.UTF_8;
        for (String key : new String[]{"native.encoding", "sun.jnu.encoding"}) {
            String name = System.getProperty(key);
            if (name == null || name.isBlank() || name.toUpperCase(Locale.ROOT).startsWith("UTF")) continue;
            try {
                return Charset.forName(name);
            } catch (Exception ignored) {
                // 继续尝试下一个
            }
        }
        try {
            return Charset.forName("GBK");
        } catch (Exception e) {
            return StandardCharsets.UTF_8;
        }
    }

    /**
     * 按首选编码解码, 但先给 UTF-8 一次机会。
     * <p>
     * <b>为什么方向是"先看 UTF-8"</b>: 同一台机器上 {@code cmd} 内建命令输出 GBK, 而现代 CLI
     * (git / node / rust) 多数输出 UTF-8。反过来判定不成立 —— GBK 的字节几乎总能在 GBK 里解出
     * "某种字符"(没有替换字符), 所以"用 GBK 解出来没有乱码"不能证明它真是 GBK;
     * 而 GBK 文本极少是合法 UTF-8。判据只能是"这段字节是否合法 UTF-8"。
     * <p>纯 ASCII 两种解法的结果完全一致, 不受影响。
     */
    static String decode(byte[] raw, Charset preferred) {
        if (raw == null || raw.length == 0) return "";
        if (StandardCharsets.UTF_8.equals(preferred)) return new String(raw, StandardCharsets.UTF_8);
        String utf8 = new String(raw, StandardCharsets.UTF_8);
        // 解出替换字符 = 这段字节不是合法 UTF-8, 那就按平台首选(GBK)解
        return utf8.indexOf('\uFFFD') < 0 ? utf8 : new String(raw, preferred);
    }

    // ===== 输出截断 =====

    /** 头尾保留截断: 报错结论常在末尾, 只留头部会让模型看到一堆进度条却看不到失败原因 */
    static String truncate(String text, int maxChars, double keepTailRatio) {
        if (text == null) return "";
        String body = text.strip();
        if (maxChars <= 0 || body.length() <= maxChars) return body;
        double ratio = Math.min(Math.max(keepTailRatio, 0), 0.5);
        int tail = (int) (maxChars * ratio);
        int head = maxChars - tail;
        return body.substring(0, head)
                + "\n...(输出过长已截断, 原始 " + body.length() + " 字符, 保留头 " + head + " + 尾 " + tail + " 字符)\n"
                + body.substring(body.length() - tail);
    }

    // ===== 闸6: 审计 =====

    /**
     * 记录审计。只留摘要: 命令里可能带 token / 密码, 落全量等于把凭据写进审计表。
     * <p>拒绝也要记 —— "有人试图执行 rm -rf" 是审计最该回答的问题之一。
     */
    private void audit(WorkspaceEntity workspace, String command, ExecResult result,
                       String rejectReason, int timeoutSeconds) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("commandHash", sha256Prefix(command));
            detail.put("commandSnippet", snippet(command));
            detail.put("cwd", workspace.getRootPath());
            detail.put("timeoutSeconds", timeoutSeconds);
            if (rejectReason != null) {
                detail.put("rejected", true);
                detail.put("reason", rejectReason);
            }
            if (result != null) {
                // 在哪跑的必须进审计: 换了后端之后, "这条命令是宿主执行的" 只能靠这里回答
                detail.put("backend", result.venue());
                detail.put("exitCode", result.exitCode());
                detail.put("timedOut", result.timedOut());
                detail.put("truncated", result.truncated());
                detail.put("durationMs", result.durationMs());
                detail.put("outputChars", result.output() == null ? 0 : result.output().length());
            }
            // userId 必须显式传入(审计异步线程读不到请求上下文)
            auditService.record(AUDIT_ACTION, "workspace", workspace.getId(), detail,
                    WorkspaceContextHolder.userId());
        } catch (Exception e) {
            // 审计失败不影响命令结果(命令已经执行了, 抛出去只会让模型误以为没执行)
            log.warn("命令执行审计失败: {}", e.getMessage());
        }
    }

    private static String sha256Prefix(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, HASH_MAX_LEN);
        } catch (NoSuchAlgorithmException e) {
            return "unavailable";
        }
    }

    private static String snippet(String text) {
        if (text == null) return "";
        return text.length() <= SNIPPET_MAX_LEN ? text : text.substring(0, SNIPPET_MAX_LEN) + "...";
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
