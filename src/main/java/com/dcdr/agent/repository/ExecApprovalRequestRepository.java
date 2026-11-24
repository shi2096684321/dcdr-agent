package com.dcdr.agent.repository;

import com.dcdr.agent.entity.ExecApprovalRequestEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 挂起中的命令审批请求仓储(V4.0 批 3)。
 */
@Repository
public interface ExecApprovalRequestRepository extends JpaRepository<ExecApprovalRequestEntity, Long> {

    /** 恢复入口只认"这条会话的这条请求": 跨会话拿到 ID 也读不到 */
    Optional<ExecApprovalRequestEntity> findByIdAndSessionId(Long id, String sessionId);

    /** 待确认列表(挂起期间前端要能一直看到卡片, 刷新/重启后同样) */
    List<ExecApprovalRequestEntity> findBySessionIdAndStatusOrderByCreatedAtDesc(String sessionId, String status);

    /** 同一会话里同一工具调用只会挂起一次; 重复拦截时复用那一行, 不制造第二张卡片 */
    Optional<ExecApprovalRequestEntity> findFirstBySessionIdAndToolCallIdAndStatus(
            String sessionId, String toolCallId, String status);

    /**
     * 状态机 CAS: 只有当前状态确实是 {@code from} 时才改成 {@code to}。
     * <p>
     * <b>为什么必须是条件更新而不是先查后改</b>: 双击、多实例并发都会同时读到 pending,
     * 先查后改会让两条请求都通过校验 → 同一条命令被执行两次。带上 {@code status = :from}
     * 之后数据库保证只有一个赢家, 输的那条拿到 0 行, 直接告诉用户"已经处理过了"。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ExecApprovalRequestEntity e set e.status = :to, e.decidedAt = :at, e.decidedBy = :by "
            + "where e.id = :id and e.status = :from")
    int compareAndSetStatus(@Param("id") Long id, @Param("from") String from, @Param("to") String to,
                            @Param("at") LocalDateTime at, @Param("by") String by);

    /**
     * 终态落地(consumed / failed), 顺带记失败原因。
     * <p>
     * <b>{@code @Transactional} 不能省</b>: Spring Data 的 {@code @Modifying} 自定义查询不继承
     * {@code SimpleJpaRepository} 的事务, 没有事务时 Hibernate 直接抛
     * {@code TransactionRequiredException}。而调用方 {@code decide()} <b>故意不标</b>
     * {@code @Transactional} —— 它中间要执行一条可能跑几分钟的命令, 把命令塞进事务会长时间占着连接。
     * 所以事务边界放在这两条单语句 update 上。
     */
    @Transactional
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update ExecApprovalRequestEntity e set e.status = :to, e.error = :error "
            + "where e.id = :id and e.status = :from")
    int finish(@Param("id") Long id, @Param("from") String from, @Param("to") String to,
               @Param("error") String error);

    /** 级联清理: 会话删了, 挂起请求留着就成了无主数据 */
    void deleteBySessionId(String sessionId);
}
