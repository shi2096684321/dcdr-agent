package com.dcdr.agent.workspace;

import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 产物声明实体与建表脚本的契约(V4.0)。
 * <p>
 * <b>为什么用注解断言而不是连库</b>: 项目单测是零外部依赖、秒级可跑的(mvn test),
 * 连 PG 的验证放在服务层用例里。这里挡的是另一类漂移 —— 实体改了列长/索引、脚本没跟上,
 * `ddl-auto=update` 会照着实体改库, 规范脚本却停在旧结构, 下次全新部署就分叉。
 * <p>
 * 断言只覆盖"必须有"的部分: 表名、唯一键、两个索引、长文本列的宽度。
 */
class WorkspaceArtifactEntityTest {

    private final Table table = WorkspaceArtifactEntity.class.getAnnotation(Table.class);

    @Test
    @DisplayName("表名与唯一键: 同一会话同一归一化路径只能有一行")
    void tableAndUniqueKey() {
        assertNotNull(table, "实体缺 @Table");
        assertEquals("workspace_artifacts", table.name());

        Set<String> uniqueCols = Arrays.stream(table.uniqueConstraints())
                .filter(c -> "uq_workspace_artifact_path".equals(c.name()))
                .map(UniqueConstraint::columnNames)
                .flatMap(Arrays::stream)
                .collect(Collectors.toSet());
        assertEquals(Set.of("sessionId", "pathKey"), uniqueCols);
    }

    @Test
    @DisplayName("两个索引: 会话列表与空间聚合各走一条, 都不做全表扫描")
    void indexesPresent() {
        Set<String> names = Arrays.stream(table.indexes())
                .map(Index::name)
                .collect(Collectors.toSet());
        assertTrue(names.contains("idx_workspace_artifact_session_time"), "缺会话维度索引");
        assertTrue(names.contains("idx_workspace_artifact_ws_time"), "缺空间维度索引");
    }

    @Test
    @DisplayName("长文本列宽与 DDL 一致: path/path_key 512, name 255, explanation 512")
    void columnWidths() throws NoSuchFieldException {
        assertEquals(512, lengthOf("path"));
        assertEquals(512, lengthOf("pathKey"));
        assertEquals(255, lengthOf("name"));
        assertEquals(512, lengthOf("explanation"));
    }

    @Test
    @DisplayName("默认值: source=present_files, reverted=false")
    void defaults() {
        WorkspaceArtifactEntity e = new WorkspaceArtifactEntity();
        assertEquals("present_files", e.getSource(), "来源默认值必须是显式声明");
        assertEquals(false, e.isReverted(), "新声明默认未撤回");
    }

    private int lengthOf(String field) throws NoSuchFieldException {
        Column column = WorkspaceArtifactEntity.class.getDeclaredField(field).getAnnotation(Column.class);
        assertNotNull(column, field + " 缺 @Column");
        return column.length();
    }
}
