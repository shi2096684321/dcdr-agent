package com.dcdr.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 用户自定义模型配置 (V3.1 新增)。
 * <p>
 * 允许用户在前端自行配置 OpenAI 兼容的 LLM (base-url + apiKey + model),
 * 实现"平台内置模型(yaml/env 管理员配) + 用户自定义模型(DB, 用户自己填)"双轨。
 * <p>
 * 安全约束:
 * <ul>
 *   <li>apiKey 存储为 AES-GCM 密文 (见 {@code ApiKeyCipher}), 不进日志、不回显前端;</li>
 *   <li>按 userId 隔离, 查询/修改均需携带归属用户。</li>
 * </ul>
 */
@Data
@Entity
@EntityListeners(OwnershipFillListener.class)
@Schema(description = "用户自定义模型配置 (V3.1 新增)")
@Table(name = "user_model_configs", indexes = {
        @Index(name = "idx_umc_user", columnList = "userId")
})
public class UserModelConfigEntity implements OwnedEntity {

    @Schema(description = "主键 ID (UUID)")
    @Id
    @Column(length = 64)
    private String id;

    @Schema(description = "归属用户 ID")
    @Column(name = "user_id", nullable = false, length = 64)
    private String userId;

    /** 展示名称(用户起的别名, 参与模型下拉展示) */
    @Schema(description = "展示名称", example = "我的 DeepSeek")
    @Column(length = 128)
    private String name;

    /**
     * 模型类型: CHAT / IMAGE / VIDEO。
     * <p>存量数据(null/空)一律按 CHAT 处理, 与 V3.1 只支持对话模型的语义一致。
     * <p>列可为 NULL 是刻意的: 老库由 {@code ddl-auto=update} 直接加列时, 带 NOT NULL 且无默认值
     * 会在已有数据上直接失败。建表脚本(v4.0_schema.sql)仍按 NOT NULL DEFAULT 'CHAT' 写入。
     */
    @Schema(description = "模型类型", allowableValues = {"CHAT", "IMAGE", "VIDEO"}, example = "CHAT")
    @Column(name = "model_type", length = 16)
    private String modelType = "CHAT";

    /** 厂商名/协议: 对话=openai-compatible; 图片=openai; 视频=kling/wan */
    @Schema(description = "厂商/协议标识", example = "openai-compatible")
    @Column(length = 64)
    private String provider;

    /** OpenAI 兼容端点, 框架在其后追加 /chat/completions */
    @Schema(description = "OpenAI 兼容端点 base-url", example = "https://api.openai.com/v1")
    @Column(nullable = false, length = 512)
    private String baseUrl;

    /** 模型名 */
    @Schema(description = "模型名", example = "gpt-4o")
    @Column(nullable = false, length = 128)
    private String model;

    /**
     * 图生视频模型名(仅视频模型、wan 协议使用)。
     * <p>万相 t2v 与 i2v 是两个模型名, 不能靠改字符串推导; 留空时沿用 {@link #model}。
     */
    @Schema(description = "图生视频模型名(仅 wan 视频协议使用, 空则沿用 model)")
    @Column(name = "i2v_model", length = 128)
    private String i2vModel;

    /** AES-GCM 密文 */
    @Schema(description = "apiKey (AES-GCM 密文, 对外不回显)")
    @Column(name = "api_key_encrypted", nullable = false, length = 1024)
    private String apiKeyEncrypted;

    @Schema(description = "采样温度 (可空)")
    private Double temperature;

    @Schema(description = "最大输出 token (可空)")
    @Column(name = "max_tokens")
    private Integer maxTokens;

    /**
     * 思考档位声明(逗号分隔, 如 {@code low,medium,xhigh})。
     * <p>{@code null} = 自动(按 base-url 识别到的厂商口径); {@code none} = 用户明确声明该模型不能调档。
     * 存字符串而不是枚举/固定集合: 档位由模型决定, 平台不该维护一份会过期的全集。
     */
    @Schema(description = "思考档位声明(auto/none/逗号分隔档位)", example = "low,medium,xhigh")
    @Column(name = "thinking_efforts", length = 128)
    private String thinkingEfforts;

    @Schema(description = "是否启用 (禁用则路由时不可用)", defaultValue = "true")
    @Column(nullable = false)
    private boolean enabled = true;

    @Schema(description = "创建时间")
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Schema(description = "最后更新时间")
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}