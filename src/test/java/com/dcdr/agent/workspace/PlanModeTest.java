package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.session.PlanState;
import com.dcdr.agent.common.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Plan 模式的服务端硬拒(V4.0 批 3)。
 *
 * <p>锁的是"只靠提示词不算数"这一条: 注入期裁掉写/删/命令工具只是第一道,
 * 执行期必须再拒一次 —— 否则重放历史、自定义 Agent 白名单、将来的批量入口都能绕过。
 */
class PlanModeTest {

    @AfterEach
    void clear() {
        WorkspaceContextHolder.clear();
    }

    @Test
    @DisplayName("计划待确认: 写/删/命令入口直接 403, 文案要求先确认")
    void planningBlocksMutations() {
        WorkspaceContextHolder.set("u1", "s1", true);

        BusinessException e = assertThrows(BusinessException.class, PlanMode::requireNotPlanning);

        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("计划"), "错误信息要说清为什么被拒, 模型才知道下一步");
    }

    @Test
    @DisplayName("非计划态(含 plan 开关关闭): 不拦")
    void nonPlanningPasses() {
        WorkspaceContextHolder.set("u1", "s1", false);
        PlanMode.requireNotPlanning();

        // 没有上下文(定时任务 / 启动期)也不能凭空拦住
        WorkspaceContextHolder.clear();
        PlanMode.requireNotPlanning();
    }

    @Test
    @DisplayName("计划态解析: 未知值按 none(收窄的一侧, 不会凭空放开写权限)")
    void planStateParsing() {
        assertEquals(PlanState.NONE, PlanState.ofStored(null));
        assertEquals(PlanState.NONE, PlanState.ofStored("weird"));
        assertEquals(PlanState.PLANNED, PlanState.ofStored("planned"));
        assertTrue(PlanState.PLANNED.planning());
        assertEquals("approved", PlanState.APPROVED.code());
    }
}
