package com.dcdr.agent.workspace.sandbox;

import com.dcdr.agent.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * 宿主进程后端 —— {@code WorkspaceExecService} 批 4 那套 {@link ProcessBuilder} 实现的原文搬迁。
 *
 * <h2>搬迁口径: 行为一字不改</h2>
 * 这里的每一处都是踩出来的, 不是随手写的, 所以<b>只搬家不改逻辑</b>:
 * <ul>
 *   <li>壳层见 {@link #shellCommand(String)} —— Windows 上 npm/git 是 {@code .cmd}, 不走 {@code cmd /c} 起不来;</li>
 *   <li>边跑边读见 {@link #drain} —— 只 {@code waitFor} 再读, 子进程写满管道会永久阻塞, 表现为"莫名超时";</li>
 *   <li>杀整棵树见 {@link #killTree} —— 只杀壳层, 孙进程还在写文件, "已终止"就是假话;</li>
 *   <li>3MB 读上限见 {@link SandboxExecutor#MAX_OUTPUT_BYTES}。</li>
 * </ul>
 *
 * <p><b>它仍然是"没有隔离"</b>: 命令里写绝对路径、起子进程、访问网络都不在覆盖范围内。
 * 容器后端降低的是"误伤宿主"的风险, 不是"命令做错事"的风险 —— 审批门(A 形态)两边都必须保留。
 */
@Slf4j
public class HostProcessExecutor implements SandboxExecutor {

    /** 后端标识: 写进审计, 让"这条命令在哪跑的"事后可查 */
    public static final String ID = "host";

    @Override
    public String id() {
        return ID;
    }

    @Override
    public ExecOutcome exec(Path cwd, String command, int timeoutSeconds) {
        long startNanos = System.nanoTime();
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int exitCode;
        boolean timedOut = false;
        Process process = null;
        try {
            ProcessBuilder builder = new ProcessBuilder(shellCommand(command));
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
        return new ExecOutcome(buffer.toByteArray(), exitCode, timedOut, durationMs, ID, null);
    }

    /**
     * 平台壳层: Windows 用 {@code cmd.exe /c}, 其余用 {@code /bin/sh -c}。
     * 不是"多给一层权力", 而是 Windows 上的 npm/git 本身就是 .cmd; {@code &&} 与管道也只有壳层能表达。
     */
    private static List<String> shellCommand(String command) {
        if (isWindows()) {
            return List.of("cmd.exe", "/c", command);
        }
        return List.of("/bin/sh", "-c", command);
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

    /** 持续读取子进程输出直到 EOF; 超过上限后继续读但丢弃, 避免子进程因管道写满而卡死 */
    private static void drain(Process process, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[8192];
        try (InputStream in = process.getInputStream()) {
            int read;
            int total = 0;
            while ((read = in.read(chunk)) != -1) {
                if (total >= MAX_OUTPUT_BYTES) continue;
                int take = Math.min(read, MAX_OUTPUT_BYTES - total);
                buffer.write(chunk, 0, take);
                total += take;
            }
        } catch (IOException e) {
            log.debug("读取命令输出结束: {}", e.getMessage());
        }
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }
}
