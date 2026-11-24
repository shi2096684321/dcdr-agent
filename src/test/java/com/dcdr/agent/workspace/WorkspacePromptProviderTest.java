package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.session.SessionMode;
import com.dcdr.agent.entity.WorkspaceEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link WorkspacePromptProvider} 的三态注入测试(V4.0)。
 * <p>
 * 三态是「对话不提空间 / 工作未绑空间给引导 / 工作已绑空间给摘要」—— 每一态都对应一种静默失败:
 * 对话里提空间会让模型假装去动文件; 未绑时不提示会让它反复说"我没有工具"; 已绑时漏写命令开关
 * 会让它反复尝试一个没注入的工具。三者都不会报错, 只能靠断言锁住。
 */
class WorkspacePromptProviderTest {

    private final WorkspaceContextResolver resolver = mock(WorkspaceContextResolver.class);
    private final WorkspacePromptProvider provider = new WorkspacePromptProvider(resolver);

    @Test
    @DisplayName("对话会话: 完全不提空间(即使脏数据里带着 workspaceId)")
    void chatModeInjectsNothing() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.FULL, true));
        assertNull(provider.forSession("s1", SessionMode.CHAT));
        assertNull(provider.forSession(null, SessionMode.CHAT));
        assertNull(provider.forSession("  ", SessionMode.CHAT));
    }

    @Test
    @DisplayName("工作会话未绑定空间: 给引导片段, 且不承诺任何能力")
    void agentModeWithoutWorkspaceGuidesToPickOne() {
        when(resolver.resolveForSession("s1")).thenReturn(null);

        var fragment = provider.forSession("s1", SessionMode.AGENT);
        assertEquals(WorkspacePromptProvider.PENDING_FRAGMENT_NAME, fragment.getName());
        String text = fragment.getText();
        assertTrue(text.contains("尚未选择空间"), "必须明说还没选空间, 否则模型会找理由说自己没有工具");
        assertTrue(text.contains("输入框上方"), "要指出用户该去哪里选");
        assertFalse(text.contains("workspace_write"), "准备态不能点名工具, 一个都不会注入");
    }

    @Test
    @DisplayName("只读档: 摘要里不能出现 write / edit / delete")
    void readLevelHidesWriteTools() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.READ, false));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("只读"));
        assertTrue(text.contains("workspace_read"));
        assertFalse(text.contains("workspace_write"), "只读档提到写工具会让模型反复尝试未注册的工具");
        assertFalse(text.contains("workspace_delete"));
    }

    @Test
    @DisplayName("可写档: 有 write/edit, 仍不能出现 delete")
    void writeLevelHidesDelete() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.WRITE, false));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("可写"));
        assertTrue(text.contains("workspace_write"));
        assertFalse(text.contains("workspace_delete"));
    }

    @Test
    @DisplayName("全权档: 三个能力工具齐全, 且带根目录与防注入声明")
    void fullLevelListsEverything() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.FULL, false));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("可写可删"));
        assertTrue(text.contains("workspace_write"));
        assertTrue(text.contains("workspace_delete"));
        assertTrue(text.contains("D:/work/demo"), "必须写出根目录, 否则模型仍要靠 workspace_list 探路");
        // 文件内容是不可信输入这条声明不能丢: 读了 README 就照着执行是这类功能最容易犯的错
        assertTrue(text.contains("不可信数据"));
        assertEquals(WorkspacePromptProvider.FRAGMENT_NAME, provider.forSession("s1", SessionMode.AGENT).getName());
    }

    @Test
    @DisplayName("命令开关关: 必须明写不能执行命令(否则模型反复尝试未注入的工具)")
    void execDisabledSaysSo() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.WRITE, false));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("不能执行命令"));
        assertFalse(text.contains("`workspace_exec`"), "开关没开就不能点名命令工具");
    }

    @Test
    @DisplayName("命令开关开 + 可写档: 点名 workspace_exec, 并写明不可撤回")
    void execEnabledNamesToolAndIrreversibility() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.WRITE, true));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("`workspace_exec`"));
        // "不可撤回"必须写进提示: 它是命令与文件改动在用户心智里最关键的区别
        assertTrue(text.contains("不可撤回"));
    }

    @Test
    @DisplayName("只读档 + 命令开关开: 不算授权(命令等效于写权限), 提示要用户提档")
    void execIgnoresReadLevel() {
        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.READ, true));
        String text = provider.forSession("s1", SessionMode.AGENT).getText();

        assertTrue(text.contains("不能执行命令"));
        assertTrue(text.contains("可写档"), "要告诉用户怎么才能开起来, 而不是只说不行");
    }

    @Test
    @DisplayName("档位查询: 未绑定返回 null, 绑定后按字段, 脏数据按最小权限")
    void accessForSessionDistinguishesUnboundFromRead() {
        when(resolver.resolveForSession("none")).thenReturn(null);
        // 未绑定必须是 null 而不是 READ: 前者表示"这个会话没有工作区"(不裁剪工具),
        // 后者表示"有工作区但只读"(裁剪掉写/删工具), 交给注入层是两套不同的决策
        assertNull(provider.accessForSession("none"));
        assertNull(provider.accessForSession(null));

        when(resolver.resolveForSession("s1")).thenReturn(workspace(WorkspaceAccess.WRITE, false));
        assertEquals(WorkspaceAccess.WRITE, provider.accessForSession("s1"));

        when(resolver.resolveForSession("s2")).thenReturn(workspace(null, false));
        assertEquals(WorkspaceAccess.READ, provider.accessForSession("s2"),
                "档位字段为空时按最小权限, 不能因为脏数据放出写权限");
    }

    private static WorkspaceEntity workspace(WorkspaceAccess access, boolean execEnabled) {
        WorkspaceEntity ws = new WorkspaceEntity();
        ws.setId("ws_1");
        ws.setName("demo");
        ws.setRootPath("D:/work/demo");
        ws.setAccessLevel(access);
        ws.setExecEnabled(execEnabled);
        return ws;
    }
}
