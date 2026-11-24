package com.dcdr.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 命令输出留存(V4.0 批 2)。
 * <p>
 * <b>为什么单独落表</b>: 回灌给模型的输出按 {@code max-output-chars} 截断到 8000 字符，
 * 而"三天后还想查那次构建的报错原文"要的是更完整的文本。两者口径不同 ——
 * 消息里保留给模型看的那份，表里保留给用户查的那份。
 * <p>
 * <b>为什么按会话归集</b>: 输出属于"哪次会话里的哪条命令"，脱离会话它就只是一段无主的日志。
 * 检索入口也按会话走（`GET /api/sessions/{id}/exec-outputs`）。
 */
@Data
@Entity
@Schema(description = "V4.0 命令输出留存")
@Table(name = "exec_outputs")
public class ExecOutputEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Schema(description = "会话 ID")
    @Column(nullable = false, length = 64)
    private String sessionId;

    @Schema(description = "空间 ID")
    @Column(length = 64)
    private String workspaceId;

    @Schema(description = "命令原文")
    @Column(nullable = false, length = 2000)
    private String command;

    @Schema(description = "退出码(-1 = 超时被杀)")
    @Column(nullable = false)
    private int exitCode;

    @Schema(description = "是否超时")
    @Column(nullable = false)
    private boolean timedOut;

    @Schema(description = "留存文本是否被截断")
    @Column(nullable = false)
    private boolean truncated;

    @Schema(description = "执行耗时(毫秒)")
    @Column(nullable = false)
    private long durationMs;

    @Schema(description = "输出正文(截断后的完整版, 比回灌给模型的更长)")
    @Column(columnDefinition = "TEXT")
    private String outputText;

    @Schema(description = "执行时间")
    @Column(nullable = false)
    private LocalDateTime createdAt;
}
