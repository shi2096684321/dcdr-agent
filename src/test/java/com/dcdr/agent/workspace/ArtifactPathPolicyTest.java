package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 产物路径策略(V4.0): 分隔符、`.`/`..`、上限、去重。
 * <p>
 * 这些用例不需要工作区与数据库 —— 纯字符串, 跑一次几十毫秒。
 */
class ArtifactPathPolicyTest {

    @Test
    @DisplayName("反斜杠统一成 /, 其余书写形式保留")
    void normalizesSeparatorOnly() {
        assertEquals("src/A.java", ArtifactPathPolicy.sanitize("src\\A.java"));
        assertEquals("./report.md", ArtifactPathPolicy.sanitize("./report.md"));
    }

    @Test
    @DisplayName("归一化键: 消解 .、折叠 //、去前导 ./")
    void keyCollapsesNoise() {
        assertEquals("a/b.md", ArtifactPathPolicy.keyOf("./a/b.md"));
        assertEquals("a/b.md", ArtifactPathPolicy.keyOf("a//b.md"));
        assertEquals("a/b.md", ArtifactPathPolicy.keyOf("a/./b.md"));
    }

    @Test
    @DisplayName("大小写保留: A.md 与 a.md 是两个键(已知限制)")
    void keyKeepsCase() {
        assertTrue(!ArtifactPathPolicy.keyOf("A.md").equals(ArtifactPathPolicy.keyOf("a.md")));
    }

    @Test
    @DisplayName("含 .. 一律拒绝, 不做消解")
    void rejectsParentSegment() {
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("../etc/passwd"));
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("a/../b.md"));
    }

    @Test
    @DisplayName("绝对路径、盘符、UNC 拒绝")
    void rejectsAbsoluteForms() {
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("/etc/passwd"));
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("C:\\Windows\\win.ini"));
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("//server/share/a.md"));
    }

    @Test
    @DisplayName("空串与根路径拒绝")
    void rejectsBlankAndRoot() {
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize(" "));
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.sanitize("./"));
    }

    @Test
    @DisplayName("超长路径拒绝, 文案带上限")
    void rejectsTooLong() {
        String longPath = "a".repeat(ArtifactPathPolicy.MAX_PATH_CHARS + 1);
        BusinessException e = assertThrows(BusinessException.class,
                () -> ArtifactPathPolicy.sanitize(longPath));
        assertTrue(e.getMessage().contains("512"));
    }

    @Test
    @DisplayName("空列表拒绝; 20 个通过, 21 个拒绝")
    void enforcesLimit() {
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.dedupe(List.of(), 20));

        List<String> twenty = new ArrayList<>();
        for (int i = 0; i < 20; i++) twenty.add("f" + i + ".md");
        assertEquals(20, ArtifactPathPolicy.dedupe(twenty, 20).paths().size());

        List<String> twentyOne = new ArrayList<>(twenty);
        twentyOne.add("f20.md");
        assertThrows(BusinessException.class, () -> ArtifactPathPolicy.dedupe(twentyOne, 20));
    }

    @Test
    @DisplayName("上限按去重后的唯一路径数算, 重复项不占额度")
    void limitCountsUniqueOnly() {
        List<String> paths = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            paths.add("f" + i + ".md");
            paths.add("./f" + i + ".md");
        }
        assertEquals(20, ArtifactPathPolicy.dedupe(paths, 20).paths().size());
    }

    @Test
    @DisplayName("去重保留首次书写形式与顺序")
    void dedupeKeepsFirstForm() {
        ArtifactPathPolicy.Cleaned cleaned = ArtifactPathPolicy.dedupe(
                List.of("./report.md", "report.md", "a//b.md"), 20);
        assertEquals(List.of("./report.md", "a//b.md"), cleaned.paths());
        assertEquals(List.of("report.md", "a/b.md"), cleaned.keys());
    }
}
