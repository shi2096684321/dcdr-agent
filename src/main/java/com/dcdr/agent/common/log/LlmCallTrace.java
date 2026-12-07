package com.dcdr.agent.common.log;

import com.dcdr.agent.rag.RagSource;
import com.dcdr.agent.tool.WebStat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单轮对话的 LLM 调用链追踪。
 * <p>
 * 一次用户请求(流式/同步)触发的全部模型调用(智能路由 / agentic 每轮生成 / chatSync)与
 * 工具执行步骤, 以统一格式输出为连续、可 grep 的 INFO 日志行, 请求结束时输出汇总链路。
 * 解决"一轮对话内 LLM 调用次数多、日志散落各处难以拼出完整链路"的问题。
 * <p>
 * 使用方式: 由 Controller 在请求入口 {@link #begin()} 创建, 显式传递给
 * IntentRouter / AgentOrchestrator(响应式线程切换频繁, 不用 ThreadLocal);
 * 各记录点在调用边界打点, 结束由管线 doFinally 触发 {@link #summary}(幂等, 只输出一次)。
 * <p>
 * 日志形如:
 * <pre>
 * [llm-trace] turn=a3f2c1 #1 LLM routing model=qwen-turbo tokens=856/45 312ms
 * [llm-trace] turn=a3f2c1 TOOL image_generation 61.2s
 * [llm-trace] turn=a3f2c1 #2 LLM round-2 model=qwen-max tokens=3120/312 4.2s
 * [llm-trace] turn=a3f2c1 SUMMARY 结束=ON_COMPLETE LLM=2次 工具=1步 tokens(入/出)=3976/357 总耗时=71.3s 链路=routing → round-1 → tool[image_generation] → round-2
 * </pre>
 * grep 关键字 {@code llm-trace} 看全部链路, grep {@code turn=a3f2c1} 看单轮完整链路。
 */
public final class LlmCallTrace {

    private static final Logger log = LoggerFactory.getLogger(LlmCallTrace.class);

    /** 本轮短 ID: 6 位十六进制, 区分并发交织的多个会话日志 */
    private final String turnId;
    /** 请求入口时间(汇总总耗时用, 含路由与全部轮次) */
    private final long startNanos = System.nanoTime();
    /** 链路步骤名(汇总时还原完整顺序) */
    private final List<String> chain = new ArrayList<>();
    /** 完整步骤事件(供前端调用链面板随消息持久化与 SSE 实时下发) */
    private final List<java.util.Map<String, Object>> steps = new ArrayList<>();
    /** SSE 实时下发回调(注册时回放缓存事件 —— 路由步骤发生在编排 sink 建立之前, 靠回放补发) */
    private volatile java.util.function.Consumer<java.util.Map<String, Object>> emitter;
    /** LLM 调用序号 */
    private int llmCalls = 0;
    /** 工具步骤数 */
    private int toolSteps = 0;
    /** RAG 检索次数 */
    private int ragCount = 0;
    /** 向用户提问次数(ask_user 被编排层拦截, 不算工具执行, 单独计数) */
    private int askCount = 0;
    /** 联网搜索/抓取次数 */
    private int webCount = 0;
    /** 长期记忆召回次数 */
    private int memoryCount = 0;
    /** 引用忠实度校验次数(每次回答收尾校验一次) */
    private int citationCount = 0;
    /** 本次请求所用 system prompt 的指纹(短哈希); null 表示尚未记录 */
    private String promptFingerprint;
    /** 失败所在的步骤(如「第 2 轮生成」「工具 web_search」); 正常结束为 null */
    private volatile String failedStep;
    /** 首个错误信息(用户可读文案); 正常结束为 null */
    private volatile String errorMessage;
    /** token 累计(入/出), 缺 usage 的调用不计 */
    private long totalIn;
    private long totalOut;
    /** 汇总只输出一次(流式管线 doFinally 与 Controller doFinally 可能都触发) */
    private final AtomicBoolean summaryLogged = new AtomicBoolean(false);
    /** 本次请求的中断原因(首个为准): 必须在 dispose 之前标记, 否则对应轮次已先落步骤 */
    private static final String DEFAULT_INTERRUPT_REASON = "下游取消(用户停止/SSE 断开/新请求顶替)";
    private final AtomicReference<String> interruptReason = new AtomicReference<>(DEFAULT_INTERRUPT_REASON);
    /** 汇总完成回调(可选): 由 Spring 侧注册, 把调用链快照持久化到独立日志表供前端独立查看 */
    private volatile CallSummaryListener summaryListener;

    private LlmCallTrace() {
        this.turnId = String.format("%06x", ThreadLocalRandom.current().nextInt(0x1000000));
    }

    /**
     * 汇总数据(供持久化到 llm_call_logs 独立日志表)。
     *
     * @param failedStep   失败步骤名; 正常结束为 null
     * @param errorMessage 首个错误信息; 正常结束为 null
     */
    public record CallSummary(String turnId, long totalMs, int llmCalls, int toolSteps,
                              long totalIn, long totalOut, String endSignal, String chain,
                              String failedStep, String errorMessage, String interruptReason,
                              List<java.util.Map<String, Object>> steps) {}

    /** 汇总完成回调 */
    @FunctionalInterface
    public interface CallSummaryListener {
        void onSummary(CallSummary summary);
    }

    /**
     * 注册汇总回调: 请求结束后(无论正常/取消/出错)回调一次, 供持久化。
     * 由持有 userId/sessionId/用户消息 的调用方(如 ChatController)注册, 以便组装完整日志记录。
     */
    public void onSummary(CallSummaryListener listener) {
        this.summaryListener = listener;
    }

    /** 请求入口创建追踪器 */
    public static LlmCallTrace begin() {
        return new LlmCallTrace();
    }

    /** 标记中断原因: 用户停止 / SSE 断开 / 新请求顶替, 首个为准(后续竞态事件不覆盖) */
    public void markInterrupt(String reason) {
        if (reason != null && !reason.isBlank()) interruptReason.compareAndSet(DEFAULT_INTERRUPT_REASON, reason);
    }

    /** 步骤字段: 本轮模型输出预览(调用链详情页展示"这一轮答了什么") */
    public static final String PARAM_OUTPUT_PREVIEW = "outputPreview";
    /** 步骤字段: 本轮模型输出原始字符数(预览被截断后仍可判断完整长度) */
    public static final String PARAM_OUTPUT_CHARS = "outputChars";
    /** 输出预览截断长度(与工具参数/结果摘要的 500 保持一致) */
    public static final int OUTPUT_PREVIEW_LIMIT = 500;

    /**
     * 把本轮模型输出写入步骤参数(截断留预览 + 保留原始字符数)。
     * <p>
     * 由各调用点(流式各轮 / chatSync / 路由判断)在记录步骤前调用, 键值随
     * {@code recordLlm} 里的 {@code step.putAll(params)} 落进 {@code llm_call_logs.steps_json}。
     * 空输出不写字段(纯工具轮的正文为空), 避免详情页出现空块。
     * <p>
     * 落在 params 而非新增表列的原因: {@code steps_json} 是 TEXT 天然可扩展, 且列表接口
     * 已有"剔除重字段"机制, 无需 DDL 变更即可控制列表体积。
     *
     * @param params 步骤参数(为 null 时不写, 允许调用点无参数场景)
     * @param output 本轮已产出的正文；异常/中断时传入已产出的部分(可能为 null)
     */
    public static void putOutput(java.util.Map<String, Object> params, CharSequence output) {
        if (params == null || output == null) return;
        String text = output.toString();
        if (text.isEmpty()) return;
        params.put(PARAM_OUTPUT_CHARS, text.length());
        params.put(PARAM_OUTPUT_PREVIEW, text.length() > OUTPUT_PREVIEW_LIMIT
                ? text.substring(0, OUTPUT_PREVIEW_LIMIT) + "…(截断)" : text);
    }

    /** 记录一次 LLM 调用完成(purpose 如 routing / round-1 / round-2 / chatSync) */
    public synchronized void recordLlm(String purpose, String model, Integer inTokens, Integer outTokens,
                                        long costMs, boolean interrupted) {
        recordLlm(purpose, model, inTokens, outTokens, costMs, interrupted, null);
    }

    /**
     * 记录一次 LLM 调用完成(带请求参数明细, 供调用链详情页展示)。
     *
     * @param params 请求参数键值(如 temperature / messageCount / toolSpecCount / finishReason), 可为 null
     */
    public synchronized void recordLlm(String purpose, String model, Integer inTokens, Integer outTokens,
                                        long costMs, boolean interrupted, java.util.Map<String, Object> params) {
        llmCalls++;
        if (inTokens != null) totalIn += inTokens;
        if (outTokens != null) totalOut += outTokens;
        chain.add(purpose);
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "llm");
        step.put("seq", llmCalls);
        step.put("purpose", purpose);
        step.put("model", model);
        step.put("inTokens", inTokens);
        step.put("outTokens", outTokens);
        step.put("costMs", costMs);
        step.put("interrupted", interrupted);
        if (interrupted) step.put("interruptReason", interruptReason.get());
        if (params != null && !params.isEmpty()) {
            step.putAll(params);
        }
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} #{} LLM {} model={} tokens={}/{} {}{}",
                turnId, llmCalls, purpose, model,
                inTokens == null ? "-" : inTokens, outTokens == null ? "-" : outTokens,
                fmtMs(costMs), interrupted ? " [中断: " + interruptReason.get() + "]" : "");
    }

    /** 记录一次工具执行步骤(非 LLM 调用, 但占据链路时延, 是理解多轮成因的关键) */
    public synchronized void recordTool(String tools, long costMs, boolean interrupted) {
        recordTool(tools, costMs, interrupted, null);
    }

    /**
     * 记录一次工具执行步骤(带调用明细, 供调用链详情页展示每个工具的参数与结果摘要)。
     *
     * @param calls 调用明细列表(元素: name / args / resultPreview), 可为 null
     */
    public synchronized void recordTool(String tools, long costMs, boolean interrupted,
                                         java.util.List<java.util.Map<String, Object>> calls) {
        toolSteps++;
        chain.add("tool[" + tools + "]");
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "tool");
        step.put("seq", toolSteps);
        step.put("tools", tools);
        step.put("costMs", costMs);
        step.put("interrupted", interrupted);
        if (interrupted) step.put("interruptReason", interruptReason.get());
        if (calls != null && !calls.isEmpty()) {
            step.put("calls", calls);
        }
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} TOOL {} {}{}", turnId, tools, fmtMs(costMs), interrupted ? " [中断]" : "");
    }

    /**
     * 记录一次「向用户提问」({@code ask_user})。
     *
     * <p><b>为什么必须单独记一条</b>: 这不是一次工具执行 —— 编排层在 {@code executeTools} 之前
     * 就把它拦下, 转成 {@code user_input_request} 卡片并结束本轮。于是调用链里既没有 tool 步骤,
     * 汇总里的"工具"也是 0 步, 而模型这一轮的<b>正文通常是空的</b>(语义产物全在工具参数里),
     * {@code outputPreview} 自然也是空 —— 三条线索叠加, 复盘时完全看不出"这一轮到底做了什么、
     * 问的是什么", 只能看到一堆 token 数字。
     *
     * <p>把问题文本写进 {@code outputPreview} 是刻意的: 日志页的"模型输出"列取的就是这个字段,
     * 提问轮在那里显示"请选择城市"才符合直觉(用户看到的正是这句话, 它只是长在卡片里而非正文里)。
     *
     * @param toolCallId 这次提问的调用 ID(与下一轮 {@code questionAnswer} 配对的键); 可为 null
     * @param questions  已归一化的问题列表(见 {@code AskUserTool#parseQuestions}); 为空时不记录
     */
    public synchronized void recordAsk(String toolCallId, List<java.util.Map<String, Object>> questions) {
        if (questions == null || questions.isEmpty()) return;
        askCount++;
        chain.add("ask[" + questions.size() + "]");
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "ask");
        step.put("seq", askCount);
        step.put("tool", "ask_user");
        if (toolCallId != null) {
            step.put("toolCallId", toolCallId);
        }
        step.put("questionCount", questions.size());
        step.put("questions", questions);
        // 与 LLM 步骤共用 outputPreview 口径: 日志页与详情页都不必为 ask 再写一套"它答了什么"
        java.util.Map<String, Object> preview = new java.util.LinkedHashMap<>();
        putOutput(preview, askPreview(questions));
        step.putAll(preview);
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} ASK ask_user 问题={} 首个='{}'", turnId, questions.size(),
                firstQuestion(questions));
    }

    /** 提问轮的可读输出: 单个问题直接给问句, 多个问题按序号列出 */
    private static String askPreview(List<java.util.Map<String, Object>> questions) {
        if (questions.size() == 1) {
            return firstQuestion(questions);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < questions.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(i + 1).append(". ").append(firstQuestion(List.of(questions.get(i))));
        }
        return sb.toString();
    }

    private static String firstQuestion(List<java.util.Map<String, Object>> questions) {
        if (questions == null || questions.isEmpty()) return "";
        Object q = questions.get(0).get("question");
        return q == null ? "" : q.toString();
    }

    /**
     * 记录一次 RAG 检索(含质量明细)。
     *
     * <p><b>为什么需要 topScore 与 docIds</b>: "线上文档持续增长时效果有没有漂移"这个问题,
     * 光靠"命中几条"回答不了 ——
     * <ul>
     *   <li>{@code topScore}(最高相似度) 整体下降 → 库里的语料与用户问题的匹配度在变差
     *       (文档变多、话题被稀释、新文档内容质量差);</li>
     *   <li>{@code docIds}(命中的文档 ID) 能反过来找出"入库很久却从未被召回过"的文档 ——
     *       切分太碎、内容重复、与库主题不符时, 这类"死文档"会出现, 而整体命中率看不出异常。</li>
     * </ul>
     * 两者都可在库侧直接用 SQL 聚合(见 {@code docs/sql/eval/retrieval-health.sql})。
     *
     * <p><b>为什么需要 source</b>: 检索有两条发起路径 —— 用户勾选知识库后的强制检索、
     * 模型自主调用 {@code knowledge_base_search} 工具。它们在调用链里长得完全一样(都是 kind=rag),
     * 于是"这一轮究竟是谁决定要查的"从数据上无从判断: 实际排查时就遇到过
     * "看到了 rag 步骤、可工具调用里根本没有 knowledge_base_search", 最后只能靠
     * "这条步骤在 LLM 轮之前还是之间"去反推。记下 source 后一眼可答,
     * 也才能按来源分别统计检索成本。
     *
     * @param source   检索来源 —— 取值为 {@link RagSource} 枚举(唯一取值定义处), 不可为空:
     *                 它是"这次检索是谁发起的"的唯一答案, 不存在"记不出来的来源"这种情形
     * @param topScore 本次检索的最高相似度; 未命中传 0
     * @param docIds   命中的文档 ID(按相似度降序, 已被 topK 截断); 未命中传空列表
     */
    public synchronized void recordRag(String query, int kbCount, int hits, long costMs,
                                       double topScore, java.util.List<String> docIds,
                                       RagSource source) {
        String tag = "rag[" + kbCount + "库/命中" + hits + "]";
        chain.add(tag);
        ragCount++;
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "rag");
        step.put("seq", ragCount);
        step.put("query", query);
        step.put("kbCount", kbCount);
        step.put("hits", hits);
        step.put("costMs", costMs);
        // 质量明细: 供库侧聚合判断"匹配度趋势"与"死文档"
        step.put("topScore", topScore);
        if (docIds != null && !docIds.isEmpty()) {
            step.put("docIds", docIds);
        }
        // 取值 + 中文名一起下发: 面板不再自己维护一份"取值 → 人话"的映射表
        // (那种映射改一边漏一边不会报错, 只会在界面上留个没人认得的英文单词)
        step.put("ragSource", source.value());
        step.put("ragSourceLabel", source.label());
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} RAG {} query='{}' {} topScore={}{}", turnId, tag, query, fmtMs(costMs),
                topScore > 0 ? String.format("%.3f", topScore) : "-", hits == 0 ? " [未命中]" : "");
    }

    /**
     * 一次联网调用的「内容」—— 搜索到的条目 / 抓到的正文。
     *
     * <p><b>为什么不塞进 {@link WebStat}</b>: WebStat 是"可聚合的质量数字"(条数 / 成功率 /
     * 字数), 健康度统计按字段逐个解析; 而这里是"可读的证据", 单篇正文可达数千字, 只有排查
     * 某一次具体请求时才看。两者体积差一个数量级, 混在同一个对象里会让健康度聚合不得不
     * 把整段正文读进内存再丢掉。
     *
     * @param phase 阶段标记: {@link #PHASE_ENRICH} = 编排层为某次搜索串联抓取; {@code null} = 顶层调用
     *              (模型自己发起的 web_search / web_extract)。健康度聚合靠它把"抓取"排除在
     *              "搜索调用数"之外, 否则一次搜索会被算成两次
     * @param items 搜索结果条目({@code index/title/url/snippet}); 非搜索为 null
     * @param pages 抓取页面({@code index/url/title/ok/chars/reason/content}); 非抓取为 null
     */
    public record WebContent(String phase,
                             List<java.util.Map<String, Object>> items,
                             List<java.util.Map<String, Object>> pages) {

        /** 编排层串联抓取(为某次搜索补正文), 依附于那条搜索步骤而非独立调用 */
        public static final String PHASE_ENRICH = "enrich";

        public static WebContent ofItems(List<java.util.Map<String, Object>> items) {
            return new WebContent(null, items, null);
        }

        public static WebContent ofEnrichPages(List<java.util.Map<String, Object>> pages) {
            return new WebContent(PHASE_ENRICH, null, pages);
        }

        public static WebContent ofPages(List<java.util.Map<String, Object>> pages) {
            return new WebContent(null, null, pages);
        }
    }

    /**
     * 记录一次联网搜索 / 网页抓取(含执行质量明细)。
     *
     * <p><b>为什么需要这一步</b>: 联网工具此前只留下 {@code recordTool} 那一条通用记录 ——
     * 工具名、耗时、结果前 500 字。于是"最近联网效果是不是变差了"这个问题,
     * <b>一个可聚合的数字都答不出来</b>, 只能翻零散的 {@code log.warn}。
     * RAG 侧靠 {@code recordRag} + 检索健康度 SQL 已经能看趋势, 联网侧缺的正是对应的这一半。
     *
     * <p><b>为什么必须记 {@code rawCount} 与 {@code results} 两个数</b>:
     * "联网没搜到东西"有两种成因, 混在一个数字里就永远分不清是谁的问题 ——
     * <ul>
     *   <li>{@code rawCount=0} —— 上游引擎一条没给(限流 / 服务异常 / 查询词过窄),
     *       是<b>外部依赖</b>故障;</li>
     *   <li>{@code rawCount=20, results=0} —— 上游给了 20 条全被清洗规则过滤掉,
     *       是<b>自家规则</b>过严(加一条黑名单就可能把好结果全干掉)。</li>
     * </ul>
     * 两者对调用方的表现完全一样, 只看结果条数无法区分。
     *
     * <p><b>为什么记 {@code contentChars} 与 {@code thinPages}</b>:
     * "抓取成功 3 篇"听起来正常, 但 3 篇都只有 50 个字(登录页 / 验证码页 / 404)时,
     * 模型拿到的等于废话。分开记才能算出「成功率虚高、实际可用内容很少」。
     *
     * @param stat   工具上报的执行统计(见 {@link WebStat}); 为 null 时静默忽略
     * @param costMs 本次工具执行耗时(含串联抓取)
     */
    public synchronized void recordWeb(WebStat stat, long costMs) {
        recordWeb(stat, costMs, null);
    }

    /**
     * 记录一次联网调用, 并保留下"这次到底拿到了什么"。
     *
     * <p><b>为什么要和 {@link #recordWeb(WebStat, long)} 分开传内容</b>: 搜索与抓取此前被合并成
     * 一条步骤 —— 抓取只以 {@code extractOk/contentChars} 几个数字挂在搜索步骤上, 于是调用链里
     * 只看得见"搜索", 看不见"抓了哪几篇、正文是什么"。拆成两条步骤后, 搜索记它搜到的条目,
     * 抓取记它抓到的正文, 各自独立可查。
     *
     * @param stat    质量统计(条数 / 成功率 / 字数), 为 null 时直接忽略
     * @param costMs  本次工具执行耗时
     * @param content 内容明细; 为 null 表示不记录内容(只有数字)
     */
    public synchronized void recordWeb(WebStat stat, long costMs, WebContent content) {
        if (stat == null) {
            return;
        }
        webCount++;
        String tag = webTag(stat);
        chain.add(tag);
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "web");
        step.put("seq", webCount);
        step.put("tool", stat.tool());
        // 记 provider: 成本核算按"次数 × 该源单价", 只有工具名分不出是收费的 deepseek 还是自建 searxng。
        // 历史数据没有这个字段, 统计侧按 none(不计费)兜底
        step.put("provider", stat.provider());
        step.put("query", stat.query());
        step.put("costMs", costMs);
        // 原始条数: -1 表示该工具不适用(web_extract 直接抓 URL, 没有"上游返回几条"的概念)。
        // 不写这个字段而不是写 0 —— 0 会被库侧统计成"一次零结果", 污染空结果率
        if (stat.rawCount() >= 0) {
            step.put("rawCount", stat.rawCount());
        }
        // 可用条数: 搜索为清洗后保留数, 抓取为成功篇数(见 WebStat#extract)。
        // 健康度侧用 results == 0 判"这次什么都没拿到", 抓取全失败必须落到 0 才能被统计到
        step.put("results", stat.results());
        // 抓取明细只在真的触发过抓取时写, 否则全是 0 的字段会让详情页多出一串无意义的 chip
        if (stat.extractOk() + stat.extractFailed() > 0) {
            step.put("extractOk", stat.extractOk());
            step.put("extractFailed", stat.extractFailed());
            step.put("contentChars", stat.contentChars());
            step.put("thinPages", stat.thinPages());
        }
        if (stat.emptyReason() != null) {
            // 取值 + 中文名一起下发, 与 ragSource 的做法一致: 前端不再自己维护映射表
            step.put("emptyReason", stat.emptyReason().value());
            step.put("emptyReasonLabel", stat.emptyReason().label());
        }
        // 内容明细: 搜索条目 / 抓取正文。字段名 items / pages 刻意分开 —— 一次调用要么是搜索、
        // 要么是抓取, 前端按 tool 二选一渲染, 不需要再判断条目长什么样
        if (content != null) {
            if (content.phase() != null) {
                step.put("phase", content.phase());
            }
            if (content.items() != null && !content.items().isEmpty()) {
                step.put("items", content.items());
            }
            if (content.pages() != null && !content.pages().isEmpty()) {
                step.put("pages", content.pages());
            }
        }
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} WEB {} query='{}' {} {} {}{}", turnId, stat.tool(), stat.query(),
                stat.rawCount() >= 0
                        ? stat.rawCount() + "→" + stat.results() + "条"
                        // 抓取: 这里给"共处理几篇", 成败由后面的「抓取2/3」表达。
                        // 不能用 results(现在是成功篇数), 否则与后者重复且丢掉"一共试了几篇"
                        : (stat.extractOk() + stat.extractFailed()) + "篇",
                stat.extractOk() + stat.extractFailed() > 0
                        ? "抓取" + stat.extractOk() + "/" + (stat.extractOk() + stat.extractFailed())
                                + " " + stat.contentChars() + "字" + (stat.thinPages() > 0 ? "(薄页" + stat.thinPages() + ")" : "")
                        : "",
                fmtMs(costMs),
                stat.emptyReason() == null ? "" : " [" + stat.emptyReason().label() + "]");
        logWebContent(stat, content);
    }

    /**
     * 把「这次到底拿到了什么」打进文件日志。
     *
     * <p><b>为什么不只是落 steps_json 就够了</b>: DB 里那份要过接口才能看到(还得先打开详情抽屉),
     * 而排查时最常见的动作恰恰是 grep 日志文件 —— "这条结果讲了什么""这篇到底抓下来没有、
     * 抓成了什么样"必须能在日志里直接看到, 不该逼人去翻数据库。
     *
     * <p><b>为什么用一次 log.info 输出多行, 而不是每条一行</b>: 一次搜索 8~15 条, 逐条打会把
     * 同一次请求的其他日志全部冲散, 前后文被切碎后反而看不出因果。这里保留一个整体块,
     * 结构上等价于既有的 {@code ==== WEB EXTRACT CONTENT BEGIN/END ====}。
     */
    private void logWebContent(WebStat stat, WebContent content) {
        if (content == null) {
            return;
        }
        if (content.items() != null && !content.items().isEmpty()) {
            StringBuilder sb = new StringBuilder(256 + content.items().size() * 260);
            sb.append("[llm-trace] turn=").append(turnId).append(" ===== SEARCH CONTENT BEGIN query='")
                    .append(stat.query()).append("' 共 ").append(content.items().size()).append(" 条 =====\n");
            for (java.util.Map<String, Object> it : content.items()) {
                sb.append("  [").append(it.get("index")).append("] ").append(it.get("title"))
                        .append(" — ").append(it.get("url")).append('\n');
                Object snippet = it.get("snippet");
                if (snippet != null && !snippet.toString().isBlank()) {
                    sb.append("      ").append(snippet).append('\n');
                }
            }
            sb.append("[llm-trace] turn=").append(turnId).append(" ===== SEARCH CONTENT END =====");
            log.info(sb.toString());
        }
        if (content.pages() != null && !content.pages().isEmpty()) {
            StringBuilder sb = new StringBuilder(512);
            sb.append("[llm-trace] turn=").append(turnId).append(" ===== FETCH CONTENT BEGIN query='")
                    .append(stat.query()).append("' 共 ").append(content.pages().size()).append(" 篇 =====\n");
            for (java.util.Map<String, Object> p : content.pages()) {
                sb.append("  [").append(p.get("index")).append("] ").append(p.get("title"))
                        .append(" — ").append(p.get("url"));
                if (Boolean.FALSE.equals(p.get("ok"))) {
                    sb.append("  抓取失败: ").append(p.get("reason") == null ? "未知原因" : p.get("reason"));
                } else {
                    sb.append("  ").append(p.get("chars")).append(" 字");
                }
                sb.append('\n');
                Object text = p.get("content");
                if (text != null && !text.toString().isBlank()) {
                    sb.append(text).append('\n');
                }
            }
            sb.append("[llm-trace] turn=").append(turnId).append(" ===== FETCH CONTENT END =====");
            log.info(sb.toString());
        }
    }

    /**
     * 链路标签。
     * <p>搜索显示「原始→保留」({@code web[15→15]}); 抓取显示「成功/总数」({@code web[2/3]})。
     * <p>抓取不能只显示成功篇数, 也不能只显示总数: 前者看不出"试了几个", 后者无法区分
     * "3 个全失败"和"3 个全成功" —— 这两件事在排查时的处置完全相反(换 URL 还是查反爬)。
     */
    private static String webTag(WebStat stat) {
        if (stat.rawCount() >= 0) {
            return "web[" + stat.rawCount() + "→" + stat.results() + "]";
        }
        int total = stat.extractOk() + stat.extractFailed();
        // 未真正执行(未启用 / URL 为空)时两者都是 0, 退回单一数字, 避免出现无意义的 web[0/0]
        return total > 0
                ? "web[" + stat.extractOk() + "/" + total + "]"
                : "web[" + stat.results() + "条]";
    }

    /**
     * 记录一次长期记忆召回。
     *
     * <p><b>为什么需要 {@code memoryIds}</b>: "记忆是不是越攒越多、越攒越没用"这个问题,
     * 光看"注入了几条"回答不了 —— 一条记忆可能每轮都在候选池里, 却从未真正进过上下文。
     * 记下当轮召回的 ID, 就能在库侧反查<b>从未命中过的记忆</b>
     * (见 {@code docs/eval/memory-health.sql}): 它们占着常驻额度、每轮都要过一遍召回与打分,
     * 却对回答毫无贡献 —— 是纯成本。
     *
     * <p>字段命名刻意与 RAG 步骤对齐({@code query} / {@code hits} / {@code costMs}):
     * 调用链面板与库侧聚合都能复用同一套解析, 不必为"记忆"再写一套。
     *
     * @param query     当轮用户提问(条件触发匹配的依据)
     * @param hits      召回的条数(常驻 + 条件触发, 已按上限截断)
     * @param chars     注入文本的字符数(受背景信息预算约束后的实际长度, 不是逐条内容之和)
     * @param costMs    召回耗时
     * @param memoryIds 召回的记忆 ID; 未召回传空列表
     */
    public synchronized void recordMemory(String query, int hits, int chars, long costMs,
                                          java.util.List<String> memoryIds) {
        memoryCount++;
        chain.add("mem[" + hits + "]");
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "memory");
        step.put("seq", memoryCount);
        step.put("query", query);
        step.put("hits", hits);
        step.put("chars", chars);
        step.put("costMs", costMs);
        if (memoryIds != null && !memoryIds.isEmpty()) {
            step.put("memoryIds", memoryIds);
        }
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} MEM 召回 {} 条 / 注入 {} 字 {}", turnId, hits, chars, fmtMs(costMs));
    }

    /**
     * 记录本次请求所用 system prompt 的<b>指纹</b>(短哈希)。
     *
     * <p><b>解决什么问题</b>: prompt 分散在配置与 classpath 模板文件里(见 {@code SystemPromptResolver}),
     * 改动它们不会有任何代码 diff 之外的痕迹。于是当"某天回答质量变了"时, 无法回答
     * <b>"是不是 prompt 被改过"</b> —— 只能靠人工回忆。
     *
     * <p>记录了指纹之后: 同一会话不同日期的回答, 只要对比日志里的 8 位哈希, 就能确认
     * "回答变化时 prompt 是否也变了", 把猜测变成事实。
     *
     * <p><b>为什么记哈希而不是全文</b>: 全文可由 git 中受版本控制的配置/模板还原;
     * 每轮都往日志里塞一份完整 prompt 只会浪费存储与带宽, 且不利于比对。
     *
     * @param systemPrompt 合并后的 L1+L2 场景级 system prompt(可为 null, 表示本轮未注入)
     */
    public synchronized void recordPromptFingerprint(String systemPrompt) {
        if (promptFingerprint != null) {
            return;   // 一个 turn 只用一份 system prompt, 记一次即可
        }
        promptFingerprint = fingerprint(systemPrompt);
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "prompt");
        step.put("seq", 1);
        step.put("systemPromptFingerprint", promptFingerprint);
        step.put("systemPromptChars", systemPrompt == null ? 0 : systemPrompt.length());
        steps.add(step);
        emit(step);
        log.info("[llm-trace] turn={} system prompt 指纹={} ({} 字)", turnId, promptFingerprint,
                systemPrompt == null ? 0 : systemPrompt.length());
    }

    /** 取文本 SHA-256 前 4 字节的十六进制(8 位), 够区分 prompt 版本且便于阅读比对 */
    private static String fingerprint(String text) {
        if (text == null || text.isBlank()) {
            return "-";
        }
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                sb.append(String.format("%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "-";
        }
    }

    /**
     * 记录一次「引用忠实度」校验结果。
     *
     * <p><b>它是什么</b>: 回答里的 {@code [[n]]} 由模型自己标注, 后端此前不校验。本方法记录
     * 「回答标注了几处引用 / 本轮共有几条来源 / 其中哪些编号越界」, 把
     * <b>幻觉引用</b>(引用了不存在的来源编号) 从"看不见"变成"可统计"。
     *
     * <p><b>为什么只记录不阻断</b>: 流式回答边生成边推送, 收到完整文本时用户已经看到内容,
     * 事后撤回体验更差。故只留痕 —— 便于统计「幻觉引用率」并在超标时回头调 prompt。
     *
     * @param citedCount     回答中出现的不同引用编号个数
     * @param availableCount 本轮可用来源条数(召回片段 + 工具来源)
     * @param outOfRange     越界编号(小于 1 或大于 availableCount); 空列表表示引用全部合法
     */
    public synchronized void recordCitation(int citedCount, int availableCount, java.util.List<Integer> outOfRange) {
        citationCount++;
        java.util.Map<String, Object> step = new java.util.LinkedHashMap<>();
        step.put("kind", "citation");
        step.put("seq", citationCount);
        step.put("citedCount", citedCount);
        step.put("availableCount", availableCount);
        if (outOfRange != null && !outOfRange.isEmpty()) {
            step.put("outOfRange", outOfRange);
        }
        steps.add(step);
        emit(step);

        if (outOfRange == null || outOfRange.isEmpty()) {
            log.info("[llm-trace] turn={} 引用校验: 标注 {} 处, 来源 {} 条, 全部在范围内",
                    turnId, citedCount, availableCount);
        } else {
            // 越界引用 = 编造了不存在的来源编号, 属幻觉信号, 用 WARN 让它更容易被发现
            log.warn("[llm-trace] turn={} 引用越界(疑似幻觉引用): 标注 {} 处, 来源仅 {} 条, 越界编号 {}",
                    turnId, citedCount, availableCount, outOfRange);
        }
    }

    /**
     * 记录本次请求的失败信息(<b>首个失败为准</b>, 后续调用忽略)。
     *
     * <p><b>为什么要把失败也写成一个步骤</b>: 调用链原本只有"成功步骤 + 一个 endSignal=ON_ERROR",
     * 于是详情页只能告诉用户"这次失败了" —— 失败发生在哪一步、错误是什么, 全靠翻服务端日志。
     * 补一个 {@code kind=error} 的收尾节点后, 时间轴上能直接看到红色终点, 头部也能给出原因,
     * 与"每一步都可见"的初衷一致。
     *
     * <p>用 volatile 字段 + 幂等判断而不是抛异常: 失败路径本身在 reactor 的 error 回调里,
     * 那里再抛异常只会把错误吞掉、连日志都留不下。
     *
     * @param step    失败步骤名(如「第 2 轮生成」「工具 web_search」); 无法定位时传 null
     * @param message 错误信息(用户可读, 由调用方拼好; null 视为未知错误)
     */
    public synchronized void fail(String step, String message) {
        if (errorMessage != null) {
            return;   // 首个失败为准: 后续往往会引发级联错误, 记住最初的才有排查价值
        }
        this.failedStep = step;
        this.errorMessage = (message == null || message.isBlank()) ? "未知错误" : message;
        java.util.Map<String, Object> s = new java.util.LinkedHashMap<>();
        s.put("kind", "error");
        s.put("seq", steps.size() + 1);
        if (step != null) {
            s.put("failedStep", step);
        }
        s.put("message", this.errorMessage);
        steps.add(s);
        emit(s);
        log.warn("[llm-trace] turn={} 失败于 {}: {}", turnId,
                step == null ? "-" : step, this.errorMessage);
    }

    /** 注册 SSE 实时下发回调: 先回放已缓存事件(路由等前置步骤), 后续事件实时推送 */
    public synchronized void emitTo(java.util.function.Consumer<java.util.Map<String, Object>> consumer) {
        this.emitter = consumer;
        for (java.util.Map<String, Object> step : steps) {
            consumer.accept(step);
        }
    }

    /** 步骤快照(供 assistant 消息落库, 刷新后前端仍可渲染调用链面板) */
    public synchronized List<java.util.Map<String, Object>> snapshot() {
        return new ArrayList<>(steps);
    }

    private void emit(java.util.Map<String, Object> step) {
        java.util.function.Consumer<java.util.Map<String, Object>> e = emitter;
        if (e != null) {
            try {
                e.accept(step);
            } catch (Exception ignore) {
                // 下发失败不影响追踪本身
            }
        }
    }

    /** 输出汇总链路(幂等: 流式管线的多个终止路径只会触发一次) */
    public void summary(String signal) {
        if (!summaryLogged.compareAndSet(false, true)) return;
        // Reactor 的 CANCEL 与既有 ON_CANCEL 取值不一致, 归一后再记录/落库
        String endSignal = "CANCEL".equals(signal) ? "ON_CANCEL" : signal;
        synchronized (this) {
            long totalMs = (System.nanoTime() - startNanos) / 1_000_000;
            log.info("[llm-trace] turn={} SUMMARY 结束={} LLM={}次 工具={}步 tokens(入/出)={}/{} 总耗时={} 链路={}{}",
                    turnId, endSignal, llmCalls, toolSteps, totalIn, totalOut,
                    fmtMs(totalMs), String.join(" → ", chain),
                    errorMessage != null ? " 失败于=" + failedStep + " 错误=" + errorMessage
                            : ("ON_CANCEL".equals(endSignal) ? " 中断原因=" + interruptReason.get() : ""));
            // 回调持久化: 独立日志表存完整快照供前端查询
            CallSummaryListener listener = summaryListener;
            if (listener != null) {
                listener.onSummary(new CallSummary(turnId, totalMs, llmCalls, toolSteps,
                        totalIn, totalOut, endSignal, String.join(" → ", chain),
                        failedStep, errorMessage, interruptReason.get(), new ArrayList<>(steps)));
            }
        }
    }

    /** 毫秒格式化: &lt;10s 用 ms, 否则用 s(1 位小数) */
    private static String fmtMs(long ms) {
        return ms < 10_000 ? ms + "ms" : String.format("%.1fs", ms / 1000.0);
    }
}
