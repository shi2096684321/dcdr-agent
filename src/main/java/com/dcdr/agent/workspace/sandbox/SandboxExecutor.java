package com.dcdr.agent.workspace.sandbox;

import java.nio.file.Path;

/**
 * 空间内命令的<b>执行后端</b>(V4.0 批 5④) —— 回答"这条命令在哪跑"。
 *
 * <h2>为什么单独抽这层</h2>
 * 批 1~4 里 {@code WorkspaceExecService} 直接拿 {@link ProcessBuilder} 起宿主进程, 于是"换个执行环境"
 * 等于重写整个执行体(六道闸、编码、截断、审计全缠在一起)。抽出后端后, 换沙箱只是换一个 bean:
 * <ul>
 *   <li>{@link HostProcessExecutor} —— 宿主进程, 默认后端, 行为与批 4 逐字一致;</li>
 *   <li>{@link ContainerExecutor} —— 容器内执行(经 opensandbox-server), 空间根 bind mount 到同一路径;</li>
 *   <li>{@link AutoSandboxExecutor} —— 优先容器, 容器不可用时退回宿主并<b>在结果里明示</b>。</li>
 * </ul>
 *
 * <h2>边界: 接口只负责"跑", 不负责"能不能跑"</h2>
 * 三层授权、cwd 锁定、黑名单、审批凭证、输出编码/截断、审计, <b>全部留在 </b>{@code WorkspaceExecService}。
 * 后端只拿到"已经过完闸的命令 + 已封顶的超时 + 已校验存在的 cwd"。
 * 反过来把闸放进后端, 会让"换沙箱"顺带改掉安全语义 —— 那正是这一项要避免的事。
 *
 * <h2>失败语义</h2>
 * 只在<b>命令还没开始跑</b>时表示"这个后端用不了"({@link SandboxUnavailableException}) ——
 * 否则 {@link AutoSandboxExecutor} 退回宿主就会把同一条命令跑两遍, 其中一遍可能已经改了文件。
 */
public interface SandboxExecutor {

    /**
     * 单次读取的输出字节上界(3MB)。
     * <p>
     * 不设上限的话, 一条 {@code npm install} 或 {@code cat 大文件} 就能把堆吃满;
     * 3MB 足够覆盖 8000 字符的回灌上限(中文按 UTF-8 3 字节/字算也还有两个数量级余量)。
     * <p>定义在接口上: 宿主后端用它封顶读取, 服务层用它判定"读缓冲触顶 = 输出被截断"。
     */
    int MAX_OUTPUT_BYTES = 3 * 1024 * 1024;

    /** 后端标识, 用于日志与审计: {@code host} / {@code container}(路由用的 auto 不出现) */
    String id();

    /**
     * 执行一条命令。调用方已保证: 授权通过、cwd 存在、黑名单未命中、审批凭证已消费、超时已封顶。
     *
     * @param cwd            工作目录(空间根)
     * @param command        命令原文
     * @param timeoutSeconds 超时(秒); 到点必须真的终止(宿主杀进程树 / 容器销毁整个沙箱)
     * @throws SandboxUnavailableException 仅当命令<b>尚未开始执行</b>而后端不可用
     */
    ExecOutcome exec(Path cwd, String command, int timeoutSeconds);

    /**
     * 一次执行的结果。
     *
     * @param output      原始字节 —— 不在后端解码: 宿主可能是 GBK, 容器一定是 UTF-8,
     *                    解码口径紧跟平台(见 {@code WorkspaceExecService#decode})
     * @param exitCode    进程退出码, 超时为 -1(与批 4 同口径)
     * @param timedOut    是否超时被终止
     * @param durationMs  端到端耗时
     * @param venue       实际执行位置: {@code host} / {@code container}。审计要能回答"这条命令在哪跑的"
     * @param notice      非空时作为工具结果的<b>首行</b> —— 用于"你以为是容器, 其实是宿主"这种情况
     */
    record ExecOutcome(byte[] output, int exitCode, boolean timedOut, long durationMs,
                       String venue, String notice) {
    }
}
