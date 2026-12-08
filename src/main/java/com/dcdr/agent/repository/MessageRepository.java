package com.dcdr.agent.repository;

import com.dcdr.agent.entity.MessageEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MessageRepository extends JpaRepository<MessageEntity, Long> {

    List<MessageEntity> findBySessionIdOrderBySeqAsc(String sessionId);

    Optional<MessageEntity> findTopBySessionIdOrderBySeqDesc(String sessionId);

    /**
     * 会话内某角色的最后一条消息（追问建议取"本轮问了什么 / 答了什么"用）。
     * <p><b>为什么按角色单独查、而不是按 seq 取相邻两条</b>：user 与 assistant 之间可能夹
     * {@code role=tool} 的消息，且"重新生成"时不写新的 user 消息 —— 相邻位置与条数都不可信。
     * <p><b>为什么按 seq 而不是 createdAt</b>：同一毫秒落两条会撞（见本接口里撤回方法的注释）。
     */
    Optional<MessageEntity> findFirstBySessionIdAndRoleOrderBySeqDesc(String sessionId, String role);

    /** V3.1 F-48: 按会话内序号精确定位消息(反馈提交时需要读取被评价回答的模型/工具等上下文) */
    Optional<MessageEntity> findBySessionIdAndSeq(String sessionId, int seq);

    /**
     * 按 tool_call id 定位一条工具结果(V4.0 批 2)。
     * <p>命令审批的凭证在下一轮才生效, 旧那条"待确认"结果必须被改写 —— 否则刷新后
     * 卡片会重新出现, 用户以为自己的批准没生效。
     */
    Optional<MessageEntity> findFirstBySessionIdAndToolCallId(String sessionId, String toolCallId);

    void deleteBySessionId(String sessionId);

    /**
     * 撤回(V3.3 F-49): 删除会话内 seq >= 指定值的所有消息。
     * <p>
     * 用 seq 而不是时间戳: 同一次对话里用户消息与助手消息可能落在同一毫秒,
     * 按时间删会把边界消息一起带走。
     */
    void deleteBySessionIdAndSeqGreaterThanEqual(String sessionId, int seq);

    long countBySessionIdAndSeqGreaterThanEqual(String sessionId, int seq);

    long countBySessionId(String sessionId);

    /**
     * 会话内指定角色的消息条数。
     * <p>
     * 用户消息数即「已发生的对话轮次」, 供自动抽取做「每 N 轮」门控。
     * <b>刻意按角色而不是按总数</b>: 助手消息是<b>异步</b>落库的(见 AgentOrchestrator 收尾段),
     * 按总数判定会与这次异步写竞争 —— 明明已经到第 4 轮, 读到的却还是落库前的计数,
     * 于是整段对话都可能错过触发点。而用户消息在阻塞的准备阶段同步落库, 计数是精确的。
     */
    long countBySessionIdAndRole(String sessionId, String role);

    /** 会话最近 N 条消息(按 seq 倒序); 供自动抽取回看"自上次抽取以来的几轮对话" */
    List<MessageEntity> findBySessionIdOrderBySeqDesc(String sessionId, Pageable pageable);

    /**
     * 批量取每个会话最后一条「用户 / 助手」消息，用于会话列表的内容摘要。
     * <p>一条 SQL 取回整页会话，避免侧栏 N 个会话发 N 次查询；工具消息与系统消息不参与摘要。
     */
    @Query("""
            select m from MessageEntity m
            where m.sessionId in :sessionIds
              and m.role in ('user', 'assistant')
              and m.seq = (select max(m2.seq) from MessageEntity m2
                           where m2.sessionId = m.sessionId and m2.role in ('user', 'assistant'))
            """)
    List<MessageEntity> findLatestDialogBySessionIds(@Param("sessionIds") Collection<String> sessionIds);

    /**
     * 会话内 seq &lt;= 指定值的消息条数(V3.4)。
     * <p>摘要的"覆盖了多少条"用它, 而不是拿 seq 除 2 去估 —— 摘要边界可能落在任意一条消息上
     * (工具往返、图片消息的条数都不规则), 估算出来的数字会与实际不符。
     */
    long countBySessionIdAndSeqLessThanEqual(String sessionId, int seq);
}
