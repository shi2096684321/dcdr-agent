package com.dcdr.agent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 产物开关的默认值(V4.0)。
 * <p>
 * <b>为什么两条断言分开写</b>: 代码默认值 false 与仓库 yml 覆盖成 true 是两个事实。
 * 只看"运行时是否开启"会把两处混成一个结论 —— 而回退能力恰恰取决于代码默认值:
 * 换一个部署环境(没有仓库 yml)时必须自动关闭, 不能因为开发机开着就以为线上也开着。
 */
class WorkspacePropertiesTest {

    @Test
    @DisplayName("代码默认关闭: 交付工具不注册、列表走旧判据")
    void artifactRegistryDisabledByDefault() {
        WorkspaceProperties properties = new WorkspaceProperties();
        assertFalse(properties.getArtifactRegistry().isEnabled());
        assertEquals(20, properties.getArtifactRegistry().getMaxFilesPerCall());
    }

    @Test
    @DisplayName("仓库 application.yml 显式开启: 默认值为 true, 且回退语义写在注释里")
    void shippedYamlEnablesIt() throws IOException {
        String yaml = Files.readString(Path.of("src/main/resources/application.yml"), StandardCharsets.UTF_8);
        assertTrue(yaml.contains("artifact-registry:"), "yml 缺 artifact-registry 段");
        assertTrue(yaml.contains("${AGENT_WORKSPACE_ARTIFACT_REGISTRY_ENABLED:true}"),
                "仓库默认值应为开启; 环境变量仍在时以环境变量为准");
        assertTrue(yaml.contains("关闭：工具不注册"), "关闭时的回退语义必须写在 yml 注释里");
    }
}
