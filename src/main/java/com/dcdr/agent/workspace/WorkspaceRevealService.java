package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceEntity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 在系统文件管理器中打开产物所在目录(V4.0)。
 * <p>
 * <b>为什么单独一个类</b>: 这是全仓唯一会启动宿主 GUI 进程的地方。混进 {@link WorkspaceService}
 * 会让那个类同时承担"磁盘读写"与"OS 集成"两个变化原因, 而这里的失败分支(部署形态 / 能力开关 /
 * 目录不存在)与文件读写也完全不同。
 * <p>
 * <b>只打开目录, 不打开文件本身</b>: 产物可能是 {@code .exe / .bat / .sh}, 直接 open 等于代用户
 * 执行程序 —— 用户点的是"看看它在哪", 不是"运行它"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceRevealService {

    private final WorkspaceProperties properties;
    private final WorkspacePathResolver resolver;

    /**
     * 打开 relPath 所在目录。
     *
     * @param relPath 空间内的相对路径(文件可以不在了 —— 产物被删除时仍能打开它原来所在的目录)
     * @return 实际打开的目录绝对路径, 供前端回显
     */
    public String revealFolder(WorkspaceEntity workspace, String relPath) {
        if (!properties.isLocalMode()) {
            throw new BusinessException(503,
                    "当前为服务器部署形态, 没有本机文件管理器: 「在文件夹中打开」只在服务跑在你自己电脑上时有效");
        }
        if (!properties.isRevealEnabled()) {
            throw new BusinessException(403,
                    "「在文件夹中打开」已关闭(agent.workspace.reveal-enabled=false)");
        }
        if (relPath == null || relPath.isBlank()) {
            throw new BusinessException(400, "请提供要打开的文件路径");
        }

        // 只用解析器做归属/越界/deny 校验: 产物可能已被删除, 这里不能要求文件本身存在
        Path target = resolver.resolve(workspace, relPath, WorkspaceIntent.READ);
        Path dir = target.getParent();
        if (dir == null || !Files.isDirectory(dir)) {
            throw new BusinessException(404, "文件所在目录不存在: " + relPath);
        }
        try {
            launch(dir);
        } catch (IOException e) {
            // 容器/精简系统上没有 explorer / xdg-open 会落到这里: 说清是环境缺文件管理器,
            // 而不是让用户以为路径或权限有问题
            throw new BusinessException(500, "无法启动系统文件管理器: " + e.getMessage());
        }
        log.info("在文件管理器中打开: workspace={}, path={}, dir={}", workspace.getId(), relPath, dir);
        return dir.toString();
    }

    /**
     * 启动系统文件管理器。单独一层是为了单测能替换掉 —— 测试进程里不能真弹出一个窗口。
     * <p>
     * Windows 的 {@code explorer.exe} 成功时退出码也可能是 1, 所以只关心"进程能否启动",
     * 不去等退出码(等它还会把请求挂住几十毫秒到几百毫秒)。
     */
    void launch(Path dir) throws IOException {
        ProcessBuilder pb = command(dir);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        pb.start();
    }

    /** 各平台的"打开目录"命令; 参数用数组传, 不拼 shell(路径里的空格/引号不需要转义) */
    private static ProcessBuilder command(Path dir) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return new ProcessBuilder("explorer.exe", dir.toString());
        if (os.contains("mac")) return new ProcessBuilder("open", dir.toString());
        return new ProcessBuilder("xdg-open", dir.toString());
    }
}
