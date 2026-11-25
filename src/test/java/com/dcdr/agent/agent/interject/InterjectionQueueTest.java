package com.dcdr.agent.agent.interject;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 插话队列的三条不变量（V4.0 批 5）。
 * <p>
 * 验收里最容易坏、坏了又最难查的正是这三条：保序（用户先说的话要先到）、
 * 合并（一轮看到一条而不是五条碎片）、清空（回合结束后不残留）。
 */
class InterjectionQueueTest {

    @Test
    @DisplayName("多次插话: 按到达顺序合并成一条, 标记只出现一次")
    void mergesInArrivalOrder() {
        InterjectionQueue q = new InterjectionQueue();
        assertTrue(q.offer("先看下 utils 目录"));
        assertTrue(q.offer("算了, 先补单元测试"));
        assertEquals(2, q.size());

        String merged = q.drainMarked();
        assertTrue(merged.startsWith(InterjectionQueue.MARKER), "标记必须在首行(前端按前缀识别)");
        // 顺序: 先说的在前 —— 排队语义是"等待期间补充了这些", 不是把最新一句顶到最前
        assertTrue(merged.indexOf("先看下 utils 目录") < merged.indexOf("算了, 先补单元测试"));
        assertEquals(1, countOccurrences(merged, InterjectionQueue.MARKER),
                "合并之后只能有一个标记: 每句一个标记会让模型以为是五次独立转向");
        assertNull(q.drainMarked(), "取过一次就空了");
        assertEquals(0, q.size());
    }

    @Test
    @DisplayName("空白内容不入队; 空队列取用返回 null")
    void blankIsIgnored() {
        InterjectionQueue q = new InterjectionQueue();
        assertFalse(q.offer("   "));
        assertFalse(q.offer(null));
        assertTrue(q.isEmpty());
        assertNull(q.drainMarked());
    }

    @Test
    @DisplayName("清空后取不到任何东西(回合结束的清理) ")
    void clearDropsEverything() {
        InterjectionQueue q = new InterjectionQueue();
        q.offer("一句补充");
        q.clear();
        assertTrue(q.isEmpty());
        assertNull(q.drainMarked(),
                "回合结束后残留会让下一个问题莫名多出一段用户发言");
    }

    @Test
    @DisplayName("单条超长被截断而不是无限进上下文")
    void longEntryIsTruncated() {
        InterjectionQueue q = new InterjectionQueue();
        String huge = "字".repeat(InterjectionQueue.MAX_ENTRY_CHARS + 500);
        assertTrue(q.offer(huge));
        String merged = q.drainMarked();
        assertTrue(merged.contains("内容过长已截断"));
        // 标记 + 上限 + 截断尾巴, 不该把五千字原样带进 history
        assertTrue(merged.length() < InterjectionQueue.MAX_ENTRY_CHARS + 200);
    }

    @Test
    @DisplayName("条数到顶后拒绝新的一条(并且先说的话不被挤掉)")
    void queueIsBounded() {
        InterjectionQueue q = new InterjectionQueue();
        for (int i = 0; i < InterjectionQueue.MAX_ENTRIES; i++) {
            assertTrue(q.offer("第" + i + "句"));
        }
        assertFalse(q.offer("超出的这一句"), "到顶要如实回 false, 不能假装排上了");
        String merged = q.drainMarked();
        assertTrue(merged.contains("第0句"), "先说的话才是用户真正想补充的, 不能被后来的挤掉");
        assertFalse(merged.contains("超出的这一句"));
    }

    @Test
    @DisplayName("合并后总长有上限(插话是补一句, 不是再发一篇需求)")
    void mergedBodyIsBounded() {
        InterjectionQueue q = new InterjectionQueue();
        for (int i = 0; i < 5; i++) {
            q.offer("x".repeat(InterjectionQueue.MAX_ENTRY_CHARS));
        }
        String merged = q.drainMarked();
        assertTrue(merged.contains("补充内容过长已截断"));
        assertTrue(merged.length() < InterjectionQueue.MAX_MERGED_CHARS + 200);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
