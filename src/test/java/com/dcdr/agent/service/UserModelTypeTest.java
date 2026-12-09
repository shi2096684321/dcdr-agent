package com.dcdr.agent.service;

import com.dcdr.agent.common.constant.ModelType;
import com.dcdr.agent.dto.ModelInfo;
import com.dcdr.agent.entity.UserModelConfigEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自定义模型的类型映射(纯单元测试, 不启 Spring)。
 *
 * <p>锁住"列表展示的类型/UI 模式/能力标签"与"实际构建的 Provider"同源:
 * 类型决定前端进对话页还是创作页, 能力决定创作页渲染哪些参数。
 */
class UserModelTypeTest {

    /** 只用到 toModelInfo, 依赖不参与 —— 传 null 即可(方法内不触发任何仓库/加密调用) */
    private final UserModelService service = new UserModelService(null, null, null, null, null);

    private static UserModelConfigEntity entity(String type, String provider) {
        UserModelConfigEntity e = new UserModelConfigEntity();
        e.setId("m1");
        e.setName("我的模型");
        e.setModel("some-model");
        e.setBaseUrl("https://example.com/v1");
        e.setEnabled(true);
        e.setModelType(type);
        e.setProvider(provider);
        return e;
    }

    @Test
    @DisplayName("存量数据没有 model_type: 按对话模型处理")
    void legacyChat() {
        ModelInfo info = service.toModelInfo(entity(null, "openai-compatible"));
        assertEquals(ModelType.CHAT, info.getType());
        assertEquals("chat", info.getUiMode());
        assertTrue(info.getCapabilities().contains("function_calling"));
    }

    @Test
    @DisplayName("图片模型: 进入创作模式, 不声明对话能力")
    void image() {
        ModelInfo info = service.toModelInfo(entity("IMAGE", "openai"));
        assertEquals(ModelType.IMAGE, info.getType());
        assertEquals("creative", info.getUiMode());
        assertTrue(info.getCapabilities().isEmpty());
        assertTrue(info.getReasoningEfforts().isEmpty());
    }

    @Test
    @DisplayName("视频模型: 能力标签跟协议走(万相支持尾帧/反向词/种子, 可灵只支持尾帧)")
    void video() {
        ModelInfo wan = service.toModelInfo(entity("VIDEO", "wan"));
        assertEquals(ModelType.VIDEO, wan.getType());
        assertEquals("creative", wan.getUiMode());
        assertEquals(List.of("end-image", "negative-prompt", "seed"), wan.getCapabilities());

        ModelInfo kling = service.toModelInfo(entity("VIDEO", "kling"));
        assertEquals(List.of("end-image"), kling.getCapabilities());
        assertFalse(kling.getCapabilities().contains("seed"));
    }
}
