package com.dcdr.agent.dto;

import com.dcdr.agent.common.constant.ModelType;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

import java.util.List;

/**
 * 模型信息 DTO - 返回给前端的模型描述
 */
@Data
@Schema(description = "模型信息")
public class ModelInfo {

    /** 模型唯一标识 */
    @Schema(description = "模型唯一标识", example = "deepseek-chat")
    private String name;
    /** 模型类型 */
    @Schema(description = "模型类型", allowableValues = {"CHAT", "IMAGE", "VIDEO", "AUDIO"}, example = "CHAT")
    private ModelType type;
    /** 提供商 */
    @Schema(description = "提供商", example = "openai")
    private String provider;
    /** 模型名 */
    @Schema(description = "模型名", example = "gpt-4o")
    private String model;
    /** 显示标签 */
    @Schema(description = "显示标签", example = "GPT-4o")
    private String label;
    /** 描述 */
    @Schema(description = "描述")
    private String desc;
    /** 能力标签 */
    @Schema(description = "能力标签", example = "[\"vision\",\"function_calling\"]")
    private List<String> capabilities;
    /**
     * 该模型可调的思考强度档位(取值由厂商/型号决定: Qwen3.8 为 low/medium/xhigh,
     * OpenAI o 系为 low/medium/high)。
     * <p>空列表 = 这个模型不能按档位调整(前端显示为不可调), 与"支持但用户没设置"是两件事 ——
     * 后者由请求里 thinkingEffort 为空表示。
     */
    @Schema(description = "可调的思考强度档位；空数组表示该模型不支持按档位调整", example = "[\"low\",\"medium\",\"xhigh\"]")
    private List<String> reasoningEfforts;
    /**
     * 上下文窗口(输入 token 上限); null = 未声明, 前端不展示。
     * <p>纯展示字段: 不参与请求参数, 也不作为截断依据 —— 实际预算由 {@code agent.memory.*} 决定。
     */
    @Schema(description = "上下文窗口(输入 token 上限)；null 表示未声明", example = "1048576")
    private Integer maxInputTokens;
    /** 是否启用 */
    @Schema(description = "是否启用")
    private boolean enabled;

    /** 对应的UI模式: chat / creative */
    @Schema(description = "对应的 UI 模式", allowableValues = {"chat", "creative"}, example = "chat")
    private String uiMode;
    /** 是否为默认对话模型(后端配置 model.default-chat) */
    @Schema(description = "是否为默认对话模型", example = "false")
    @JsonProperty("isDefault")
    private boolean isDefault;
}
