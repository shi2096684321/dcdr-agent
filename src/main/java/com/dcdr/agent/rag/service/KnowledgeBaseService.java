package com.dcdr.agent.rag.service;

import com.dcdr.agent.auth.ownership.OwnershipGuard;
import com.dcdr.agent.auth.ownership.ResourceType;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.DocumentEntity;
import com.dcdr.agent.entity.KnowledgeBaseEntity;
import com.dcdr.agent.rag.config.RagProperties;
import com.dcdr.agent.rag.embedding.EmbeddingRegistry;
import com.dcdr.agent.rag.splitter.SplitterFactory;
import com.dcdr.agent.repository.DocumentChunkRepository;
import com.dcdr.agent.repository.DocumentRepository;
import com.dcdr.agent.repository.KnowledgeBaseRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 知识库管理 Service (V2.1, 对应 F-21)。
 * <p>
 * 提供知识库 CRUD; 删除时级联清理文档与向量(数据库 FK ON DELETE CASCADE 已兜底,
 * 此处显式调 repository 便于日志与计数同步)。
 * <p>
 * <b>userId 处理与越权防护</b>: 已接入多用户认证(V2.2+)。知识库按 {@code userId} 归属,
 * 并区分 {@code visibility}(USER 用户级 / PLATFORM 平台级):
 * <ul>
 *   <li>admin: 可访问/修改任意知识库</li>
 *   <li>普通用户: 仅可访问/修改自己创建的 USER 级; PLATFORM 级只读</li>
 *   <li>未登录(认证关闭): userId 为 null, 退化为单用户视角(兼容历史部署方式)</li>
 * </ul>
 * 所有外部入口(Controller)必须经 {@link #getAccessible(String, String, boolean, boolean)} 校验,
 * 避免用户跨账号访问/篡改他人知识库。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeBaseService {

    private final KnowledgeBaseRepository kbRepository;
    private final DocumentRepository documentRepository;
    private final DocumentChunkRepository chunkRepository;
    private final RagProperties properties;
    /** 默认向量化模型: 取 agent.rag.embedding.default-provider, 未配置时回退第一个已注册 provider */
    private final EmbeddingRegistry embeddingRegistry;
    /** 校验/解析每个知识库自己的分块配置 */
    private final SplitterFactory splitterFactory;
    /** V3.1 F-41: 归属判定统一收敛到 OwnershipGuard(与此前手写口径等价, 越权返回 404) */
    private final OwnershipGuard ownershipGuard;

    /**
     * 创建知识库。
     * <p>分块参数可按库指定; 为 null 时全部回退到全局 {@code agent.rag.splitter.*} 配置。
     */
    @Transactional
    public KnowledgeBaseEntity create(String name, String description, String userId, String visibility,
                                      String chunkStrategy, Integer chunkSize, Integer chunkOverlap) {
        validateEnabled();
        if (name == null || name.isBlank()) {
            throw new BusinessException(400, "知识库名称不能为空");
        }
        KnowledgeBaseEntity kb = new KnowledgeBaseEntity();
        kb.setId(generateId("kb_"));
        kb.setUserId(userId);
        kb.setName(name.trim());
        kb.setDescription(description);
        // visibility: USER(用户级, 默认) 或 PLATFORM(平台级, 对所有对话无感可用)
        kb.setVisibility("PLATFORM".equalsIgnoreCase(visibility) ? "PLATFORM" : "USER");
        // 模型名不写死在代码/实体里: 取配置的默认 provider, 未配置时回退到第一个已注册 provider
        kb.setEmbeddingModel(embeddingRegistry.getDefault().getName());
        applyChunkOptions(kb, splitterFactory.resolve(chunkStrategy, chunkSize, chunkOverlap));
        kb.setDocCount(0);
        kb.setStatus("ready");
        LocalDateTime now = LocalDateTime.now();
        kb.setCreatedAt(now);
        kb.setUpdatedAt(now);
        kbRepository.save(kb);
        log.info("创建知识库: {} (name={}, user={}, visibility={})", kb.getId(), kb.getName(), userId, kb.getVisibility());
        return kb;
    }

    public KnowledgeBaseEntity get(String kbId) {
        validateEnabled();
        KnowledgeBaseEntity kb = kbRepository.findById(kbId)
                .orElseThrow(() -> new BusinessException(404, "知识库不存在: " + kbId, "KB_NOT_FOUND"));
        return kb;
    }

    /**
     * 校验用户对知识库的访问权并返回知识库(防越权统一入口)。
     * <p>
     * V3.1 F-41: 判定逻辑已<b>收敛到 {@link OwnershipGuard}</b>, 本方法只负责"校验 + 返回实体",
     * 口径(admin 放行 / PLATFORM 只读 / USER 级仅创建者 / 越权即 404)由
     * {@code KnowledgeBaseOwnershipProvider} 单点定义。
     * <ul>
     *   <li>admin: 任意知识库可访问/可写</li>
     *   <li>普通用户: USER 级仅可访问/写自己的; PLATFORM 级只读(写操作拒绝)</li>
     *   <li>匿名: 仅认证关闭时兼容放行(V2.1 单用户部署)</li>
     * </ul>
     *
     * @param write true 表示写操作(创建文档/更新/删除), false 表示读操作(查看/检索/上传受限)
     */
    public KnowledgeBaseEntity getAccessible(String kbId, String userId, boolean isAdmin, boolean write) {
        validateEnabled();
        ownershipGuard.check(ResourceType.KNOWLEDGE_BASE, kbId, userId, isAdmin, write);
        return kbRepository.findById(kbId)
                .orElseThrow(() -> new BusinessException(404, "知识库不存在: " + kbId, "KB_NOT_FOUND"));
    }

    public List<KnowledgeBaseEntity> list(String userId) {
        validateEnabled();
        // 仅返回该用户的 USER 级知识库(平台级不在此接口返回, 由 Controller 单独合并)
        if (userId == null) {
            // 匿名/认证关闭: 返回全部 USER 级(V2.1 单用户兜底)
            return new ArrayList<>(kbRepository.findAll().stream()
                    .filter(kb -> "USER".equals(kb.getVisibility()))
                    .toList());
        }
        return new ArrayList<>(kbRepository.findByVisibilityAndUserIdOrderByUpdatedAtDesc("USER", userId));
    }

    /**
     * 查询平台级知识库(visibility=PLATFORM)。
     * <p>平台级知识库由管理员维护, 普通用户不可见, 但对话时通过配置自动加入 RAG 检索范围。
     */
    public List<KnowledgeBaseEntity> listPlatform() {
        validateEnabled();
        return kbRepository.findByVisibilityOrderByUpdatedAtDesc("PLATFORM");
    }

    /**
     * 查询全部知识库(管理界面用, 不区分 visibility)。
     */
    public List<KnowledgeBaseEntity> listAll() {
        validateEnabled();
        return kbRepository.findAll();
    }

    /**
     * 更新知识库。分块参数可编辑; 任一参数非 null 即按"整体配置"校验并写回
     * (未传的项回退全局默认), 避免只改一项时留下非法组合如 overlap >= chunkSize。
     * <p>分块参数变更只影响<b>之后</b>入库的文档; 存量片段需重新入库才会按新配置切分。
     */
    @Transactional
    public KnowledgeBaseEntity update(String kbId, String name, String description, String userId, boolean isAdmin,
                                      String chunkStrategy, Integer chunkSize, Integer chunkOverlap) {
        validateEnabled();
        KnowledgeBaseEntity kb = getAccessible(kbId, userId, isAdmin, true);
        if (name != null && !name.isBlank()) kb.setName(name.trim());
        if (description != null) kb.setDescription(description);
        if (chunkStrategy != null || chunkSize != null || chunkOverlap != null) {
            // 未传的项以该库当前值为基准(而非全局默认), 这样只改一项不会重置另外两项
            applyChunkOptions(kb, splitterFactory.resolve(
                    chunkStrategy != null ? chunkStrategy : kb.getChunkStrategy(),
                    chunkSize != null ? chunkSize : kb.getChunkSize(),
                    chunkOverlap != null ? chunkOverlap : kb.getChunkOverlap()));
        }
        kb.setUpdatedAt(LocalDateTime.now());
        return kbRepository.save(kb);
    }

    /** 将工厂校验后的分块配置写入实体, 策略 code 统一归一化为小写 */
    private static void applyChunkOptions(KnowledgeBaseEntity kb, SplitterFactory.SplitOptions options) {
        kb.setChunkStrategy(options.strategy().getCode());
        kb.setChunkSize(options.chunkSize());
        kb.setChunkOverlap(options.chunkOverlap());
    }

    /**
     * 删除知识库: 级联删除文档(含落盘文件)与向量。
     * DB 层 FK ON DELETE CASCADE 已保证 document_chunks / documents 跟随删除,
     * 此处主要做落盘文件清理 + 计数日志。
     */
    @Transactional
    public void delete(String kbId, String userId, boolean isAdmin) {
        validateEnabled();
        KnowledgeBaseEntity kb = getAccessible(kbId, userId, isAdmin, true);
        List<DocumentEntity> docs = documentRepository.findByKbIdOrderByCreatedAtDesc(kbId);
        // 先删 chunks(防止部分 DB FK 未配 CASCADE 时残留)
        for (DocumentEntity doc : docs) {
            chunkRepository.deleteAll(chunkRepository.findByDocIdOrderByChunkIndexAsc(doc.getId()));
        }
        documentRepository.deleteAll(docs);
        kbRepository.delete(kb);
        log.info("删除知识库: {} ({} 个文档)", kbId, docs.size());
        // 落盘文件清理留给 DocumentService 处理(此处不引入 storage 依赖); 当前实现见 DocumentService.deleteDocumentFiles
    }

    /** 文档上传后由 DocumentService 调用, 同步更新文档计数与时间戳 */
    @Transactional
    public void incrementDocCount(String kbId) {
        kbRepository.findById(kbId).ifPresent(kb -> {
            kb.setDocCount(kb.getDocCount() + 1);
            kb.setUpdatedAt(LocalDateTime.now());
            kbRepository.save(kb);
        });
    }

    /** 文档删除后同步递减计数(不低于 0) */
    @Transactional
    public void decrementDocCount(String kbId) {
        kbRepository.findById(kbId).ifPresent(kb -> {
            kb.setDocCount(Math.max(0, kb.getDocCount() - 1));
            kb.setUpdatedAt(LocalDateTime.now());
            kbRepository.save(kb);
        });
    }

    private void validateEnabled() {
        if (!properties.isEnabled()) {
            throw new BusinessException(503, "RAG 功能未启用 (agent.rag.enabled=false)", "RAG_DISABLED");
        }
    }

    /**
     * 生成业务 ID: 前缀 + 时间戳 + 4 位随机十六进制, 避免同毫秒并发冲突。
     * 与 SessionManager 的 sess_ 风格一致, 比 UUID 更短可读。
     */
    private static String generateId(String prefix) {
        return prefix + System.currentTimeMillis()
                + Integer.toHexString(ThreadLocalRandom.current().nextInt(0x10000, 0xfffffff));
    }
}
