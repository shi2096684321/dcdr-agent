package com.dcdr.agent.agent.session;

import com.dcdr.agent.agent.feedback.FeedbackService;
import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.dto.MessageDTO;
import com.dcdr.agent.dto.SessionDTO;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.entity.SessionEntity;
import com.dcdr.agent.model.registry.ModelRegistry;
import com.dcdr.agent.repository.MessageRepository;
import com.dcdr.agent.repository.SessionRepository;
import com.dcdr.agent.workspace.WorkspaceJournal;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 会话管理器 (对话模式) - 管理会话的创建、切换、删除
 * <p>
 * 基于 JPA 持久化，会话元数据存 sessions 表，消息历史存 messages 表。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SessionManager {

    /** 默认会话标题，首个用户问题到达时会被替换 */
    private static final String DEFAULT_TITLE = "新对话";

    private final SessionRepository sessionRepository;
    private final MessageRepository messageRepository;
    private final ChatMemory memory;
    private final AgentProperties properties;
    /** 会话默认模型回退: 配置未指定时取第一个已注册对话模型(不把模型名写死在代码里) */
    private final ModelRegistry modelRegistry;
    /** V3.1 F-48: 读取消息时回填当前用户对该条回答的反馈状态 (点赞/点踩), 并负责会话级联清理 */
    private final FeedbackService feedbackService;
    /**
     * V3.3: 级联删除抽到独立 bean。
     * <p>本类内部方法互调不走 Spring 代理, {@code @Transactional} 不生效 ——
     * 会话按批收敛时会出现"会话删了、消息还在"的孤儿数据。
     */
    private final SessionCleanupService cleanupService;

    /** 会话 ID 前缀, 与 WorkspaceJournal / ToolResultSpillStore 的目录命名沿用同一风格 */
    private static final String ID_PREFIX = "sess_";

    /**
     * 生成会话 ID: 毫秒时间戳 + 6 位随机后缀。
     * <p>
     * 只用时间戳会撞主键: 工作流 parallel 模式下多个步骤在同一毫秒内并发创建会话,
     * 后插入的那条直接抛主键冲突, 表现为"并行工作流偶尔有步骤失败"。
     * 加随机后缀后同一毫秒内重复的概率降到 1/16M, 而 ID 依然保持"可读 + 按时间排序"的性质。
     */
    private static String nextSessionId() {
        return ID_PREFIX + System.currentTimeMillis() + "_"
                + String.format("%06x", ThreadLocalRandom.current().nextInt(0x1000000));
    }

    /** 创建新会话(带 userId, V2.2 数据隔离); 用途缺省为对话 */
    @Transactional
    public SessionDTO createSession(String title, String model, String userId) {
        return createSession(title, model, userId, SessionSource.USER.code(), null, SessionMode.CHAT);
    }

    /**
     * 创建新会话(带来源 V3.3 + 用途 V4.0)。
     * <p>
     * 定时任务 / 工作流执行时用 {@link SessionSource#SCHEDULE} / {@link SessionSource#WORKFLOW},
     * 并把任务或工作流 ID 放进 {@code sourceRef} —— 这两件事决定了它会不会出现在对话侧边栏,
     * 以及保留数量按什么粒度收敛。
     * <p>
     * <b>用途必须显式传, 且自动执行链路一律传 {@link SessionMode#AGENT}</b>:
     * 它们本来就在用户目录里干活, 建成对话会话后会在工具过滤生效那天悄然失去文件能力
     * (表现只是"模型说它没有工具")。刻意不提供省略用途的重载 —— 多一个默认 chat 的入口,
     * 就多一处会漏传的地方。
     *
     * @param source    会话来源 code, 见 {@link SessionSource}
     * @param sourceRef 来源聚合 ID(定时任务 ID / 工作流 ID); 用户会话为 null
     * @param mode      会话用途, 见 {@link SessionMode}; null 按对话处理(收窄的一侧)
     */
    @Transactional
    public SessionDTO createSession(String title, String model, String userId,
                                    String source, String sourceRef, SessionMode mode) {
        SessionMode effectiveMode = mode != null ? mode : SessionMode.CHAT;
        String id = nextSessionId();
        LocalDateTime now = LocalDateTime.now();
        SessionEntity entity = new SessionEntity();
        entity.setId(id);
        entity.setTitle(title != null ? title : DEFAULT_TITLE);
        entity.setTitleAuto(true);
        entity.setModel(resolveModel(model));
        entity.setUserId(userId);
        entity.setSource(source == null || source.isBlank() ? SessionSource.USER.code() : source);
        entity.setSourceRef(sourceRef);
        entity.setMode(effectiveMode.code());
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        sessionRepository.save(entity);

        // V3.1: 不再把用户角色设定写为独立 system 消息(用户文本不得以系统指令身份生效),
        // 仅存 sessions.system_prompt 字段, 对话时由 AgentOrchestrator 包装后注入(平台包壳)。
        log.info("创建会话: {} (user={}, source={}, sourceRef={}, mode={}, title={})",
                id, userId, entity.getSource(), sourceRef, entity.getMode(), entity.getTitle());
        return toDTO(entity);
    }

    /** 会话模型: 显式指定 &gt; 配置默认 &gt; 第一个已注册模型(避免把模型名写死在代码里) */
    private String resolveModel(String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested;
        }
        String configured = properties.getModels().getDefaultChat();
        return (configured != null && !configured.isBlank())
                ? configured : modelRegistry.getDefaultChatProvider().getName();
    }

    /** 获取会话 */
    public SessionDTO getSession(String id) {
        return sessionRepository.findById(id).map(SessionManager::toDTO).orElse(null);
    }

    /** 获取会话(按 userId 隔离, V2.2) */
    public SessionDTO getSession(String id, String userId) {
        if (userId == null) return getSession(id);
        return sessionRepository.findByIdAndUserId(id, userId).map(SessionManager::toDTO).orElse(null);
    }

    /**
     * 绑定 / 解绑工作区(V4.0)。
     * <p>
     * 抽到本类是为了让「创建时直接落到某个空间」与「事后 PUT 绑定」共用同一段落库逻辑 ——
     * 两处各写一次 {@code setWorkspaceId + save} 迟早漂移(比如一边忘了更新 updatedAt)。
     * <p>
     * <b>归属与用途校验不在本方法</b>: 那需要当前请求的用户身份与 admin 标记, 属于
     * Controller / 归属框架的职责。本方法只做"把值写进去", 调用方必须先验完再进来。
     *
     * @param workspaceId null / 空串表示解绑
     */
    @Transactional
    public void bindWorkspace(String sessionId, String workspaceId) {
        SessionEntity entity = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new com.dcdr.agent.common.exception.BusinessException(
                        404, "会话不存在: " + sessionId));
        entity.setWorkspaceId(workspaceId == null || workspaceId.isBlank() ? null : workspaceId);
        entity.setUpdatedAt(LocalDateTime.now());
        sessionRepository.save(entity);
    }

    /**
     * 取会话用途(V4.0), 供工具注入期决定给不给工作区工具({@code AgentOrchestrator} 准备阶段)。
     * <p>
     * 只查一列: 注入期每轮都要这个值, 而完整 DTO 会带上知识库解析、反馈回填等无关开销。
     * 会话不存在时按对话处理 —— 构造不出"能干活的会话"这个状态, 交给后续步骤报"会话不存在"。
     */
    public SessionMode getSessionMode(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return SessionMode.CHAT;
        return sessionRepository.findById(sessionId)
                .map(SessionEntity::getMode)
                .map(SessionMode::ofStored)
                .orElse(SessionMode.CHAT);
    }

    /**
     * 计划态与计划正文(V4.0 批 3)。
     * <p>
     * 一次查库拿两个值: 准备阶段既要用状态决定工具作用域, 又要用正文拼注入片段 ——
     * 分两次查会在同一个准备阶段里读到不同版本(确认动作可能正好插在中间)。
     */
    public record PlanInfo(PlanState state, String text) {
        public static PlanInfo none() {
            return new PlanInfo(PlanState.NONE, null);
        }
    }

    public PlanInfo planOf(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) return PlanInfo.none();
        return sessionRepository.findById(sessionId)
                .map(e -> new PlanInfo(PlanState.ofStored(e.getPlanState()), e.getPlanText()))
                .orElse(PlanInfo.none());
    }

    /**
     * 让一个工作会话进入计划态。
     * <p>
     * 只允许 agent 会话: 对话会话没有空间, "确认后转执行"无对象可执行。
     * 只允许从 none 进入: 已经确认过的会话再开计划, 会让"已验证的改动"和"计划"混在一起,
     * 用户无法解释当前这一轮到底能不能动手。
     */
    @Transactional
    public SessionDTO startPlanning(String sessionId) {
        SessionEntity e = sessionRepository.findById(sessionId)
                .orElseThrow(() -> new com.dcdr.agent.common.exception.BusinessException(404, "会话不存在"));
        if (SessionMode.ofStored(e.getMode()) != SessionMode.AGENT) {
            throw new com.dcdr.agent.common.exception.BusinessException(409,
                    "只有工作会话(空间)可以先出计划; 对话会话没有可执行的空间");
        }
        if (PlanState.ofStored(e.getPlanState()) != PlanState.NONE) {
            throw new com.dcdr.agent.common.exception.BusinessException(409, "该会话已经走过计划流程");
        }
        e.setPlanState(PlanState.PLANNED.code());
        e.setUpdatedAt(LocalDateTime.now());
        return toDTO(sessionRepository.save(e));
    }

    /**
     * 确认计划: {@code planned → approved}, 并把计划正文固定下来。
     * <p>
     * 用条件更新而不是先读后写: 双击"确认计划"按钮时, 第二条必须失败 ——
     * 否则会再触发一轮生成, 用户看到两次"开始执行"。
     *
     * @return false 表示不在计划态(已确认过 / 从未开启)
     */
    @Transactional
    public boolean approvePlan(String sessionId, String planText) {
        return sessionRepository.approvePlan(sessionId, PlanState.PLANNED.code(),
                PlanState.APPROVED.code(), planText) > 0;
    }

    /** 获取指定来源的会话列表 (不分用户, 供认证关闭的多用户兼容模式使用); 不按用途过滤 */
    public List<SessionDTO> listSessions(List<String> sources) {
        return listSessions(sources, SessionMode.allCodes());
    }

    /** 获取指定来源 + 用途的会话列表 (不分用户, 供认证关闭的多用户兼容模式使用) */
    public List<SessionDTO> listSessions(List<String> sources, List<String> modes) {
        List<SessionDTO> dtos = sessionRepository.findBySourceInAndModeInOrderByUpdatedAtDesc(sources, modes).stream()
                .map(SessionManager::toDTO)
                .toList();
        return withPreviews(dtos);
    }

    /** 获取会话列表(V2.2 数据隔离, V3.3 按来源筛选); 不按用途过滤 */
    public List<SessionDTO> listSessions(String userId, boolean isAdmin, List<String> sources) {
        return listSessions(userId, isAdmin, sources, SessionMode.allCodes());
    }

    /**
     * 获取会话列表(V2.2 数据隔离, V3.3 按来源筛选, V4.0 再按用途筛选)。
     * <p>
     * V3.1 F-41: 管理员返回全部会话; 普通用户仅自己的。
     * {@code userId == null}(认证关闭)退化为全部, 兼容 V2.1 单用户部署。
     * <p>
     * {@code sources} 由 {@link SessionSource#parseFilter} 解析: 对话侧边栏只传
     * {@code user}, 「任务对话」传 {@code schedule + workflow}。筛选放在服务端而非前端,
     * 是为了让"自动执行产生的会话"在接口层面就不可能漏进对话列表。
     * <p>
     * {@code modes} 由 {@link SessionMode#parseFilter} 解析: 「对话」传 {@code chat},
     * 「空间」传 {@code agent}, 不传则是全部取值(= 不过滤)。用途不做前端二次过滤,
     * 同一条理由: 想让它"不可能出现在对面那个列表里", 只能落在 SQL 的 where 上。
     */
    public List<SessionDTO> listSessions(String userId, boolean isAdmin, List<String> sources, List<String> modes) {
        if (isAdmin || userId == null) return listSessions(sources, modes);
        List<SessionDTO> dtos = sessionRepository.findByUserIdAndSourceInAndModeInOrderByUpdatedAtDesc(userId, sources, modes).stream()
                .map(SessionManager::toDTO)
                .toList();
        return withPreviews(dtos);
    }

    /**
     * 给会话列表补「最后一句内容」：一条批量 SQL，不按会话逐条查。
     * <p>内容压成单行并截到 80 字，侧栏只显示一行摘要；工具/系统消息不参与。
     */
    private List<SessionDTO> withPreviews(List<SessionDTO> dtos) {
        if (dtos == null || dtos.isEmpty()) return dtos;
        List<String> ids = dtos.stream().map(SessionDTO::getId).toList();
        Map<String, String> previews = new HashMap<>();
        for (MessageEntity message : messageRepository.findLatestDialogBySessionIds(ids)) {
            previews.putIfAbsent(message.getSessionId(), previewOf(message.getContent()));
        }
        for (SessionDTO dto : dtos) {
            dto.setLastMessagePreview(previews.get(dto.getId()));
        }
        return dtos;
    }

    private static String previewOf(String content) {
        if (content == null || content.isBlank()) return null;
        String text = content.replaceAll("\\s+", " ").trim();
        return text.length() <= 80 ? text : text.substring(0, 80) + "…";
    }

    /**
     * 收敛自动会话的保留数量 (V3.3)。
     * <p>
     * 定时任务按分钟级跑, 若每次执行的会话都留着, 一天就能攒出上千条 —— 既拖慢列表,
     * 也让"回看上次执行"变成翻垃圾。这里按 {@code (source, sourceRef)} 只保留最近
     * {@code keep} 条, 更早的连同消息 / 反馈一起删掉。
     * <p>
     * 清理失败只记日志: 它是维护性动作, 不该把一次成功的任务执行变成失败。
     *
     * @param source    会话来源 (schedule / workflow)
     * @param sourceRef 任务 ID 或工作流 ID
     * @param keep      保留条数
     */
    public void trimAutoSessions(String source, String sourceRef, int keep) {
        if (sourceRef == null || sourceRef.isBlank() || keep <= 0) return;
        try {
            List<SessionEntity> all = sessionRepository
                    .findBySourceAndSourceRefOrderByCreatedAtDesc(source, sourceRef);
            if (all.size() <= keep) return;
            for (SessionEntity old : all.subList(keep, all.size())) {
                deleteSession(old.getId());
            }
            log.debug("清理自动会话: source={}, ref={}, 删除 {} 条 (保留最近 {})",
                    source, sourceRef, all.size() - keep, keep);
        } catch (Exception e) {
            log.warn("清理自动会话失败 (source={}, ref={}): {}", source, sourceRef, e.getMessage());
        }
    }

    /**
     * 删除会话。
     * <p>V3.3: 实现搬到 {@link SessionCleanupService} —— 那里跨 bean 调用, 事务才真正生效。
     */
    public void deleteSession(String id) {
        cleanupService.deleteCascade(id);
    }

    /** 获取会话历史消息 */
    public List<MessageDTO> getMessages(String sessionId) {
        return getMessages(sessionId, null);
    }

    /**
     * 获取会话历史消息 (附带当前用户的反馈状态回填)。
     * <p>
     * V3.1 F-48: 每条助手回答会带上 {@code feedback} 字段 (up / down / null), 使前端刷新后
     * 仍能正确显示"已点赞/已点踩"。反馈以 {@code (sessionId, seq)} 为键 —— seq 是 messages
     * 表的会话内序号, 在记忆层与 DB 回退两条路径上都稳定, 而 DTO 的 id 是运行时合成值。
     *
     * @param sessionId 会话 ID
     * @param userId    当前用户 ID (null 表示未登录/认证关闭, 此时按 anonymous 哨兵值匹配)
     */
    public List<MessageDTO> getMessages(String sessionId, String userId) {
        Map<Integer, String> feedbacks = feedbackService.ratingsOfSession(sessionId, userId);
        List<Message> messages = memory.load(sessionId);
        // 优先用记忆模块(含窗口截断逻辑)；若为空则回退查库
        if (!messages.isEmpty()) {
            List<MessageDTO> dtos = new java.util.ArrayList<>();
            int idx = 0;
            // 累积被隐藏消息携带的工具调用, 挂到下一个可见消息(通常是最终 assistant)
            java.util.List<Map<String, Object>> pendingInvocations = new java.util.ArrayList<>();
            for (Message msg : messages) {
                if ("system".equals(msg.getRole())) continue;
                // 抓取被隐藏工具消息里的工具调用明细(assistant(tool_calls) 携带 name+arguments)
                if (isHiddenToolMessage(msg) && msg.getToolCalls() != null) {
                    // 复制一份可变 Map: 下面要往里回填 opId, 直接引用原列表元素可能落到不可变集合上
                    for (Map<String, Object> tc : msg.getToolCalls()) {
                        pendingInvocations.add(new java.util.LinkedHashMap<>(tc));
                    }
                }
                // 工具结果里携带的单操作撤销 ID(仅 workspace 写/删工具会有), 回填到对应的调用项,
                // 前端据此在该工具旁渲染「撤销」。工具结果本身对用户隐藏, 不这样做前端就无从拿到 opId。
                if ("tool".equals(msg.getRole()) && msg.getToolCallId() != null) {
                    fillOpId(pendingInvocations, msg.getToolCallId(), msg.getContent());
                }
                // 过滤对用户无意义的工具往返中间消息(模型内部决策, 非给用户看的回答)
                if (isHiddenToolMessage(msg)) continue;
                MessageDTO dto = new MessageDTO();
                dto.setId(sessionId + "_" + (++idx));
                dto.setSessionId(sessionId);
                dto.setRole(msg.getRole());
                dto.setType(msg.getType() != null ? msg.getType() : "text");
                dto.setContent(msg.getContent());
                dto.setReasoningContent(msg.getReasoningContent());
                dto.setModel(msg.getModel());
                dto.setSeq(msg.getSeq());
                // V3.1 F-48: 回填当前用户的反馈状态
                dto.setFeedback(msg.getSeq() == null ? null : feedbacks.get(msg.getSeq()));
                dto.setError(msg.getError());
                dto.setTokenUsage(msg.getTokenUsage());
                dto.setDurationMs(msg.getDurationMs());
                dto.setImages(msg.getImages());
                dto.setSources(msg.getSources());
                dto.setToolCalls(msg.getToolCalls());
                // 时间线(思考片段 + 工具顺序): 有它前端才能把"累计的一大段思考"重新切成
                // "想了→做了→又想了"; 老消息没存则为 null, 前端按旧排法兜底
                dto.setTrace(msg.getTrace());
                dto.setToolCallId(msg.getToolCallId());
                dto.setName(msg.getName());
                // 把累积的工具调用清单挂到可见消息(回答)上, 供前端折叠展示
                if (!pendingInvocations.isEmpty()) {
                    dto.setToolInvocations(new java.util.ArrayList<>(pendingInvocations));
                    pendingInvocations.clear();
                }
                dto.setCreatedAt(LocalDateTime.now());
                dtos.add(dto);
            }
            return dtos;
        }
        // 回退: 直接查 messages 表
        List<MessageEntity> entities = messageRepository.findBySessionIdOrderBySeqAsc(sessionId);
        java.util.List<Map<String, Object>> pend = new java.util.ArrayList<>();
        List<MessageDTO> result = new java.util.ArrayList<>();
        for (MessageEntity m : entities) {
            if ("system".equals(m.getRole())) continue;
            if (isHiddenToolMessage(m) && m.getToolCallsJson() != null && !m.getToolCallsJson().isBlank()) {
                List<Map<String, Object>> tcs = parseToolCalls(m.getToolCallsJson());
                if (tcs != null) {
                    for (Map<String, Object> tc : tcs) {
                        pend.add(new java.util.LinkedHashMap<>(tc));
                    }
                }
            }
            if ("tool".equals(m.getRole()) && m.getToolCallId() != null) {
                fillOpId(pend, m.getToolCallId(), m.getContent());
            }
            if (isHiddenToolMessage(m)) continue;
            MessageDTO dto = toMessageDTO(m, feedbacks.get(m.getSeq()));
            if (!pend.isEmpty()) {
                dto.setToolInvocations(new java.util.ArrayList<>(pend));
                pend.clear();
            }
            result.add(dto);
        }
        return result;
    }

    /** 更新会话标题 */
    @Transactional
    public void updateTitle(String sessionId, String title) {
        sessionRepository.findById(sessionId).ifPresent(s -> {
            s.setTitle(title);
            s.setTitleAuto(false);
            s.setUpdatedAt(LocalDateTime.now());
            sessionRepository.save(s);
        });
    }

    /**
     * 绑定/解绑本会话使用的自定义 Agent (V3.1)。
     * <p>
     * 会话的 {@code agentId} 是 Agent 级长期记忆的归属依据: 落库后, 后续对话才能确定
     * "这条 Agent 级记忆属于哪个 Agent 的会话"。仅在值发生变化时落库, 避免每轮无谓写入。
     * <p>
     * 注意: 此处<b>不</b>更新 {@code updatedAt} —— 绑定 Agent 不是"会话有新内容",
     * 不应因此把会话顶到列表最前。
     *
     * @param sessionId 会话 ID
     * @param agentId   自定义 Agent ID; 为空表示解绑(通用助手)
     */
    @Transactional
    public void bindAgent(String sessionId, String agentId) {
        String normalized = (agentId == null || agentId.isBlank()) ? null : agentId;
        sessionRepository.findById(sessionId).ifPresent(s -> {
            String current = s.getAgentId();
            boolean unchanged = (current == null) ? normalized == null : current.equals(normalized);
            if (unchanged) return;
            s.setAgentId(normalized);
            sessionRepository.save(s);
            log.info("会话 {} 绑定 Agent: {} -> {}", sessionId, current, normalized);
        });
    }

    /**
     * 解析「本会话挂载的知识库」，并把本轮请求里的选择落库。
     * <p>
     * <b>为什么归到会话上</b>: 知识库是"这个会话的工作资料", 与 {@code model} 同一层级。
     * 只放在浏览器状态里有三个副作用 —— 刷新即丢(用户以为还在引用, 实际已退回模型自主检索)、
     * 跨会话乱带(A 会话选的库作用到 B)、多端不一致。
     * <p>
     * <b>三态</b>:
     * <ul>
     *   <li>{@code requested} 非空 → 写回会话, 本轮即用它</li>
     *   <li>{@code requested} 空列表 → 用户明确清空, 会话一并清空</li>
     *   <li>{@code requested == null} → 调用方没表态(脚本/接口调用), 沿用会话里挂的</li>
     * </ul>
     * 与 {@link #bindAgent} 同一取舍: <b>不</b>更新 {@code updatedAt} —— 改资料挂载不是"会话有新内容",
     * 不该把会话顶到列表最前。
     *
     * @param sessionId 会话 ID; null 时无法持久化, 仅回显请求值
     * @param requested 本轮请求里的选择; null 表示调用方未表态
     * @return 本轮生效的显式选择(可能为空列表)
     */
    @Transactional
    public List<String> resolveKnowledgeBases(String sessionId, List<String> requested) {
        List<String> normalized = requested == null ? null : normalizeKbIds(requested);
        if (sessionId == null) return normalized == null ? List.of() : normalized;
        SessionEntity s = sessionRepository.findById(sessionId).orElse(null);
        if (s == null) return normalized == null ? List.of() : normalized;
        if (normalized == null) {
            return parseKbIds(s.getKbIds());
        }
        String current = s.getKbIds();
        // 空列表统一落成 null: DB 里 null 与 "" 都表示"未挂载", 只留一种表示才好比较
        String next = normalized.isEmpty() ? null : String.join(",", normalized);
        if (!java.util.Objects.equals(current, next)) {
            s.setKbIds(next);
            sessionRepository.save(s);
            log.info("会话 {} 知识库变更: {} -> {}", sessionId, current, next);
        }
        return normalized;
    }

    /** 逗号分隔的知识库 ID → 列表(去空、去重), null/空串返回空列表 */
    static List<String> parseKbIds(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String part : raw.split(",")) {
            String id = part.trim();
            if (!id.isEmpty() && !out.contains(id)) out.add(id);
        }
        return out;
    }

    private static List<String> normalizeKbIds(List<String> ids) {
        List<String> out = new ArrayList<>(ids.size());
        for (String id : ids) {
            if (id == null) continue;
            String v = id.trim();
            if (!v.isEmpty() && !out.contains(v)) out.add(v);
        }
        return out;
    }

    /**
     * 保存最近一轮的上下文占用快照 (V3.4)。     * <p>
     * <b>不更新 {@code updatedAt}</b>: 这不是"会话有新内容", 不应因此把会话顶到列表最前 ——
     * 与 {@link #bindAgent} 同一取舍。
     * <p>
     * 调用方(编排器)在流式链路上异步调用它, 因此这里必须是<b>独立事务且不抛异常</b>:
     * 存不下快照是展示层降级, 绝不能反过来让一轮已成功的对话失败。
     *
     * @param sessionId 会话 ID
     * @param json      快照 JSON; 为空表示清除
     */
    @Transactional
    public void saveContextUsage(String sessionId, String json) {
        if (json == null || json.isBlank()) return;
        sessionRepository.findById(sessionId).ifPresent(s -> {
            s.setContextUsage(json);
            sessionRepository.save(s);
        });
    }

    /**
     * 读取最近一轮的上下文占用快照 (V3.4)。
     *
     * @return 快照 JSON; 会话不存在或从未对话过时返回 {@code null}
     */
    public String findContextUsage(String sessionId) {
        return sessionRepository.findById(sessionId)
                .map(SessionEntity::getContextUsage)
                .filter(v -> !v.isBlank())
                .orElse(null);
    }

    /** 以首个用户问题作为会话标题（仅在标题仍为自动默认时生效，避免覆盖用户自定义标题） */
    @Transactional
    public void autoTitleFromFirstMessage(String sessionId, String userMessage) {
        sessionRepository.findById(sessionId).ifPresent(s -> {
            if (!Boolean.TRUE.equals(s.getTitleAuto())) return;
            String title = deriveTitle(userMessage);
            s.setTitle(title);
            s.setTitleAuto(false);
            s.setUpdatedAt(LocalDateTime.now());
            sessionRepository.save(s);
            log.info("会话 {} 自动命名标题: {}", sessionId, title);
        });
    }

    /** 从消息内容派生标题: 去除多余空白并截断 */
    private static String deriveTitle(String text) {
        if (text == null) return DEFAULT_TITLE;
        String clean = text.replaceAll("\\s+", " ").trim();
        if (clean.isEmpty()) return DEFAULT_TITLE;
        return clean.length() > 30 ? clean.substring(0, 30) + "…" : clean;
    }

    /** 更新会话时间(供编排器调用) */
    @Transactional
    public void touch(String sessionId) {
        sessionRepository.findById(sessionId).ifPresent(s -> {
            s.setUpdatedAt(LocalDateTime.now());
            sessionRepository.save(s);
        });
    }

    // ===== 转换 =====

    static SessionDTO toDTO(SessionEntity e) {
        SessionDTO dto = new SessionDTO();
        dto.setId(e.getId());
        dto.setTitle(e.getTitle());
        // 兼容尚未执行回填的旧库：读不到用途时按能力更窄的 chat 解释，不能默认放出文件工具。
        dto.setMode(e.getMode() == null || e.getMode().isBlank() ? "chat" : e.getMode());
        dto.setTitleAuto(Boolean.TRUE.equals(e.getTitleAuto()));
        dto.setModel(e.getModel());
        dto.setKnowledgeBaseIds(parseKbIds(e.getKbIds()));
        dto.setAgentId(e.getAgentId());
        dto.setWorkspaceId(e.getWorkspaceId());
        // 存量数据没有这一列时为 null: 按 none 解释(不会因为没有计划态而放开写权限,
        // 放开与否由 agent.plan.enabled 与 planState=planned 共同决定)
        dto.setPlanState(e.getPlanState() == null || e.getPlanState().isBlank()
                ? PlanState.NONE.code() : e.getPlanState());
        // 存量数据 source 可能为 null(加列前的会话), 一律按用户会话兜底, 否则对话列表会漏掉它们
        dto.setSource(e.getSource() == null || e.getSource().isBlank()
                ? SessionSource.USER.code() : e.getSource());
        dto.setSourceRef(e.getSourceRef());
        dto.setCreatedAt(e.getCreatedAt());
        dto.setUpdatedAt(e.getUpdatedAt());
        return dto;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static List<String> parseImages(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 判断内存态消息是否应对用户隐藏(工具往返中间消息)。
     * - role=tool: 工具结果原文, 用户无需直接看
     * - role=assistant 且仅有 toolCalls、无正文/推理: 模型调用工具的内部决策, 非回答
     */
    private static boolean isHiddenToolMessage(Message m) {
        if ("tool".equals(m.getRole())) return true;
        if ("assistant".equals(m.getRole())
                && m.getToolCalls() != null && !m.getToolCalls().isEmpty()
                && (m.getContent() == null || m.getContent().isBlank())
                && (m.getReasoningContent() == null || m.getReasoningContent().isBlank())) {
            return true;
        }
        return false;
    }

    /**
     * 判断持久化态消息是否应对用户隐藏(同 {@link #isHiddenToolMessage(Message)}，基于 MessageEntity)。
     */
    private static boolean isHiddenToolMessage(MessageEntity m) {
        if ("tool".equals(m.getRole())) return true;
        if ("assistant".equals(m.getRole())
                && m.getToolCallsJson() != null && !m.getToolCallsJson().isBlank()
                && (m.getContent() == null || m.getContent().isBlank())
                && (m.getReasoningContent() == null || m.getReasoningContent().isBlank())) {
            return true;
        }
        return false;
    }

    /**
     * 把工具结果里携带的 opId 回填到对应的工具调用项上, 供前端渲染「撤销」按钮。
     * <p>
     * 工具结果消息对用户隐藏, 所以 opId 只能靠这种"旁路回填"到达界面 ——
     * 它的用处是让用户可以只撤销某一次写/删, 而不是整轮退回。
     *
     * @param invocations 已累积的工具调用项(可变 Map)
     * @param toolCallId  当前工具结果对应的调用 ID
     * @param result      工具结果原文
     */
    private static void fillOpId(List<Map<String, Object>> invocations, String toolCallId, String result) {
        if (invocations == null || invocations.isEmpty()) return;
        String opId = WorkspaceJournal.extractOpId(result);
        if (opId == null) return;
        for (Map<String, Object> inv : invocations) {
            if (!toolCallId.equals(String.valueOf(inv.get("id")))) continue;
            // 只认工作区写/删工具。否则"读到的文件内容里恰好写着 [workspace-op:xxx]"
            // 也会在界面上长出一个点不动的撤销按钮 —— 标记是文本协议, 必须配合工具名收敛。
            Object name = inv.get("name");
            if (name == null || !String.valueOf(name).startsWith("workspace_")) return;
            inv.put("opId", opId);
            return;
        }
    }

    private static List<Map<String, Object>> parseSources(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private static List<Map<String, Object>> parseToolCalls(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, new TypeReference<List<Map<String, Object>>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    static MessageDTO toMessageDTO(MessageEntity m) {
        return toMessageDTO(m, null);
    }

    /**
     * 消息实体 → DTO。
     *
     * @param feedback 当前用户对该条回答的反馈 (up / down / null), V3.1 F-48
     */
    static MessageDTO toMessageDTO(MessageEntity m, String feedback) {
        MessageDTO dto = new MessageDTO();
        dto.setId(m.getSessionId() + "_" + m.getSeq());
        dto.setSessionId(m.getSessionId());
        dto.setRole(m.getRole());
        dto.setType(m.getType());
        dto.setContent(m.getContent());
        dto.setReasoningContent(m.getReasoningContent());
        dto.setImages(parseImages(m.getImages()));
        dto.setSources(parseSources(m.getSources()));
        dto.setToolCalls(parseToolCalls(m.getToolCallsJson()));
        // 时间线与 toolCalls 同为 Map 数组, 复用同一个解析口径
        dto.setTrace(parseToolCalls(m.getTraceJson()));
        dto.setToolCallId(m.getToolCallId());
        dto.setName(m.getToolName());
        dto.setModel(m.getModel());
        dto.setToolsUsed(m.getToolsUsed());
        dto.setTokenUsage(m.getTokenUsage());
        dto.setDurationMs(m.getDurationMs());
        dto.setSeq(m.getSeq());
        dto.setFeedback(feedback);
        dto.setError(m.getError());
        dto.setInterrupted(m.getInterrupted());
        dto.setCreatedAt(m.getCreatedAt());
        return dto;
    }
}
