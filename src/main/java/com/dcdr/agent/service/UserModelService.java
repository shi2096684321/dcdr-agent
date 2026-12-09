package com.dcdr.agent.service;

import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.auth.ownership.ResourceType;
import com.dcdr.agent.common.constant.ModelType;
import com.dcdr.agent.common.constant.UIMode;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.common.util.ApiKeyCipher;
import com.dcdr.agent.common.util.WebClientFactory;
import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.config.LlmMetrics;
import com.dcdr.agent.dto.ModelInfo;
import com.dcdr.agent.dto.UserModelConfigDTO;
import com.dcdr.agent.entity.UserModelConfigEntity;
import com.dcdr.agent.model.circuitbreaker.CircuitBreakerChatProvider;
import com.dcdr.agent.model.circuitbreaker.LlmCircuitBreaker;
import com.dcdr.agent.model.kling.KlingVideoProvider;
import com.dcdr.agent.model.langchain4j.LangChain4jChatProvider;
import com.dcdr.agent.model.langchain4j.ThinkingDialect;
import com.dcdr.agent.model.openai.OpenAiImageProvider;
import com.dcdr.agent.model.provider.ChatModelProvider;
import com.dcdr.agent.model.provider.ImageModelProvider;
import com.dcdr.agent.model.provider.VideoModelProvider;
import com.dcdr.agent.model.wan.WanVideoProvider;
import com.dcdr.agent.repository.UserModelConfigRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * V3.1 用户自定义模型服务: CRUD + 按需动态构建 ChatModelProvider。
 * <p>
 * 用户自定义模型走系统内置的 LangChain4j OpenAI 兼容内核 (base-url/api-key/model 三要素),
 * 覆盖 DeepSeek/通义/智谱/Kimi/中转站等一切 OpenAI 兼容端点, 无需逐个厂商适配。
 * 与平台内置模型(yaml/env, 启动时注册)互补, 用户模型按 userId 隔离、动态构建。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class UserModelService {

    /** 用户自定义对话模型的命名前缀, 路由层据此区分平台模型与用户模型 */
    public static final String CUSTOM_PREFIX = "custom:";

    /**
     * 输出上限(max_tokens)的健康下限, 低于它只告警不阻断。
     * <p>
     * 4096 的依据: 思考型模型单轮思维链常见 1~3K token, 上限小于它时预算会被思考吃光,
     * 表现为"正文一个字都没输出、finish_reason=length"。这里<b>不拦</b>是因为"就要极短回答"
     * 是合法用法, 硬性拒绝会把正常需求挡在门外 —— 只留一条日志, 出问题时能回溯到是谁配的。
     */
    private static final int HEALTHY_OUTPUT_TOKENS = 4096;

    private final UserModelConfigRepository repository;
    private final ApiKeyCipher cipher;
    private final LlmCircuitBreaker circuitBreaker;
    private final LlmMetrics metrics;
    /** V3.1 F-41: 管理入口的归属判定统一收敛到 OwnershipGuard (越权返回 404) */
    private final OwnershipGuard ownershipGuard;

    // ===== CRUD =====

    @Transactional
    public UserModelConfigDTO create(String userId, UserModelConfigDTO dto) {
        validateFields(dto);
        UserModelConfigEntity e = new UserModelConfigEntity();
        e.setId(UUID.randomUUID().toString());
        e.setUserId(userId);
        applyDto(e, dto, true);
        e.setCreatedAt(LocalDateTime.now());
        e.setUpdatedAt(LocalDateTime.now());
        repository.save(e);
        log.info("用户 {} 新增自定义模型: {} ({})", userId, e.getName(), e.getModel());
        return toDto(e);
    }

    @Transactional
    public UserModelConfigDTO update(String userId, String id, UserModelConfigDTO dto, boolean isAdmin) {
        ownershipGuard.check(ResourceType.USER_MODEL, id, userId, isAdmin, true);
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime touched = updatedAt(dto, now);
        UserModelConfigEntity e = repository.findById(id)
                .orElseThrow(() -> new BusinessException(404, "自定义模型不存在: " + id, "USER_MODEL_NOT_FOUND"));
        String prevName = e.getName();
        // apiKey 为空视为保留原值(不支持置空, 湖: 变更 key 需重新提交新 key)
        applyDto(e, dto, dto.getApiKey() != null && !dto.getApiKey().isBlank());
        e.setUpdatedAt(touched);
        repository.save(e);
        log.info("用户 {} 更新自定义模型: {} -> {} ({})", userId, prevName, e.getName(), e.getModel());
        return toDto(e);
    }

    @Transactional
    public void delete(String userId, String id, boolean isAdmin) {
        ownershipGuard.check(ResourceType.USER_MODEL, id, userId, isAdmin, true);
        repository.deleteById(id);
        log.info("用户 {} 删除自定义模型: {}", userId, id);
    }

    @Transactional(readOnly = true)
    public List<ModelInfo> listModels(String userId) {
        return repository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(this::toModelInfo)
                .toList();
    }

    /**
     * 管理页展示用: 返回配置 DTO 列表 (apiKey 掩码)。
     * <p>
     * V3.1 F-41: 管理员返回全部用户的配置; 普通用户仅自己的。
     */
    @Transactional(readOnly = true)
    public List<UserModelConfigDTO> listConfigs(String userId, boolean isAdmin) {
        List<UserModelConfigEntity> entities = isAdmin
                ? repository.findAllByOrderByCreatedAtDesc()
                : repository.findByUserIdOrderByCreatedAtDesc(userId);
        return entities.stream()
                .map(this::toDto)
                .toList();
    }

    // ===== 路由支持 =====

    /** 模型名是否属于用户自定义模型 (格式: custom:<id>) */
    public boolean isCustomModelName(String modelName) {
        return modelName != null && modelName.startsWith(CUSTOM_PREFIX);
    }

    /**
     * 按模型名(带 custom: 前缀)解析用户自定义<b>对话</b>模型, 归属校验 + 动态构建 provider (含熔断装饰)。
     * 找不到、未启用或类型不符抛 404, 由上层转为不可用。
     */
    public ChatModelProvider resolveProvider(String userId, String modelName) {
        return wrap(buildChatProvider(loadUsable(userId, modelName, ModelType.CHAT)));
    }

    /** 解析用户自定义<b>图片</b>模型: 归属校验 + 构建 OpenAI 兼容图片 Provider。 */
    public ImageModelProvider resolveImageProvider(String userId, String modelName) {
        return buildImageProvider(loadUsable(userId, modelName, ModelType.IMAGE));
    }

    /** 解析用户自定义<b>视频</b>模型: 归属校验 + 按协议(kling/wan)构建 Provider。 */
    public VideoModelProvider resolveVideoProvider(String userId, String modelName) {
        return buildVideoProvider(loadUsable(userId, modelName, ModelType.VIDEO));
    }

    /**
     * 只校验可用性(存在 + 归属 + 未禁用 + 是对话模型), <b>不</b>构建 provider。
     * <p>给"保存时校验模型名"这类场景用: 那里只需要判断能不能用, 没必要解密 apiKey、
     * new 一个客户端 —— 构造有成本, 也让一次纯校验带上了副作用。
     */
    public void assertUsable(String userId, String modelName) {
        loadUsable(userId, modelName, ModelType.CHAT);
    }

    /** 取出"归属当前用户且已启用"的自定义模型, 不满足抛 404(与越权统一口径) */
    private UserModelConfigEntity loadUsable(String userId, String modelName, ModelType expected) {
        String id = modelName.substring(CUSTOM_PREFIX.length());
        UserModelConfigEntity e = repository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BusinessException(404,
                        "自定义模型不存在或不属于当前用户: " + modelName, "USER_MODEL_NOT_FOUND"));
        if (!e.isEnabled()) {
            throw new BusinessException(404, "自定义模型已禁用: " + modelName, "USER_MODEL_NOT_FOUND");
        }
        // 模型名只有 custom:<id>, 不区分类型; 拿对话模型的 id 当图片模型用必须在这里挡住,
        // 否则会拿着对话端点去调 /images/generations, 报错信息只会是上游 404。
        ModelType actual = typeOf(e);
        if (actual != expected) {
            throw new BusinessException(404,
                    "自定义模型类型不匹配(" + actual.getLabel() + ", 需要" + expected.getLabel() + "): " + modelName,
                    "USER_MODEL_NOT_FOUND");
        }
        return e;
    }

    /** 构建底层对话 ChatModelProvider (langchain4j 内核) */
    private ChatModelProvider buildChatProvider(UserModelConfigEntity e) {
        AgentProperties.ModelConfig config = new AgentProperties.ModelConfig();
        config.setName(CUSTOM_PREFIX + e.getId());
        config.setProvider("custom");
        config.setEngine("langchain4j");
        config.setApiKey(cipher.decrypt(e.getApiKeyEncrypted()));
        config.setBaseUrl(e.getBaseUrl());
        config.setModel(e.getModel());
        config.setTemperature(e.getTemperature());
        config.setMaxTokens(e.getMaxTokens());
        // 档位声明与列表接口同源(同一个 resolveEfforts), 否则会出现"列表显示可调、实际不发"
        config.setThinkingEfforts(resolveEfforts(e.getThinkingEfforts(), e.getBaseUrl()));
        // 与 toModelInfo 的对外口径对齐: 自定义模型是 OpenAI 兼容对话端点, 必须真的把 tools 发出去。
        // 此前漏设导致 supportsFunctionCalling() 恒为 false, Provider 会静默丢弃工具定义 ——
        // 模型拿不到 schema 只能按训练习惯瞎猜参数名(如把 maxResults 猜成 count), 表现为
        // "看似在调工具、实际一个都没执行"。
        config.setCapabilities(List.of("function_calling"));
        return new LangChain4jChatProvider(config);
    }

    /** 套熔断/打点装饰器, 与平台内置模型一致 (F-40.4 / F-40.2) */
    private ChatModelProvider wrap(ChatModelProvider provider) {
        return new CircuitBreakerChatProvider(provider, circuitBreaker, metrics);
    }

    /**
     * 构建图片 Provider: 自定义图片模型统一走 OpenAI 兼容 {@code /images/generations}。
     * <p>不做厂商分发 —— 图片侧只承诺这一个通用协议, 避免把"自定义"做成"再维护一份厂商清单"。
     */
    private ImageModelProvider buildImageProvider(UserModelConfigEntity e) {
        String apiKey = cipher.decrypt(e.getApiKeyEncrypted());
        return new OpenAiImageProvider(authClient(e.getBaseUrl(), apiKey), e.getModel(),
                "1024x1024", CUSTOM_PREFIX + e.getId());
    }

    /**
     * 构建视频 Provider: 协议由 {@code provider} 列决定(kling / wan)。
     * <p>视频没有跨厂商通用协议, 只能复用已实现的两种; 图生视频模型名仅 wan 需要。
     */
    private VideoModelProvider buildVideoProvider(UserModelConfigEntity e) {
        String apiKey = cipher.decrypt(e.getApiKeyEncrypted());
        WebClient client = authClient(e.getBaseUrl(), apiKey);
        String name = CUSTOM_PREFIX + e.getId();
        if ("wan".equalsIgnoreCase(e.getProvider())) {
            return new WanVideoProvider(client, apiKey, e.getModel(), name, e.getI2vModel());
        }
        return new KlingVideoProvider(client, apiKey, e.getModel(), name);
    }

    /**
     * 动态 Provider 的 WebClient 一律走 {@link WebClientFactory}(统一连接池/超时),
     * 不能各自 {@code WebClient.builder()} —— 否则每配一个模型就多一套连接池。
     */
    private WebClient authClient(String baseUrl, String apiKey) {
        return WebClientFactory.build(baseUrl, null,
                Map.of("Authorization", "Bearer " + apiKey, "Content-Type", "application/json"));
    }

    // ===== 字段映射 =====

    private void applyDto(UserModelConfigEntity e, UserModelConfigDTO dto, boolean applyApiKey) {
        if (dto.getName() == null || dto.getName().isBlank()) {
            throw new BusinessException(400, "展示名称不能为空", "BAD_REQUEST");
        }
        if (dto.getBaseUrl() == null || dto.getBaseUrl().isBlank()) {
            throw new BusinessException(400, "base-url 不能为空", "BAD_REQUEST");
        }
        if (dto.getModel() == null || dto.getModel().isBlank()) {
            throw new BusinessException(400, "model 不能为空", "BAD_REQUEST");
        }
        ModelType type = requireType(dto.getModelType());
        e.setModelType(type.name());
        e.setName(dto.getName().trim());
        e.setProvider(resolveProviderName(type, dto.getProvider()));
        e.setBaseUrl(dto.getBaseUrl().trim());
        e.setModel(dto.getModel().trim());
        // i2vModel 只对 wan 视频有意义, 其他类型显式清空, 避免改类型后残留脏值
        e.setI2vModel(type == ModelType.VIDEO && "wan".equals(e.getProvider())
                ? trimToNull(dto.getI2vModel()) : null);
        if (type == ModelType.CHAT) {
            e.setTemperature(dto.getTemperature());
            e.setMaxTokens(dto.getMaxTokens());
            e.setThinkingEfforts(normalizeEfforts(dto.getThinkingEfforts()));
            if (dto.getMaxTokens() != null && dto.getMaxTokens() < HEALTHY_OUTPUT_TOKENS) {
                // 思考型模型的思维链与正文共用这份预算: 过小会"想完就没了"(正文零输出 + finish_reason=length),
                // 用户只会看到一句没有数字的截断提示, 然后去改"总上下文"—— 那与此毫无关系, 改了也没用
                log.warn("自定义模型输出上限偏小: model={}, max_tokens={} (< {}), "
                                + "思考型模型可能在思考阶段就耗尽预算、正文无法输出",
                        e.getModel(), dto.getMaxTokens(), HEALTHY_OUTPUT_TOKENS);
            }
        } else {
            // 温度/输出上限/思考档位是对话模型的参数, 图片/视频 Provider 不消费, 存下来只会误导前端
            e.setTemperature(null);
            e.setMaxTokens(null);
            e.setThinkingEfforts(null);
        }
        e.setEnabled(dto.isEnabled());
        if (applyApiKey) {
            e.setApiKeyEncrypted(cipher.encrypt(dto.getApiKey()));
        }
    }

    /**
     * 写入时的类型校验: 只接受 CHAT / IMAGE / VIDEO。
     * <p>空值按 CHAT 处理 —— V3.1 的存量前端与管理接口都不带该字段, 不能因此拒绝保存。
     */
    private static ModelType requireType(String raw) {
        if (raw == null || raw.isBlank()) return ModelType.CHAT;
        ModelType t = parseType(raw, null);
        if (t == null) {
            throw new BusinessException(400, "不支持的模型类型: " + raw, "BAD_REQUEST");
        }
        return t;
    }

    /** 读取时的类型解析: 脏数据/未知值回落到 CHAT, 不让列表接口整体 500 */
    private static ModelType typeOf(UserModelConfigEntity e) {
        return parseType(e.getModelType(), ModelType.CHAT);
    }

    private static ModelType parseType(String raw, ModelType fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            ModelType t = ModelType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            if (t == ModelType.CHAT || t == ModelType.IMAGE || t == ModelType.VIDEO) return t;
        } catch (IllegalArgumentException ignored) {
            // 落到 fallback
        }
        return fallback;
    }

    /**
     * 类型 → 协议标识。
     * <p>图片只有 OpenAI 兼容一种, 直接写死; 视频必须显式选 kling / wan, 因为两者请求协议完全不同;
     * 对话保持 V3.1 的 openai-compatible。
     */
    private static String resolveProviderName(ModelType type, String raw) {
        String p = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (type) {
            case IMAGE -> "openai";
            case VIDEO -> {
                String protocol = p.isEmpty() ? "kling" : p;
                if (!"kling".equals(protocol) && !"wan".equals(protocol)) {
                    throw new BusinessException(400, "视频模型协议只支持 kling / wan: " + raw, "BAD_REQUEST");
                }
                yield protocol;
            }
            default -> p.isEmpty() ? "openai-compatible" : p;
        };
    }

    private static String trimToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /**
     * 表单值 → 存储值。
     * <p>{@code auto}/空 → {@code null}(按端点自动识别); {@code none} → 原样存(明确不可调);
     * 其余按逗号清洗去重后存。
     */
    private static String normalizeEfforts(String raw) {
        if (raw == null || raw.isBlank() || "auto".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        if ("none".equalsIgnoreCase(raw.trim())) {
            return "none";
        }
        List<String> list = parseEfforts(raw);
        return list.isEmpty() ? "none" : String.join(",", list);
    }

    /**
     * 存储值 + base-url → 实际档位列表(列表接口与 Provider 共用, 保证"显示"与"实际下发"一致)。
     * <p>{@code null}/空 = 按端点取厂商口径; {@code none} = 空列表(不可调); 其余按逗号拆。
     */
    private static List<String> resolveEfforts(String stored, String baseUrl) {
        if (stored == null || stored.isBlank()) {
            return ThinkingDialect.of(baseUrl).defaultReasoningEfforts();
        }
        if ("none".equalsIgnoreCase(stored.trim())) {
            return List.of();
        }
        return List.copyOf(parseEfforts(stored));
    }

    /** 逗号分隔 → 去空去重; 只留短标识(挡掉空格、中文、以及手滑粘进来的整段说明) */
    private static List<String> parseEfforts(String raw) {
        List<String> list = new ArrayList<>();
        for (String part : raw.split(",")) {
            String v = part.trim();
            if (v.matches("[a-zA-Z][a-zA-Z0-9_-]{1,15}") && !list.contains(v)) {
                list.add(v);
            }
        }
        return list;
    }

    private static void validateFields(UserModelConfigDTO dto) {
        requireType(dto.getModelType());
        if (dto.getApiKey() == null || dto.getApiKey().isBlank()) {
            throw new BusinessException(400, "apiKey 不能为空", "BAD_REQUEST");
        }
        if (dto.getBaseUrl() == null || dto.getBaseUrl().isBlank()) {
            throw new BusinessException(400, "base-url 不能为空", "BAD_REQUEST");
        }
        if (dto.getModel() == null || dto.getModel().isBlank()) {
            throw new BusinessException(400, "model 不能为空", "BAD_REQUEST");
        }
    }

    private static LocalDateTime updatedAt(UserModelConfigDTO dto, LocalDateTime fallback) {
        return dto.getUpdatedAt() != null ? dto.getUpdatedAt() : fallback;
    }

    /** 转模型列表项 (供前端下拉选择用户自定义模型; 对话/图片/视频共用) */
    public ModelInfo toModelInfo(UserModelConfigEntity e) {
        ModelType type = typeOf(e);
        ModelInfo info = new ModelInfo();
        info.setName(CUSTOM_PREFIX + e.getId());
        info.setType(type);
        info.setProvider("custom");
        info.setModel(e.getModel());
        info.setLabel(e.getName() != null ? e.getName() : e.getModel());
        info.setCapabilities(capabilitiesOf(e, type));
        // 档位声明: 用户显式声明优先; 没声明(auto)时按 base-url 识别(DashScope/OpenAI/DeepSeek 有档位,
        // 中转站与本地端点识别不出 → 空 → 前端置灰, 避免发一个上游不认的字段被 400)。
        // 图片/视频模型没有思考档位, 统一返回空列表。
        info.setReasoningEfforts(type == ModelType.CHAT
                ? resolveEfforts(e.getThinkingEfforts(), e.getBaseUrl()) : List.of());
        info.setEnabled(e.isEnabled());
        info.setUiMode(UIMode.fromModelType(type).getValue());
        info.setDefault(false);
        return info;
    }

    /**
     * 能力标签与创建时实际构建的 Provider 对齐 —— 前端据此渲染创作参数:
     * 视频的能力决定是否显示尾帧/反向提示词/种子, 写错会显示一个上游不认的参数。
     */
    private static List<String> capabilitiesOf(UserModelConfigEntity e, ModelType type) {
        if (type == ModelType.CHAT) {
            return List.of("function_calling");
        }
        if (type == ModelType.VIDEO) {
            return "wan".equalsIgnoreCase(e.getProvider())
                    ? List.of(VideoModelProvider.CAP_END_IMAGE, VideoModelProvider.CAP_NEGATIVE_PROMPT,
                            VideoModelProvider.CAP_SEED)
                    : List.of(VideoModelProvider.CAP_END_IMAGE);
        }
        return List.of();
    }

    /** 转展示 DTO (apiKey 恒置 null, 不回显) */
    public UserModelConfigDTO toDto(UserModelConfigEntity e) {
        UserModelConfigDTO dto = new UserModelConfigDTO();
        dto.setId(e.getId());
        dto.setName(e.getName());
        dto.setModelType(e.getModelType() != null ? e.getModelType() : ModelType.CHAT.name());
        dto.setProvider(e.getProvider());
        dto.setBaseUrl(e.getBaseUrl());
        dto.setModel(e.getModel());
        dto.setI2vModel(e.getI2vModel());
        dto.setApiKey(null);
        dto.setHasApiKey(e.getApiKeyEncrypted() != null && !e.getApiKeyEncrypted().isBlank());
        dto.setTemperature(e.getTemperature());
        dto.setMaxTokens(e.getMaxTokens());
        dto.setThinkingEfforts(e.getThinkingEfforts());
        dto.setEnabled(e.isEnabled());
        dto.setCreatedAt(e.getCreatedAt());
        dto.setUpdatedAt(e.getUpdatedAt());
        return dto;
    }
}