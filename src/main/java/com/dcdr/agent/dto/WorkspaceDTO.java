package com.dcdr.agent.dto;

import com.dcdr.agent.workspace.WorkspaceAccess;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 工作区 DTO(V3.3 F-49)。
 * <p>
 * {@code rootPath} 原样返回真实绝对路径 —— 用户必须能随时确认"模型到底在读哪个目录",
 * 这是安全感的来源, 不做任何脱敏或简化。
 */
@Data
@Schema(description = "工作区信息")
public class WorkspaceDTO {

    @Schema(description = "工作区 ID")
    private String id;

    @Schema(description = "名称")
    private String name;

    @Schema(description = "真实绝对路径")
    private String rootPath;

    @Schema(description = "授权档位", allowableValues = {"READ", "WRITE", "FULL"})
    private WorkspaceAccess accessLevel;

    @Schema(description = "是否允许模型在该目录执行命令 (V4.0)；默认关闭，命令副作用不可撤回")
    private boolean execEnabled;

    /**
     * 执行命令前是否需用户确认（V4.0 批 2）。
     * <p>与 {@link #execEnabled} 正交：一个管"允不允许跑"，一个管"跑之前问不问"。
     */
    @Schema(description = "执行命令前是否需用户确认；默认开启")
    private boolean execRequireApproval = true;

    /**
     * 部署方是否启用了命令执行能力({@code agent.workspace.exec.enabled})。
     * <p>
     * 与 {@link #execEnabled} 是两个不同的问题: 前者回答"本次部署是否提供这个能力",
     * 后者回答"这个空间是否打开了它"。前端据此决定开关是渲染还是整体隐藏 ——
     * 部署方没开时, 用户在一个永远开不了的开关上点来点去只会困惑。
     */
    @Schema(description = "部署方是否启用了命令执行能力(V4.0)；false 时空间开关整体不可用")
    private boolean execAvailable;

    @Schema(description = "创建时间")
    private LocalDateTime createdAt;

    @Schema(description = "更新时间")
    private LocalDateTime updatedAt;
}
