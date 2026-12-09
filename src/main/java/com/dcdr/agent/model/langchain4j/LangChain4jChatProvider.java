package com.dcdr.agent.model.langchain4j;

import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.common.constant.ModelType;
import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.dto.ChatResponse;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.provider.MessageNormalizer;
import com.dcdr.agent.model.provider.ModelCallFailures;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.Content;
import dev.langchain4j.data.message.ImageContent;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.TextContent;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ResponseFormat;
import dev.langchain4j.model.chat.request.ResponseFormatType;
import dev.langchain4j.model.chat.request.ToolChoice;
import dev.langchain4j.model.chat.request.json.JsonSchema;
import dev.langchain4j.model.chat.response.PartialResponse;
import dev.langchain4j.model.chat.response.PartialResponseContext;
import dev.langchain4j.model.chat.response.PartialThinking;
import dev.langchain4j.model.chat.response.PartialThinkingContext;
import dev.langchain4j.model.chat.response.PartialToolCall;
import dev.langchain4j.model.chat.response.PartialToolCallContext;
import dev.langchain4j.model.chat.response.StreamingChatResponseHandler;
import dev.langchain4j.model.chat.response.StreamingHandle;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import dev.langchain4j.model.openai.OpenAiTokenUsage;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
import lombok.extern.slf4j.Slf4j;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 基于 LangChain4j 的对话模型 Provider (V3.0 框架化改造)。
 * <p>
 * 实现 {@link ChatModelProvider} 业务接口, 内核替换为框架的
 * {@link OpenAiChatModel}(同步) + {@link OpenAiStreamingChatModel}(流式):
 * 请求构造、SSE 解析、tool_calls 增量聚合、reasoning_content(思维链)解析、
 * token usage 统计全部由框架完成, 替代手写版 {@code OpenAiCompatibleChatProvider}
 * 的 WebClient + Jackson 实现。
 * <p>
 * 对外契约(与手写版完全一致, AgentOrchestrator 等编排层零改动):
 * <ul>
 *   <li>stream 发出 chunk(正文/思维链) → usage(含 finishReason) → tool_call 块, 失败发 error 块</li>
 *   <li>invoke 在 responseFormat=tool_call 时取强制工具调用的 arguments 作为结构化结果</li>
 *   <li>base-url 约定一致: 框架在 baseUrl 后追加 /chat/completions, 与手写版
 *       getChatPath()="/chat/completions" 拼出的 URL 相同, 配置无需改动</li>
 * </ul>
 * <p>
 * 已知差异(可接受):
 * <ul>
 *   <li>框架默认对 429/5xx 自动重试(手写版不重试)</li>
 * </ul>
 * <p>
 * 中断口径: 下游取消订阅(用户点停止 / SSE 断开)时, {@code stream} 经框架 1.8+ 的
 * {@link StreamingHandle} 关闭上游响应流, 底层 HTTP 请求随之终止 —— 不再有
 * "界面已停、模型还在生成"的孤儿流(那段时间照常计费)。
 */
@Slf4j
public class LangChain4jChatProvider implements ChatModelProvider {

    /** 同步/流式调用 HTTP 超时, 对齐手写版 SYNC_TIMEOUT/STREAM_TIMEOUT(120s) */
    private static final Duration TIMEOUT = Duration.ofSeconds(120);

    /**
     * 余额不足的独立错误码。
     * <p>与 {@code MODEL_ERROR} 分开的原因: 前者是"充值才能解决"的账户状态, 后者是"上游抖动/参数错"。
     * 混成一个码之后, 前端与调用链都无法区分"等一会儿再试"和"去找管理员", 用户只能反复重试烧时间。
     */
    private static final String CODE_INSUFFICIENT_BALANCE = "MODEL_INSUFFICIENT_BALANCE";

    /** 日志里上游原文的截断长度: 够看到 code / message / request_id, 又不至于把整个响应体刷进日志 */
    private static final int UPSTREAM_BRIEF_CHARS = 500;

    private final ChatModel chatModel;
    private final StreamingChatModel streamingChatModel;
    private final String name;
    private final String label;
    private final String provider;
    private final String model;
    private final Double temperature;
    /** 输出上限(max_tokens), 原样取自 ModelConfig; null=不传该字段, 走上游厂商默认。
     *  留存一份给编排层用: finish_reason=length 的提示要报出数值, 否则用户只能靠猜 */
    private final Integer maxTokens;
    private final Set<String> capabilities;
    /** 本厂商"关闭思考"的请求参数(null=厂商不支持关闭, 忽略用户开关) */
    private final Map<String, Object> thinkingDisableParams;
    /** 本端点的思考参数方言(不认识=档位与关闭都不下发) */
    private final ThinkingDialect thinkingDialect;
    /** 本模型可调的档位(厂商/型号决定, 可被 yml 的 thinking-efforts 覆盖) */
    private final List<String> reasoningEfforts;
    /** 模型级默认思考档位(yml 的 thinking-effort); 请求未指定时用它 */
    private final String defaultThinkingEffort;

    public LangChain4jChatProvider(AgentProperties.ModelConfig config) {
        // baseUrl 约定: 框架在 baseUrl 后追加 /chat/completions
        // (与手写版 getChatPath() 拼接结果一致, base-url 配置原样复用)
        var chatBuilder = OpenAiChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModel())
                .timeout(TIMEOUT)
                // 强制 HTTP/1.1: 消除 H2 连接池惰性清理竞态导致的高频 Connection reset(详见 LangChain4jHttp)
                .httpClientBuilder(LangChain4jHttp.forcedHttp11());
        if (config.getTemperature() != null) {
            chatBuilder.temperature(config.getTemperature());
        }
        if (config.getMaxTokens() != null) {
            chatBuilder.maxTokens(config.getMaxTokens());
        }
        this.chatModel = chatBuilder.build();

        var streamBuilder = OpenAiStreamingChatModel.builder()
                .baseUrl(config.getBaseUrl())
                .apiKey(config.getApiKey())
                .modelName(config.getModel())
                .timeout(TIMEOUT)
                // 强制 HTTP/1.1: 消除 H2 连接池惰性清理竞态导致的高频 Connection reset(详见 LangChain4jHttp)
                .httpClientBuilder(LangChain4jHttp.forcedHttp11())
                // 思维链开关: 框架默认 false, 开启后 delta.reasoning_content(DashScope/DeepSeek 风格)
                // 才会经 onPartialThinking 回调发出, 否则思考内容在框架内部被静默丢弃
                .returnThinking(true);
        if (config.getTemperature() != null) {
            streamBuilder.temperature(config.getTemperature());
        }
        if (config.getMaxTokens() != null) {
            streamBuilder.maxTokens(config.getMaxTokens());
        }
        this.streamingChatModel = streamBuilder.build();

        this.name = config.getName();
        this.label = config.getModel();
        this.provider = config.getProvider();
        this.model = config.getModel();
        this.temperature = config.getTemperature();
        this.maxTokens = config.getMaxTokens();
        this.capabilities = config.getCapabilities() != null ? Set.copyOf(config.getCapabilities()) : Set.of();
        this.thinkingDialect = ThinkingDialect.of(config.getBaseUrl());
        this.thinkingDisableParams = thinkingDialect.disableParams();
        this.reasoningEfforts = resolveReasoningEfforts(config, thinkingDialect);
        this.defaultThinkingEffort = config.getThinkingEffort();
    }

    /**
     * 本模型可调的档位。
     * <p>优先取 yml 的 {@code thinking-efforts}(不同型号档位不同, 部署方可以精确声明);
     * 未配置时按厂商取文档口径的默认值。显式配 {@code [none]} 表示"这个模型不能调档"
     * (例如同一 DashScope 端点下跑的是不支持档位的老模型)。
     */
    private static List<String> resolveReasoningEfforts(AgentProperties.ModelConfig config, ThinkingDialect dialect) {
        List<String> configured = config.getThinkingEfforts();
        if (configured == null) {
            return dialect.defaultReasoningEfforts();
        }
        List<String> cleaned = new ArrayList<>();
        for (String effort : configured) {
            if (effort != null && !effort.isBlank()) {
                String v = effort.trim();
                if (!cleaned.contains(v)) {
                    cleaned.add(v);
                }
            }
        }
        // [none] = 明确声明"该模型不能调档"。用它而不是 [] 是因为空数组在部分绑定路径下
        // 会被当成"没配置", 从而退回厂商默认 —— 那正好是反的
        if (cleaned.size() == 1 && "none".equalsIgnoreCase(cleaned.get(0))) {
            return List.of();
        }
        return List.copyOf(cleaned);
    }

    /**
     * 本轮实际要下发的思考参数(null=不干预, 走模型默认)。
     * <p>优先级: 关闭 &gt; 指定档位 &gt; 模型默认。关闭优先是因为"不思考"与"想多深"是互斥的两件事,
     * 两个参数一起发只会让上游报冲突。
     * <p>档位不在本模型声明的集合里时<b>静默忽略</b>: 前端不会给出这种组合, 只可能是换模型后残留的旧值
     * 或直接调接口 —— 这时候"发一个上游不认的档位"必然 400, 不如回到模型默认。
     */
    private Map<String, Object> resolveThinkingParams(ChatRequest request) {
        if (Boolean.FALSE.equals(request.getThinkingEnabled())) {
            return thinkingDisableParams;
        }
        String effort = request.getThinkingEffort() != null && !request.getThinkingEffort().isBlank()
                ? request.getThinkingEffort().trim() : defaultThinkingEffort;
        if (effort == null || effort.isBlank()) {
            return null;
        }
        if (!reasoningEfforts.contains(effort)) {
            log.debug("[{}] 忽略未声明的思考档位 {} (可选: {})", name, effort, reasoningEfforts);
            return null;
        }
        return thinkingDialect.effortParams(effort);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public ModelType getType() {
        return ModelType.CHAT;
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
    public List<String> getReasoningEfforts() {
        return reasoningEfforts;
    }

    @Override
    public Integer getMaxTokens() {
        return maxTokens;
    }

    @Override
    public ChatResponse invoke(ChatRequest request, List<Message> history) {
        try {
            dev.langchain4j.model.chat.request.ChatRequest chatRequest =
                    buildChatRequest(request, history, true);
            dev.langchain4j.model.chat.response.ChatResponse lcResponse = chatModel.chat(chatRequest);
            AiMessage aiMessage = lcResponse.aiMessage();
            String content = aiMessage != null ? aiMessage.text() : null;
            // tool_call 结构化模式: 结果在强制的 tool_calls[0].function.arguments 中(而非 content)
            if ("tool_call".equals(request.getResponseFormat())
                    && aiMessage != null && aiMessage.hasToolExecutionRequests()) {
                String arguments = aiMessage.toolExecutionRequests().get(0).arguments();
                if (arguments != null && !arguments.isBlank()) {
                    content = arguments;
                } else {
                    log.warn("[{}] tool_call 模式未返回 arguments, 回退取 content", name);
                }
            }
            ChatResponse response = new ChatResponse();
            response.setContent(content);
            response.setModel(model);
            // usage 映射: 同步路径此前缺失, 导致 chatSync/路由等调用方拿不到 token 统计
            TokenUsage usage = lcResponse.metadata() != null ? lcResponse.metadata().tokenUsage() : null;
            if (usage != null) {
                ChatResponse.TokenUsage u = new ChatResponse.TokenUsage();
                u.setPrompt(nz(usage.inputTokenCount()));
                u.setCompletion(nz(usage.outputTokenCount()));
                u.setTotal(nz(usage.totalTokenCount()));
                u.setCacheReadTokens(cacheReadTokens(usage));
                response.setTokenUsage(u);
            }
            return response;
        } catch (Exception e) {
            // 余额不足: 单独分支 —— 文案要告诉用户"去充值", 日志要带 request_id 供与厂商对账,
            // 而不是把上游那段英文 JSON 原样丢给用户
            if (ModelCallFailures.isInsufficientBalance(e)) {
                logInsufficientBalance("同步", e);
                ChatResponse resp = new ChatResponse();
                resp.setContent(insufficientBalanceText(e));
                resp.setModel(model);
                return resp;
            }
            log.error("[{}] 同步调用失败: provider={} model={} 原因={} 上游原文={}", name, provider, model,
                    ModelCallFailures.reason(e), ModelCallFailures.upstreamBrief(e, UPSTREAM_BRIEF_CHARS), e);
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

    @Override
    public Flux<ChatChunk> stream(ChatRequest request, List<Message> history, boolean includeCurrentUser) {
        dev.langchain4j.model.chat.request.ChatRequest chatRequest =
                buildChatRequest(request, history, includeCurrentUser);
        // 框架流式为回调式 API(StreamingChatResponseHandler), 用 Flux.create 桥接为响应式流;
        // 回调发生在框架 HTTP 客户端线程上, FluxSink 保证线程安全
        return Flux.create(sink -> {
            // 上游取消句柄(1.8+ 才有): 只从带 context 的回调里下发, 且要等首个 chunk 才出现 —— 先用 cancelled
            // 记号兜住"首 token 前就中断", 句柄一到立刻补一次 cancel。只 dispose 下游订阅不够: 框架仍在读 SSE,
            // 模型会一路生成到自然结束, 这段 token 照常计费(见 docs/03-设计与实现/02-代码地图.md 第 7 节)
            AtomicReference<StreamingHandle> upstreamHandle = new AtomicReference<>();
            AtomicBoolean cancelled = new AtomicBoolean(false);
            sink.onCancel(() -> {
                cancelled.set(true);
                log.info("{} 流式调用被中断: 原因=下游取消(用户停止/SSE 断开/新请求顶替)", name);
                StreamingHandle handle = upstreamHandle.get();
                if (handle != null) {
                    handle.cancel();
                }
            });
            streamingChatModel.chat(chatRequest, new StreamingChatResponseHandler() {

                @Override
                public void onPartialResponse(PartialResponse partialResponse, PartialResponseContext context) {
                    bindUpstreamHandle(context.streamingHandle(), upstreamHandle, cancelled);
                    sink.next(ChatChunk.chunk(partialResponse.text()));
                }

                @Override
                public void onPartialThinking(PartialThinking partialThinking, PartialThinkingContext context) {
                    // 思维链(reasoning_content): 与正文同为 chunk 块, 以 reasoningContent 字段区分
                    bindUpstreamHandle(context.streamingHandle(), upstreamHandle, cancelled);
                    sink.next(ChatChunk.chunk(null, partialThinking.text()));
                }

                @Override
                public void onPartialToolCall(PartialToolCall partialToolCall, PartialToolCallContext context) {
                    // 本 Provider 不在流中逐块转发工具调用(完整块在 onCompleteResponse 统一发),
                    // 这里只取句柄: 强制工具调用(结构化输出)时正文可能一个 chunk 都没有,
                    // 全靠这里才拿得到取消能力
                    bindUpstreamHandle(context.streamingHandle(), upstreamHandle, cancelled);
                }

                @Override
                public void onCompleteResponse(dev.langchain4j.model.chat.response.ChatResponse completeResponse) {
                    // usage 块: token 消耗 + 结束原因(与手写版流尾 usage 块契约一致, 先于 tool_call)
                    TokenUsage usage = completeResponse.metadata().tokenUsage();
                    if (usage != null) {
                        ChatChunk usageChunk = ChatChunk.usage(
                                nz(usage.inputTokenCount()), nz(usage.outputTokenCount()), nz(usage.totalTokenCount()),
                                cacheReadTokens(usage), 0);
                        String fr = mapFinishReason(completeResponse.metadata().finishReason());
                        if (fr != null) {
                            usageChunk.setFinishReason(fr);
                        }
                        sink.next(usageChunk);
                    }
                    // 工具调用块: 框架聚合好的完整 tool calls(与手写版流尾 concat 行为一致)
                    AiMessage aiMessage = completeResponse.aiMessage();
                    if (aiMessage != null && aiMessage.hasToolExecutionRequests()) {
                        for (ToolExecutionRequest toolRequest : aiMessage.toolExecutionRequests()) {
                            sink.next(ChatChunk.toolCall(toolRequest.id(), toolRequest.name(), toolRequest.arguments()));
                        }
                    }
                    sink.complete();
                }

                @Override
                public void onError(Throwable error) {
                    // 用户中断会关掉响应流, 框架把 IOException 当错误上报 —— 不是模型故障, 不能下发 error 块
                    if (cancelled.get()) {
                        log.debug("{} 流式调用已中断: 原因=下游取消(用户停止/SSE 断开), 忽略中断引发的异常: {}",
                                name, error.getMessage());
                        return;
                    }
                    // 余额不足: 上游 402 或错误体写明欠费。它不会因为重试/重生成而恢复,
                    // 所以单独出码 + 中文指引, 让调用链与用户都能一眼看出"要充值", 而不是"网络抖了"
                    if (ModelCallFailures.isInsufficientBalance(error)) {
                        logInsufficientBalance("流式", error);
                        sink.next(ChatChunk.error(insufficientBalanceText(error), CODE_INSUFFICIENT_BALANCE));
                        sink.complete();
                        return;
                    }
                    log.error("[{}] 流式调用失败: provider={} model={} 原因={} 上游原文={}", name, provider, model,
                            ModelCallFailures.reason(error), ModelCallFailures.upstreamBrief(error, UPSTREAM_BRIEF_CHARS),
                            error);
                    sink.next(ChatChunk.error("流式调用失败: " + error.getMessage(), "MODEL_ERROR"));
                    sink.complete();
                }
            });
        });
    }

    /**
     * 记住框架下发的取消句柄(同一条响应流每次回调给的都是同一个对象, 只认第一次);
     * 若用户在首个 chunk 之前就已中断, 句柄到手立刻关流, 把"提前停止"补上。
     */
    private static void bindUpstreamHandle(StreamingHandle handle, AtomicReference<StreamingHandle> holder,
                                           AtomicBoolean cancelled) {
        if (handle == null) {
            return;
        }
        if (holder.compareAndSet(null, handle) && cancelled.get()) {
            handle.cancel();
        }
    }

    // ===== 请求转换: 业务模型 → LangChain4j ChatRequest =====

    /**
     * 构造框架请求。
     *
     * @param includeCurrentUser 是否把 request.getMessage() 作为当前 user 消息追加;
     *                           工具循环回灌轮须传 false(当前 user 消息已在 history 中)
     */
    private dev.langchain4j.model.chat.request.ChatRequest buildChatRequest(
            ChatRequest request, List<Message> history, boolean includeCurrentUser) {
        return buildChatRequest(request, history, includeCurrentUser, null);
    }

    /**
     * 构造框架请求。
     *
     * @param includeCurrentUser 是否把 request.getMessage() 作为当前 user 消息追加;
     *                           工具循环回灌轮须传 false(当前 user 消息已在 history 中)
     * @param capture            可空。非空时在<b>同一次组装</b>中填充"实际发出的消息与参数"快照,
     *                           供调用链日志归档 —— 与真实请求同源, 不会随时间漂移
     */
    private dev.langchain4j.model.chat.request.ChatRequest buildChatRequest(
            ChatRequest request, List<Message> history, boolean includeCurrentUser, WireCapture capture) {
        List<ChatMessage> messages = new ArrayList<>();
        // system 归一化: 编排层按片段注入了多条 system, 在此统一形状(详见 MessageNormalizer):
        // 首段合并成唯一一条放 messages[0]; 中段(记忆/时间/RAG)折进前面最近的 user 消息。
        // 这是严格端点(vLLM/Qwen3)唯一接受的形状, 也是所有端点的合法形状。
        // 快照 capture 与真实请求同源, 见 MessageNormalizer 的说明
        for (Message msg : MessageNormalizer.normalize(history)) {
            appendHistoryMessage(messages, msg, capture);
        }
        if (includeCurrentUser) {
            messages.add(toUserMessage(request.getMessage(), request.getImages()));
            // 当前用户消息: 与上面 appendHistoryMessage 同规则(空内容也会被 toUserMessage 原样发出,
            // 故此处不额外过滤), 图片仅记张数(模型不支持视觉时实际发了 0 张)
            Map<String, Object> wm = wireMessage("user", request.getMessage());
            if (request.getImages() != null && !request.getImages().isEmpty()) {
                wm.put("imageCount", supportsVision() ? request.getImages().size() : 0);
            }
            capture(capture, wm);
        }

        var builder = dev.langchain4j.model.chat.request.ChatRequest.builder()
                .messages(messages);
        Double temp = request.getTemperature() != null ? request.getTemperature() : temperature;

        String responseFormat = request.getResponseFormat();
        // tool_call 结构化输出: 仅注入"提交结果"工具并强制调用(tool_choice=required),
        // 模型唯一可调用的工具即 schema 工具, arguments 必须符合 parameters schema;
        // 等价于手写版的 tool_choice={type:function, function:{name}}。
        // 注意: 通义等模型默认开启思考模式, DashScope 思考模式下不支持 tool_choice=required/object,
        // 故对识别到的厂商经 customParameters 关闭思考以保证强约束成立 —— 参数是厂商私有的,
        // 不认识的端点(自部署 vLLM 等)不发送, 否则未知字段会被严格校验拒绝
        // (仅影响路由等结构化调用, 普通对话的思维链能力不受影响)
        boolean forcedToolMode = "tool_call".equals(responseFormat)
                && request.getJsonSchema() != null && supportsFunctionCalling();

        if (forcedToolMode) {
            String fnName = request.getJsonSchemaName() != null
                    ? request.getJsonSchemaName() : "submit_result";
            ToolSpecification submitTool = ToolSpecification.builder()
                    .name(fnName)
                    .description(request.getJsonSchemaDescription() != null
                            ? request.getJsonSchemaDescription() : "提交处理结果")
                    .parameters(JsonSchemaConverter.toObjectSchema(request.getJsonSchema()))
                    .build();
            // 参数全部走 parameters 对象(ChatRequest 在 flat 字段全空时原样使用显式 parameters)
            var paramsBuilder = OpenAiChatRequestParameters.builder()
                    .toolSpecifications(List.of(submitTool))
                    .toolChoice(ToolChoice.REQUIRED);
            // "关闭思考"是各厂商私有参数(DashScope enable_thinking / 智谱 thinking),
            // 只对识别到的厂商下发: 自部署 vLLM 等严格校验端点上, 多带一个未知字段会直接 400
            if (thinkingDisableParams != null) {
                paramsBuilder.customParameters(thinkingDisableParams);
            }
            if (temp != null) {
                paramsBuilder.temperature(temp);
            }
            builder.parameters(paramsBuilder.build());
            captureForcedToolParams(capture, fnName, submitTool, request, temp, thinkingDisableParams);
            return builder.build();
        }

        // 普通调用路径: 参数走 flat 字段
        if (temp != null) {
            builder.temperature(temp);
        }
        // 用户级思考控制: false 真关闭(省思考 token 与首字延迟), 否则按档位下发强度参数,
        // 都没有则不干预走模型默认。customParameters 无 flat 字段, 须走 parameters 对象
        // (框架将 flat 字段与 parameters 逐字段合并, 与 toolSpecifications 等共存无冲突)
        Map<String, Object> thinkingParams = resolveThinkingParams(request);
        if (thinkingParams != null) {
            builder.parameters(OpenAiChatRequestParameters.builder()
                    .customParameters(thinkingParams)
                    .build());
        }
        if (request.getToolSpecifications() != null && !request.getToolSpecifications().isEmpty()
                && supportsFunctionCalling()) {
            // V3.0 主路径: ToolRegistry 注册期缓存的框架原生工具规范直供, 零 Map 往返转换
            builder.toolSpecifications(request.getToolSpecifications());
        } else if (request.getTools() != null && !request.getTools().isEmpty() && supportsFunctionCalling()) {
            // 兼容路径: OpenAI 格式 JSON 定义 → ToolSpecification
            List<ToolSpecification> specs = new ArrayList<>();
            for (Map<String, Object> tool : request.getTools()) {
                ToolSpecification spec = toToolSpecification(tool);
                if (spec != null) {
                    specs.add(spec);
                }
            }
            if (!specs.isEmpty()) {
                builder.toolSpecifications(specs);
            }
        }

        // 结构化输出约束: json_object 强制合法 JSON; json_schema 按 Schema 输出
        if ("json_object".equals(responseFormat)) {
            builder.responseFormat(ResponseFormat.JSON);
        } else if ("json_schema".equals(responseFormat) && request.getJsonSchema() != null) {
            builder.responseFormat(ResponseFormat.builder()
                    .type(ResponseFormatType.JSON)
                    .jsonSchema(JsonSchema.builder()
                            .name(request.getJsonSchemaName() != null
                                    ? request.getJsonSchemaName() : "response")
                            .rootElement(JsonSchemaConverter.toSchemaElement(request.getJsonSchema()))
                            .build())
                    .build());
        }
        captureNormalParams(capture, request, responseFormat, temp);
        return builder.build();
    }

    /**
     * 历史 Message(role=system/user/assistant/tool) → 框架消息。
     * <p>
     * 同时把<b>实际发出的消息</b>写入 capture(被跳过的分支不写) —— 调用链日志由此与真实请求严格
     * 一致, 包括"空消息被过滤""生图占位被改写为『已生成图片。』""不支持视觉时图片被丢弃"这类差异。
     */
    private void appendHistoryMessage(List<ChatMessage> messages, Message msg, WireCapture capture) {
        String role = msg.getRole();
        if ("system".equals(role)) {
            // content 为空的 system 消息不发送(故也不进快照)
            if (msg.getContent() != null && !msg.getContent().isBlank()) {
                messages.add(SystemMessage.from(msg.getContent()));
                capture(capture, wireMessage("system", msg.getContent()));
            }
            return;
        }
        if ("tool".equals(role)) {
            // 工具结果消息: 携带 tool_call_id 与工具名, 与 assistant 的 tool_calls 配对
            String content = msg.getContent() == null ? "" : msg.getContent();
            messages.add(ToolExecutionResultMessage.from(msg.getToolCallId(), msg.getName(), content));
            Map<String, Object> wm = wireMessage("tool", content);
            wm.put("tool_call_id", msg.getToolCallId());
            wm.put("name", msg.getName());
            capture(capture, wm);
            return;
        }
        if ("assistant".equals(role)) {
            // 助手消息携带 tool_calls: 函数调用往返(此时 content 可能为空)
            List<Map<String, Object>> toolCalls = msg.getToolCalls();
            if (toolCalls != null && !toolCalls.isEmpty()) {
                List<ToolExecutionRequest> requests = new ArrayList<>(toolCalls.size());
                for (Map<String, Object> tc : toolCalls) {
                    requests.add(ToolExecutionRequest.builder()
                            .id(String.valueOf(tc.get("id")))
                            .name(String.valueOf(tc.get("name")))
                            .arguments(tc.get("arguments") == null ? "" : String.valueOf(tc.get("arguments")))
                            .build());
                }
                messages.add(AiMessage.from(msg.getContent(), requests));
                Map<String, Object> wm = wireMessage("assistant", msg.getContent());
                wm.put("tool_calls", toolCalls);
                capture(capture, wm);
                return;
            }
            if (msg.getContent() == null || msg.getContent().isBlank()) {
                // 生图纯工具轮: assistant 正文为空但携带 images —— 从结构化字段合成最小标记,
                // 避免历史中 tool 消息后无 assistant 响应(部分提供方校验消息配对), 也让模型感知生图记录
                if (msg.getImages() != null && !msg.getImages().isEmpty()) {
                    // 快照记改写后的文本(而非空), 如实反映模型实际看到的内容
                    messages.add(AiMessage.from("已生成图片。"));
                    capture(capture, wireMessage("assistant", "已生成图片。"));
                }
                // 无内容且无图片: 整条不发送(故也不进快照)
                return;
            }
            messages.add(AiMessage.from(msg.getContent()));
            capture(capture, wireMessage("assistant", msg.getContent()));
            return;
        }
        // user 消息(跳过空内容, 与手写版一致)
        if (msg.getContent() == null || msg.getContent().isBlank()) {
            return;
        }
        messages.add(toUserMessage(msg.getContent(), msg.getImages()));
        Map<String, Object> wm = wireMessage("user", msg.getContent());
        if (msg.getImages() != null && !msg.getImages().isEmpty()) {
            wm.put("imageCount", supportsVision() ? msg.getImages().size() : 0);
        }
        capture(capture, wm);
    }

    /** 用户消息: 支持视觉模型时图片转为 image content, 与手写版 image_url 结构一致 */
    private UserMessage toUserMessage(String text, List<String> images) {
        if (images == null || images.isEmpty() || !supportsVision()) {
            if (images != null && !images.isEmpty()) {
                log.warn("[{}] 当前模型不支持视觉能力, 已忽略 {} 张上传图片", name, images.size());
            }
            return UserMessage.from(text);
        }
        List<Content> contents = new ArrayList<>(images.size() + 1);
        contents.add(TextContent.from(text));
        for (String img : images) {
            contents.add(ImageContent.from(img));
        }
        return UserMessage.from(contents.toArray(new Content[0]));
    }

    /** OpenAI 格式工具定义({type:function, function:{name,description,parameters}}) → ToolSpecification */
    private ToolSpecification toToolSpecification(Map<String, Object> openAiTool) {
        Object fnObj = openAiTool.get("function");
        @SuppressWarnings("unchecked")
        Map<String, Object> fn = fnObj instanceof Map ? (Map<String, Object>) fnObj : openAiTool;
        if (fn.get("name") == null) {
            log.warn("[{}] 跳过缺少 name 的工具定义: {}", name, openAiTool);
            return null;
        }
        ToolSpecification.Builder builder = ToolSpecification.builder()
                .name(String.valueOf(fn.get("name")));
        if (fn.get("description") != null) {
            builder.description(String.valueOf(fn.get("description")));
        }
        if (fn.get("parameters") instanceof Map<?, ?> params) {
            @SuppressWarnings("unchecked")
            Map<String, Object> paramMap = (Map<String, Object>) params;
            builder.parameters(JsonSchemaConverter.toObjectSchema(paramMap));
        }
        return builder.build();
    }

    // ===== 请求体快照(调用链日志: 保证"日志 = 实际发给 LLM") =====

    /** 请求体快照序列化(静态, 与实例上下文无关) */
    private static final com.fasterxml.jackson.databind.ObjectMapper WIRE_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * 生成实际发给上游的请求体快照。
     * <p>
     * 复用 {@link #buildChatRequest} 的<b>同一次组装</b>: 消息过滤/改写、工具定义、工具选择、
     * 输出格式、厂商参数全部由同一份逻辑产出, 因此日志不会随 Provider 改动而漂移。
     * <p>
     * 精度说明: 这是<b>逻辑等价</b>的请求体 —— 框架在 HTTP 序列化阶段仍可能补充少量字段
     * (如流式的 stream_options)。要字节级精确需拦截 HTTP body, 代价与风险过高, 故不采用。
     */
    @Override
    public String describeWireRequest(ChatRequest request, List<Message> history,
                                      boolean includeCurrentUser, boolean stream) {
        try {
            WireCapture capture = new WireCapture();
            buildChatRequest(request, history, includeCurrentUser, capture);
            Map<String, Object> wire = new LinkedHashMap<>();
            wire.put("model", model);
            wire.put("stream", stream);
            wire.put("messages", capture.messages);
            wire.putAll(capture.params);
            return WIRE_MAPPER.writeValueAsString(wire);
        } catch (Exception e) {
            // 快照失败绝不影响对话
            log.warn("[{}] 请求体快照生成失败(不影响对话): {}", name, e.getMessage());
            return null;
        }
    }

    /** 请求体快照采集器: 由 {@link #buildChatRequest} 在组装过程中填充, 与真实请求一一对应 */
    private static final class WireCapture {
        /** 实际进入请求的消息(已被同样的规则过滤/改写) */
        final List<Map<String, Object>> messages = new ArrayList<>();
        /** 实际生效的请求参数(温度/工具定义/工具选择/输出格式/厂商参数) */
        final Map<String, Object> params = new LinkedHashMap<>();
    }

    /** 构造一条快照消息(LinkedHashMap 保持字段插入顺序便于阅读; 允许 null 值) */
    private static Map<String, Object> wireMessage(String role, String content) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content == null ? "" : content);
        return m;
    }

    /** 收集一条快照消息(capture 为空则跳过) */
    private static void capture(WireCapture capture, Map<String, Object> message) {
        if (capture != null) {
            capture.messages.add(message);
        }
    }

    /**
     * 采集 tool_call 强制结构化模式的请求参数。
     * <p>该分支下实际发出的工具定义被替换为"提交结果"工具, 且 tool_choice 被强制,
     * 与普通路径差异很大, 故单独采集。
     */
    private static void captureForcedToolParams(WireCapture capture, String fnName, ToolSpecification submitTool,
                                               ChatRequest request, Double temp,
                                               Map<String, Object> customParams) {
        if (capture == null) return;
        if (temp != null) capture.params.put("temperature", temp);
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", fnName);
        fn.put("description", submitTool.description());
        fn.put("parameters", request.getJsonSchema());
        capture.params.put("tools", List.of(Map.of("type", "function", "function", fn)));
        capture.params.put("tool_choice", "required(仅可调用 " + fnName + ")");
        // 与实际请求一致: 仅识别到厂商时才带"关闭思考"参数(DashScope 思考模式不支持 tool_choice=required)
        if (customParams != null) {
            capture.params.put("customParameters", customParams);
        }
    }

    /** 采集普通调用路径的请求参数(与 buildChatRequest 中的各分支一一对应) */
    private void captureNormalParams(WireCapture capture, ChatRequest request, String responseFormat, Double temp) {
        if (capture == null) return;
        if (temp != null) capture.params.put("temperature", temp);
        if (request.getTools() != null && !request.getTools().isEmpty() && supportsFunctionCalling()) {
            capture.params.put("tools", request.getTools());
            capture.params.put("tool_choice", "auto");
        }
        if (responseFormat != null && !responseFormat.isBlank()) {
            capture.params.put("response_format", responseFormat);
            if (request.getJsonSchema() != null) {
                capture.params.put("json_schema_name", request.getJsonSchemaName());
                capture.params.put("json_schema", request.getJsonSchema());
            }
        }
        Map<String, Object> thinkingParams = resolveThinkingParams(request);
        if (thinkingParams != null) {
            capture.params.put("customParameters", thinkingParams);
        }
    }

    // ===== 工具方法 =====

    /**
     * 余额不足的专用日志(一条日志说清"哪个模型、哪家厂商、上游怎么说、request_id 是多少")。
     * <p>
     * 为什么值得单开一条: 这类失败在排障时最需要的不是 Java 异常栈, 而是<b>能拿去跟厂商对账的
     * request_id + 上游原文</b>。混在通用的"流式调用失败"里, 值班同学只看到一句原因,
     * 既分不清是欠费还是限流, 也无法向服务商举证。
     * <p>
     * 用 ERROR 级别而不是 WARN: 账户欠费属于"服务整体不可用", 且只能由人处理, 必须让它出现在告警里。
     */
    private void logInsufficientBalance(String phase, Throwable error) {
        log.error("[{}] {}调用失败: 原因=上游账户余额不足(不可重试, 需充值) provider={} model={} "
                        + "上游错误类型={} requestId={} 上游原文={}",
                name, phase, provider, model,
                orDash(ModelCallFailures.upstreamErrorType(error)),
                orDash(ModelCallFailures.upstreamRequestId(error)),
                ModelCallFailures.upstreamBrief(error, UPSTREAM_BRIEF_CHARS));
    }

    /**
     * 余额不足的用户可见文案。
     * <p>
     * 不带上游原始 JSON: 用户需要的是"怎么办"(去充值), 不是一行 {@code Insufficient Balance} 英文错误体;
     * 但保留 request_id —— 用户找管理员或找服务商时, 那是唯一能对上这次调用的凭据。
     * 两边共用一份文案, 避免流式与同步两条路径说法不一致。
     */
    private static String insufficientBalanceText(Throwable error) {
        String requestId = ModelCallFailures.upstreamRequestId(error);
        return "模型账户余额不足，请在模型服务商控制台充值后重试"
                + (requestId == null ? "" : "（上游请求 ID: " + requestId + "）");
    }

    private static String orDash(String value) {
        return value == null ? "-" : value;
    }

    /** 框架 FinishReason 枚举 → OpenAI 风格字符串(编排层按 "tool_calls"/"length"/"content_filter" 判断) */
    private static String mapFinishReason(FinishReason finishReason) {
        if (finishReason == null) {
            return null;
        }
        return switch (finishReason) {
            case STOP -> "stop";
            case LENGTH -> "length";
            case TOOL_EXECUTION -> "tool_calls";
            case CONTENT_FILTER -> "content_filter";
            default -> "other";
        };
    }

    private static int nz(Integer value) {
        return value != null ? value : 0;
    }

    /**
     * 读取「命中前缀缓存」的输入 token 数。
     * <p>
     * 框架基类 {@link TokenUsage} 只有三项计数, 缓存明细在 OpenAI 子类
     * {@link OpenAiTokenUsage#inputTokensDetails()} 里。非 OpenAI 系模型(或供应商未上报)拿不到,
     * 一律按 0 处理 —— 这里只做可观测, 不臆造数值。
     */
    private static int cacheReadTokens(TokenUsage usage) {
        if (!(usage instanceof OpenAiTokenUsage openAi)) return 0;
        OpenAiTokenUsage.InputTokensDetails details = openAi.inputTokensDetails();
        if (details == null || details.cachedTokens() == null) return 0;
        int cached = details.cachedTokens();
        int input = nz(usage.inputTokenCount());
        // 缓存读不会超过输入总量: 夹一下, 避免个别网关口径不一致导致命中率 >100%
        return input > 0 ? Math.min(cached, input) : Math.max(cached, 0);
    }
}
