package com.dcdr.agent.controller;

import com.dcdr.agent.agent.AgentOrchestrator;
import com.dcdr.agent.agent.session.SessionManager;
import com.dcdr.agent.auth.ownership.AuthContext;
import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.common.Result;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.common.util.SseKeepAlive;
import com.dcdr.agent.dto.FileVersionDtos.VersionList;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.SessionRepository;
import com.dcdr.agent.workspace.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** version-inspect T2: /files/versions 的归属校验、路径校验、空工作区回退。 */
class FileVersionControllerTest {

    private static final String SESSION_ID = "sess_1";
    private static final String USER = "u1";

    private SessionRepository sessionRepository;
    private WorkspaceService workspaceService;
    private FileVersionService fileVersionService;
    private WorkspacePathResolver pathResolver;
    private OwnershipGuard guard;
    private SessionWorkspaceController controller;

    @BeforeEach
    void setUp() {
        sessionRepository = mock(SessionRepository.class);
        workspaceService = mock(WorkspaceService.class);
        fileVersionService = mock(FileVersionService.class);
        pathResolver = mock(WorkspacePathResolver.class);
        guard = mock(OwnershipGuard.class);
        when(guard.currentContext()).thenReturn(Mono.just(new AuthContext(USER, false, true)));

        controller = new SessionWorkspaceController(
                sessionRepository,
                mock(SessionManager.class),
                workspaceService,
                mock(SessionRewindService.class),
                mock(WorkspaceChangeService.class),
                fileVersionService,
                pathResolver,
                mock(com.dcdr.agent.workspace.WorkspaceArtifactService.class),
                mock(ArtifactRegistryService.class),
                mock(com.dcdr.agent.workspace.ExecOutputService.class),
                mock(com.dcdr.agent.workspace.ExecApprovalRequestService.class),
                mock(AgentOrchestrator.class),
                guard,
                mock(SseKeepAlive.class));
    }

    private SessionEntity session(String workspaceId, String owner) {
        SessionEntity s = new SessionEntity();
        s.setId(SESSION_ID);
        s.setUserId(owner);
        s.setWorkspaceId(workspaceId);
        return s;
    }

    /** 正常返回: 归属通过 + 路径解析通过 → 调服务 */
    @Test
    void 正常返回版本列表() {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        when(sessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session("ws_1", USER)));
        when(workspaceService.requireOwned(anyString(), anyString(), anyBoolean())).thenReturn(ws);
        VersionList expected = new VersionList("a.md", java.util.List.of(), null, null);
        when(fileVersionService.versions(any(), eq(SESSION_ID), eq("a.md"), isNull())).thenReturn(expected);

        Result<VersionList> res = controller.fileVersions(SESSION_ID, "a.md", null).block();

        assertNotNull(res);
        assertEquals(expected, res.getData());
        verify(pathResolver).resolve(ws, "a.md", WorkspaceIntent.READ);
    }

    /** 越权访问: 会话属于别人 → 404, 且不调服务 */
    @Test
    void 越权访问返回404() {
        when(sessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session("ws_1", "other")));

        BusinessException e = assertThrows(BusinessException.class,
                () -> controller.fileVersions(SESSION_ID, "a.md", null).block());
        assertEquals(404, e.getCode());
        verifyNoInteractions(fileVersionService);
    }

    /** 未绑工作区: 返回空清单, 不调服务 */
    @Test
    void 未绑定工作区返回空清单() {
        when(sessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session(null, USER)));

        Result<VersionList> res = controller.fileVersions(SESSION_ID, "a.md", null).block();

        assertNotNull(res);
        assertTrue(res.getData().items().isEmpty());
        verifyNoInteractions(fileVersionService, pathResolver);
    }

    /** 路径越界: resolver 抛 BusinessException(400) → 原样上抛, 不调服务 */
    @Test
    void 路径越界返回400() {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        when(sessionRepository.findById(SESSION_ID)).thenReturn(Optional.of(session("ws_1", USER)));
        when(workspaceService.requireOwned(anyString(), anyString(), anyBoolean())).thenReturn(ws);
        doThrow(new BusinessException(400, "路径越界")).when(pathResolver)
                .resolve(ws, "../etc/passwd", WorkspaceIntent.READ);

        BusinessException e = assertThrows(BusinessException.class,
                () -> controller.fileVersions(SESSION_ID, "../etc/passwd", null).block());
        assertEquals(400, e.getCode());
        verifyNoInteractions(fileVersionService);
    }
}
