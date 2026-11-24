package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.dto.WorkspaceDTO;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.WorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 空间命令开关的授予规则(V4.0, {@code PATCH /api/workspaces/{id}} 的业务面)。
 * <p>
 * 这里守的是"自相矛盾的最终状态": {@code exec_enabled=true + READ} 在运行时按不可执行处理,
 * 但界面会显示"已开启"—— 用户既看不懂也解释不了。判定必须针对<b>合并后</b>的档位与开关,
 * 只校验入参挡不住"开着命令再把档位降到只读"这条路。
 */
class WorkspaceExecGrantTest {

    private final WorkspaceRepository repository = mock(WorkspaceRepository.class);
    private final WorkspaceProperties properties = new WorkspaceProperties();
    private WorkspaceService service;
    private WorkspaceEntity entity;

    @BeforeEach
    void setUp() {
        service = new WorkspaceService(repository, properties);
        entity = new WorkspaceEntity();
        entity.setId("ws_1");
        entity.setName("demo");
        entity.setRootPath("D:/work/demo");
        entity.setAccessLevel(WorkspaceAccess.WRITE);
        entity.setExecEnabled(false);
        when(repository.findById("ws_1")).thenReturn(Optional.of(entity));
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    @DisplayName("可写档开命令: 允许, 结果落库")
    void enablesExecOnWriteLevel() {
        WorkspaceDTO dto = service.update("ws_1", null, null, true);

        assertTrue(dto.isExecEnabled());
        assertTrue(entity.getExecEnabled());
    }

    @Test
    @DisplayName("只读档直接开命令: 400(命令等效于写权限)")
    void rejectsExecOnReadLevel() {
        entity.setAccessLevel(WorkspaceAccess.READ);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update("ws_1", null, null, true));
        assertEquals(400, e.getCode());
        assertFalse(entity.getExecEnabled(), "被拒绝时不能把开关悄悄打开");
    }

    @Test
    @DisplayName("开着命令再把档位降到只读: 同样 400, 不留矛盾状态")
    void rejectsDowngradeWhileExecOn() {
        entity.setExecEnabled(true);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update("ws_1", null, "READ", null));
        assertEquals(400, e.getCode());
        assertEquals(WorkspaceAccess.WRITE, entity.getAccessLevel(), "被拒绝时档位不能改");
    }

    @Test
    @DisplayName("先关命令再降档: 允许")
    void allowsDowngradeAfterExecOff() {
        entity.setExecEnabled(true);

        WorkspaceDTO dto = service.update("ws_1", null, "READ", false);

        assertEquals(WorkspaceAccess.READ, dto.getAccessLevel());
        assertFalse(dto.isExecEnabled());
    }

    @Test
    @DisplayName("execAvailable 反映部署级开关, 与空间级 execEnabled 分开表达")
    void execAvailableComesFromDeployment() {
        properties.getExec().setEnabled(false);
        assertFalse(service.update("ws_1", null, null, null).isExecAvailable(),
                "部署方没开时, 前端要把开关整体隐藏而不是置灰后让用户反复尝试");

        properties.getExec().setEnabled(true);
        assertTrue(service.update("ws_1", null, null, null).isExecAvailable());
    }

    @Test
    @DisplayName("不传档位与开关: 两项都保持不变")
    void keepsExistingValuesWhenOmitted() {
        entity.setAccessLevel(WorkspaceAccess.FULL);
        entity.setExecEnabled(true);

        WorkspaceDTO dto = service.update("ws_1", "改名", null, null);

        assertEquals("改名", dto.getName());
        assertEquals(WorkspaceAccess.FULL, dto.getAccessLevel());
        assertTrue(dto.isExecEnabled());
    }
}
