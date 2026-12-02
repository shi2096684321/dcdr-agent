package com.dcdr.agent.agent.todo;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.TodoItemEntity;
import com.dcdr.agent.repository.TodoItemRepository;
import com.dcdr.agent.tool.TodoWriteTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 任务清单(V4.0 批 2)。
 * <p>
 * 锁三件事:
 * <ul>
 *   <li>覆盖语义 —— 每次都是"删旧 + 插全量"，不是增量 diff（模型算增删必然出错）；</li>
 *   <li>校验对模型友好 —— 状态写 {@code todo}/{@code completed} 要归一而不是 400，
 *       否则轮次全浪费在措辞上；条数与长度超限要明确说"哪一项不对"；</li>
 *   <li>工具结果要能回答"还剩几步"—— 模型下一轮读到的是这段文字。</li>
 * </ul>
 */
class TodoWriteTest {

    private final TodoItemRepository repository = mock(TodoItemRepository.class);
    private final TodoService service = new TodoService(repository);

    private static Map<String, Object> item(String text, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        if (status != null) m.put("status", status);
        return m;
    }

    @Test
    @DisplayName("覆盖式更新: 顺序按数组下标, 进度按 done 统计")
    @SuppressWarnings("unchecked")
    void replacesWithOrderAndCounts() {
        List<Map<String, Object>> items = List.of(
                item("读 pom.xml", "done"),
                item("改 build.gradle", "in_progress"),
                item("跑构建", null));

        TodoService.Summary summary = service.replace("s1", items);

        ArgumentCaptor<List<TodoItemEntity>> captor = ArgumentCaptor.forClass(List.class);
        verify(repository).deleteBySessionId("s1");
        verify(repository).saveAll(captor.capture());
        List<TodoItemEntity> saved = captor.getValue();
        assertEquals(3, saved.size());
        assertEquals(0, saved.get(0).getItemOrder());
        assertEquals(2, saved.get(2).getItemOrder());
        assertEquals("pending", saved.get(2).getStatus(), "缺 status 默认 pending");
        assertEquals(1, summary.done());
        assertEquals(3, summary.total());
    }

    @Test
    @DisplayName("状态同义词归一: 模型写 todo/doing/completed 不报错")
    void normalizesStatusSynonyms() {
        TodoService.Summary summary = service.replace("s1", List.of(
                item("a", "todo"),
                item("b", "doing"),
                item("c", "completed")));

        assertEquals("pending", summary.items().get(0).status());
        assertEquals("in_progress", summary.items().get(1).status());
        assertEquals("done", summary.items().get(2).status());
        assertEquals(1, summary.done());
    }

    @Test
    @DisplayName("超限与非法值: 400 且说清哪一项不对")
    void rejectsInvalidItems() {
        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < TodoService.MAX_ITEMS + 1; i++) tooMany.add(item("步骤 " + i, null));
        assertTrue(assertThrows(BusinessException.class, () -> service.replace("s1", tooMany))
                .getMessage().contains("最多"));

        assertThrows(BusinessException.class, () -> service.replace("s1", List.of(item("  ", null))));
        assertThrows(BusinessException.class, () -> service.replace("s1",
                List.of(item("x".repeat(TodoService.MAX_TEXT + 1), null))));

        BusinessException bad = assertThrows(BusinessException.class,
                () -> service.replace("s1", List.of(item("a", "halfway"))));
        assertTrue(bad.getMessage().contains("pending"), "要告诉模型合法的三个取值");

        verify(repository, never()).saveAll(anyList());
    }

    @Test
    @DisplayName("空数组 = 清空: 只删不插")
    void emptyListClears() {
        TodoService.Summary summary = service.replace("s1", List.of());

        verify(repository).deleteBySessionId("s1");
        assertEquals(0, summary.total());
        assertTrue(summary.isEmpty());
    }

    @Test
    @DisplayName("读取: 空会话返回空概览(前端据此隐藏进度条)")
    void listsEmpty() {
        when(repository.findBySessionIdOrderByItemOrderAsc("s1")).thenReturn(List.of());

        TodoService.Summary summary = service.list("s1");
        assertEquals(0, summary.total());
        assertTrue(summary.isEmpty());
        assertTrue(service.list(null).isEmpty(), "没有会话上下文时不查库");
    }

    @Test
    @DisplayName("清空: 历史被截断(重新生成/撤回)时整表删掉, 空 sessionId 不落库")
    void clearRemovesAllRows() {
        TodoItemRepository repo = mock(TodoItemRepository.class);
        TodoService todoService = new TodoService(repo);

        todoService.clear("s1");
        verify(repo).deleteBySessionId("s1");
        verify(repo, never()).saveAll(anyList());

        // 没有会话上下文时不该发出任何 SQL(调用方是"没会话"的边界, 直接返回)
        todoService.clear(null);
        todoService.clear("  ");
        verify(repo).deleteBySessionId("s1");
    }

    @Test
    @DisplayName("工具结果: 写出进度与逐项状态, 未完成时提醒持续更新")
    void toolRendersProgress() {
        TodoWriteTool tool = new TodoWriteTool(service);
        TodoContextHolder.set("s1");
        try {
            String out = tool.execute(Map.of("items", List.of(
                    item("读 pom.xml", "done"),
                    item("跑构建", "in_progress"))));

            assertTrue(out.contains("1/2 完成"), out);
            assertTrue(out.contains("[x] 读 pom.xml"));
            assertTrue(out.contains("[>] 跑构建"));
            assertTrue(out.contains("重新提交完整清单"), "不提醒的话模型只会更新一次");
        } finally {
            TodoContextHolder.clear();
        }
    }

    @Test
    @DisplayName("工具缺会话上下文: 给一句能理解的话, 不抛异常")
    void toolWithoutSession() {
        TodoWriteTool tool = new TodoWriteTool(service);

        String out = tool.execute(Map.of("items", List.of(item("a", null))));
        assertTrue(out.contains("不可用"));
        verify(repository, never()).saveAll(any());
    }
}
