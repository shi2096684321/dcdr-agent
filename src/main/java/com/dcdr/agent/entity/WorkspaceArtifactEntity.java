package com.dcdr.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * Agent 产物声明(V4.0 产物落盘)。
 * <p>
 * 一行 = 某会话把某文件显式声明为交付物。**不存文件内容** —— 文件仍在工作区原位,
 * 这里只记"哪些文件算交付物"以及展示所需的事实。
 * <p>
 * <b>为什么不实现 {@link OwnedEntity}</b>: 归属由 workspace 决定(会话 → 工作区 → 属主),
 * 再加一个 user_id 就是第二份归属真值, 两边不一致时无从判断该信哪个。
 * <p>
 * <b>为什么 first_declared_at 与 updated_at 分开</b>: 重复声明要刷新排序与时间窗口(用 updated_at),
 * 但"第一次是什么时候交的"不能被覆盖, 否则产物卡的时间线会随每次重声明漂移。
 */
@Data
@Entity
@Schema(description = "Agent 产物声明")
@Table(name = "workspace_artifacts",
        indexes = {
                @Index(name = "idx_workspace_artifact_ws_time", columnList = "workspaceId,updatedAt"),
                @Index(name = "idx_workspace_artifact_session_time", columnList = "sessionId,updatedAt")
        },
        uniqueConstraints = @UniqueConstraint(
                name = "uq_workspace_artifact_path",
                columnNames = {"sessionId", "pathKey"}))
public class WorkspaceArtifactEntity {

    @Schema(description = "内部主键(art_ + nanoTime), 不对外暴露; 对外 id 是 workspaceId::path")
    @Id
    @Column(length = 64)
    private String id;

    @Schema(description = "所属工作区 ID")
    @Column(nullable = false, length = 64)
    private String workspaceId;

    @Schema(description = "声明所属会话 ID")
    @Column(nullable = false, length = 64)
    private String sessionId;

    @Schema(description = "相对路径(清洗后), 重复声明不改写")
    @Column(nullable = false, length = 512)
    private String path;

    @Schema(description = "归一化相对路径, 唯一键的一部分")
    @Column(nullable = false, length = 512)
    private String pathKey;

    @Schema(description = "文件名")
    @Column(nullable = false, length = 255)
    private String name;

    @Schema(description = "声明时的字节数快照")
    @Column(nullable = false, columnDefinition = "bigint default 0")
    private long bytes;

    @Schema(description = "来源; 本期恒为 present_files")
    @Column(nullable = false, length = 32)
    private String source = "present_files";

    @Schema(description = "可选的一句话交付说明")
    @Column(length = 512)
    private String explanation;

    @Schema(description = "声明是否被用户撤回; 与磁盘文件是否存在无关")
    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean reverted;

    @Schema(description = "首次声明时间, 写入后不变")
    @Column(nullable = false)
    private LocalDateTime firstDeclaredAt;

    @Schema(description = "最近一次声明时间; 排序与窗口过滤用")
    @Column(nullable = false)
    private LocalDateTime updatedAt;
}
