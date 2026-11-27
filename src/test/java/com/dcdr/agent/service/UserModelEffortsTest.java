package com.dcdr.agent.service;

import com.dcdr.agent.dto.ModelInfo;
import com.dcdr.agent.entity.UserModelConfigEntity;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自定义模型的思考档位声明(纯单元测试, 不启 Spring)。
 *
 * <p>锁住三件事:
 * (1) 没声明(auto/null)时按 base-url 识别厂商 —— 用户填官方端点就能调档, 不用额外配置;
 * (2) 声明 {@code none} 时明确不可调(前端置灰);
 * (3) 手填档位时按自己的声明走, 与 base-url 无关(中转站也能用)。
 */
class UserModelEffortsTest {

    /** 只用到 toModelInfo, 依赖不参与 —— 传 null 即可(方法内不触发任何仓库/加密调用) */
    private final UserModelService service = new UserModelService(null, null, null, null, null);

    private static UserModelConfigEntity entity(String baseUrl, String efforts) {
        UserModelConfigEntity e = new UserModelConfigEntity();
        e.setId("m1");
        e.setName("我的模型");
        e.setModel("some-model");
        e.setBaseUrl(baseUrl);
        e.setEnabled(true);
        e.setThinkingEfforts(efforts);
        return e;
    }

    @Test
    @DisplayName("未声明: DashScope 端点自动给 low/medium/xhigh")
    void autoByBaseUrl() {
        ModelInfo info = service.toModelInfo(
                entity("https://dashscope.aliyuncs.com/compatible-mode/v1", null));
        assertEquals(List.of("low", "medium", "xhigh"), info.getReasoningEfforts());
    }

    @Test
    @DisplayName("未声明: 中转/本地端点识别不出 → 不可调")
    void autoUnknownEndpoint() {
        assertTrue(service.toModelInfo(entity("https://my-gateway.example.com/v1", null))
                .getReasoningEfforts().isEmpty());
    }

    @Test
    @DisplayName("声明 none: 即使 base-url 是官方端点也不可调")
    void explicitNone() {
        assertTrue(service.toModelInfo(
                entity("https://api.deepseek.com", "none")).getReasoningEfforts().isEmpty());
    }

    @Test
    @DisplayName("手填档位: 按声明走, 且清洗空格/非法项")
    void explicitList() {
        assertEquals(List.of("low", "medium"),
                service.toModelInfo(entity("https://my-gateway.example.com/v1", " low , medium ,, 中 "))
                        .getReasoningEfforts());
    }
}
