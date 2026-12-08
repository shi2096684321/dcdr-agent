package com.dcdr.agent.agent.suggestion;

import com.dcdr.agent.agent.governance.CostSource;
import com.dcdr.agent.agent.governance.CostTracker;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.agent.prompt.PromptTemplateLoader;
import com.dcdr.agent.config.FollowUpProperties;
import com.dcdr.agent.dto.ChatRequest;
import com.dcdr.agent.dto.ChatResponse;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.registry.ModelRegistry;
import com.dcdr.agent.repository.MessageRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 追问建议：一轮回答结束后，为前端生成「用户接下来可能想问的问题」。
 *
 * <p><b>为什么另起一次调用、而不是塞进主回答流</b>：主链路是流式的，把这段塞进 {@code done}
 * 之前会让"回答结束"的体感延后一个小模型往返（1~8s）；而这次调用生成的东西<b>不是回答的一部分</b>，
 * 慢了就该干脆不显示。独立调用还能单独换小模型、单独超时、单独记账。
 *
 * <p><b>为什么上下文从库里取、不让前端传正文</b>：正文由客户端传等于让调用方决定"给模型看什么"，
 * 而且大段文本白跑一次网络。assistant 回答保证在 {@code done} 之前落库，前端收到 done 后查得到。
 *
 * <p><b>为什么所有失败都返回空列表</b>：建议是锦上添花。任何异常（无模型、超时、非 JSON、
 * 结构不符）都不该冒泡成一个错误提示 —— 用户看到一句"追问建议生成失败"只会觉得系统坏了。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FollowUpSuggestionService {

    private static final String ROLE_USER = "user";
    private static final String ROLE_ASSISTANT = "assistant";
    /** 回答只取前 800 字：追问该落在"这轮讲的东西"上，长回答的后半段对选话题贡献很小，喂全只会烧 token */
    private static final int MAX_ANSWER_CHARS = 800;
    /** 截断后不足 8 字的丢弃：半句话会误导用户，宁可不显示 */
    private static final int MIN_KEEP_CHARS = 8;

    /** 模型"表示没话说"的各种写法 —— 这类结果不该变成一张卡片 */
    private static final Set<String> PLACEHOLDERS = Set.of(
            "done", "none", "null", "n/a", "na", "nothing", "nothing found", "no suggestion", "silence",
            "无", "暂无", "无建议", "没有建议", "无追问", "无内容");

    /** 评价性语句：用户不会这样追问，出现即说明模型跑偏成"助手点评" */
    private static final List<String> EVALUATIVE = List.of(
            "很好", "很棒", "不错", "完美", "太好了",
            "thanks", "thank you", "looks good", "well done", "great job");

    /** 助手口吻开头：追问必须站在用户视角，否则读起来像系统自问自答 */
    private static final List<String> ASSISTANT_VOICE = List.of(
            "我可以", "让我", "我来", "这里是", "以下是", "下面是", "希望这",
            "here's", "here is", "let me", "i'll", "i can", "i will");

    /** 模型偶尔带编号/项目符号，去掉后再判断内容 */
    private static final Pattern LIST_PREFIX = Pattern.compile("^\\s*(?:[-*•]|\\d{1,2}[.、)])\\s*");

    private static final String FALLBACK_PROMPT = """
            你在为一段已结束的对话生成用户接下来可能想问的问题。
            只返回 JSON 对象 {"suggestions": ["问题1", "问题2", "问题3"]}，最多 3 条。
            每条必须是用户视角的疑问句或可执行请求，指向回答里出现过的具体内容，不超过 16 个汉字。
            使用与回答相同的语言。不要评价性语句，不要以助手口吻（"我可以""让我"）开头，不要多句拼接。
            看不清下一步会问什么就返回 {"suggestions": []}。""";

    private final FollowUpProperties properties;
    private final MessageRepository messageRepository;
    private final PromptTemplateLoader promptTemplateLoader;
    private final ModelRegistry modelRegistry;
    private final CostTracker costTracker;
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 生成本轮的追问建议。
     *
     * @param userId    调用方用户（记账用；后台链路没有 SecurityContext，必须显式传）
     * @param sessionId 会话；按其最后一条 user 与最后一条 assistant 取上下文
     * @return 至多 {@code count} 条；关闭开关、上下文缺失或任何失败均为空列表
     */
    public List<String> suggest(String userId, String sessionId) {
        if (!properties.isEnabled() || sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        String question = contentOf(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc(sessionId, ROLE_USER));
        String answer = contentOf(messageRepository.findFirstBySessionIdAndRoleOrderBySeqDesc(sessionId, ROLE_ASSISTANT));
        if (question.isBlank() || answer.isBlank()) {
            return List.of();
        }

        ChatResponse response;
        try {
            ChatModelProvider provider = resolveProvider();
            ChatRequest request = new ChatRequest();
            request.setMessage(buildUserPrompt(question, answer));
            request.setStream(false);
            // 低温: 要的是"顺着这轮走"的几个方向, 不是创意
            request.setTemperature(0.3);
            request.setResponseFormat("json_object");
            response = provider.invoke(request, List.of(Message.system(systemPrompt())));
            // 记账: usage 为空时 CostTracker 自己会跳过, 这里不必特判
            costTracker.record(userId, sessionId, null, CostSource.FOLLOW_UP, provider.getName(),
                    response == null ? null : response.getTokenUsage());
        } catch (Exception e) {
            // 建议是增强项: 不冒泡, 不打 ERROR —— 用户看不到建议只是少了个便利
            log.warn("追问建议生成失败(不影响对话): session={}, err={}", sessionId, e.getMessage());
            return List.of();
        }
        return normalize(parse(response == null ? null : response.getContent()));
    }

    // ==================== 输入组装 ====================

    private ChatModelProvider resolveProvider() {
        String model = properties.getModel();
        ChatModelProvider provider = (model == null || model.isBlank())
                ? modelRegistry.getDefaultChatProvider()
                : modelRegistry.getChatProvider(model);
        if (provider == null) {
            throw new IllegalStateException("未找到可用的对话模型");
        }
        return provider;
    }

    private String systemPrompt() {
        String text = promptTemplateLoader.load(properties.getPromptLocation());
        return (text == null || text.isBlank()) ? FALLBACK_PROMPT : text;
    }

    private String buildUserPrompt(String question, String answer) {
        return "【用户】\n" + question.strip() + "\n\n【助手】\n" + clip(answer, MAX_ANSWER_CHARS);
    }

    private static String contentOf(Optional<MessageEntity> message) {
        return message.map(MessageEntity::getContent).map(String::strip).orElse("");
    }

    // ==================== 解析（宽容） ====================

    /**
     * 解析模型输出。先按 {@code {"suggestions": [...]}} 读，读不到再当顶层数组读 ——
     * 提示词要求的是对象，但实测模型经常直接给数组或裹一层 markdown 代码块。
     */
    private List<String> parse(String content) {
        if (content == null || content.isBlank()) {
            return List.of();
        }
        String text = stripFence(content).stripLeading();
        // 已经是对象就只认对象: 若再从里面捞数组, {"items": [...]} 这种结构不符的返回会被误当建议
        if (text.startsWith("{")) return readObjectSuggestions(text);
        if (text.startsWith("[")) return readTopLevelArray(text);
        // 前面裹了一句说明文字时, 谁先出现按谁解析
        int objectAt = text.indexOf('{');
        int arrayAt = text.indexOf('[');
        if (objectAt >= 0 && (arrayAt < 0 || objectAt < arrayAt)) return readObjectSuggestions(text);
        return readTopLevelArray(text);
    }

    private static String stripFence(String content) {
        String text = content.strip();
        if (!text.contains("```")) {
            return text;
        }
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n")) {
            if (line.strip().startsWith("```")) continue;
            sb.append(line).append('\n');
        }
        return sb.toString().strip();
    }

    private List<String> readObjectSuggestions(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return List.of();
        }
        try {
            JsonNode root = mapper.readTree(text.substring(start, end + 1));
            JsonNode array = root.path("suggestions");
            return array.isArray() ? textsOf(array) : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<String> readTopLevelArray(String text) {
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) {
            return List.of();
        }
        try {
            JsonNode array = mapper.readTree(text.substring(start, end + 1));
            return array.isArray() ? textsOf(array) : List.of();
        } catch (Exception e) {
            return List.of();
        }
    }

    private static List<String> textsOf(JsonNode array) {
        List<String> items = new ArrayList<>();
        for (JsonNode node : array) {
            if (node != null && node.isTextual()) {
                items.add(node.asText());
            }
        }
        return items;
    }

    // ==================== 过滤与裁剪 ====================

    /** 过滤 → 去重 → 截断 → 丢过短 → 限量；提示词不可靠，这一层才是真正的质量闸门 */
    private List<String> normalize(List<String> raw) {
        int maxChars = Math.max(4, properties.getMaxChars());
        int minChars = Math.min(MIN_KEEP_CHARS, maxChars);
        int limit = Math.max(1, properties.getCount());
        Map<String, String> kept = new LinkedHashMap<>();
        for (String item : raw) {
            String cleaned = clean(item);
            if (!acceptable(cleaned)) continue;
            String clipped = cleaned.length() > maxChars ? cleaned.substring(0, maxChars).strip() : cleaned;
            if (clipped.length() < minChars || !acceptable(clipped)) continue;
            kept.putIfAbsent(clipped.toLowerCase(Locale.ROOT), clipped);
            if (kept.size() >= limit) break;
        }
        return new ArrayList<>(kept.values());
    }

    private static String clean(String raw) {
        if (raw == null) return "";
        String text = LIST_PREFIX.matcher(raw.strip()).replaceFirst("").strip();
        text = stripWrappers(text);
        return text.strip();
    }

    /** 整体被括号/引号包裹的（模型偶尔会加一层），剥掉后再判断内容 */
    private static String stripWrappers(String text) {
        String s = text;
        boolean changed = true;
        while (changed && s.length() >= 2) {
            changed = false;
            char first = s.charAt(0);
            char last = s.charAt(s.length() - 1);
            if ((first == '(' && last == ')') || (first == '（' && last == '）')
                    || (first == '[' && last == ']') || (first == '【' && last == '】')
                    || (first == '「' && last == '」') || (first == '"' && last == '"')) {
                s = s.substring(1, s.length() - 1).strip();
                changed = true;
            }
        }
        return s;
    }

    private static boolean acceptable(String text) {
        if (text.isBlank() || text.length() < 2) return false;
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0
                || text.indexOf('*') >= 0 || text.indexOf('`') >= 0) return false;
        String lower = text.toLowerCase(Locale.ROOT);
        if (PLACEHOLDERS.contains(lower)) return false;
        if (containsAny(lower, EVALUATIVE) || startsWithAny(lower, ASSISTANT_VOICE)) return false;
        return !multiSentence(text);
    }

    /** 句末标点后还有实义字符 = 多句；只有末尾一个标点不算 */
    private static boolean multiSentence(String text) {
        for (int i = 0; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if (c == '。' || c == '！' || c == '？' || c == '!' || c == '?') {
                if (text.substring(i + 1).chars().anyMatch(Character::isLetterOrDigit)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean containsAny(String text, List<String> needles) {
        for (String needle : needles) {
            if (text.contains(needle)) return true;
        }
        return false;
    }

    private static boolean startsWithAny(String text, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String clip(String text, int max) {
        String stripped = text == null ? "" : text.strip();
        return stripped.length() > max ? stripped.substring(0, max) : stripped;
    }
}
