package com.dcdr.agent.controller;

import com.dcdr.agent.agent.session.SessionMode;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.SessionEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V4.0 接口层的两个"参数/状态"校验。
 * <p>
 * 两者都属于"静默出错"那一类, 所以单独锁住:
 * <ul>
 *   <li>{@code execEnabled} 若是宽松解析, 非法值会变成 {@code false} —— 用户以为打开了开关;</li>
 *   <li>对话会话绑空间若被放行, 用户会看到一个空间徽标却没有任何文件工具。</li>
 * </ul>
 */
class WorkspaceModeSwitchTest {

    @Test
    @DisplayName("execEnabled 只认 true / false, 不传表示不改")
    void parsesExecEnabledStrictly() {
        assertEquals(Boolean.TRUE, WorkspaceController.parseExecEnabled("true"));
        assertEquals(Boolean.TRUE, WorkspaceController.parseExecEnabled("TRUE"));
        assertEquals(Boolean.FALSE, WorkspaceController.parseExecEnabled("false"));
        assertNull(WorkspaceController.parseExecEnabled(null));
        assertNull(WorkspaceController.parseExecEnabled("  "));
    }

    @Test
    @DisplayName("execEnabled 非法值 400: 不能用 Boolean.parseBoolean 静默当成 false")
    void rejectsInvalidExecEnabled() {
        for (String bad : new String[]{"1", "0", "yes", "no", "on", "off", "truthy"}) {
            BusinessException e = assertThrows(BusinessException.class,
                    () -> WorkspaceController.parseExecEnabled(bad), bad);
            assertEquals(400, e.getCode(), bad);
            assertTrue(e.getMessage().contains("true 或 false"));
        }
    }

    @Test
    @DisplayName("对话会话绑空间: 409 并引导新建工作会话")
    void chatSessionCannotBindWorkspace() {
        SessionEntity chat = new SessionEntity();
        chat.setMode(SessionMode.CHAT.code());

        BusinessException e = assertThrows(BusinessException.class,
                () -> SessionWorkspaceController.requireAgentSession(chat));
        assertEquals(409, e.getCode());
        assertTrue(e.getMessage().contains("工作会话"), e.getMessage());
    }

    @Test
    @DisplayName("存量会话 mode 为空按对话处理(读库口径), 同样拒绝绑定")
    void legacyNullModeTreatedAsChat() {
        SessionEntity legacy = new SessionEntity();
        legacy.setMode(null);

        assertEquals(409, assertThrows(BusinessException.class,
                () -> SessionWorkspaceController.requireAgentSession(legacy)).getCode());
    }

    @Test
    @DisplayName("工作会话可以绑定空间")
    void agentSessionCanBind() {
        SessionEntity agent = new SessionEntity();
        agent.setMode(SessionMode.AGENT.code());

        SessionWorkspaceController.requireAgentSession(agent);   // 不抛即通过
    }
}
