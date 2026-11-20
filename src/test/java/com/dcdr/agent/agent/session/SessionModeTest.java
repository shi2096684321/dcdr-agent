package com.dcdr.agent.agent.session;

import com.dcdr.agent.dto.SessionDTO;
import com.dcdr.agent.entity.SessionEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** V4.0 会话用途模式的创建、查询与 DTO 映射。 */
class SessionModeTest {

    @Test
    @DisplayName("会话 DTO 返回 mode，旧数据空值按 chat 收紧")
    void mapsModeAndDefaultsLegacyNullToChat() {
        SessionEntity entity = new SessionEntity();
        entity.setMode("agent");
        SessionDTO agent = SessionManager.toDTO(entity);
        assertEquals("agent", agent.getMode());

        entity.setMode(null);
        assertEquals("chat", SessionManager.toDTO(entity).getMode());
    }
}
