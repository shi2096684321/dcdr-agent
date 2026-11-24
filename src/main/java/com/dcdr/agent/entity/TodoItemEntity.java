package com.dcdr.agent.entity;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 会话任务清单项(V4.0 批 2)。
 * <p>
 * <b>为什么落库而不是只放在回复文本里</b>: 长任务跑十几轮工具后，最早那条"我打算这么做"的清单
 * 早已被新一轮推理挤到上下文之外；而用户关心的是"还剩几步"。清单必须独立于消息存活 ——
 * 刷新、切会话、隔天回来看都还在。
 * <p>
 * <b>为什么整表覆盖而不是增量 diff</b>: 模型每次给出的是"当前完整清单"，让它算增删是多余的心智负担，
 * 也容易出现"删了但没删干净"。覆盖式写入的代价只是一次 delete + insert，清单最多 20 条。
 */
@Data
@Entity
@Schema(description = "V4.0 任务清单项")
@Table(name = "todo_items")
public class TodoItemEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Schema(description = "会话 ID")
    @Column(nullable = false, length = 64)
    private String sessionId;

    @Schema(description = "清单内顺序(0 起)")
    @Column(nullable = false)
    private int itemOrder;

    @Schema(description = "任务描述")
    @Column(nullable = false, length = 200)
    private String text;

    @Schema(description = "状态: pending / in_progress / done")
    @Column(nullable = false, length = 16)
    private String status;

    @Schema(description = "最后更新时间")
    @Column(nullable = false)
    private LocalDateTime updatedAt;
}
