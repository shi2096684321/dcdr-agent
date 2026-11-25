package com.dcdr.agent.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 流式中途插话请求(V4.0 批 5)。
 *
 * <p>刻意<b>不</b>复用 {@link ChatRequest}: 插话不是"再发一条消息", 它没有模型 / 图片 /
 * 知识库 / 审批凭证这些字段, 复用会让调用方以为传了就会生效(实际一个都不会读)。
 * 两个字段就是它的全部语义 —— 往哪个回合的队列里、放什么话。
 */
@Data
@Schema(description = "流式中途插话请求（V4.0 批 5）")
public class ChatInterjectRequest {

    @Schema(description = "会话 ID（必须是正在流式中的那个回合）",
            requiredMode = Schema.RequiredMode.REQUIRED, example = "a1b2c3d4")
    private String sessionId;

    /**
     * 要插的话。上限 2000 字(见 {@code InterjectionQueue#MAX_ENTRY_CHARS}),
     * 超限直接 400 而不是静默截断 —— 用户有权知道自己那句话没被完整收到。
     */
    @Schema(description = "补充内容（上限 2000 字）", requiredMode = Schema.RequiredMode.REQUIRED)
    private String message;
}
