package com.dcdr.agent.workspace.sandbox;

import com.dcdr.agent.workspace.WorkspaceProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 执行后端的条件装配(V4.0 批 5④) —— {@code agent.workspace.exec.backend} 决定注入哪个 bean。
 *
 * <h2>为什么用条件装配而不是运行时 if</h2>
 * "换沙箱 = 换一个 bean" 是这一项的核心收益: {@code WorkspaceExecService} 只依赖 {@link SandboxExecutor},
 * 不知道容器存在。运行时 if 会让这条依赖重新长回来, 下次加第三种后端(远程 executor / 云沙箱)
 * 又要回到"改执行体的 if"。
 *
 * <h2>三个后端的分工</h2>
 * <ul>
 *   <li>{@code host}(默认, 且配置缺失时也走它): 行为与批 4 完全一致 —— 升级不会让存量部署需要 Docker;</li>
 *   <li>{@code auto}: 容器优先, 不可用退回宿主并明示(见 {@link AutoSandboxExecutor});</li>
 *   <li>{@code container}: 只准容器, 不可用直接报错(见 {@link ContainerExecutor})。</li>
 * </ul>
 * <p>
 * 非法值(如 {@code backend=docker})不会落到任何一个分支, 结果是启动期缺少 {@link SandboxExecutor} bean ——
 * 故意如此: 拼错的配置必须在启动时炸, 而不是悄悄跑在宿主上。
 */
@Configuration
@RequiredArgsConstructor
public class SandboxExecutorConfiguration {

    private final WorkspaceProperties properties;
    private final SandboxSessionFactory sessionFactory;

    /** 默认后端: 宿主进程(与批 4 逐字一致) */
    @Bean
    @ConditionalOnProperty(prefix = "agent.workspace.exec", name = "backend",
            havingValue = "host", matchIfMissing = true)
    public SandboxExecutor hostSandboxExecutor() {
        return new HostProcessExecutor();
    }

    /** 只准容器: 不可用时报错, 不静默退回宿主 */
    @Bean
    @ConditionalOnProperty(prefix = "agent.workspace.exec", name = "backend", havingValue = "container")
    public SandboxExecutor containerSandboxExecutor() {
        return new ContainerExecutor(sessionFactory, properties.getExec().getContainer());
    }

    /** 容器优先, 失败降级到宿主(结果首行写明"宿主执行（容器不可用）") */
    @Bean
    @ConditionalOnProperty(prefix = "agent.workspace.exec", name = "backend", havingValue = "auto")
    public SandboxExecutor autoSandboxExecutor() {
        return new AutoSandboxExecutor(
                new ContainerExecutor(sessionFactory, properties.getExec().getContainer()),
                new HostProcessExecutor());
    }
}
