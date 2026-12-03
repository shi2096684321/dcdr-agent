package com.dcdr.agent.repository;

import com.dcdr.agent.entity.WorkspaceArtifactEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 产物声明仓储(V4.0 产物落盘)。
 * <p>
 * 所有查询都以 session_id / workspace_id 起头: 列表接口不允许为了组装一个会话的响应
 * 去扫其它会话的数据 —— 那是 AC-27 的硬要求, 也是旧实现逐个读 journal 文件变慢的原因。
 * <p>
 * 不提供"按 path 模糊查": 调用方拿到的路径来自前端或模型, 必须走归一化 + 精确匹配,
 * 模糊匹配只会让 `a.md` 命中 `xa.md`。
 */
@Repository
public interface WorkspaceArtifactRepository extends JpaRepository<WorkspaceArtifactEntity, String> {

    /** upsert 前查重: 唯一键是 (session_id, path_key) */
    Optional<WorkspaceArtifactEntity> findBySessionIdAndPathKey(String sessionId, String pathKey);

    /** 会话产物列表; 截断与窗口过滤在服务层做, 这里只保证按最近声明时间倒序 */
    List<WorkspaceArtifactEntity> findBySessionIdOrderByUpdatedAtDesc(String sessionId);

    /** 判断是否超过 200 条以决定 truncated; 不算全表 */
    long countBySessionId(String sessionId);

    /** 空间聚合: 只取窗口内的行, 按最近声明时间倒序 */
    List<WorkspaceArtifactEntity> findByWorkspaceIdAndUpdatedAtAfterOrderByUpdatedAtDesc(
            String workspaceId, LocalDateTime after);
}
