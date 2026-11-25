package com.dcdr.agent.workspace.sandbox;

import java.nio.file.Path;

/**
 * 容器内外的路径换算（V4.0 批 5④，Windows 支持）。
 *
 * <h2>为什么必须换算</h2>
 * 原设计是"宿主与容器内同路径"（bind mount 到同一字符串），这在 Linux 上成立，在 Windows 上
 * <b>不可能</b>：Docker 要求容器内 cwd 是 POSIX 绝对路径（以 {@code /} 开头），而宿主路径是
 * {@code E:\prog\...}。实测 {@code docker run -w "E:\..."} 直接被拒：
 * <pre>the working directory 'E:\...' is invalid, it needs to be an absolute path</pre>
 * 而"只有 Linux 能用"对一个 Windows 用户群的产品等于没做，所以改成固定挂载点 + 双向换算。
 *
 * <h2>换算规则</h2>
 * <ul>
 *   <li><b>进</b>：宿主 cwd → {@code mountTarget + 相对空间根的路径}（{@link #containerPath}）；</li>
 *   <li><b>出</b>：容器输出里的 {@code /workspace/...} → 宿主路径（{@link #toHostPath}）。</li>
 * </ul>
 * 出向替换是必要的：模型接下来会用 {@code workspace_read} 等工具按路径读文件，若它看到的是
 * {@code /workspace/src/a.js}，会把它当绝对路径传回去，然后在宿主上找不到。替换成宿主路径后，
 * 模型看到的与文件工具认的是同一套。
 *
 * <h2>它不能覆盖什么</h2>
 * 命令里**写死**绝对路径（{@code cd C:\proj}、{@code cat E:\a.txt}）在容器里依然会失败 ——
 * 容器里只有 {@code /workspace}。提示词要求用相对路径；这条限制写进了工具描述。
 */
public final class SandboxPaths {

    /** 挂载点末尾不留斜杠，便于按前缀替换 */
    private static String normalizeTarget(String mountTarget) {
        String target = mountTarget == null ? "" : mountTarget.strip();
        if (target.isEmpty()) return "/workspace";
        while (target.length() > 1 && target.endsWith("/")) {
            target = target.substring(0, target.length() - 1);
        }
        return target;
    }

    /**
     * 宿主 cwd → 容器内 cwd。
     * <p>cwd 不在空间根之下（理论上不会，但可能是符号链接或用户传了别的目录）时退回挂载点本身 ——
     * 在空间根里跑命令总比拒绝执行更有用，而且越界目录在容器里本来就不存在。
     */
    public static String containerPath(Path workspaceRoot, Path cwd, String mountTarget) {
        String target = normalizeTarget(mountTarget);
        if (workspaceRoot == null || cwd == null) return target;
        try {
            Path root = workspaceRoot.toAbsolutePath().normalize();
            Path work = cwd.toAbsolutePath().normalize();
            if (!work.startsWith(root)) return target;
            // 空 Path 的 getNameCount() 在 Java 里是 1（名字是空串），不能用它判"cwd 就是根"
            String relative = root.relativize(work).toString().replace('\\', '/');
            if (relative.isEmpty()) return target;
            // 容器内一律用正斜杠: 不能把 Windows 的 \ 带进去
            return target + "/" + relative;
        } catch (RuntimeException e) {
            // 不同盘符 / 非法路径: 退回挂载点，不让一次换算把命令拦下来
            return target;
        }
    }

    /**
     * 宿主路径 → 传给挂载配置的形式。
     * <p>Windows 下改用正斜杠（{@code E:/prog/x}）：反斜杠要经过 TOML / JSON / 命令行多层转义，
     * 而 Docker Desktop 对两种写法等价。Linux 原样返回。
     */
    public static String hostPathForMount(Path root) {
        if (root == null) return "";
        String raw = root.toAbsolutePath().normalize().toString();
        return isWindows() ? raw.replace('\\', '/') : raw;
    }

    /**
     * 容器输出 → 宿主口径。
     * <p>只替换"完整路径段"：{@code /workspace2} 不会被误伤（下一个字符既不是 {@code /} 也不是结尾）。
     */
    public static String toHostPath(String text, String mountTarget, Path workspaceRoot) {
        if (text == null || text.isEmpty()) return text;
        String target = normalizeTarget(mountTarget);
        String host = workspaceRoot == null ? "" : workspaceRoot.toAbsolutePath().normalize().toString();
        if (host.isEmpty()) return text;

        StringBuilder out = new StringBuilder(text.length());
        int from = 0;
        while (true) {
            int hit = text.indexOf(target, from);
            if (hit < 0) {
                out.append(text, from, text.length());
                break;
            }
            int after = hit + target.length();
            boolean segmentEnd = after >= text.length()
                    || text.charAt(after) == '/' || text.charAt(after) == '\\'
                    || Character.isWhitespace(text.charAt(after))
                    || text.charAt(after) == ':' || text.charAt(after) == '\'' || text.charAt(after) == '"';
            if (!segmentEnd) {
                // /workspace2 这类同前缀但不同目录: 原样保留
                out.append(text, from, after);
                from = after;
                continue;
            }
            out.append(text, from, hit).append(host);
            from = after;
        }
        // 替换后可能留下 "/workspace/" 变成 "E:\x\" 的重复分隔符 —— 交给调用方按需清理，
        // 这里不动结构: 多一个反斜杠比把路径改错安全
        return out.toString();
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private SandboxPaths() {
    }
}
