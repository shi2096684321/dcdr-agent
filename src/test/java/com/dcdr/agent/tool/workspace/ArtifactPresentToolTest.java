package com.dcdr.agent.tool.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.workspace.ArtifactRegistryService;
import com.dcdr.agent.workspace.WorkspaceAccess;
import com.dcdr.agent.workspace.WorkspaceContextResolver;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * {@code present_files} 工具(V4.0): 归属来源、失败文案、开关、线程。
 */
class ArtifactPresentToolTest {

    private final WorkspaceContextResolver contextResolver = mock(WorkspaceContextResolver.class);
    private final ArtifactRegistryService registryService = mock(ArtifactRegistryService.class);
    private final ArtifactPresentTool tool = new ArtifactPresentTool(contextResolver, registryService);

    @Test
    @DisplayName("未绑定工作区: 返回引导文案, 不碰登记服务")
    void noWorkspaceReturnsGuidance() {
        when(contextResolver.current()).thenThrow(new BusinessException(400,
                "当前会话未绑定空间。请先选择要操作的空间, 再让我读写文件。"));

        String result = tool.execute(Map.of("files", List.of("a.md")));

        assertTrue(result.startsWith("操作失败: "), "工具失败必须是模型可读的文案: " + result);
        assertTrue(result.contains("未绑定空间"));
        verifyNoInteractions(registryService);
    }

    @Test
    @DisplayName("归属只取上下文: 参数里的 workspaceId/sessionId 被忽略, schema 也不暴露")
    void ignoresOwnershipParams() {
        WorkspaceEntity workspace = workspace();
        when(contextResolver.current()).thenReturn(workspace);
        when(contextResolver.currentSessionId()).thenReturn("s1");
        when(registryService.present(any(), any(), any(), any())).thenReturn(List.of());

        tool.execute(Map.of("files", List.of("a.md"),
                "workspaceId", "ws_evil", "sessionId", "s_evil"));

        verify(registryService).present(eq(workspace), eq("s1"), any(), any());

        JsonObjectSchema schema = tool.getParameters();
        assertFalse(schema.properties().containsKey("workspaceId"));
        assertFalse(schema.properties().containsKey("sessionId"));
    }

    @Test
    @DisplayName("开关关闭时不注册: 条件注解的键与值固定")
    void notRegisteredWhenDisabled() {
        ConditionalOnProperty annotation = ArtifactPresentTool.class.getAnnotation(ConditionalOnProperty.class);
        assertNotNull(annotation, "缺 @ConditionalOnProperty, 关闭开关时会照旧注册");
        assertEquals(Set.of("agent.workspace.artifact-registry.enabled"), Set.of(annotation.name()));
        assertEquals("true", annotation.havingValue());
    }

    @Test
    @DisplayName("在调用线程执行: 工具自己不切线程, 也不阻塞事件循环之外另开池")
    void runsOnCallerThread() {
        Thread caller = Thread.currentThread();
        when(contextResolver.current()).thenReturn(workspace());
        when(contextResolver.currentSessionId()).thenReturn("s1");
        when(registryService.present(any(), any(), any(), any())).thenAnswer(inv -> {
            assertSame(caller, Thread.currentThread(), "工具不得自行切换线程");
            return List.of();
        });

        tool.execute(Map.of("files", List.of("a.md")));

        verify(registryService).present(any(), any(), any(), any());
    }

    @Test
    @DisplayName("成功文案: 文件列表 + 体积 + 标记")
    void rendersDeliveredFiles() {
        WorkspaceArtifactEntity entity = new WorkspaceArtifactEntity();
        entity.setPath("report.md");
        entity.setBytes(2048);
        entity.setExplanation("本次报告");
        when(contextResolver.current()).thenReturn(workspace());
        when(contextResolver.currentSessionId()).thenReturn("s1");
        when(registryService.present(any(), any(), any(), any())).thenReturn(List.of(entity));

        String result = tool.execute(Map.of("files", List.of("report.md")));

        assertTrue(result.contains("已交付 1 个文件"), result);
        assertTrue(result.contains("report.md (2.0 KB)"), result);
        assertTrue(result.contains("说明: 本次报告"), result);
        assertTrue(result.endsWith("[workspace-artifact:1]"), result);
    }

    @Test
    @DisplayName("单值 files 也兼容; 对象数组明确拒绝")
    void acceptsSingleValueAndRejectsObjects() {
        when(contextResolver.current()).thenReturn(workspace());
        when(contextResolver.currentSessionId()).thenReturn("s1");
        when(registryService.present(any(), any(), any(), any())).thenReturn(List.of());

        tool.execute(Map.of("files", "a.md"));
        verify(registryService).present(any(), any(), eq(List.of("a.md")), any());

        String failed = tool.execute(Map.of("files", List.of(Map.of("path", "a.md"))));
        assertTrue(failed.contains("只接受字符串数组"), failed);
    }

    @Test
    @DisplayName("交付工具属于 READ 档: 只读工作区也能交付")
    void includedInReadLevel() {
        assertTrue(WorkspaceAccess.READ.allowsTool(ArtifactPresentTool.NAME));
    }

    private static WorkspaceEntity workspace() {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_1");
        return w;
    }
}
