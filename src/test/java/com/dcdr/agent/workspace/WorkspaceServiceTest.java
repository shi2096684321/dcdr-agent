package com.dcdr.agent.workspace;

import com.dcdr.agent.dto.WorkspaceDTO;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** V4.0 空间命令开关的 DTO 映射。 */
class WorkspaceServiceTest {

    @Test
    @DisplayName("空间 DTO 返回 execEnabled，空值与默认均为关闭")
    void mapsExecEnabledWithClosedDefault() {
        WorkspaceEntity entity = new WorkspaceEntity();
        assertFalse(entity.getExecEnabled());
        assertFalse(WorkspaceService.toDTO(entity).isExecEnabled());

        entity.setExecEnabled(true);
        WorkspaceDTO dto = WorkspaceService.toDTO(entity);
        assertTrue(dto.isExecEnabled());

        entity.setExecEnabled(null);
        assertFalse(WorkspaceService.toDTO(entity).isExecEnabled());
    }
}
