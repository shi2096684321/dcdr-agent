package com.dcdr.agent.workspace;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 空间内命令的静态拒绝规则(V4.0 第 3 道闸)。
 *
 * <h2>它解决什么, 不解决什么</h2>
 * 黑名单只覆盖<b>已知的破坏性形态</b>({@code rm -rf}、{@code del /s /q}、{@code git reset --hard} …)。
 * 它追不上变体 —— {@code rm -rf x} 可以写成 {@code find x -delete}。所以它是"降低误伤概率"的一道闸,
 * 不是隔离边界; 真正的边界是三层授权 + 默认关闭 + 审计, 以及后续批次的审批门。
 *
 * <h2>为什么按"段 + 首词"判, 而不是整串子串匹配</h2>
 * 整串匹配会误杀 {@code npm run format}(里面有 "format")、{@code git commit -m "fix del /s"}(提交信息里带字面量)。
 * 命令先按 {@code && || ; | 换行} 切成段, 每段取首词(跳过 sudo 这类包装器)再判, 误杀会少一个数量级;
 * 代价是 {@code echo rm -rf /} 这种"只是打印"的命令不拦 —— 它也确实不危险。
 *
 * <h2>个人目录</h2>
 * 工作区可能在用户家目录下, 但命令里出现的<b>家目录/桌面/下载/文档绝对路径</b>配合删除类动词时一律拒绝:
 * 那几乎必然是"清理一下"这类误伤面最大的指令, 而它删的东西回收区救不回来。
 */
public final class WorkspaceExecGuard {

    /** 命令分隔: 一段一条命令。多行命令同样逐段判 */
    private static final String SEGMENT_SPLIT = "[\n\r;&|]+";

    /**
     * 首词就是破坏性工具的命令(与参数无关): 格式化、分区、关机。
     * <p>{@code takeown} / {@code icacls} 没有列进来: 它们改的是权限, 修权限是正当需求,
     * 只在误伤面极大的动作上拦(见下方 {@code cipher /w})。
     */
    private static final Set<String> ALWAYS_DENY = Set.of(
            "format", "mkfs", "diskpart", "shutdown", "reboot", "poweroff", "halt");

    /** 包装器: 真正执行的命令在它后面 */
    private static final Set<String> WRAPPERS = Set.of("sudo", "doas", "nohup", "env", "time");

    /** 删除类动词(用于个人目录判定) */
    private static final Set<String> DELETE_VERBS = Set.of(
            "rm", "del", "erase", "rd", "rmdir", "remove-item", "move", "mv");

    /** 危险命令的判定结果文案; null 表示放行 */
    public static String rejection(String command, List<String> extraDenyPatterns) {
        if (command == null || command.isBlank()) return "命令为空";
        String lower = command.toLowerCase(Locale.ROOT);

        // 部署方追加的黑名单: 只做子串匹配, 命中的是"这个环境里绝对不许跑"的东西
        if (extraDenyPatterns != null) {
            for (String pattern : extraDenyPatterns) {
                if (pattern != null && !pattern.isBlank() && lower.contains(pattern.toLowerCase(Locale.ROOT))) {
                    return "命令命中部署方黑名单（" + pattern + "），已拒绝执行";
                }
            }
        }

        for (String segment : lower.split(SEGMENT_SPLIT)) {
            String reason = checkSegment(segment.strip());
            if (reason != null) return reason;
        }
        return personalDirRejection(lower);
    }

    // ===== 内部 =====

    private static String checkSegment(String segment) {
        if (segment.isEmpty()) return null;
        String[] tokens = segment.split("\\s+");

        // 跳过包装器与其选项, 找到真正执行的命令
        int start = 0;
        while (start < tokens.length && WRAPPERS.contains(basename(tokens[start]))) {
            start++;
            while (start < tokens.length && tokens[start].startsWith("-")) start++;
        }
        if (start >= tokens.length) return null;

        String bin = basename(tokens[start]);
        List<String> args = List.of(tokens).subList(start + 1, tokens.length);

        // mkfs 系列(mkfs.ext4 / mkfs.xfs …)按前缀认: 文件名带文件系统后缀, 精确匹配会漏
        if (ALWAYS_DENY.contains(bin) || bin.startsWith("mkfs")) {
            return "禁止执行 `" + bin + "`（会破坏系统/磁盘，且无法撤回）";
        }
        if ("rm".equals(bin) && hasRecursive(args) && hasForce(args)) {
            return "禁止执行递归强删（`rm -rf` / `rm -fr`），请指定具体文件或改用 workspace_delete";
        }
        if (("del".equals(bin) || "erase".equals(bin)) && anyArg(args, "/s", "/f", "/q")) {
            return "禁止执行 `del /s|/f|/q`，请指定具体文件或改用 workspace_delete";
        }
        if (("rd".equals(bin) || "rmdir".equals(bin)) && anyArg(args, "/s")) {
            return "禁止执行 `rd /s`（递归删目录），无法撤回";
        }
        if ("reg".equals(bin) && args.contains("delete")) {
            return "禁止修改/删除注册表项";
        }
        if ("cipher".equals(bin) && args.contains("/w")) {
            return "禁止 `cipher /w`（擦除整块磁盘的空闲空间，耗时且不可中断）";
        }
        if ("find".equals(bin) && args.contains("-delete")) {
            return "禁止 `find -delete`（等价于递归删除）";
        }
        if ("git".equals(bin)) {
            return gitRejection(args);
        }
        return null;
    }

    /** git 的破坏性子命令: 改写远端历史 / 丢弃本地改动 / 递归清理未跟踪文件 */
    private static String gitRejection(List<String> args) {
        if (args.isEmpty()) return null;
        String sub = args.get(0);
        List<String> rest = args.subList(1, args.size());
        if ("push".equals(sub) && anyArg(rest, "-f", "--force", "--force-with-lease")) {
            return "禁止强推（git push --force）：会改写远端历史";
        }
        if ("reset".equals(sub) && rest.contains("--hard")) {
            return "禁止 `git reset --hard`：会丢弃未提交的改动且无法撤回";
        }
        if ("clean".equals(sub) && rest.stream().anyMatch(a -> a.startsWith("-") && a.contains("f"))) {
            return "禁止 `git clean -f*`：会删除未跟踪文件且无法撤回";
        }
        return null;
    }

    /** 个人目录(家目录/桌面/下载/文档)绝对路径 + 删除类动词 → 拒绝 */
    private static String personalDirRejection(String lower) {
        String normalized = lower.replace('\\', '/');
        String home = System.getProperty("user.home", "").toLowerCase(Locale.ROOT).replace('\\', '/');
        boolean touchesHome = !home.isBlank() && normalized.contains(home);
        boolean touchesPersonal = normalized.contains("/desktop/") || normalized.contains("/downloads/")
                || normalized.contains("/documents/") || normalized.contains("/桌面/")
                || normalized.contains("/下载/") || normalized.contains("/文档/");
        if (!touchesHome && !touchesPersonal) return null;

        for (String segment : normalized.split(SEGMENT_SPLIT)) {
            String[] tokens = segment.strip().split("\\s+");
            for (String token : tokens) {
                if (DELETE_VERBS.contains(basename(token))) {
                    return "禁止对个人目录（桌面/下载/文档/家目录）做清理类操作";
                }
            }
        }
        return null;
    }

    private static boolean hasRecursive(List<String> args) {
        return args.stream().anyMatch(a -> a.startsWith("--recursive") || a.matches("-[a-z]*r[a-z]*"));
    }

    private static boolean hasForce(List<String> args) {
        return args.stream().anyMatch(a -> a.startsWith("--force") || a.matches("-[a-z]*f[a-z]*"));
    }

    private static boolean anyArg(List<String> args, String... values) {
        for (String v : values) {
            if (args.contains(v)) return true;
        }
        return false;
    }

    /** 取词干: {@code C:\Windows\system32\format.com} / {@code /bin/rm} → format / rm */
    private static String basename(String token) {
        int slash = Math.max(token.lastIndexOf('/'), token.lastIndexOf('\\'));
        String name = slash >= 0 ? token.substring(slash + 1) : token;
        int dot = name.lastIndexOf('.');
        // 只剥可执行扩展名; "rm.txt" 这种参数不该被当成 rm
        if (dot > 0) {
            String ext = name.substring(dot + 1);
            if (ext.equals("exe") || ext.equals("cmd") || ext.equals("bat") || ext.equals("com") || ext.equals("ps1")) {
                name = name.substring(0, dot);
            }
        }
        return name;
    }

    private WorkspaceExecGuard() {
    }
}
