package com.dcdr.agent.repository;

import com.dcdr.agent.entity.ExecOutputEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 命令输出留存仓储(V4.0 批 2)。
 */
@Repository
public interface ExecOutputRepository extends JpaRepository<ExecOutputEntity, Long> {

    /** 会话内按时间倒序取最近 N 条(列表不返回正文, 详情再查) */
    List<ExecOutputEntity> findBySessionIdOrderByCreatedAtDesc(String sessionId);

    /** 详情: 必须同时匹配会话, 否则会跨会话读到别人的输出 */
    Optional<ExecOutputEntity> findByIdAndSessionId(Long id, String sessionId);

    /** 过期清理: 只删创建时间早于截止点的记录 */
    @Modifying
    @Query("delete from ExecOutputEntity e where e.createdAt < :deadline")
    int deleteOlderThan(@Param("deadline") LocalDateTime deadline);
}
