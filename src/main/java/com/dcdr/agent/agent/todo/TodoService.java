package com.dcdr.agent.agent.todo;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.TodoItemEntity;
import com.dcdr.agent.repository.TodoItemRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 会话任务清单(V4.0 批 2)。
 *
 * <h2>为什么要这个清单</h2>
 * {@code ThinkingTrace} 只能展示"已经发生了什么"，回答不了"还剩几步"。长任务里用户看到的是一串
 * 工具流水 —— 跑到第 20 轮时，他自己也说不清还剩多少。清单是唯一能回答这个问题的东西，
 * 而且它必须活过上下文压缩（所以落库，而不是塞在回复文本里）。
 *
 * <h2>为什么整体覆盖</h2>
 * 模型每次给的是"当前完整清单"。让它算增删（"第 3 项删掉、第 5 项状态改成 done"）既增加出错面，
 * 又容易出现"删了但没删干净"。覆盖写入的代价只是一次 delete + insert，清单最多 20 条。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TodoService {

    /** 清单条数上限: 超过这个数说明模型把"步骤"拆成了流水账, 用户也读不过来 */
    public static final int MAX_ITEMS = 20;

    /** 单项描述长度上限(字符) */
    public static final int MAX_TEXT = 120;

    public static final String PENDING = "pending";
    public static final String IN_PROGRESS = "in_progress";
    public static final String DONE = "done";

    private static final Set<String> STATUSES = Set.of(PENDING, IN_PROGRESS, DONE);

    private final TodoItemRepository repository;

    /** 清单项(对外视图) */
    public record TodoItem(String text, String status) {
    }

    /** 清单概览: 前端进度条只用得到 items 与两个计数 */
    public record Summary(List<TodoItem> items, int done, int total) {
        /** 不参与序列化: 它是 {@code total == 0} 的同义信息, 多一个字段只会让契约含糊 */
        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean isEmpty() {
            return items.isEmpty();
        }
    }

    /**
     * 覆盖式更新清单。
     *
     * @param sessionId 会话 ID(由编排层注入, 不接受模型传参)
     * @param rawItems  模型给的完整清单; 空数组表示清空
     * @return 落库后的清单
     */
    @Transactional
    public Summary replace(String sessionId, List<Map<String, Object>> rawItems) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new BusinessException(409, "任务清单需要会话上下文（当前调用不来自会话）");
        }
        List<Map<String, Object>> safe = rawItems == null ? List.of() : rawItems;
        if (safe.size() > MAX_ITEMS) {
            throw new BusinessException(400,
                    "清单最多 " + MAX_ITEMS + " 项（当前 " + safe.size() + "）。请合并相近步骤，别把任务拆成流水账");
        }

        List<TodoItemEntity> rows = new ArrayList<>(safe.size());
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < safe.size(); i++) {
            Map<String, Object> raw = safe.get(i);
            if (raw == null) {
                throw new BusinessException(400, "第 " + (i + 1) + " 项为空");
            }
            String text = raw.get("text") == null ? "" : String.valueOf(raw.get("text")).strip();
            if (text.isEmpty()) {
                throw new BusinessException(400, "第 " + (i + 1) + " 项缺少 text");
            }
            if (text.length() > MAX_TEXT) {
                throw new BusinessException(400,
                        "第 " + (i + 1) + " 项太长（" + text.length() + " 字符 > " + MAX_TEXT + "），请写成一句话");
            }
            TodoItemEntity e = new TodoItemEntity();
            e.setSessionId(sessionId);
            e.setItemOrder(i);
            e.setText(text);
            e.setStatus(normalizeStatus(raw.get("status"), i));
            e.setUpdatedAt(now);
            rows.add(e);
        }

        // 先删后插: 覆盖语义。事务保证"删了但没插进去"不会发生
        repository.deleteBySessionId(sessionId);
        repository.saveAll(rows);
        log.info("会话 {} 任务清单更新: {} 项, 完成 {}", sessionId, rows.size(),
                rows.stream().filter(r -> DONE.equals(r.getStatus())).count());
        return summarize(rows);
    }

    /** 读取清单; 没有则返回空概览(前端据此隐藏进度条) */
    @Transactional(readOnly = true)
    public Summary list(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return new Summary(List.of(), 0, 0);
        return summarize(repository.findBySessionIdOrderByItemOrderAsc(sessionId));
    }

    /**
     * 清空清单。
     * <p>
     * <b>调用方是"历史被截断"的三条路径</b>(重新生成 / 编辑重发 / 撤回对话): 清单描述的是
     * "那段对话正在做的事", 消息都作废了, 清单留着就变成对用户的假信息 —— 表现为进度条在
     * 一个全新回答下面继续显示上一轮的 x/y。
     */
    @Transactional
    public void clear(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return;
        repository.deleteBySessionId(sessionId);
        log.info("会话 {} 任务清单已清空(历史被截断)", sessionId);
    }

    private static Summary summarize(List<TodoItemEntity> rows) {
        List<TodoItem> items = rows.stream()
                .map(r -> new TodoItem(r.getText(), r.getStatus()))
                .toList();
        int done = (int) rows.stream().filter(r -> DONE.equals(r.getStatus())).count();
        return new Summary(items, done, rows.size());
    }

    /**
     * 状态归一。
     * <p>
     * <b>为什么容忍同义词</b>: 模型经常写 {@code todo} / {@code doing} / {@code completed}。
     * 直接 400 会让它反复重试同一次调用，把轮次浪费在措辞上；归一之后代价为零，
     * 返回值里再告诉它规范写法即可。
     */
    private static String normalizeStatus(Object raw, int index) {
        if (raw == null) return PENDING;
        String s = String.valueOf(raw).strip().toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (s) {
            case "done", "completed", "complete", "finished", "finish" -> DONE;
            case "in_progress", "doing", "active", "current", "running" -> IN_PROGRESS;
            case "", "pending", "todo", "open", "waiting" -> PENDING;
            default -> throw new BusinessException(400,
                    "第 " + (index + 1) + " 项状态非法: " + s + "（只能是 pending / in_progress / done）");
        };
    }

    /** 状态集合的只读视图(工具渲染与测试共用) */
    public static Set<String> statuses() {
        return STATUSES;
    }
}
