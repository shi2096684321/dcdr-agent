package com.dcdr.agent.agent.loop;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 单会话 token 预算(V4.0 批 2)。
 * <p>
 * 这个闸最容易出两种错，都在这里锁住:
 * <ul>
 *   <li><b>误拦</b>: 配置为 0（默认关）时绝不能拦 —— 否则所有部署的对话都会在第一次工具调用后停住;</li>
 *   <li><b>不提示</b>: 到顶收尾必须明说"因预算停止"与"还缺什么"，否则用户拿到一份看起来完成、实际没做完的回答。</li>
 * </ul>
 */
class SessionTokenBudgetTest {

    @Test
    @DisplayName("预算为 0 / 负数 = 不约束(默认关)")
    void disabledByDefault() {
        assertFalse(SessionTokenBudget.exceeded(0, 1_000_000, 500_000));
        assertFalse(SessionTokenBudget.exceeded(-1, 1_000_000, 500_000));
    }

    @Test
    @DisplayName("历史累计 + 本次消耗达到上限即触发(等于也算到顶)")
    void triggersAtLimit() {
        assertTrue(SessionTokenBudget.exceeded(10_000, 8_000, 2_000), "等于上限就该停, 不能等到超");
        assertTrue(SessionTokenBudget.exceeded(10_000, 9_000, 2_000));
        assertFalse(SessionTokenBudget.exceeded(10_000, 3_000, 2_000));
    }

    @Test
    @DisplayName("本次消耗为负按 0 处理: 脏数据不能把预算判成'还没到'或提前触发")
    void clampsNegativeCurrent() {
        assertFalse(SessionTokenBudget.exceeded(10_000, 1_000, -5_000));
        assertTrue(SessionTokenBudget.exceeded(10_000, 10_000, -5_000), "历史已到顶时仍然触发");
    }

    @Test
    @DisplayName("收尾文案: 点名预算、要求列出未完成、禁止再调工具")
    void wrapUpNoticeIsExplicit() {
        String text = SessionTokenBudget.wrapUpNotice(50_000, 51_200);

        assertTrue(text.contains("预算"));
        assertTrue(text.contains("51200") || text.contains("51,200") || text.contains("51200"));
        assertTrue(text.contains("未完成"), "半成品必须被点名");
        assertTrue(text.contains("不要再尝试调用工具"));
    }

    @Test
    @DisplayName("用户提示: 说清是'整个会话'的预算, 并给出两条出路")
    void warningGivesWayOut() {
        String text = SessionTokenBudget.warning(50_000, 51_200);

        assertTrue(text.contains("本会话"));
        assertTrue(text.contains("新开一个会话"));
        assertTrue(text.contains("已完成部分如上"));
    }
}
