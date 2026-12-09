package com.dcdr.agent.workspace.sandbox;

import com.alibaba.opensandbox.sandbox.Sandbox;
import com.alibaba.opensandbox.sandbox.config.ConnectionConfig;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.Execution;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.OutputMessage;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.RunCommandRequest;
import com.alibaba.opensandbox.sandbox.domain.models.execd.filesystem.WriteEntry;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.Host;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.NetworkPolicy;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.Volume;
import com.dcdr.agent.config.ToolsProperties;
import com.dcdr.agent.workspace.WorkspaceProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 容器后端的 SDK 出口 —— 复用 {@code OpenSandboxService}(V3.1 F-43)那套"沙箱即服务"的口径。
 *
 * <h2>为什么还用 OpenSandbox, 而不是直接 docker run</h2>
 * 项目早就定过这条线: 业务进程<b>不持有 docker.sock</b>, 只连 opensandbox-server 的 HTTP。
 * 换成 {@code docker run} 等于把"能给宿主 docker 下命令"这张牌发回给业务进程, 而沙箱的价值恰恰是把它收走。
 * 代价是容器能力依赖 opensandbox-server 在场 —— 它不在, {@code auto} 退回宿主并明示。
 *
 * <h2>挂载: 固定挂载点 + 双向路径换算</h2>
 * {@code Volume.host(宿主路径).mountPath(/workspace)} —— 不再要求两侧同路径。
 * 原因是 Windows：Docker 要求容器内 cwd 是 POSIX 绝对路径，{@code -w "E:\..."} 会被直接拒绝，
 * 而用户群是 Windows 桌面，按"只有 Linux 能用"交付等于没做。
 * <p>
 * 换算由 {@link SandboxPaths} 负责：进容器时宿主 cwd → {@code /workspace/相对路径}；
 * 出容器时把输出里的 {@code /workspace} 前缀换回宿主路径 —— 这样模型看到的路径与
 * {@code workspace_read} 等文件工具用的是同一套，它照着改文件时不会对不上。
 * <p>
 * <b>部署前提</b>: opensandbox-server 的 {@code sandbox.toml} 里 {@code [storage] allowed_host_paths}
 * 默认是空(拒绝一切宿主挂载), 必须放行空间根所在目录（Windows 上是 {@code E:\...} 这种宿主路径），
 * 否则 {@link #open} 会被服务端拒绝。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenSandboxSessionFactory implements SandboxSessionFactory {

    /** 挂载点名字: 只影响服务端侧的资源标识, 与路径无关 */
    private static final String WORKSPACE_VOLUME_NAME = "workspace";

    /** 每条命令落成的脚本路径(容器内 /tmp, 随容器销毁) */
    private static final String COMMAND_SCRIPT_PATH = "/tmp/dcdr-cmd.sh";
    /**
     * 命令 → shell 脚本正文。
     * <p>两个必须做的处理:
     * <ul>
     *   <li>CRLF 换行会让 sh 把 {@code \r} 当成命令的一部分（报 {@code command not found}），统一成 LF；</li>
     *   <li>末尾补换行：最后一行没有换行时，某些 sh 实现会丢掉最后一条命令。</li>
     * </ul>
     * 不做引号转义 —— 命令本来就是要交给 shell 的原文。
     */
    static String toShellScript(String command) {
        String text = command == null ? "" : command.replace("\r\n", "\n").replace('\r', '\n');
        return text.endsWith("\n") ? text : text + "\n";
    }

    /** 连接超时冗余(秒): 覆盖沙箱创建 + 就绪等待 + 执行 */
    private static final int CONNECTION_TIMEOUT_MARGIN_SECONDS = 30;

    /** 与 code_interpreter 共用连接口径(server 地址 / API Key / 代理), 避免出现第二个真值源 */
    private final ToolsProperties toolsProperties;
    private final WorkspaceProperties workspaceProperties;

    @Override
    public boolean available(StringBuilder reason) {
        // Windows 不再直接判死: 改成固定挂载点 + 路径换算后，Windows 与 Linux 走同一条代码路径。
        // 这里只判"服务端在不在"，镜像/挂载白名单/权限由 open() 报出真实原因。
        String host = hostOf(domain());
        int port = portOf(domain());
        int timeoutMillis = Math.max(1, workspaceProperties.getExec().getContainer().getProbeTimeoutSeconds()) * 1000;
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            return true;
        } catch (IOException | RuntimeException e) {
            // 探测失败是常态(没装容器), 用 debug 级别: 每次执行都 warn 会把日志刷满
            log.debug("容器后端探测失败({}:{}): {}", host, port, e.getMessage());
            reason.append("opensandbox-server 不可达(").append(host).append(':').append(port)
                    .append(", ").append(e.getMessage()).append(')');
            return false;
        }
    }

    @Override
    public SandboxSession open(Path workspaceRoot, int timeoutSeconds) {
        WorkspaceProperties.ContainerConfig container = workspaceProperties.getExec().getContainer();
        String hostPath = SandboxPaths.hostPathForMount(workspaceRoot);
        String mountTarget = container.getMountTarget();
        Sandbox.Builder builder = Sandbox.builder()
                .connectionConfig(connectionConfig())
                .image(container.getImage())
                .resource(Map.of("cpu", container.getCpus(), "memory", container.getMemory()))
                .volume(workspaceVolume(hostPath, mountTarget))
                // 沙箱存活超时: 服务端到期强杀, 覆盖 JVM 崩溃/网络断开导致 kill() 没发出去的场景
                .timeout(Duration.ofSeconds((long) timeoutSeconds + container.getLifetimeMarginSeconds()))
                .readyTimeout(Duration.ofSeconds(container.getReadyTimeoutSeconds()));
        if (!container.isNetworkEnabled()) {
            builder.networkPolicy(NetworkPolicy.builder()
                    .defaultAction(NetworkPolicy.DefaultAction.DENY)
                    .build());
        }
        try {
            Sandbox sandbox = builder.build();
            // 容器 id 单独记一行: kill 失败时要靠它去宿主上找残留
            log.info("容器后端已创建沙箱 {}: 宿主 {} → 容器 {}{}", sandbox.getId(), hostPath, mountTarget,
                    isWindows() ? "（Windows 路径映射）" : "");
            return new SdkSession(sandbox, workspaceRoot, mountTarget);
        } catch (SandboxUnavailableException e) {
            throw e;
        } catch (Exception e) {
            // 命令尚未开始执行 → 可降级; 原因(镜像缺失 / 挂载被拒)必须原样带给用户
            throw new SandboxUnavailableException("沙箱创建失败: " + e.getMessage(), e);
        }
    }

    /**
     * 空间根的挂载定义: 宿主路径 → 容器内固定挂载点, 可写。
     * <p>抽成包级静态方法是为了能被单测直接断言(不能靠"起个容器看看"来验证挂载与映射)。
     *
     * @param hostPath    宿主绝对路径(Windows 已转正斜杠, 见 {@link SandboxPaths#hostPathForMount})
     * @param mountTarget 容器内挂载点, 由 {@code agent.workspace.exec.container.mount-target} 配置
     */
    static Volume workspaceVolume(String hostPath, String mountTarget) {
        return Volume.builder()
                .name(WORKSPACE_VOLUME_NAME)
                .host(Host.of(hostPath))
                .mountPath(mountTarget)
                .readOnly(false)
                .build();
    }

    /** {@code localhost:18080} → {@code localhost}; 兼容带协议前缀的写法 */
    static String hostOf(String domain) {
        String value = stripScheme(domain);
        int colon = value.lastIndexOf(':');
        return colon > 0 ? value.substring(0, colon) : value;
    }

    /** {@code localhost:18080} → {@code 18080}; 缺端口时回退 8080(服务端默认) */
    static int portOf(String domain) {
        String value = stripScheme(domain);
        int colon = value.lastIndexOf(':');
        if (colon <= 0 || colon == value.length() - 1) return 8080;
        try {
            return Integer.parseInt(value.substring(colon + 1));
        } catch (NumberFormatException e) {
            return 8080;
        }
    }

    private static String stripScheme(String domain) {
        String value = domain == null ? "" : domain.strip();
        int scheme = value.indexOf("://");
        if (scheme >= 0) value = value.substring(scheme + 3);
        int slash = value.indexOf('/');
        return slash >= 0 ? value.substring(0, slash) : value;
    }

    private String domain() {
        return toolsProperties.getSandbox().getDomain();
    }

    private ConnectionConfig connectionConfig() {
        ToolsProperties.SandboxConfig sandbox = toolsProperties.getSandbox();
        long timeoutSeconds = (long) sandbox.getTimeoutSeconds()
                + sandbox.getReadyTimeoutSeconds()
                + workspaceProperties.getExec().getContainer().getReadyTimeoutSeconds()
                + CONNECTION_TIMEOUT_MARGIN_SECONDS;
        return ConnectionConfig.builder()
                .apiKey(sandbox.getApiKey())
                .domain(sandbox.getDomain())
                .protocol(sandbox.getProtocol())
                .requestTimeout(Duration.ofSeconds(timeoutSeconds))
                // 客户端与沙箱不在同一 docker bridge 网络, 无法直连沙箱内网 IP, 必须由 Server 代理转发。
                // 与 OpenSandboxService 同一条坑, 切勿去掉。
                .useServerProxy(sandbox.isUseServerProxy())
                .build();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /**
     * 真实 SDK 会话。持有 {@link Sandbox} 句柄, 只做"跑一条命令 + 销毁"两件事。
     * <p>
     * <b>命令经 {@code RunCommandRequest#command} 传给 execd</b>: 与 {@code OpenSandboxService}
     * 的用法一致。注意这条尚未在真实容器里验证过 —— 若 execd 不走 shell, {@code &&} 与管道会失效;
     * 首次真容器验收时应先跑 {@code echo a && echo b} 确认(已记入 docs/archive/TODO-施工流水-至2026-11-25.md 的待验证项)。
     */
    private final class SdkSession implements SandboxSession {

        private final Sandbox sandbox;
        /** 宿主空间根: 用于把宿主 cwd 换算成容器内路径, 以及把输出里的挂载点换回来 */
        private final Path workspaceRoot;
        private final String mountTarget;

        private SdkSession(Sandbox sandbox, Path workspaceRoot, String mountTarget) {
            this.sandbox = sandbox;
            this.workspaceRoot = workspaceRoot;
            this.mountTarget = mountTarget;
        }

        @Override
        public Output run(Path cwd, String command, int timeoutSeconds) {
            long startNanos = System.nanoTime();
            Execution execution;
            try {
                // 不指定 uid/gid(与 code_interpreter 的 65534=nobody 不同): 这里要往 bind mount 的
                // 空间根里写产物, 以 nobody 跑在绝大多数宿主目录上会直接 Permission denied。
                // 代价: POSIX 宿主上新生成的文件属主是容器内用户(镜像默认 root), 部署时需接受这一点。
                // 宿主 cwd → 容器内 cwd: Windows 上两者必然不同（见 SandboxPaths），Linux 上也会变成
                // /workspace/相对路径 —— 统一口径，避免"Linux 能跑、Windows 不能"的分叉
                String containerCwd = SandboxPaths.containerPath(workspaceRoot, cwd, mountTarget);
                // 命令落成脚本再执行: execd 对 command 是按空格切分的（实测 `sh -c "pwd; ls"` 只跑了 pwd），
                // 直接传原文会让管道、&&、引号全部失效 —— 而"跑构建"恰恰离不开这些。
                // 与 OpenSandboxService 同一个做法（写文件 + 执行解释器），也顺带解决 PATH 查找。
                // 不设 mode: 用 `sh 脚本` 显式解释，不需要可执行位；
                // 而 SDK 的 mode 是 int，服务端按八进制解析（传 493 会 500），少一个坑
                sandbox.files().write(List.of(WriteEntry.builder()
                        .path(COMMAND_SCRIPT_PATH)
                        .data(toShellScript(command))
                        .build()));
                execution = sandbox.commands().run(RunCommandRequest.builder()
                        .command("sh " + COMMAND_SCRIPT_PATH)
                        .workingDirectory(containerCwd)
                        .timeout(Duration.ofSeconds(timeoutSeconds))
                        .build());
            } catch (Exception e) {
                // 已经开始了 → 不降级(见 SandboxUnavailableException 的注释)
                throw new IllegalStateException("容器内命令执行失败: " + e.getMessage(), e);
            }
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000;
            String text = renderLogs(execution);
            Integer exitCode = execution.getExitCode();
            // execd 超时的表现形式不稳定(可能是非零退出码, 也可能没有退出码), 用耗时判定更可靠
            boolean timedOut = durationMs >= timeoutSeconds * 1000L;
            int code = timedOut || exitCode == null ? -1 : exitCode;
            return new Output(text, code, timedOut, durationMs);
        }

        @Override
        public void destroy() {
            try {
                sandbox.kill();
            } catch (Exception e) {
                // 沙箱可能已被服务端超时回收; 但必须留痕 —— 真要排查残留容器, 这行日志是唯一线索
                log.warn("沙箱 {} 销毁失败(可能已被服务端超时回收): {}", sandbox.getId(), e.getMessage());
            }
        }

        /** stdout + stderr 合并成一段文本, 并按宿主侧同一口径封顶 */
        private String renderLogs(Execution execution) {
            StringBuilder output = new StringBuilder();
            if (execution.getLogs() != null) {
                appendMessages(output, execution.getLogs().getStdout());
                List<OutputMessage> stderr = execution.getLogs().getStderr();
                if (stderr != null && !stderr.isEmpty()) {
                    appendMessages(output, stderr);
                }
            }
            String text = output.toString();
            // 容器里的 /workspace/... 换回宿主路径: 模型下一步会拿这个路径去调 workspace_read,
            // 不换的话它按 /workspace 读文件，在宿主上根本不存在
            text = SandboxPaths.toHostPath(text, mountTarget, workspaceRoot);
            // 按字符截而不是按字节截: 砍在多字节字符中间会留下替换字符, 而服务层的编码判定
            // 恰好用"解出 U+FFFD = 不是合法 UTF-8"来识别 GBK —— 那会导致整段输出被误判成 GBK
            int maxChars = SandboxExecutor.MAX_OUTPUT_BYTES / 3;
            if (text.length() <= maxChars) return text;
            return text.substring(0, maxChars);
        }

        private void appendMessages(StringBuilder target, List<OutputMessage> messages) {
            if (messages == null) return;
            for (OutputMessage message : messages) {
                if (message != null && message.getText() != null) {
                    target.append(message.getText()).append('\n');
                }
            }
        }
    }
}
