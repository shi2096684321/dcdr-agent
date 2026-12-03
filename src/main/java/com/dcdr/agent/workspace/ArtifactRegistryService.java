package com.dcdr.agent.workspace;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.WorkspaceArtifactRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 产物声明登记(V4.0) —— 本模块**唯一**的写入口。
 *
 * <h2>为什么先全量校验再写</h2>
 * 一次声明里有 1 个文件不合法就整批不写(AC-02/AC-25)。部分成功会让"模型说交付了 3 个、
 * 实际只有 2 个"变成常态, 而用户没有任何办法看出来。所以校验与写入严格分成两段。
 *
 * <h2>为什么路径必须过 Resolver</h2>
 * 本类只判断"是不是普通文件、多大", 越界/软链逃逸/敏感目录/授权档位全部交给
 * {@link WorkspacePathResolver}。constitution 第 12 条: 它是文件访问的唯一入口,
 * 在这里另写一套前缀判断, 等于给沙箱开第二个口子。
 *
 * <h2>为什么 upsert 不换 id</h2>
 * 前端拿 `workspaceId::path` 当 key, 重声明换 id 会让同一张卡片渲染成两张。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ArtifactRegistryService {

    /** 与 DDL 的 explanation VARCHAR(512) 对齐 */
    private static final int MAX_EXPLANATION_CHARS = 512;

    /** 单次撤回上限; 与列表 200 条对齐, 界面上选不出更大的集合 */
    private static final int MAX_WITHDRAW_PATHS = 200;

    /** 撤回结果: 命中条目的最新状态 + 未匹配路径 */
    public record Withdrawn(String path, String id, boolean reverted, LocalDateTime declaredAt) {
    }

    public record WithdrawResult(List<Withdrawn> withdrawn, List<String> notFound) {
    }

    private final WorkspaceArtifactRepository repository;
    private final WorkspacePathResolver resolver;
    private final WorkspaceProperties properties;

    /**
     * 校验并登记一批交付物。
     *
     * @param rawPaths 模型给的原样路径(相对工作区)
     * @return 落库后的实体, 顺序与去重后的入参一致
     * @throws BusinessException 空列表、超限、任一路径不合法、持久化失败
     */
    @Transactional
    public List<WorkspaceArtifactEntity> present(WorkspaceEntity workspace, String sessionId,
                                                 List<String> rawPaths, String explanation) {
        if (explanation != null && explanation.length() > MAX_EXPLANATION_CHARS) {
            throw new BusinessException(400, "交付说明过长(上限 " + MAX_EXPLANATION_CHARS + " 字符)");
        }
        if (rawPaths == null || rawPaths.isEmpty()) {
            throw new BusinessException(400, "files 不能为空");
        }

        int maxFiles = properties.getArtifactRegistry().getMaxFilesPerCall();
        Map<String, Checked> byKey = new LinkedHashMap<>();
        List<String> verdicts = new ArrayList<>(rawPaths.size());
        boolean failed = false;
        for (String raw : rawPaths) {
            try {
                String path = ArtifactPathPolicy.sanitize(raw);
                String key = ArtifactPathPolicy.keyOf(path);
                Checked checked = check(workspace, path, key);
                if (byKey.putIfAbsent(key, checked) == null) {
                    verdicts.add("- " + raw + ": 合法");
                } else {
                    verdicts.add("- " + raw + ": 与前面的路径重复, 已合并");
                }
            } catch (BusinessException e) {
                failed = true;
                verdicts.add("- " + raw + ": " + e.getMessage());
            }
        }
        if (failed) {
            // 逐条列出判定(AC-02): 模型要知道是哪一个不合法, 而不是只拿到一句"操作失败"
            throw new BusinessException(400,
                    "本次未登记任何文件:\n" + String.join("\n", verdicts));
        }
        ArtifactPathPolicy.assertWithinLimit(byKey.size(), maxFiles);

        try {
            return saveAll(workspace, sessionId, new ArrayList<>(byKey.values()), explanation);
        } catch (DataAccessException e) {
            // 不把 SQL/表名抛给模型: 它既看不懂也无法据此修正参数
            log.warn("产物登记失败: session={}, count={}, err={}", sessionId, byKey.size(), e.getMessage());
            throw new BusinessException(500, "产物登记失败, 请稍后重试");
        }
    }

    /** 会话内的原始声明行(未做窗口/条数裁剪, 由列表服务决定) */
    public List<WorkspaceArtifactEntity> listSession(String sessionId) {
        return repository.findBySessionIdOrderByUpdatedAtDesc(sessionId);
    }

    /**
     * 撤回声明(幂等)。
     * <p>
     * <b>不校验文件是否存在</b>: 撤回的是"交付声明", 文件被用户删掉后仍然该能撤。
     * 也**不刷新 updated_at** —— 那是排序与时间窗口的键, 刷新会让一条 300 天前的声明
     * 重新出现在窗口里。
     *
     * @return 命中的条目最新状态 + 未匹配路径(不区分"从未声明"与"已删", 避免探测)
     */
    @Transactional
    public WithdrawResult withdraw(WorkspaceEntity workspace, String sessionId, List<String> rawPaths) {
        if (rawPaths == null || rawPaths.isEmpty()) {
            throw new BusinessException(400, "paths 不能为空");
        }
        if (rawPaths.size() > MAX_WITHDRAW_PATHS) {
            throw new BusinessException(400, "一次最多撤回 " + MAX_WITHDRAW_PATHS + " 条");
        }
        List<Withdrawn> withdrawn = new ArrayList<>();
        List<String> notFound = new ArrayList<>();
        for (String raw : rawPaths) {
            String key = ArtifactPathPolicy.keyOf(ArtifactPathPolicy.sanitize(raw));
            Optional<WorkspaceArtifactEntity> found = repository.findBySessionIdAndPathKey(sessionId, key);
            if (found.isEmpty()) {
                notFound.add(raw);
                continue;
            }
            WorkspaceArtifactEntity entity = found.get();
            if (!entity.isReverted()) {
                entity.setReverted(true);
                repository.save(entity);
            }
            withdrawn.add(new Withdrawn(entity.getPath(),
                    workspace.getId() + "::" + entity.getPath(), entity.isReverted(), entity.getUpdatedAt()));
        }
        return new WithdrawResult(withdrawn, notFound);
    }

    /** 会话声明总数, 用于列表接口判断 truncated */
    public long countSession(String sessionId) {
        return repository.countBySessionId(sessionId);
    }

    /** 空间内在 cutoff 之后声明过的行 */
    public List<WorkspaceArtifactEntity> listWorkspaceSince(String workspaceId, LocalDateTime cutoff) {
        return repository.findByWorkspaceIdAndUpdatedAtAfterOrderByUpdatedAtDesc(workspaceId, cutoff);
    }

    // ===== 内部 =====

    /** 校验单条并取出落库所需事实 */
    private Checked check(WorkspaceEntity workspace, String path, String key) {
        Path real = resolver.resolve(workspace, path, WorkspaceIntent.READ);
        if (!Files.exists(real)) {
            throw new BusinessException(404, "文件不存在");
        }
        if (!Files.isRegularFile(real)) {
            throw new BusinessException(400, "不是普通文件");
        }
        long bytes;
        try {
            bytes = Files.size(real);
        } catch (IOException e) {
            throw new BusinessException(500, "读取文件大小失败: " + e.getMessage());
        }
        return new Checked(path, key, nameOf(path), bytes);
    }

    private List<WorkspaceArtifactEntity> saveAll(WorkspaceEntity workspace, String sessionId,
                                                  List<Checked> checked, String explanation) {
        LocalDateTime now = LocalDateTime.now();
        List<WorkspaceArtifactEntity> saved = new ArrayList<>(checked.size());
        for (Checked item : checked) {
            Optional<WorkspaceArtifactEntity> existing =
                    repository.findBySessionIdAndPathKey(sessionId, item.key());
            WorkspaceArtifactEntity entity = existing.orElseGet(() -> {
                WorkspaceArtifactEntity created = new WorkspaceArtifactEntity();
                created.setId("art_" + System.nanoTime());
                created.setSessionId(sessionId);
                created.setPath(item.path());
                created.setPathKey(item.key());
                created.setFirstDeclaredAt(now);
                return created;
            });
            entity.setWorkspaceId(workspace.getId());
            entity.setName(item.name());
            entity.setBytes(item.bytes());
            entity.setUpdatedAt(now);
            // 重新声明 = 重新交付: 已撤回的条目要恢复; 说明没传就保留上一次的
            entity.setReverted(false);
            if (explanation != null) {
                entity.setExplanation(explanation);
            }
            saved.add(repository.save(entity));
        }
        return saved;
    }

    private static String nameOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? path : path.substring(slash + 1);
    }

    private record Checked(String path, String key, String name, long bytes) {
    }
}
