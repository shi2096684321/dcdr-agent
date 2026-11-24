package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.ExecOutputEntity;
import com.dcdr.agent.repository.ExecOutputRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 命令输出留存(V4.0 批 2)。
 * <p>
 * 锁三件事:
 * <ul>
 *   <li>留存口径比回灌更长 —— 但超长时保头尾、且**尾部权重更高**（报错结论在最后几行）；</li>
 *   <li>留存是旁路 —— 关掉开关、保存失败都只返回 null，绝不影响命令执行结果；</li>
 *   <li>跨会话读不到 —— 输出归属会话，越权即不存在。</li>
 * </ul>
 */
class ExecOutputServiceTest {

    private final ExecOutputRepository repository = mock(ExecOutputRepository.class);
    private final WorkspaceProperties properties = new WorkspaceProperties();
    private final ExecOutputService service = new ExecOutputService(repository, properties);

    private static ExecOutputEntity row(long id, String command, String text) {
        ExecOutputEntity e = new ExecOutputEntity();
        e.setId(id);
        e.setSessionId("s1");
        e.setWorkspaceId("ws_1");
        e.setCommand(command);
        e.setExitCode(1);
        e.setDurationMs(1200);
        e.setOutputText(text);
        e.setCreatedAt(LocalDateTime.now());
        return e;
    }

    @Test
    @DisplayName("保存: 截断到 max-saved-chars, 保留头尾并标注省略")
    void savesWithTruncation() {
        properties.getExec().setMaxSavedChars(100);
        when(repository.save(any())).thenAnswer(inv -> {
            ExecOutputEntity e = inv.getArgument(0);
            e.setId(99L);
            return e;
        });

        String big = "HEAD-" + "x".repeat(500) + "-TAIL";
        Long id = service.save("s1", "ws_1", "npm run build", 1, false, 1200, big);

        assertEquals(99L, id);
        ArgumentCaptor<ExecOutputEntity> captor = ArgumentCaptor.forClass(ExecOutputEntity.class);
        verify(repository).save(captor.capture());
        ExecOutputEntity saved = captor.getValue();
        assertTrue(saved.isTruncated());
        assertTrue(saved.getOutputText().startsWith("HEAD-"), "头部要保留");
        assertTrue(saved.getOutputText().endsWith("-TAIL"), "报错结论在尾部, 必须保留");
        assertTrue(saved.getOutputText().contains("已省略中间"));
    }

    @Test
    @DisplayName("保存: 开关关闭 / 无会话 / 仓储异常都只返回 null, 不抛")
    void saveIsBestEffort() {
        properties.getExec().setPersistOutput(false);
        assertNull(service.save("s1", "ws_1", "ls", 0, false, 1, "ok"));
        verify(repository, never()).save(any());

        properties.getExec().setPersistOutput(true);
        assertNull(service.save(null, "ws_1", "ls", 0, false, 1, "ok"), "没有会话就当不留存");

        when(repository.save(any())).thenThrow(new RuntimeException("db down"));
        assertNull(service.save("s1", "ws_1", "ls", 0, false, 1, "ok"), "留存失败不能影响命令结果");
    }

    @Test
    @DisplayName("列表: 按时间倒序、q 同时匹配命令与正文、默认限量")
    void listsWithSearch() {
        when(repository.findBySessionIdOrderByCreatedAtDesc("s1")).thenReturn(List.of(
                row(3, "npm run build", "error TS2304: Cannot find name"),
                row(2, "npm test", "all green"),
                row(1, "ls", "src README.md")));

        assertEquals(3, service.list("s1", null, 50).size());
        List<ExecOutputService.ExecOutputView> hit = service.list("s1", "TS2304", 10);
        assertEquals(1, hit.size());
        assertEquals(3L, hit.get(0).id());
        assertEquals(1, service.list("s1", "BUILD", 10).size(), "命令字段也要匹配(大小写不敏感)");
        assertTrue(service.list("s1", null, 2).size() <= 2);
        assertTrue(service.list(null, null, 50).isEmpty());
    }

    @Test
    @DisplayName("详情: 跨会话读不到(越权即不存在)")
    void detailIsSessionScoped() {
        when(repository.findByIdAndSessionId(1L, "s1"))
                .thenReturn(Optional.of(row(1, "npm run build", "boom")));
        when(repository.findByIdAndSessionId(1L, "s2")).thenReturn(Optional.empty());

        assertEquals("boom", service.get("s1", 1L).outputText());
        assertEquals(404, assertThrows(BusinessException.class, () -> service.get("s2", 1L)).getCode());
    }

    @Test
    @DisplayName("过期清理: 保留天数为 0 时不动数据")
    void purgeRespectsRetention() {
        assertEquals(0, service.purgeOlderThan(0));
        verify(repository, never()).deleteOlderThan(any());

        when(repository.deleteOlderThan(any())).thenReturn(4);
        assertEquals(4, service.purgeOlderThan(30));
    }
}
