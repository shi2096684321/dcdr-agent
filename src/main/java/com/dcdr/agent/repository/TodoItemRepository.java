package com.dcdr.agent.repository;

import com.dcdr.agent.entity.TodoItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 任务清单仓储(V4.0 批 2)。
 */
@Repository
public interface TodoItemRepository extends JpaRepository<TodoItemEntity, Long> {

    /** 按会话取完整清单, 顺序即展示顺序 */
    List<TodoItemEntity> findBySessionIdOrderByItemOrderAsc(String sessionId);

    /** 覆盖式更新的前半步: 先清掉旧清单 */
    void deleteBySessionId(String sessionId);
}
