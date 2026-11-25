package com.dcdr.agent.workspace.sandbox;

import java.nio.file.Path;

/**
 * 沙箱会话工厂 —— 容器后端的唯一 SDK 出口。
 *
 * <p>拆成"探测 + 开会话"两个方法, 是因为它们在失败处理上完全不同:
 * <ul>
 *   <li>{@link #available} 失败 = 这个部署没有容器能力 → {@code auto} 退回宿主、{@code container} 直接报错;</li>
 *   <li>{@link #open} 失败 = 有容器但这次起不来(镜像缺失/挂载被拒/服务端 500) → 同样属于"还没开始跑",
 *       可以降级, 但必须把原因原样带给用户。</li>
 * </ul>
 */
public interface SandboxSessionFactory {

    /**
     * 探测容器后端是否可用。应用<b>不直连 docker.sock</b>, 所以"可用"的判据是
     * opensandbox-server 可达 + 宿主形态支持同路径挂载(见 {@link OpenSandboxSessionFactory})。
     *
     * @param reason 不可用时写入人能看懂的原因(会原样出现在工具结果与日志里)
     */
    boolean available(StringBuilder reason);

    /**
     * 创建沙箱会话: 空间根 bind mount 到<b>容器内同一路径</b>, 网络默认关闭。
     *
     * @param workspaceRoot 空间根(宿主绝对路径)
     * @param timeoutSeconds 本次命令的超时; 沙箱存活时间按它加余量, 作为容器泄漏的兜底
     * @throws SandboxUnavailableException 创建失败(命令尚未开始执行)
     */
    SandboxSession open(Path workspaceRoot, int timeoutSeconds);
}
