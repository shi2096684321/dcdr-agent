package com.dcdr.agent.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

/**
 * 流式消息块 - SSE 推送的最小单元
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "流式消息块 - SSE 推送的最小单元")
public class ChatChunk {

    /** 块类型: chunk / tool_call / tool_result / done / error / interrupted / context_usage */
    @Schema(description = "块类型",
            allowableValues = {"chunk", "tool_call", "tool_result", "done", "error", "interrupted",
                    "context_warning", "context_usage", "status", "image", "trace_step",
                    "user_input_request", "exec_approval_request", "widget"},
            example = "chunk")
    private String type;
    /** 文本内容(type=chunk时) */
    @Schema(description = "文本内容（type=chunk 时）")
    private String content;

    @Schema(description = "推理内容（type=chunk 时）")
    private String reasoningContent;

    /** 工具名(type=tool_call/tool_result时) */
    @Schema(description = "工具名（type=tool_call/tool_result 时）", example = "calculator")
    private String tool;

    /** 工具调用 id(type=tool_call / tool_result 时, 由 provider 生成, 用于配对) */
    @Schema(description = "工具调用 id（type=tool_call / tool_result 时，用于配对）")
    private String id;

    /** 工具参数(type=tool_call时, JSON字符串) */
    @Schema(description = "工具参数（type=tool_call 时，JSON 字符串）")
    private String args;

    /** 工具结果(type=tool_result时) */
    @Schema(description = "工具执行结果（type=tool_result 时）")
    private String result;

    /** 引用来源(type=tool_result且为联网搜索时, 携带来自 web_search 的来源列表) */
    @Schema(description = "引用来源（type=tool_result 且为联网搜索时，携带来源列表）")
    private java.util.List<java.util.Map<String, Object>> sources;

    /**
     * 提问列表(type=user_input_request 时)。
     * <p>元素结构: {@code {id, header, question, options:[{value,label,description}], multiSelect}}。
     * id 由服务端生成(q1/q2…), 用户回答时按 id 回传, 两者靠它对齐 —— 不让模型自己编 id,
     * 否则它两次调用生成不同的 id, 前端回传的答案就配不上。
     */
    @Schema(description = "提问列表（type=user_input_request 时）")
    private java.util.List<java.util.Map<String, Object>> questions;

    /** 图片 URL(type=image 时, 文生图内联结果) */
    @Schema(description = "图片 URL（type=image 时，文生图内联结果）")
    private String imageUrl;

    /**
     * 受限可视化组件的 HTML/SVG(type=widget 时, V4.0 批 5)。
     * <p>
     * 已在后端过白名单清洗（{@code WidgetSanitizer}）。前端仍必须用
     * {@code <iframe sandbox srcdoc>} 渲染并<b>再洗一遍</b> —— 这是"不要 v-html"这件事的
     * 唯一可接受写法: v-html 等于把模型输出当代码执行, 一次提示注入就能拿到整页上下文。
     */
    @Schema(description = "受限可视化组件 HTML/SVG（type=widget 时，已后端清洗）")
    private String widgetHtml;

    /**
     * 待审批的命令列表(type=exec_approval_request 时, V4.0 批 2)。
     * <p>元素结构: {@code {command, hash, cwd, timeoutSeconds}}。
     * hash 是 {@code sha256(命令原文 + cwd)} 的前 16 位, 用户点"允许"时原样回传 ——
     * 服务端只认它, 不认模型在回复里写的"用户已批准"。
     */
    @Schema(description = "待审批的命令列表（type=exec_approval_request 时）")
    private java.util.List<java.util.Map<String, Object>> execApprovals;

    /** 调用链步骤事件(type=llm_trace 时): kind/seq/purpose/model/inTokens/outTokens/costMs/interrupted */
    @Schema(description = "LLM 调用链步骤事件（type=llm_trace 时）：kind=llm/tool 及元数据")
    private java.util.Map<String, Object> traceStep;

    /** 错误信息(type=error时) */
    @Schema(description = "错误信息（type=error 时）")
    private String message;

    /** 错误码(type=error时) */
    @Schema(description = "错误码（type=error 时）")
    private String code;

    /** Token消耗(type=done时) */
    @Schema(description = "Token 消耗（type=done 时）")
    private ChatResponse.TokenUsage tokenUsage;

    /**
     * 上下文占用明细(type=context_usage 时, V3.4)。
     * <p>在<b>调用模型之前</b>下发: 这一块的数字就是本轮请求的 prompt 规模,
     * 用户在等待回答时就能看到"这次要花多少上下文", 而不是等答完才回填。
     */
    @Schema(description = "上下文占用明细（type=context_usage 时）")
    private ContextUsage contextUsage;

    /** 结束原因(type=usage/done时, 来自模型 finish_reason, 如 stop/length/content_filter/insufficient_system_resource) */
    @Schema(description = "结束原因（来自模型 finish_reason）")
    private String finishReason;

    /** 本次请求服务端耗时(毫秒, type=done时) */
    @Schema(description = "本次请求服务端耗时(毫秒)")
    private Long durationMs;

    /**
     * 实际使用的模型名（type=done 时）。
     * <p>供 {@code chatSync} 把流式块收集回 {@code ChatResponse} 时补齐 model 字段 ——
     * 流式前端不需要它，但成本计价（{@code costTracker.record}）依赖模型名查单价。
     */
    @Schema(description = "实际使用的模型名")
    private String model;

    // ===== 静态工厂方法 =====

    public static ChatChunk chunk(String content) {
        ChatChunk c = new ChatChunk();
        c.setType("chunk");
        c.setContent(content);
        return c;
    }
    public static ChatChunk chunk(String content, String reasoningContent) {
        ChatChunk c = new ChatChunk();
        c.setType("chunk");
        c.setReasoningContent(reasoningContent);
        c.setContent(content);
        return c;
    }

    public static ChatChunk toolCall(String tool, String args) {
        return toolCall(null, tool, args);
    }

    /** 工具调用块(携带 id, 用于与后续 tool_result 配对回灌) */
    public static ChatChunk toolCall(String id, String tool, String args) {
        ChatChunk c = new ChatChunk();
        c.setType("tool_call");
        c.setId(id);
        c.setTool(tool);
        c.setArgs(args);
        return c;
    }

    public static ChatChunk toolResult(String tool, String result) {
        ChatChunk c = new ChatChunk();
        c.setType("tool_result");
        c.setTool(tool);
        c.setResult(result);
        return c;
    }

    /** 工具结果块(携带来源, 如联网搜索) */
    public static ChatChunk toolResult(String tool, String result, java.util.List<java.util.Map<String, Object>> sources) {
        ChatChunk c = toolResult(tool, result);
        c.setSources(sources);
        return c;
    }

    /**
     * 工具结果块(带调用 id + 来源)。
     * <p>同一批里可能有两个同名工具, 只靠工具名无法把结果配回发起的那一步 —— 带上 id 让前端精确配对。
     */
    public static ChatChunk toolResult(String id, String tool, String result,
                                       java.util.List<java.util.Map<String, Object>> sources) {
        ChatChunk c = toolResult(tool, result, sources);
        c.setId(id);
        return c;
    }

    /** 文生图内联结果: type=image, 携带可访问的图片 URL */
    public static ChatChunk image(String imageUrl) {
        ChatChunk c = new ChatChunk();
        c.setType("image");
        c.setImageUrl(imageUrl);
        return c;
    }

    /**
     * 受限可视化组件块(V4.0 批 5): type=widget, 携带<b>已清洗</b>的受限 HTML/SVG。
     * <p>
     * 与 tool_result 分开的原因: 前者是"给用户看的一张图", 后者是"给模型看的一段结果"。
     * 混在 tool_result 里前端只能靠工具名再猜一次, 而且那段结果会进工具面板的正文 ——
     * 一张 SVG 被塞进折叠面板的 <pre> 里, 用户看到的是一堆坐标。
     *
     * @param html 已过 {@code WidgetSanitizer} 的 HTML；为 null/空白时不产生本块
     */
    public static ChatChunk widget(String html) {
        ChatChunk c = new ChatChunk();
        c.setType("widget");
        c.setWidgetHtml(html);
        return c;
    }

    /** 调用链步骤事件: type=trace_step, 前端收集后在回答下方渲染"调用链"折叠面板 */
    public static ChatChunk traceStep(java.util.Map<String, Object> step) {
        ChatChunk c = new ChatChunk();
        c.setType("trace_step");
        c.setTraceStep(step);
        return c;
    }

    public static ChatChunk done(int prompt, int completion, int total) {
        ChatChunk c = new ChatChunk();
        c.setType("done");
        c.setTokenUsage(new ChatResponse.TokenUsage(prompt, completion, total));
        return c;
    }

    /** 完成块: 携带 token 统计 + 服务端耗时(毫秒) */
    public static ChatChunk done(int prompt, int completion, int total, long durationMs) {
        ChatChunk c = new ChatChunk();
        c.setType("done");
        c.setTokenUsage(new ChatResponse.TokenUsage(prompt, completion, total));
        c.setDurationMs(durationMs);
        return c;
    }

    /** 完成块: 携带 token 统计 + 服务端耗时 + 引用来源(如 RAG 知识库检索片段) */
    public static ChatChunk done(int prompt, int completion, int total, long durationMs,
                                 java.util.List<java.util.Map<String, Object>> sources) {
        ChatChunk c = done(prompt, completion, total, durationMs);
        c.setSources(sources);
        return c;
    }

    /** 附加实际模型名（链式，供 chatSync 拼装 ChatResponse） */
    public ChatChunk withModel(String model) {
        this.model = model;
        return this;
    }

    public static ChatChunk error(String message, String code) {
        ChatChunk c = new ChatChunk();
        c.setType("error");
        c.setMessage(message);
        c.setCode(code);
        return c;
    }

    /** 中断块: 用户主动中断或客户端断开后由后端下发 */    public static ChatChunk interrupted() {
        ChatChunk c = new ChatChunk();
        c.setType("interrupted");
        c.setMessage("对话已被用户中断");
        return c;
    }

    /** 临时状态提示: 如"正在识别图片…", 前端展示为过渡态, 收到正文/完成后清除 */
    public static ChatChunk status(String message) {
        ChatChunk c = new ChatChunk();
        c.setType("status");
        c.setMessage(message);
        return c;
    }

    /**
     * 向用户提问块: 模型调用 {@code ask_user} 时下发, 前端渲染成选项卡片。
     * <p>
     * <b>这是一次「未完成的工具调用」</b>: 本块之后本轮立即结束, 不产生 tool_result。
     * 用户的选择会作为下一条普通用户消息发回来, 由编排层的配对修复补成该 tool_call 的结果 ——
     * 因此前端不需要记住任何 pending 状态, 也不需要额外接口。
     *
     * @param id        对应 assistant.tool_calls[].id, 修复器靠它把答案配对回去
     * @param questions 已归一化的问题列表(id/header/question/options/multiSelect)
     */
    public static ChatChunk userInputRequest(String id, java.util.List<java.util.Map<String, Object>> questions) {
        ChatChunk c = new ChatChunk();
        c.setType("user_input_request");
        c.setId(id);
        c.setQuestions(questions);
        return c;
    }

    /**
     * 命令审批请求块(V4.0 批 2, A 形态)。
     * <p>
     * 与 {@code user_input_request} 的区别不是形状而是**性质**: 前者是"信息", 后者是"授权"。
     * 用户的答复必须带回 {@code hash} 由服务端校验 —— 模型在回复里写一句"用户已批准"不算数,
     * 那不是凭证。这也是为什么不能直接复用提问卡片: 复用会在第一次被模型绕过时就失效。
     *
     * @param items 待审批项 {@code {command, hash, cwd, timeoutSeconds}}, 同一轮的多条命令合并成一张卡片
     */
    public static ChatChunk execApprovalRequest(java.util.List<java.util.Map<String, Object>> items) {
        ChatChunk c = new ChatChunk();
        c.setType("exec_approval_request");
        c.setExecApprovals(items);
        return c;
    }

    /** 上下文接近上限提示: 建议用户开启新对话 */
    public static ChatChunk contextWarning(String message) {
        ChatChunk c = new ChatChunk();
        c.setType("context_warning");
        c.setMessage(message != null ? message : "对话已较长，建议开启新对话");
        return c;
    }

    /** 上下文占用明细块(V3.4): 五段分词 + 本轮生效上限, 供界面圆环与明细面板展示 */
    public static ChatChunk contextUsage(ContextUsage usage) {
        ChatChunk c = new ChatChunk();
        c.setType("context_usage");
        c.setContextUsage(usage);
        return c;
    }

    /** 用量块: 模型真实返回的 token 消耗(prompt/completion/total) */
    public static ChatChunk usage(int prompt, int completion, int total) {
        ChatChunk c = new ChatChunk();
        c.setType("usage");
        c.setTokenUsage(new ChatResponse.TokenUsage(prompt, completion, total));
        return c;
    }

    /**
     * 用量块(带前缀缓存明细)。
     * <p>缓存读写 token 必须随 usage 块一起下发, 否则流式链路上「观测到的缓存命中」会在
     * 收尾统计时丢掉 —— 收尾只搬 usage 块里的字段, 不会再回查供应商响应。
     */
    public static ChatChunk usage(int prompt, int completion, int total,
                                  int cacheReadTokens, int cacheCreationTokens) {
        ChatChunk c = new ChatChunk();
        c.setType("usage");
        c.setTokenUsage(new ChatResponse.TokenUsage(prompt, completion, total,
                cacheReadTokens, cacheCreationTokens));
        return c;
    }
}
