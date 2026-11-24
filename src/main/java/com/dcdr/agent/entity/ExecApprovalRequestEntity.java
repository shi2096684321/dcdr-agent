package com.dcdr.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 挂起中的命令审批请求(V4.0 批 3, B 形态)。
 *
 * <h2>为什么必须落库</h2>
 * A 形态把"待确认"只写在工具结果文本里, 于是用户必须在<b>同一轮</b>里答复 —— 浏览器/网关 60s 级断流,
 * 想 5 分钟后再点允许是常态。落一张表之后, "挂起"是状态而不是连接: SSE 可以立即结束,
 * 用户十分钟后点允许仍然能从这一行恢复。
 *
 * <h2>为什么状态要和凭证哈希一起存</h2>
 * 恢复时<b>只能用落库的原始参数执行</b>, 不能信前端传回来的命令文本。哈希一起存是为了在恢复前
 * 重算一次 {@code sha256(命令 + cwd)}: 库被改过就拒绝恢复, 而不是照着改过的命令去跑。
 *
 * <h2>恢复锚点</h2>
 * 锚点是 {@code (session_id, tool_call_id)}: 它精确定位"哪一次工具调用在等确认", 恢复时把结果
 * 补写成那条 tool 消息即可。{@code resume_round} 只是留痕, 不参与定位 —— 消息历史本身已经是顺序的。
 */
@Data
@Entity
@Schema(description = "V4.0 挂起中的命令审批请求")
@Table(name = "exec_approval_requests")
public class ExecApprovalRequestEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Schema(description = "会话 ID")
    @Column(nullable = false, length = 64)
    private String sessionId;

    @Schema(description = "空间 ID")
    @Column(nullable = false, length = 64)
    private String workspaceId;

    @Schema(description = "发起这次命令的工具调用 ID(恢复时按它补写工具结果)")
    @Column(nullable = false, length = 64)
    private String toolCallId;

    @Schema(description = "命令原文(恢复时按它执行, 不接受前端传入)")
    @Column(nullable = false, length = 2000)
    private String command;

    @Schema(description = "执行目录(= 空间根目录; 与命令一起参与哈希)")
    @Column(nullable = false, length = 1024)
    private String cwd;

    @Schema(description = "sha256(命令原文 + cwd) 前 16 位")
    @Column(nullable = false, length = 32)
    private String commandHash;

    @Schema(description = "请求超时秒数(来自模型参数, 已按上限收敛)")
    @Column(nullable = false)
    private int timeoutSeconds;

    @Schema(description = "pending / approved / denied / consumed / failed")
    @Column(nullable = false, length = 16)
    private String status;

    @Schema(description = "挂起时间")
    @Column(nullable = false)
    private LocalDateTime createdAt;

    @Schema(description = "用户做出选择的时间")
    private LocalDateTime decidedAt;

    @Schema(description = "做选择的用户")
    @Column(length = 64)
    private String decidedBy;

    @Schema(description = "留痕: 挂起发生在第几轮工具调用(不参与恢复定位)")
    private Integer resumeRound;

    @Schema(description = "执行失败/被闸拒绝时的原因")
    @Column(length = 1024)
    private String error;
}
