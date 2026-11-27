package com.dcdr.agent.agent.memory;

import com.dcdr.agent.config.AgentProperties;
import com.dcdr.agent.entity.MessageEntity;
import com.dcdr.agent.repository.MessageRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 JPA 持久化的对话记忆(V3.4 起只负责存储)。
 * <p>
 * 按会话隔离, 消息持久化到 messages 表, 应用重启后历史不丢失。
 * <b>发给模型的裁剪/压缩不在这里</b>: 交给
 * {@code com.dcdr.agent.agent.memory.strategy.ContextStrategy} —— 存储与"发什么"是两件会分别演进的事,
 * 混在一个方法里(旧版 {@code loadWindow})意味着换一种上下文策略就要改存储实现。
 */
@Component
public class InMemoryChatMemory implements ChatMemory {

    /** V3.1 F-47.6: sources 落库前单个来源正文的字符上限 */
    private final int sourceContentMaxLength;
    private final MessageRepository messageRepository;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public InMemoryChatMemory(AgentProperties properties, MessageRepository messageRepository) {
        this.sourceContentMaxLength = properties.getTools().getResult().getSourceContentMaxLength();
        this.messageRepository = messageRepository;
    }

    private static List<String> parseImages(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            return MAPPER.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return null;
        }
    }

    private static String toJson(List<String> images) {
        if (images == null || images.isEmpty()) return null;
        try {
            return MAPPER.writeValueAsString(images);
        } catch (Exception e) {
            return null;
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

    /**
     * 序列化引用来源, 并做<b>落库截断</b>(V3.1 F-47.6)。
     * <p>{@code web_extract} 抓取的整页正文若不截断, 单行可达数百 KB —— 既撑大 messages 表,
     * 又让刷新后前端每次都要全量拉取。这里在落库边界统一收口(与
     * {@code agent.tools.result.source-content-max-length} 同一口径)。
     * <p>刻意不改动入参集合: 同一份 sources 还会经 done 分块下发前端, 序列化器不应有副作用。
     */
    private String toJsonSources(List<Map<String, Object>> sources) {
        if (sources == null || sources.isEmpty()) return null;
        try {
            List<Map<String, Object>> safe = new ArrayList<>(sources.size());
            for (Map<String, Object> source : sources) {
                if (source == null) continue;
                Map<String, Object> copy = new LinkedHashMap<>(source);
                Object content = copy.get("content");
                if (content != null && content.toString().length() > sourceContentMaxLength) {
                    copy.put("content", content.toString().substring(0, sourceContentMaxLength)
                            + "…(来源正文已截断)");
                }
                safe.add(copy);
            }
            return MAPPER.writeValueAsString(safe);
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

    private static String toJsonToolCalls(List<Map<String, Object>> toolCalls) {
        if (toolCalls == null || toolCalls.isEmpty()) return null;
        try {
            return MAPPER.writeValueAsString(toolCalls);
        } catch (Exception e) {
            return null;
        }
    }

    /** 时间线与 toolCalls 同构(都是 Map 数组)，复用同一个序列化口径 */
    private static List<Map<String, Object>> parseTrace(String json) {
        return parseToolCalls(json);
    }

    private static String toJsonTrace(List<Map<String, Object>> trace) {
        return toJsonToolCalls(trace);
    }

    @Override
    public List<Message> load(String sessionId) {
        List<MessageEntity> entities = messageRepository.findBySessionIdOrderBySeqAsc(sessionId);
        List<Message> messages = new ArrayList<>(entities.size());
        for (MessageEntity e : entities) {
            Message m = new Message(e.getRole(), e.getContent(), e.getModel(), e.getReasoningContent());
            m.setTokenUsage(e.getTokenUsage());
            m.setDurationMs(e.getDurationMs());
            m.setError(e.getError());
            m.setInterrupted(e.getInterrupted());
            m.setSeq(e.getSeq());
            m.setImages(parseImages(e.getImages()));
            m.setSources(parseSources(e.getSources()));
            m.setType(e.getType());
            m.setToolCalls(parseToolCalls(e.getToolCallsJson()));
            m.setTrace(parseTrace(e.getTraceJson()));
            m.setToolCallId(e.getToolCallId());
            m.setName(e.getToolName());
            m.setVisionModel(e.getVisionModel());
            m.setImageStatus(e.getImageStatus());
            m.setImageCaption(e.getImageCaption());
            m.setImageTokenUsage(e.getImageTokenUsage());
            messages.add(m);
        }
        return messages;
    }

    @Override
    @Transactional
    public void save(String sessionId, String userMessage, String assistantMessage, String model) {
        save(sessionId, Message.user(userMessage));
        save(sessionId, Message.assistant(assistantMessage, model));
    }

    @Override
    @Transactional
    public void save(String sessionId, Message message) {
        int nextSeq = messageRepository.findTopBySessionIdOrderBySeqDesc(sessionId)
                .map(MessageEntity::getSeq).orElse(-1) + 1;

        MessageEntity entity = new MessageEntity();
        entity.setSessionId(sessionId);
        entity.setSeq(nextSeq);
        entity.setRole(message.getRole());
        entity.setType(message.getType() != null ? message.getType() : "text");
        entity.setContent(message.getContent());
        entity.setModel(message.getModel());
        entity.setCreatedAt(LocalDateTime.now());
        entity.setReasoningContent(message.getReasoningContent());
        entity.setTokenUsage(message.getTokenUsage());
        entity.setDurationMs(message.getDurationMs());
        entity.setError(message.getError());
        entity.setInterrupted(message.getInterrupted());
        entity.setImages(toJson(message.getImages()));
        entity.setSources(toJsonSources(message.getSources()));
        entity.setToolCallsJson(toJsonToolCalls(message.getToolCalls()));
        entity.setTraceJson(toJsonTrace(message.getTrace()));
        entity.setToolCallId(message.getToolCallId());
        entity.setToolName(message.getName());
        entity.setVisionModel(message.getVisionModel());
        entity.setImageStatus(message.getImageStatus());
        entity.setImageCaption(message.getImageCaption());
        entity.setImageTokenUsage(message.getImageTokenUsage());
        messageRepository.save(entity);
    }

    @Override
    @Transactional
    public void clear(String sessionId) {
        messageRepository.deleteBySessionId(sessionId);
    }

    /**
     * 改写某条工具结果(V4.0 批 2 命令审批)。
     * <p>只改 content, 不动 seq / role / toolCallId: 这条消息在历史里的位置与配对关系不能变,
     * 否则 ToolPairingRepair 会把整轮工具往返认成错位的两条。
     */
    @Override
    @Transactional
    public void updateToolResult(String sessionId, String toolCallId, String content) {
        if (sessionId == null || toolCallId == null || toolCallId.isBlank()) return;
        messageRepository.findFirstBySessionIdAndToolCallId(sessionId, toolCallId).ifPresent(entity -> {
            entity.setContent(content);
            messageRepository.save(entity);
        });
    }

    @Override
    @Transactional
    public int deleteFrom(String sessionId, int fromSeq) {
        List<MessageEntity> entities = messageRepository.findBySessionIdOrderBySeqAsc(sessionId);
        int deleted = 0;
        for (MessageEntity e : entities) {
            if (e.getSeq() >= fromSeq) {
                messageRepository.delete(e);
                deleted++;
            }
        }
        return deleted;
    }
}
