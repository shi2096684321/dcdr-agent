package com.dcdr.agent.tool;

import com.dcdr.agent.agent.todo.TodoContextHolder;
import com.dcdr.agent.agent.todo.TodoService;
import com.dcdr.agent.common.exception.BusinessException;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 任务清单工具 {@code todo_write}（V4.0 批 2）。
 *
 * <h2>它解决什么</h2>
 * 长任务里用户看到的是一串工具流水，回答不了"还剩几步"。清单是唯一能回答这个问题的东西，
 * 而它必须活过上下文压缩 —— 所以落库（{@link TodoService}），不是让模型在回复里重复列一遍。
 *
 * <h2>为什么只有一个工具、整体覆盖</h2>
 * 增删改三个工具会让模型在"该用哪个"上花轮次，而它每次给出的本来就该是"当前完整清单"。
 * 覆盖写入的代价只是一次 delete + insert，清单最多 20 条。
 *
 * <h2>为什么默认开</h2>
 * 它没有任何副作用（不碰文件、不执行命令），只是让进度可见；关掉它得到的唯一结果是
 * 用户又变回"只能看流水账"。配置项 {@code agent.todo.enabled} 用于按 §15.6 的"每个能力自带开关"回退。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "agent.todo.enabled", havingValue = "true", matchIfMissing = true)
public class TodoWriteTool extends AbstractTool {

    public static final String NAME = "todo_write";

    private final TodoService todoService;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "维护本会话的任务清单（整体覆盖：每次提交当前完整清单）。"
                + "多步任务（3 步以上）在动手前先列出 3–8 项；之后每完成一步就更新状态并重新提交完整清单。"
                + "清单会显示在界面上，用户据此判断还剩几步。传空数组表示清空（任务结束或取消时）。"
                + "状态只有三种：pending（未开始）/ in_progress（进行中）/ done（已完成）。";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("items", JsonArraySchema.builder()
                        .description("当前完整清单；数组顺序即展示顺序")
                        .items(JsonObjectSchema.builder()
                                .addProperty("text", JsonStringSchema.builder()
                                        .description("一句话描述这一步做什么（不超过 120 字）")
                                        .build())
                                .addProperty("status", JsonStringSchema.builder()
                                        .description("pending / in_progress / done")
                                        .build())
                                .required(List.of("text"))
                                .build())
                        .build())
                .required(List.of("items"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    /** 清单内容来自模型，但它只影响展示（不产生文件改动），按可信数据处理 */
    @Override
    public boolean untrustedOutput() {
        return false;
    }

    @Override
    public String execute(Map<String, Object> params) {
        String sessionId = TodoContextHolder.sessionId();
        if (sessionId == null || sessionId.isBlank()) {
            // 不抛异常: 让模型看到一句能理解的话, 而不是一个工具错误码
            return "任务清单当前不可用（缺少会话上下文）。请继续推进任务，稍后再尝试更新清单。";
        }
        List<Map<String, Object>> items = normalizeItems(params.get("items"));
        try {
            TodoService.Summary summary = todoService.replace(sessionId, items);
            return render(summary);
        } catch (BusinessException e) {
            // 校验失败的原样告诉模型: 它需要知道"哪一项不对", 才能自己改正
            log.info("任务清单更新被拒绝(session={}): {}", sessionId, e.getMessage());
            return "清单未更新：" + e.getMessage() + "\n请修正后重新提交完整清单。";
        } catch (Exception e) {
            log.warn("任务清单更新失败(session={}): {}", sessionId, e.getMessage());
            return "清单未更新（系统错误）。请继续任务，稍后再试。";
        }
    }

    /** 参数归一: 模型偶尔把 items 写成 JSON 字符串, 或元素缺 status */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> normalizeItems(Object raw) {
        if (raw == null) return List.of();
        if (raw instanceof List<?> list) {
            List<Map<String, Object>> out = new ArrayList<>(list.size());
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
            return out;
        }
        return List.of();
    }

    /**
     * 结果文案。
     * <p>必须写出"进度 x/y"与逐项状态: 模型下一轮读到的是这段文字，它要能据此判断"还差几步"，
     * 而不是靠回忆自己刚才提交了什么。
     */
    private static String render(TodoService.Summary summary) {
        if (summary.isEmpty()) {
            return "任务清单已清空。";
        }
        StringBuilder sb = new StringBuilder(256);
        sb.append("任务清单已更新（").append(summary.done()).append('/').append(summary.total()).append(" 完成）\n");
        for (TodoService.TodoItem item : summary.items()) {
            sb.append(mark(item.status())).append(' ').append(item.text()).append('\n');
        }
        if (summary.done() < summary.total()) {
            sb.append("提示：完成一步就更新状态并重新提交完整清单；收尾时把清单与最终结果一起交代。");
        } else {
            sb.append("全部完成。收尾时请对照清单确认每一项目标都已交付，再给出最终结论。");
        }
        return sb.toString();
    }

    private static String mark(String status) {
        return switch (status) {
            case TodoService.DONE -> "[x]";
            case TodoService.IN_PROGRESS -> "[>]";
            default -> "[ ]";
        };
    }
}
