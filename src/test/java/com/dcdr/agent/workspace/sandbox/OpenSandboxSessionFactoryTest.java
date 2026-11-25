package com.dcdr.agent.workspace.sandbox;

import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.Volume;
import com.dcdr.agent.config.ToolsProperties;
import com.dcdr.agent.workspace.WorkspaceProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 容器后端 SDK 适配的<b>纯函数部分</b>(V4.0 批 5④)。
 *
 * <p>能测的只有"挂载定义"和"地址解析"这类不联网、不起容器的逻辑 —— 本机没有可用容器运行时,
 * 真实创建沙箱 / 容器内执行 / 超时销毁 都没有验证过, 这一点必须写在 TODO.md 里, 不能靠单测冒充。
 */
class OpenSandboxSessionFactoryTest {

    @Test
    @DisplayName("挂载: 宿主路径与容器内路径完全一致, 且可写(产物要能写回宿主)")
    void mountsWorkspaceAtSamePath() {
        Volume volume = OpenSandboxSessionFactory.workspaceVolume("/data/workspaces/ws_1");

        assertEquals("/data/workspaces/ws_1", volume.getMountPath());
        assertEquals("/data/workspaces/ws_1", volume.getHost().getPath(),
                "不同路径会让 cwd、报错里的文件名两边对不上, 还要额外做路径换算");
        assertFalse(volume.getReadOnly(), "只读挂载会让构建/测试直接失败");
    }

    @Test
    @DisplayName("地址解析: host:port / 带协议 / 带路径 / 缺端口")
    void parsesDomain() {
        assertEquals("localhost", OpenSandboxSessionFactory.hostOf("localhost:18080"));
        assertEquals(18080, OpenSandboxSessionFactory.portOf("localhost:18080"));

        assertEquals("sandbox.internal", OpenSandboxSessionFactory.hostOf("http://sandbox.internal:9000/v1"));
        assertEquals(9000, OpenSandboxSessionFactory.portOf("http://sandbox.internal:9000/v1"));

        assertEquals(8080, OpenSandboxSessionFactory.portOf("sandbox.internal"), "缺端口按服务端默认");
    }

    @Test
    @DisplayName("Windows 上诚实判不可用(宿主路径无法与容器内一致), 不假装支持")
    void windowsIsNotSupported() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return;   // 非 Windows 由真实探测决定, 这条用例只在 Windows 上有意义
        }
        OpenSandboxSessionFactory factory = new OpenSandboxSessionFactory(
                new ToolsProperties(), new WorkspaceProperties());

        StringBuilder reason = new StringBuilder();
        assertFalse(factory.available(reason));
        assertTrue(reason.toString().contains("Windows"), reason.toString());
    }
}
