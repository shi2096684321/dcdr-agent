package com.dcdr.agent.workspace.sandbox;

import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.Volume;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * 容器后端 SDK 适配的<b>纯函数部分</b>(V4.0 批 5④)。
 *
 * <p>挂载已从"宿主同路径"改为"固定挂载点 {@code /workspace} + 双向路径换算"：
 * Docker 要求容器内 cwd 是 POSIX 绝对路径，Windows 的 {@code E:\...} 做不到同路径，
 * 而用户群就是 Windows —— 按"只有 Linux 能用"交付等于没做。
 *
 * <p>能测的只有"挂载定义"和"地址解析"这类不联网、不起容器的逻辑；真实创建沙箱 / 容器内执行 /
 * 超时销毁仍以 docs/archive/TODO-施工流水-至2026-11-25.md 记录的实测结论为准，不能用单测冒充。
 */
class OpenSandboxSessionFactoryTest {

    @Test
    @DisplayName("挂载: 宿主路径挂到固定挂载点, 可写(产物要能写回宿主)")
    void mountsWorkspaceAtFixedTarget() {
        Volume volume = OpenSandboxSessionFactory.workspaceVolume(
                "E:/program/back-end/dcdr-agent", "/workspace");

        assertEquals("/workspace", volume.getMountPath(),
                "固定挂载点才能同时支持 Linux 与 Windows（Windows 上不可能同路径）");
        assertEquals("E:/program/back-end/dcdr-agent", volume.getHost().getPath(),
                "宿主路径要原样传给服务端，否则挂载的是别的目录");
        assertFalse(volume.getReadOnly(), "只读挂载会让构建/测试直接失败");
    }

    @Test
    @DisplayName("命令落脚本: CRLF 归一 + 末尾补换行(否则最后一条命令会被 sh 丢掉)")
    void shellScriptNormalizesLineEndings() {
        assertEquals("a\nb\n", OpenSandboxSessionFactory.toShellScript("a\r\nb"));
        assertEquals("echo hi\n", OpenSandboxSessionFactory.toShellScript("echo hi"));
        assertEquals("\n", OpenSandboxSessionFactory.toShellScript(null));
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
}
