package com.dcdr.agent.model.langchain4j;

import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.dto.ChatRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 思考强度/开关 → 厂商参数的映射(纯单元测试, 不联网)。
 *
 * <p>断言的是 {@code describeWireRequest} 产出的请求体快照 —— 该快照与真实请求<b>同源</b>
 * (同一个 buildChatRequest), 所以它出现 {@code reasoning_effort} 就说明真的会发出去。
 *
 * <p>锁住四条容易回归的口径:
 * (1) 档位<b>按模型</b>声明, 不是平台固定三档(Qwen3.8 没有 high, 只有 xhigh);
 * (2) 不在声明集合里的档位静默忽略 —— 换模型残留的旧值不该让整轮对话 400;
 * (3) {@code thinkingEnabled=false} 优先于档位, 且两者不会同时下发;
 * (4) 识别不到的端点(本地 Ollama / 中转站)一个思考字段都不发, 也不对外声明可调档位。
 */
class LangChain4jThinkingParamsTest {

    private static AgentProperties.ModelConfig config(String baseUrl) {
        AgentProperties.ModelConfig cfg = new AgentProperties.ModelConfig();
        cfg.setName("test-chat");
        cfg.setProvider("test");
        cfg.setApiKey("demo-key");
        cfg.setBaseUrl(baseUrl);
        cfg.setModel("test-model");
        return cfg;
    }

    private static ChatRequest request(String effort, Boolean enabled) {
        ChatRequest req = new ChatRequest();
        req.setSessionId("s1");
        req.setMessage("hi");
        req.setThinkingEnabled(enabled);
        req.setThinkingEffort(effort);
        return req;
    }

    private static String wire(AgentProperties.ModelConfig cfg, ChatRequest req) {
        String json = new LangChain4jChatProvider(cfg).describeWireRequest(req, List.of(), true, false);
        return json == null ? "" : json;
    }

    @Test
    @DisplayName("DashScope: 默认档位是 low/medium/xhigh, 原样透传")
    void dashscopeEfforts() {
        AgentProperties.ModelConfig cfg = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        assertEquals(List.of("low", "medium", "xhigh"), new LangChain4jChatProvider(cfg).getReasoningEfforts());
        assertTrue(wire(cfg, request("xhigh", true)).contains("\"reasoning_effort\":\"xhigh\""));
        assertTrue(wire(cfg, request("low", true)).contains("\"reasoning_effort\":\"low\""));
    }

    @Test
    @DisplayName("未在模型集合里的档位: 静默忽略, 不下发")
    void effortNotDeclaredIgnored() {
        AgentProperties.ModelConfig cfg = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        // Qwen3.8 没有 "high" 这一档; 换模型残留的旧值不能直接发给上游
        assertFalse(wire(cfg, request("high", true)).contains("reasoning_effort"));
    }

    @Test
    @DisplayName("OpenAI 官方: 默认 low/medium/high")
    void openAiEfforts() {
        AgentProperties.ModelConfig cfg = config("https://api.openai.com/v1");
        assertEquals(List.of("low", "medium", "high"), new LangChain4jChatProvider(cfg).getReasoningEfforts());
        assertTrue(wire(cfg, request("high", true)).contains("\"reasoning_effort\":\"high\""));
    }

    @Test
    @DisplayName("DeepSeek: 默认 low/high/max, 关闭走 thinking.type=disabled")
    void deepseekEfforts() {
        AgentProperties.ModelConfig cfg = config("https://api.deepseek.com");
        assertEquals(List.of("low", "high", "max"), new LangChain4jChatProvider(cfg).getReasoningEfforts());
        assertTrue(wire(cfg, request("max", true)).contains("\"reasoning_effort\":\"max\""));
        String off = wire(cfg, request(null, false));
        assertTrue(off.contains("thinking"));
        assertTrue(off.contains("disabled"));
    }

    @Test
    @DisplayName("Moonshot Kimi: 默认 low/high/max, 始终推理没有关闭参数")
    void moonshotEfforts() {
        AgentProperties.ModelConfig cfg = config("https://api.moonshot.cn/v1");
        assertEquals(List.of("low", "high", "max"), new LangChain4jChatProvider(cfg).getReasoningEfforts());
        assertTrue(wire(cfg, request("high", true)).contains("\"reasoning_effort\":\"high\""));
        String off = wire(cfg, request(null, false));
        assertFalse(off.contains("reasoning_effort"));
        assertFalse(off.contains("disabled"));
    }

    @Test
    @DisplayName("火山方舟豆包: 没有档位, 但关闭走 thinking.type=disabled")
    void arkEfforts() {
        AgentProperties.ModelConfig cfg = config("https://ark.cn-beijing.volces.com/api/v3");
        assertTrue(new LangChain4jChatProvider(cfg).getReasoningEfforts().isEmpty());
        String off = wire(cfg, request(null, false));
        assertTrue(off.contains("disabled"));
        assertFalse(off.contains("reasoning_effort"));
    }

    @Test
    @DisplayName("MiniMax: 五档 low/medium/high/xhigh/max; 始终推理, 关闭开关不下发任何参数")
    void minimaxEfforts() {
        AgentProperties.ModelConfig cfg = config("https://api.minimax.cn/v1");
        assertEquals(List.of("low", "medium", "high", "xhigh", "max"), new LangChain4jChatProvider(cfg).getReasoningEfforts());
        assertTrue(wire(cfg, request("xhigh", true)).contains("\"reasoning_effort\":\"xhigh\""));
        // 文档明确: 传 thinking.type=disabled 会 400, 所以"关闭"只能什么都不发
        String off = wire(cfg, request(null, false));
        assertFalse(off.contains("reasoning_effort"));
        assertFalse(off.contains("disabled"));
    }

    @Test
    @DisplayName("腾讯混元(TokenHub): 没有可调档位, 但关闭走 thinking.type=disabled")
    void hunyuanEfforts() {
        AgentProperties.ModelConfig cfg = config("https://tokenhub.tencentmaas.com/v1");
        assertTrue(new LangChain4jChatProvider(cfg).getReasoningEfforts().isEmpty());
        String off = wire(cfg, request(null, false));
        assertTrue(off.contains("disabled"));
        assertFalse(off.contains("reasoning_effort"));
    }

    @Test
    @DisplayName("yml 可按模型覆盖档位; [none] = 不能调档")
    void effortsFromConfig() {
        AgentProperties.ModelConfig custom = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        custom.setThinkingEfforts(List.of("minimal", "high"));
        assertEquals(List.of("minimal", "high"), new LangChain4jChatProvider(custom).getReasoningEfforts());
        assertTrue(wire(custom, request("minimal", true)).contains("\"reasoning_effort\":\"minimal\""));
        assertFalse(wire(custom, request("xhigh", true)).contains("reasoning_effort"));

        AgentProperties.ModelConfig disabled = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        disabled.setThinkingEfforts(List.of("none"));
        assertTrue(new LangChain4jChatProvider(disabled).getReasoningEfforts().isEmpty());
        assertFalse(wire(disabled, request("low", true)).contains("reasoning_effort"));
    }

    @Test
    @DisplayName("关闭优先: 同时给档位也只发 enable_thinking=false")
    void disableWinsOverEffort() {
        AgentProperties.ModelConfig cfg = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        String json = wire(cfg, request("xhigh", false));
        assertTrue(json.contains("\"enable_thinking\":false"));
        assertFalse(json.contains("reasoning_effort"));
    }

    @Test
    @DisplayName("模型级默认档: 请求未指定时用 yml 的 thinking-effort")
    void modelDefaultEffort() {
        AgentProperties.ModelConfig cfg = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        cfg.setThinkingEffort("medium");
        assertTrue(wire(cfg, request(null, true)).contains("\"reasoning_effort\":\"medium\""));
        // 请求显式给档位时以请求为准
        assertTrue(wire(cfg, request("low", true)).contains("\"reasoning_effort\":\"low\""));
    }

    @Test
    @DisplayName("熔断装饰器必须代理档位声明: 否则 /api/models 把所有内置模型都报成不可调")
    void circuitBreakerDelegatesEfforts() {
        AgentProperties.ModelConfig cfg = config("https://dashscope.aliyuncs.com/compatible-mode/v1");
        var inner = new LangChain4jChatProvider(cfg);
        var wrapped = new com.dcdr.agent.model.circuitbreaker.CircuitBreakerChatProvider(inner, null);
        assertEquals(inner.getReasoningEfforts(), wrapped.getReasoningEfforts());
        assertEquals(List.of("low", "medium", "xhigh"), wrapped.getReasoningEfforts());
        // 快照同样要透传, 否则调用链日志里永远没有请求体
        assertTrue(wrapped.describeWireRequest(request("low", true), List.of(), true, false)
                .contains("reasoning_effort"));
    }

    @Test
    @DisplayName("未识别端点(本地 Ollama / 中转站): 不声明档位, 也不发任何思考参数")
    void unknownEndpointSendsNothing() {
        AgentProperties.ModelConfig cfg = config("http://localhost:11434/v1");
        assertTrue(new LangChain4jChatProvider(cfg).getReasoningEfforts().isEmpty());
        String json = wire(cfg, request("high", false));
        assertFalse(json.contains("reasoning_effort"));
        assertFalse(json.contains("enable_thinking"));
    }
}
