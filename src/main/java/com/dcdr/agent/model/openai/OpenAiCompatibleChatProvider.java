package com.dcdr.agent.model.openai;

import com.dcdr.agent.common.util.WebClientFactory;
import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.dto.ChatResponse;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.provider.MessageNormalizer;
import com.dcdr.agent.model.provider.ModelCallFailures;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.common.constant.ModelType;
import com.dcdr.agent.dto.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * OpenAI 兼容格式对话模型 Provider 抽象基类。
 * OpenAI / 智谱 / 通义(兼容模式) 均使用此格式。
 */
@Slf4j
public abstract class OpenAiCompatibleChatProvider implements ChatModelProvider {

    protected final WebClient webClient;
    protected final ObjectMapper mapper = new ObjectMapper();
    protected final String name;
    protected final String label;
    protected final String provider;
    protected final String model;
    protected final Double temperature;
    protected final Integer maxTokens;
    protected final Set<String> capabilities;

    /**
     * 同步调用总超时: 超过该时长仍未返回完整响应即中断并抛异常。
     * 同步模式只有一次发射, 故为"总等待时长"。可按需调整, 后续可提升为可配置字段。
     */
    private static final Duration SYNC_TIMEOUT = Duration.ofSeconds(120);

    /**
     * 流式空闲超时: 自上一次收到数据(或订阅)起, 超过该时长仍无新 chunk 即中断。
     * 这是"空闲/无响应超时"而非"总时长", 长文本持续生成不会触发; 用于防止模型服务假死挂起。
     */
    private static final Duration STREAM_TIMEOUT = Duration.ofSeconds(120);

    protected OpenAiCompatibleChatProvider(String baseUrl, String apiKey, String name,
                                           String label, String provider, String model,
                                           Double temperature, Integer maxTokens, List<String> capabilities) {
        // 使用带连接池淘汰策略的 WebClient, 避免复用被上游关闭的空闲连接导致 Connection reset
        this.webClient = WebClientFactory.build(baseUrl, null, Map.of(
                "Authorization", "Bearer " + apiKey,
                "Content-Type", "application/json"));
        this.name = name;
        this.label = label;
        this.provider = provider;
        this.model = model;
        this.temperature = temperature;
        this.maxTokens = maxTokens;
        this.capabilities = capabilities != null ? Set.copyOf(capabilities) : Set.of();
    }

    protected String getChatPath() {
        // 路径不带 /v1, 版本段由 base-url 携带(与 langchain4j 引擎约定一致, 切换引擎无需改 base-url)
        return "/chat/completions";
    }

    @Override
    public ModelType getType() {
        return ModelType.CHAT;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String getLabel() {
        return label;
    }

    @Override
    public String getProvider() {
        return provider;
    }

    @Override
    public boolean supportsVision() {
        return capabilities.contains("vision");
    }

    @Override
    public boolean supportsFunctionCalling() {
        return capabilities.contains("function_calling");
    }

    @Override
    public Integer getMaxTokens() {
        return maxTokens;
    }

    /**
     * 构建请求体
     */
    protected String buildRequestBody(ChatRequest request, List<Message> history, boolean stream) {
        return buildRequestBody(request, history, stream, true);
    }

    /**
     * 构建请求体(重载)。
     *
     * @param includeCurrentUser 是否把 request.getMessage() 作为当前 user 消息追加。
     *                           工具循环回灌轮须传 false(当前 user 消息已在 history 中), 避免重复追加。
     */
    protected String buildRequestBody(ChatRequest request, List<Message> history, boolean stream, boolean includeCurrentUser) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", model);
        body.put("stream", stream);
        if (temperature != null)
            body.put("temperature", request.getTemperature() != null ? request.getTemperature() : temperature);
        if (maxTokens != null) body.put("max_tokens", maxTokens);

        ArrayNode messages = body.putArray("messages");
        if (history != null) {
            // system 归一化(与 langchain4j 引擎同口径): 编排层注入的多条 system 在此统一形状。
            // 首段 system 合并成一条放 messages[0], 中段(记忆/时间/RAG)折进前面最近的 user 消息。
            // 这是严格端点(vLLM/Qwen3)唯一接受的形状, 也是所有端点的合法形状(详见 MessageNormalizer)。
            for (Message msg : MessageNormalizer.normalize(history)) {
                ObjectNode mNode = messages.addObject();
                String role = msg.getRole();
                mNode.put("role", role);
                // 助手消息携带 tool_calls: 序列化 function calling 往返(此时 content 可为 null)
                List<Map<String, Object>> tcs = msg.getToolCalls();
                if (tcs != null && !tcs.isEmpty()) {
                    ArrayNode tcsNode = mNode.putArray("tool_calls");
                    for (Map<String, Object> tc : tcs) {
                        ObjectNode tcNode = tcsNode.addObject();
                        tcNode.put("id", String.valueOf(tc.get("id")));
                        tcNode.put("type", "function");
                        ObjectNode fnNode = tcNode.putObject("function");
                        fnNode.put("name", String.valueOf(tc.get("name")));
                        fnNode.put("arguments", String.valueOf(tc.get("arguments") == null ? "" : tc.get("arguments")));
                    }
                    // tool_calls 场景下 content 置空串(OpenAI 要求 assistant 不能带 content 同时 tool_calls 时 content=null)
                    mNode.put("content", (msg.getContent() == null) ? "" : msg.getContent());
                    continue;
                }
                // 工具结果消息(role=tool): 需携带 tool_call_id 与 name 配对
                if ("tool".equals(role)) {
                    mNode.put("tool_call_id", msg.getToolCallId());
                    if (msg.getName() != null) mNode.put("name", msg.getName());
                    mNode.put("content", msg.getContent() == null ? "" : msg.getContent());
                    continue;
                }
                // 普通消息: 跳过空内容(移除已占位的空节点, 避免残留仅含 role 的消息)
                if (msg.getContent() == null || msg.getContent().isBlank()) {
                    messages.remove(messages.size() - 1);
                    // 生图纯工具轮: assistant 正文为空但携带 images —— 从结构化字段合成最小标记,
                    // 避免历史中 tool 消息后无 assistant 响应(部分提供方校验消息配对), 也让模型感知生图记录
                    if ("assistant".equals(role) && msg.getImages() != null && !msg.getImages().isEmpty()) {
                        ObjectNode imgNode = messages.addObject();
                        imgNode.put("role", "assistant");
                        imgNode.put("content", "已生成图片。");
                    }
                    continue;
                }
                List<String> imgs = msg.getImages();
                if (imgs != null && !imgs.isEmpty() && supportsVision() && "user".equals(role)) {
                    ArrayNode content = mNode.putArray("content");
                    content.addObject().put("type", "text").put("text", msg.getContent());
                    for (String img : imgs) {
                        content.addObject().put("type", "image_url")
                                .putObject("image_url").put("url", img);
                    }
                } else {
                    mNode.put("content", msg.getContent());
                }
            }
        }
        // 当前用户消息(可关闭以适配工具循环回灌)
        if (includeCurrentUser) {
            ObjectNode userMsg = messages.addObject();
            userMsg.put("role", "user");
            List<String> images = request.getImages();
            if (images != null && !images.isEmpty() && supportsVision()) {
                ArrayNode content = userMsg.putArray("content");
                content.addObject().put("type", "text").put("text", request.getMessage());
                for (String img : images) {
                    content.addObject().put("type", "image_url")
                            .putObject("image_url").put("url", img);
                }
            } else {
                if (images != null && !images.isEmpty() && !supportsVision()) {
                    log.warn("[{}] 当前模型不支持视觉能力, 已忽略 {} 张上传图片", name, images.size());
                }
                userMsg.put("content", request.getMessage());
            }
        }
        // 函数调用工具(仅支持 function calling 的模型生效, OpenAI 格式)
        List<Map<String, Object>> tools = request.getTools();
        if (tools != null && !tools.isEmpty() && supportsFunctionCalling()) {
            ArrayNode toolsNode = body.putArray("tools");
            for (Map<String, Object> t : tools) {
                toolsNode.addPOJO(t);
            }
            body.put("tool_choice", "auto");
        }
        // 结构化输出约束:
        // json_object: 强制输出合法 JSON (兼容性最好); json_schema: 按 Schema 输出 (需模型支持 strict 模式);
        // tool_call: 把期望输出包装为"提交结果"工具并强制调用, 从 arguments 取符合 schema 的 JSON
        //            (schema 级保证, 国产模型 function calling 通道普遍支持)
        String responseFormat = request.getResponseFormat();
        if ("tool_call".equals(responseFormat) && request.getJsonSchema() != null) {
            if (supportsFunctionCalling()) {
                String fnName = request.getJsonSchemaName() != null
                        ? request.getJsonSchemaName() : "submit_result";
                // 追加到 tools 数组(不存在则创建), 复用请求自带工具
                ArrayNode toolsNode = body.has("tools")
                        ? (ArrayNode) body.get("tools") : body.putArray("tools");
                ObjectNode tool = toolsNode.addObject();
                tool.put("type", "function");
                ObjectNode fn = tool.putObject("function");
                fn.put("name", fnName);
                fn.put("description", request.getJsonSchemaDescription() != null
                        ? request.getJsonSchemaDescription() : "提交处理结果");
                fn.putPOJO("parameters", request.getJsonSchema());
                // tool_choice 指定函数(覆盖 auto): 模型无别的输出通道, arguments 必须符合 parameters schema
                ObjectNode choice = body.putObject("tool_choice");
                choice.put("type", "function");
                choice.putObject("function").put("name", fnName);
            } else {
                log.warn("[{}] 模型不支持 function calling, tool_call 结构化约束降级为不约束", name);
            }
        } else if (responseFormat != null && !responseFormat.isBlank()) {
            ObjectNode rf = body.putObject("response_format");
            rf.put("type", responseFormat);
            // strict 模式: 强制模型按 JSON Schema 输出 (字段名/类型/枚举/必填全保证)
            if ("json_schema".equals(responseFormat) && request.getJsonSchema() != null) {
                ObjectNode schemaNode = rf.putObject("json_schema");
                schemaNode.put("name", request.getJsonSchemaName() != null
                        ? request.getJsonSchemaName() : "response");
                schemaNode.put("strict", true);
                schemaNode.putPOJO("schema", request.getJsonSchema());
            }
        }
        return body.toString();
    }

    /**
     * 请求体快照: 手动引擎的 {@link #buildRequestBody} 产物<b>就是</b>实际 POST 的 JSON,
     * 直接复用即天然保证"日志 = 实际发出", 不存在二次拼装导致的漂移。
     */
    @Override
    public String describeWireRequest(ChatRequest request, List<Message> history,
                                      boolean includeCurrentUser, boolean stream) {
        try {
            return buildRequestBody(request, history, stream, includeCurrentUser);
        } catch (Exception e) {
            log.warn("[{}] 请求体快照生成失败(不影响对话): {}", name, e.getMessage());
            return null;
        }
    }

    @Override
    public ChatResponse invoke(ChatRequest request, List<Message> history) {
        String json = buildRequestBody(request, history, false);
        try {
        String resp = webClient.post().uri(getChatPath()).bodyValue(json)
                .retrieve().bodyToMono(String.class).block(SYNC_TIMEOUT);
            JsonNode root = mapper.readTree(resp);
            JsonNode message = root.path("choices").path(0).path("message");
            String content = message.path("content").asText();
            // tool_call 结构化模式: 结果在强制的 tool_calls[0].function.arguments 中(而非 content)
            if ("tool_call".equals(request.getResponseFormat())) {
                JsonNode args = message.path("tool_calls").path(0).path("function").path("arguments");
                if (!args.isMissingNode() && !args.isNull() && !args.asText().isBlank()) {
                    content = args.asText();
                } else {
                    log.warn("[{}] tool_call 模式未返回 tool_calls, 回退取 content", name);
                }
            }
            ChatResponse response = new ChatResponse();
            response.setContent(content);
            response.setModel(model);
            return response;
        } catch (Exception e) {
            log.error("{} 同步调用失败: 原因={}", name, ModelCallFailures.reason(e), e);
            ChatResponse resp = new ChatResponse();
            resp.setContent("调用失败: " + e.getMessage());
            resp.setModel(model);
            return resp;
        }
    }

    @Override
    public Flux<ChatChunk> stream(ChatRequest request, List<Message> history) {
        return stream(request, history, true);
    }

    /**
     * 流式调用(重载)。
     *
     * @param includeCurrentUser 是否把 request.getMessage() 作为当前 user 消息追加。
     *                           工具循环回灌轮须传 false(user 消息已在 history 中), 避免重复发送用户输入。
     */
    public Flux<ChatChunk> stream(ChatRequest request, List<Message> history, boolean includeCurrentUser) {
        String json = buildRequestBody(request, history, true, includeCurrentUser);
        AtomicLong rawLines = new AtomicLong();
        AtomicLong dataLines = new AtomicLong();
        AtomicLong produced = new AtomicLong();
        // 函数调用累积器: 跨 SSE chunk 拼接 tool_calls
        Map<Integer, ToolCallState> toolCallMap = new LinkedHashMap<>();
        List<ToolCallState> toolCalls = new ArrayList<>();
        log.info("{} 发起流式请求, body={}", name, json);
        return webClient.post().uri(getChatPath()).bodyValue(json)
                .retrieve().bodyToFlux(String.class)
                .timeout(STREAM_TIMEOUT)
                .doOnNext(line -> {
                    long n = rawLines.incrementAndGet();
                    log.debug("[RAW] 收到字符串行({}): {}", n, line);
                })
                .map(line -> {
                    // 兼容两种格式: 标准 SSE 带 "data:" 前缀, 或裸 JSON 行(无前缀)
                    String trimmed = line.trim();
                    if (trimmed.startsWith("data:")) {
                        trimmed = trimmed.substring(5).trim();
                    }
                    return trimmed;
                })
                .filter(data -> !data.isEmpty() && !"[DONE]".equals(data))
                .doOnNext(d -> dataLines.incrementAndGet())
                .mapNotNull(data -> {
                    try {
                        JsonNode root = mapper.readTree(data);
                        // 1. usage 节点(流式最后一块, choices 可能为空): 优先识别并回传真实 token 消耗
                        //    注意: 该块同时携带 finish_reason, 需一并读取(不要 early-return 漏掉)
                        JsonNode usageNode = root.path("usage");
                        if (!usageNode.isMissingNode() && !usageNode.isNull()) {
                            int prompt = usageNode.path("prompt_tokens").asInt(0);
                            int completion = usageNode.path("completion_tokens").asInt(0);
                            int total = usageNode.path("total_tokens").asInt(0);
                            int[] cache = parseCacheTokens(usageNode);
                            log.debug("[USAGE] 解析到 token 消耗: prompt={}, completion={}, total={}, "
                                            + "cacheRead={}, cacheCreation={}",
                                    prompt, completion, total, cache[0], cache[1]);
                            ChatChunk usageChunk = ChatChunk.usage(prompt, completion, total, cache[0], cache[1]);
                            JsonNode finishNode = root.path("choices").path(0).path("finish_reason");
                            if (!finishNode.isMissingNode() && !finishNode.isNull()) {
                                String fr = finishNode.asText();
                                if (!fr.isEmpty()) {
                                    usageChunk.setFinishReason(fr);
                                    log.debug("[FINISH] 解析到结束原因: {}", fr);
                                }
                            }
                            return usageChunk;
                        }
                        // 函数调用: delta.tool_calls 跨 chunk 增量拼接
                        JsonNode toolCallsNode = root.path("choices").path(0).path("delta").path("tool_calls");
                        if (toolCallsNode.isArray() && !toolCallsNode.isEmpty()) {
                            for (JsonNode tc : toolCallsNode) {
                                int idx = tc.path("index").asInt(0);
                                ToolCallState st = toolCallMap.get(idx);
                                if (st == null) {
                                    st = new ToolCallState();
                                    // 生成稳定 id: 优先用服务端返回的 id, 否则用 call_<index>
                                    JsonNode idNode = tc.path("id");
                                    st.id = (idNode.isMissingNode() || idNode.isNull() || idNode.asText().isEmpty())
                                            ? ("call_" + idx) : idNode.asText();
                                    toolCallMap.put(idx, st);
                                    toolCalls.add(st);
                                }
                                JsonNode fn = tc.path("function");
                                if (!fn.path("name").isMissingNode() && !fn.path("name").isNull()) {
                                    st.name = fn.path("name").asText();
                                }
                                JsonNode argsNode = fn.path("arguments");
                                if (!argsNode.isMissingNode() && !argsNode.isNull() && !argsNode.asText().isEmpty()) {
                                    st.arguments.append(argsNode.asText());
                                }
                            }
                            return null;
                        }
                        JsonNode delta = root.path("choices").path(0).path("delta").path("content");
                        JsonNode reasoningContent = root.path("choices").path(0).path("delta").path("reasoning_content");
                        // reasoning_content(思维链) 与 content(正文) 是模型返回的两个互斥阶段,
                        // 每个 chunk 只携带当前实际存在的那个字段, 另一个保持为 null 不下发
                        String contentText = (!delta.isMissingNode() && !delta.isNull()) ? delta.asText() : null;
                        String reasoningText = (!reasoningContent.isMissingNode() && !reasoningContent.isNull()) ? reasoningContent.asText() : null;
                        boolean hasContent = contentText != null && !contentText.isEmpty();
                        boolean hasReasoning = reasoningText != null && !reasoningText.isEmpty();
                        if (hasContent || hasReasoning) {
                            produced.incrementAndGet();
                            log.debug("[CONTENT] 解析到推理内容: {}，[CONTENT] 解析到文本块: {}", reasoningText, contentText);
                            return ChatChunk.chunk(hasContent ? contentText : null, hasReasoning ? reasoningText : null);
                        }
                        return null;
                    } catch (Exception e) {
                        log.warn("解析SSE失败: {}", data);
                        return null;
                    }
                })
                .concatWith(Flux.defer(() -> {
                    if (toolCalls.isEmpty()) return Flux.empty();
                    log.info("{} 检测到函数调用: {}", name, toolCalls.stream().map(t -> t.name).toList());
                    List<ChatChunk> chunks = new ArrayList<>(toolCalls.size());
                    for (ToolCallState st : toolCalls) {
                        chunks.add(ChatChunk.toolCall(st.id, st.name, st.arguments.toString()));
                    }
                    return Flux.fromIterable(chunks);
                }))
                .doOnComplete(() -> log.info("{} 流式接收完成: 原始字符串行={}, 有效data行={}, 生成文本块={}",
                        name, rawLines.get(), dataLines.get(), produced.get()))
                .doOnCancel(() -> log.info("{} 流式调用被中断: 原因=下游取消(用户停止/SSE 断开/新请求顶替), 已产出 {} 块",
                        name, produced.get()))
                .onErrorResume(e -> {
                    log.error("{} 流式调用失败: 原因={}", name, ModelCallFailures.reason(e), e);
                    return Flux.just(ChatChunk.error("流式调用失败: " + e.getMessage(), "MODEL_ERROR"));
                });
    }

    /** 函数调用累积状态(跨 SSE chunk 拼接 name/arguments) */
    private static final class ToolCallState {
        String id;
        String name;
        StringBuilder arguments = new StringBuilder();
    }

    /**
     * 从 usage 节点归一化「前缀缓存」读写 token。
     * <p>
     * 同一件事各家字段名不同, 且都是<b>可选</b>字段 —— 认不出来就返回 0, 不要猜:
     * 这里只是可观测性, 猜错会让命中率这条指标失去意义。
     * <ul>
     *   <li>OpenAI:    {@code prompt_tokens_details.cached_tokens}</li>
     *   <li>DeepSeek:  {@code prompt_cache_hit_tokens}(读) / {@code prompt_cache_miss_tokens}(未读, 不计入写)</li>
     *   <li>Anthropic 兼容网关: {@code cache_read_input_tokens} / {@code cache_creation_input_tokens}</li>
     * </ul>
     *
     * @return {@code [cacheReadTokens, cacheCreationTokens]}
     */
    static int[] parseCacheTokens(JsonNode usageNode) {
        if (usageNode == null || usageNode.isMissingNode() || usageNode.isNull()) {
            return new int[]{0, 0};
        }
        JsonNode details = usageNode.path("prompt_tokens_details");
        int read = details.path("cached_tokens").asInt(0);
        if (read <= 0) read = usageNode.path("prompt_cache_hit_tokens").asInt(0);
        if (read <= 0) read = usageNode.path("cache_read_input_tokens").asInt(0);
        int creation = usageNode.path("cache_creation_input_tokens").asInt(0);
        // 缓存读不可能超过输入总量: 个别网关会把 total 与 detail 口径混用, 夹一下避免命中率 >100%
        int prompt = usageNode.path("prompt_tokens").asInt(0);
        if (prompt > 0 && read > prompt) read = prompt;
        return new int[]{Math.max(read, 0), Math.max(creation, 0)};
    }
}
