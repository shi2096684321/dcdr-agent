package com.dcdr.agent.workspace;

import com.dcdr.agent.audit.AuditService;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.concurrent.TimeUnit;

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
 * <h2>边界(必须说清)</h2>
 * <b>这不是沙箱</b>: 命令里写绝对路径、起子进程、访问网络都不在覆盖范围内。
 * 因此它默认关闭、要求至少 WRITE 档、且<b>命令造成的改动不进回收区、无法撤回</b> ——
 * 这点与文件工具有本质区别, 界面与提示词都必须写明。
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

    /**
     * 输出读取的字节上界。
     * <p>不设上限的话, 一条 {@code npm install} 或 {@code cat 大文件} 就能把堆吃满;
     * 3MB 足够覆盖 8000 字符的输出上限(中文按 UTF-8 3 字节/字算也还有两个数量级余量)。
     */
    private static final int MAX_READ_BYTES = 3 * 1024 * 1024;

    private final WorkspaceProperties properties;
    private final AuditService auditService;
    /** 命令输出留存(V4.0 批 2): 给用户事后查, 口径比回灌给模型的那份更长 */
    private final ExecOutputService outputService;

    /**
     * 一次命令执行的结果; {@code timedOut} 与 {@code truncated} 都要如实回给模型。
     * <p>{@code outputId} 是留存记录的 ID(未开启留存或保存失败时为 null), 工具结果里会带上,
     * 用户据此在「命令」面板里查完整输出。
     */
    public record ExecResult(String output, int exitCode, boolean timedOut, boolean truncated,
                             long durationMs, int timeoutSeconds, Long outputId) {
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

        long startNanos = System.nanoTime();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int exitCode;
        boolean timedOut = false;
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(shellCommand(cmd));
            builder.directory(cwd.toFile());
            // 合并 stderr: 构建失败的结论多数写在 stderr, 分开读会让模型只看到一行进度
            builder.redirectErrorStream(true);
            process = builder.start();

            // 必须边跑边读: 只 waitFor 再读, 子进程写满管道缓冲区后会永久阻塞, 表现为"莫名超时"
            final Process running = process;
            Thread reader = new Thread(() -> drain(running, buffer), "workspace-exec-reader");
            reader.setDaemon(true);
            reader.start();

            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                timedOut = true;
                killTree(process);
                process.waitFor(5, TimeUnit.SECONDS);
            }
            reader.join(2000);
            exitCode = timedOut ? -1 : process.exitValue();
        } catch (IOException e) {
            throw new BusinessException(500, "命令启动失败: " + e.getMessage());
        } catch (InterruptedException e) {
            // 中断是"用户点了停止"这类信号: 杀掉子进程再把中断还回去, 吞掉它会让上层以为正常结束
            if (process != null) killTree(process);
            Thread.currentThread().interrupt();
            throw new BusinessException(500, "命令执行被中断");
        }

        long durationMs = (System.nanoTime() - startNanos) / 1_000_000;
        String raw = decode(buffer.toByteArray(), resolveCharset(config));
        // 截断判定按"字符"而不是字节: max-output-chars 的单位是字符, 拿字节数比会误报(中文 3 字节/字)。
        // 读缓冲触顶也算截断 —— 那说明真实输出比我们能读到的更长。
        boolean truncated = buffer.size() >= MAX_READ_BYTES
                || (config.getMaxOutputChars() > 0 && raw.strip().length() > config.getMaxOutputChars());
        String output = truncate(raw, config.getMaxOutputChars(), config.getKeepTailRatio());

        // 留存"给用户查"的那份: 用截断前的完整文本, 口径与回灌给模型的不同(见 ExecOutputService)
        Long outputId = outputService.save(WorkspaceContextHolder.sessionId(), workspace.getId(),
                cmd, exitCode, timedOut, durationMs, raw);
        ExecResult result = new ExecResult(output, exitCode, timedOut, truncated, durationMs,
                timeoutSeconds, outputId);
        // 闸6: 审计(只留摘要)
        audit(workspace, cmd, result, null, timeoutSeconds);
        log.info("空间 {} 执行命令完成: exit={}, {}ms", workspace.getId(), exitCode, durationMs);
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
     */
    public static String renderResult(String command, ExecResult result) {
        StringBuilder sb = new StringBuilder(512);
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

    /**
     * 杀整棵进程树。
     * <p>
     * 只 {@code destroyForcibly} 壳层是不够的: Windows 上 {@code cmd /c ping} 里的 ping 是壳层的
     * 子进程, 杀掉 cmd 之后孙进程还在跑 —— 它继续占着工作目录、继续写文件, 于是"超时已终止"
     * 只是对模型说了一句假话。{@code ProcessHandle.descendants()} 能把子进程一起收掉。
     */
    private static void killTree(Process process) {
        process.descendants().forEach(handle -> {
            try {
                handle.destroyForcibly();
            } catch (Exception ignored) {
                // 进程可能刚好自己退出了, 忽略
            }
        });
        process.destroyForcibly();
    }

    /**
     * 平台壳层: Windows 用 {@code cmd.exe /c}, 其余用 {@code /bin/sh -c}。
     * 理由见类注释 —— 不是"多给一层权力", 而是 Windows 上的 npm/git 本身就是 .cmd。
     */
    private static java.util.List<String> shellCommand(String command) {
        if (isWindows()) {
            return java.util.List.of("cmd.exe", "/c", command);
        }
        return java.util.List.of("/bin/sh", "-c", command);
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

    // ===== 输出读取 =====

    /** 持续读取子进程输出直到 EOF; 超过上限后继续读但丢弃, 避免子进程因管道写满而卡死 */
    private static void drain(Process process, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[8192];
        try (InputStream in = process.getInputStream()) {
            int read;
            int total = 0;
            while ((read = in.read(chunk)) != -1) {
                if (total >= MAX_READ_BYTES) continue;
                int take = Math.min(read, MAX_READ_BYTES - total);
                buffer.write(chunk, 0, take);
                total += take;
            }
        } catch (IOException e) {
            log.debug("读取命令输出结束: {}", e.getMessage());
        }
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
