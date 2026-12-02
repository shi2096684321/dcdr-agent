package com.dcdr.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 会话 DTO
 */
@Data
@Schema(description = "会话信息（对话模式）")
public class SessionDTO {

    @Schema(description = "会话 ID")
    private String id;
    @Schema(description = "标题")
    private String title;
    @Schema(description = "会话用途 (V4.0): chat=对话; agent=工作。创建后不可改", allowableValues = {"chat", "agent"})
    private String mode;
    @Schema(description = "标题是否为自动默认标题（首个用户问题到达后自动更新）")
    private boolean titleAuto;
    @Schema(description = "默认模型")
    private String model;
    @Schema(description = "本会话挂载的知识库 ID 列表(空=未挂载)。随会话持久化: 刷新/换设备/切会话都不丢")
    private List<String> knowledgeBaseIds = new ArrayList<>();
    @Schema(description = "本会话使用的自定义 Agent ID (V3.1; 为空表示通用助手)。用于 Agent 级长期记忆归属")
    private String agentId;
    @Schema(description = "绑定的工作区 ID (V3.3 F-49; 为空表示未授权任何目录)") 
    private String workspaceId;
    @Schema(description = "计划态 (V4.0 批 3): none / planned / approved。"
            + "planned = 只出计划待确认, 此时前端显示「确认计划」入口")
    private String planState;
    @Schema(description = "会话来源 (V3.3): user=用户自己开的对话; schedule=定时任务自动执行; workflow=工作流步骤自动执行")
    private String source;
    @Schema(description = "来源聚合 ID (V3.3): 定时任务 ID 或工作流 ID; 用户会话为空")
    private String sourceRef;
    @Schema(description = "创建时间")
    private LocalDateTime createdAt;
    @Schema(description = "更新时间")
    private LocalDateTime updatedAt;

    @Schema(description = "最后一条对话内容摘要（列表展示用，最多 80 字）")
    private String lastMessagePreview;

    /** 消息列表(查询历史时返回) */
    @Schema(description = "消息列表（查询历史时返回）")
    private List<MessageDTO> messages = new ArrayList<>();
}
