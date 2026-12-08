package com.dcdr.agent.tool.result;

import com.dcdr.agent.agent.governance.CostSource;
import com.dcdr.agent.agent.governance.CostTracker;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.agent.memory.TokenEstimator;
import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.dto.ChatResponse;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.registry.ModelRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * V3.1 F-47 工具结果体积治理 —— <b>唯一收口点</b>。
 * <p>
 * 设计取舍: 不在"回灌模型 / 前端下发 / 落库"三处各截一次, 而在<b>工具结果产出处</b>压缩一次,
 * 三处共用同一份结果。理由: 三处各截必然漂移(V3.0 的现状就是只有 2 处截断 —— 前端下发与
 * assistant 正文拼接都漏了), 而单点收口让"口径一致"成为结构性保证而非纪律要求。
 * <p>
 * 压缩优先级(从上到下逐级降级, 每级都只在必要时触发):
 * <ol>
 *   <li><b>落盘</b>({@link ToolResultSpillStore}): 超过 {@code spill.threshold} 时全文落盘,
 *       只回灌"路径 + 规模 + 前 N 行", 模型可用 {@code tool_result_read} 分页取全文。
 *       放在摘要之前 —— 落盘后回灌体积已很小, 再做一次模型调用纯属浪费</li>
 *   <li><b>LLM 摘要</b>: 未落盘且超过 {@code summary.threshold} 时做一次摘要;
 *       失败/异常一律回退硬截断(压缩失败绝不能影响主链路)</li>
 *   <li><b>头尾保留硬截断</b>: 字符上限({@code max-length}) + token 预算({@code max-token-budget})
 *       双约束。保留头部 <b>与尾部</b> —— 只保头部会丢掉结论、总计行与表格末尾(V3.0 的固有缺陷)</li>
 * </ol>
 * 默认值与 V3.0 现值一致({@code max-length=6000}), 升级后"上限"行为不变。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ToolResultCompressor {

    /** 尾部占比上限: 尾部保留过多会让头部信息(通常更关键)被挤掉 */
    private static final double MAX_TAIL_RATIO = 0.5;

    /** 收缩重试时的下限, 避免退化成空串 */
    private static final int MIN_ALLOWANCE = 200;

    /** token 预算比字符上限更紧时的收缩次数上限(按比例收缩 + 复验, 不做逐字符二分) */
    private static final int SHRINK_RETRY = 4;

    /** 参与空闲统计的会话上限: 超过后按时间清掉过期键, 避免长跑进程无界增长 */
    private static final int IDLE_TRACK_LIMIT = 2048;

    /**
     * 会话 → 上次真正发起模型调用的时间戳(仅 cache-first 判定用)。
     * <p>只用于回答"这段前缀现在还有没有缓存价值", 不参与任何内容决策。
     */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastCallAt =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final String SUMMARY_SYSTEM_PROMPT = """
            你是工具结果压缩器。把下面的工具返回内容压缩成结构化摘要, 要求:
            1. 保留全部事实性信息: 数字、日期、名称、URL、代码标识符、结论与判断
            2. 保留列表/表格的结构要点; 丢弃广告、导航、重复内容与寒暄
            3. 不做推理, 不补充原文没有的信息, 不使用"可能/大概"等模糊表述
            4. 直接输出摘要正文, 不要前言、不要结尾说明
            5. 使用与原文相同的语言输出""";

    private final AgentProperties properties;
    private final TokenEstimator tokenEstimator;
    private final ToolResultSpillStore spillStore;
    private final ModelRegistry modelRegistry;
    private final CostTracker costTracker;

    /**
     * 压缩结果。
     *
     * @param text          压缩后的文本(三处消费点共用这一份)
     * @param originalChars 原始字符数
     * @param keptChars     压缩后字符数
     * @param originalTokens 原始 token 估算
     * @param keptTokens    压缩后 token 估算
     * @param truncated     是否发生硬截断
     * @param summarized    是否发生 LLM 摘要
     * @param spilled       是否落盘
     */
    public record Compressed(String text, int originalChars, int keptChars,
                             int originalTokens, int keptTokens,
                             boolean truncated, boolean summarized, boolean spilled) {

        /** 内容是否发生过任何形式的压缩(截断/摘要/落盘), 供统计与日志使用 */
        public boolean changed() {
            return truncated || summarized || spilled;
        }
    }

    public Compressed compress(String toolName, String raw) {
        return compress(toolName, raw, 0);
    }

    /**
     * 压缩单条工具结果。
     *
     * @param maxCharsOverride 本轮单条字符上限(&gt;0 时生效, 取与配置值的较小者),
     *                         由 {@link #allowanceForRound} 依据窗口预算给出; 0 表示用配置默认
     */
    public Compressed compress(String toolName, String raw, int maxCharsOverride) {
        if (raw == null || raw.isEmpty()) {
            return new Compressed("", 0, 0, 0, 0, false, false, false);
        }
        AgentProperties.ResultConfig cfg = cfg();
        int originalChars = raw.length();
        int originalTokens = tokenEstimator.estimate(raw);
        int maxChars = maxCharsOverride > 0
                ? Math.min(maxCharsOverride, cfg.getMaxLength()) : cfg.getMaxLength();
        int tokenBudget = cfg.getMaxTokenBudget();
        if (originalChars <= maxChars && (tokenBudget <= 0 || originalTokens <= tokenBudget)) {
            return new Compressed(raw, originalChars, originalChars, originalTokens, originalTokens,
                    false, false, false);
        }

        String text = raw;
        boolean spilled = false;
        boolean summarized = false;

        // ① 落盘(极端超长)
        if (spillStore.enabled() && originalChars > cfg.getSpill().getThreshold()) {
            String path = spillStore.spill(toolName, raw);
            if (path != null) {
                text = spillHint(path, raw, cfg.getSpill().getHeadLines());
                spilled = true;
            }
        }

        // ② LLM 摘要(中间带: 未到落盘阈值但已远超上下文可承受的体积)
        if (!spilled && cfg.getSummary().isEnabled() && text.length() > cfg.getSummary().getThreshold()) {
            String summary = summarize(toolName, text);
            if (summary != null && !summary.isBlank()) {
                text = summary;
                summarized = true;
            }
        }

        // ③ 硬截断(头尾保留 + token 预算)
        String beforeClip = text;
        text = clipWithinBudget(text, maxChars, tokenBudget, cfg.getKeepTailRatio());
        boolean truncated = !text.equals(beforeClip);

        Compressed result = new Compressed(text, originalChars, text.length(), originalTokens,
                tokenEstimator.estimate(text), truncated, summarized, spilled);
        if (result.changed()) {
            // F-47.8 截断统计: 线上排查的可见入口(具体数值也会以"已截断"标记留在回灌文本里, 随调用链快照归档)
            log.warn("工具结果已压缩: tool={} {}字符/{}token -> {}字符/{}token (截断={}, 摘要={}, 落盘={})",
                    toolName, originalChars, originalTokens, result.keptChars(), result.keptTokens(),
                    truncated, summarized, spilled);
        }
        return result;
    }

    /**
     * 依据「回灌窗口内工具结果的 token 总量」给出本轮单条结果的字符上限。
     * <p>
     * 为什么需要: 单条已限 6000 字符, 但工具循环最多 10 轮、窗口保留若干条消息,
     * 若不做总量约束, 多轮工具结果的合计仍可能远超模型窗口(中文场景 1 字符 ≈ 1 token)。
     * 策略取"两级降级"而不是按剩余预算比例分配 —— 后者要在 token 与字符两种量纲间换算,
     * 近似会引入难解释的抖动; 触顶后统一收紧到 {@code window-floor-length} 更可预测。
     *
     * @return 0 表示不额外收紧(用配置的 max-length)
     */
    public int allowanceForRound(List<Message> history) {
        AgentProperties.ResultConfig cfg = cfg();
        int budget = cfg.getWindowTokenBudget();
        if (budget <= 0 || history == null || history.isEmpty()) return 0;
        int used = 0;
        for (Message m : history) {
            if ("tool".equals(m.getRole())) used += tokenEstimator.estimate(m.getContent());
        }
        if (used < budget) return 0;
        log.warn("工具结果窗口预算已用尽({}/{} token), 本轮压缩上限收紧到 {} 字符",
                used, budget, cfg.getWindowFloorLength());
        return cfg.getWindowFloorLength();
    }

    // ===== 内部 =====

    /** 清理后回灌给模型的占位文本: 明确告诉它内容去哪了、怎么再拿 */
    private static final String CLEARED_PLACEHOLDER =
            "[旧工具结果已清理以释放上下文，内容不再回灌。需要时重新调用该工具即可。]";

    /**
     * 可安全清理的只读工具 —— 结果<b>可重新获取</b>, 清掉不丢信息。
     * <p>刻意用白名单而不是黑名单: 黑名单漏了"生图 / 文件写入 / 沙箱执行"这类带副作用的工具时,
     * 清掉的是一份不可复现的结果(再跑一次可能是另一张图、另一份文件内容)。白名单漏了新工具,
     * 只是少清几条, 不会出错。
     */
    private static final java.util.Set<String> RECLAIMABLE_TOOLS = java.util.Set.of(
            "web_search", "web_extract", "knowledge_base_search",
            "workspace_list", "workspace_read", "workspace_search", "workspace_pdf_read",
            "tool_result_read", "skill_load",
            "weather", "time", "calculator");

    /**
     * 清理较早的只读工具结果, 释放回灌窗口(cache-first 口径, 供编排层调用)。
     *
     * <p><b>为什么需要 sessionId</b>: 清理会改写<b>历史中段</b>, 该位置之后的全部前缀缓存立即作废。
     * 因此是否值得清, 取决于"这段前缀现在还有没有缓存价值" —— 而这只与会话是否还在缓存 TTL 内有关。
     * 编排层每轮工具循环都会调用本方法, 用它的时间戳即可判断"上一次真正发请求"距今多久。
     *
     * <p><b>cache-first(默认)</b>: 缓存窗口内<b>不清</b>, 靠已有的「落盘 + tool_result_read」保前缀 ——
     * 那条路径在结果产出时就把大结果换成"路径 + 前 N 行", 从不触碰历史, 因此不产生任何失效。
     * 只有会话空闲超过 {@code cache-ttl-seconds}(缓存已确定过期)、清理不再额外损失缓存时, 才真正清理。
     *
     * <p><b>compact-first</b>: 保持旧行为, 每次调用都清。
     *
     * @param sessionId 会话 ID, 用于判断空闲时长; 为空时按"未过期"处理(不知道 ≠ 已过期)
     * @return 实际清理的条数(0 表示没动)
     */
    public int microcompact(String sessionId, List<Message> history) {
        AgentProperties.MicrocompactConfig cfg = cfg().getMicrocompact();
        if (!cfg.isEnabled() || history == null || history.isEmpty()) {
            return 0;
        }
        if (isCompactFirst(cfg)) {
            return microcompact(history);
        }
        // cache-first: 先判定缓存是否已过期(用"上一次调用"作为时间基准, 而不是"本轮开始")
        boolean expired = cacheLikelyExpired(sessionId, cfg.getCacheTtlSeconds());
        touch(sessionId);
        if (!expired) {
            log.debug("微压缩跳过(cache-first): 会话 {} 仍在缓存窗口内, 改写历史中段会让其后前缀全部失效; "
                    + "大结果请依赖 spill + tool_result_read 落盘保前缀", sessionId);
            return 0;
        }
        return microcompact(history);
    }

    private static boolean isCompactFirst(AgentProperties.MicrocompactConfig cfg) {
        String strategy = cfg.getStrategy();
        return strategy != null && "compact-first".equalsIgnoreCase(strategy.trim());
    }

    /**
     * 缓存是否大概率已过期。
     * <p>会话没记录(进程内第一次见它)时按<b>未过期</b>处理: 能走到这里说明本轮刚发过一轮请求
     * (就在几秒前), 缓存正热。这条判定直接决定"要不要牺牲缓存", 宁可保守(不清)。
     */
    private boolean cacheLikelyExpired(String sessionId, int ttlSeconds) {
        if (sessionId == null || ttlSeconds <= 0) return false;
        Long last = lastCallAt.get(sessionId);
        if (last == null) return false;
        return System.currentTimeMillis() - last >= ttlSeconds * 1000L;
    }

    private void touch(String sessionId) {
        if (sessionId == null) return;
        if (lastCallAt.size() > IDLE_TRACK_LIMIT) {
            long cutoff = System.currentTimeMillis() - 3_600_000L;
            lastCallAt.entrySet().removeIf(e -> e.getValue() < cutoff);
        }
        lastCallAt.put(sessionId, System.currentTimeMillis());
    }

    /**
     * 清理较早的只读工具结果, 释放回灌窗口(compact-first 口径)。
     *
     * <p><b>为什么必须在每轮算额度之前调用</b>: {@link #allowanceForRound} 是按
     * "历史工具结果的 token 总量"来决定本轮收紧到多少的。只清不算是白清, 只算不清是越用越紧 ——
     * 两者顺序错了, 这个机制就等于没有。
     *
     * @return 实际清理的条数(0 表示没动)
     */
    public int microcompact(List<Message> history) {
        AgentProperties.MicrocompactConfig cfg = cfg().getMicrocompact();
        if (!cfg.isEnabled() || history == null || history.isEmpty()) {
            return 0;
        }
        List<Message> toolMessages = new java.util.ArrayList<>();
        for (Message m : history) {
            if ("tool".equals(m.getRole()) && m.getName() != null
                    && RECLAIMABLE_TOOLS.contains(m.getName())) {
                toolMessages.add(m);
            }
        }
        // 最近一整轮的 tool 消息无条件保留:
        // 它们刚被 add 进 history, 而落库是异步派发的(fire-and-forget)。此时改 content,
        // 落库可能写进占位文本 —— 表现是"调用链详情里工具结果是 [旧工具结果已清理]"。
        // 尾部连续 tool 消息就是最近一轮的全部结果, 数出来即可, 不需要额外的轮次标记。
        int keep = Math.max(cfg.getKeepRecent(), tailToolCount(history));
        int clearCount = toolMessages.size() - keep;
        if (clearCount <= 0) {
            return 0;
        }
        int cleared = 0;
        for (int i = 0; i < clearCount; i++) {
            Message m = toolMessages.get(i);
            if (CLEARED_PLACEHOLDER.equals(m.getContent())) {
                continue;   // 已清过, 不重复计数
            }
            m.setContent(CLEARED_PLACEHOLDER);
            cleared++;
        }
        if (cleared > 0) {
            log.info("旧工具结果微压缩: 清理 {} 条(保留最近 {} 条), 释放回灌上下文",
                    cleared, cfg.getKeepRecent());
        }
        return cleared;
    }

    /** 尾部连续 tool 消息的条数(= 最近一轮的工具结果数) */
    private static int tailToolCount(List<Message> history) {
        int count = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            if (!"tool".equals(history.get(i).getRole())) {
                break;
            }
            count++;
        }
        return count;
    }

    private AgentProperties.ResultConfig cfg() {
        return properties.getTools().getResult();
    }

    /** 落盘提示: 路径 + 规模 + 前 N 行预览(预览过长时由后续硬截断兜住) */
    private static String spillHint(String path, String raw, int headLines) {
        String[] lines = raw.split("\n", -1);
        StringBuilder sb = new StringBuilder(512);
        sb.append("[工具结果已落盘, 未全文回灌] 原始 ").append(raw.length()).append(" 字符 / ")
          .append(lines.length).append(" 行; 路径: ").append(path).append('\n');
        sb.append("需要完整内容时调用 tool_result_read 工具分页读取 (参数 path=\"")
          .append(path).append("\", 可选 offset/limit)。\n");
        sb.append("--- 前 ").append(Math.min(headLines, lines.length)).append(" 行预览 ---\n");
        for (int i = 0; i < Math.min(headLines, lines.length); i++) {
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    /** 字符上限 + token 预算双约束下的截断(头尾保留) */
    private String clipWithinBudget(String text, int maxChars, int tokenBudget, double tailRatio) {
        boolean overChars = text.length() > maxChars;
        boolean overTokens = tokenBudget > 0 && tokenEstimator.estimate(text) > tokenBudget;
        if (!overChars && !overTokens) return text;

        int allowance = maxChars;
        String candidate = clipHeadTail(text, allowance, tailRatio);
        // token 预算比字符上限更紧: 按「预算 / 实际估算」的比例收缩并复验。
        // 用比例而非固定系数是关键 —— 固定系数(如 0.6)在预算远小于上限时迭代 4 轮仍收敛不到,
        // 会静默返回一个超预算的结果, 等于预算失效。
        for (int i = 0; i < SHRINK_RETRY && tokenBudget > 0; i++) {
            int estimated = tokenEstimator.estimate(candidate);
            if (estimated <= tokenBudget) break;
            double factor = Math.min(0.9, (double) tokenBudget / estimated);
            allowance = Math.max(MIN_ALLOWANCE, (int) (allowance * factor));
            candidate = clipHeadTail(text, allowance, tailRatio);
            if (allowance <= MIN_ALLOWANCE) break;
        }
        return candidate;
    }

    /** 保留头部 + 标记 + 尾部(标记不计入 limit, 与 V3.0 "上限 + 标记" 的语义一致) */
    private static String clipHeadTail(String text, int limit, double tailRatio) {
        int total = text.length();
        if (total <= limit) return text;
        double ratio = Math.max(0d, Math.min(tailRatio, MAX_TAIL_RATIO));
        int tail = ratio <= 0 ? 0 : Math.max(1, (int) (limit * ratio));
        int head = Math.max(1, limit - tail);
        if (head + tail >= total) return text;
        String marker = "\n…(工具结果过长已截断: 原始 " + total + " 字符, 保留头 " + head
                + " + 尾 " + tail + " 字符)…\n";
        return text.substring(0, head) + marker + (tail > 0 ? text.substring(total - tail) : "");
    }

    /**
     * LLM 摘要降级。任何异常都返回 {@code null}, 由调用方回退硬截断 ——
     * 压缩是"尽力而为"的优化, 绝不能因为模型不可用而让工具调用失败。
     */
    private String summarize(String toolName, String text) {
        try {
            ChatModelProvider provider = resolveSummaryProvider();
            ChatRequest request = new ChatRequest();
            request.setSessionId(ToolResultContextHolder.sessionId());
            request.setMessage(text);
            request.setStream(false);
            ChatResponse response = provider.invoke(request, List.of(Message.system(SUMMARY_SYSTEM_PROMPT)));
            if (response == null || response.getContent() == null || response.getContent().isBlank()) {
                return null;
            }
            // 摘要调用同样是真实 LLM 开销, 计入用量 —— 否则 F-39/F-44 的成本报表会出现"看不见的费用"
            if (response.getTokenUsage() != null) {
                costTracker.record(ToolResultContextHolder.userId(), ToolResultContextHolder.sessionId(),
                        null, CostSource.SUMMARY, provider.getName(), response.getTokenUsage());
            }
            return "[工具结果摘要(原文 " + text.length() + " 字符)]\n" + response.getContent().trim();
        } catch (Exception e) {
            log.warn("工具结果摘要失败, 回退硬截断: tool={}, {}", toolName, e.getMessage());
            return null;
        }
    }

    /**
     * 摘要用模型: 显式配置优先, 留空则跟随本轮主对话选中的模型。
     * <p>
     * 为什么不是"留空 = 部署默认模型": 用户选了自定义模型, 后台却去调平台内置的默认模型,
     * 结果是一笔看不见的跨平台调用 —— 内置模型没配 Key/余额时, 摘要还会静默失败(压缩退化为硬截断),
     * 日志里只留下一条与主对话无关的模型报错。跟随本轮 provider 后, "这一轮用谁的 Key 就用谁的"。
     * <p>
     * 取实例而不是按名字查: 自定义模型的 provider 不在 ModelRegistry 里({@code custom:<id>} 查不到),
     * 由 {@code UserModelService} 动态构建, 名字解析不了, 实例可直接复用。
     */
    private ChatModelProvider resolveSummaryProvider() {
        String model = cfg().getSummary().getModel();
        if (model != null && !model.isBlank()) {
            return modelRegistry.getChatProvider(model);
        }
        ChatModelProvider current = ToolResultContextHolder.provider();
        return current != null ? current : modelRegistry.getDefaultChatProvider();
    }
}
