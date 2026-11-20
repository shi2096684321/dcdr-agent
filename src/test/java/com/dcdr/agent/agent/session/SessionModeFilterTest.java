package com.dcdr.agent.agent.session;

import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.dto.SessionDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V4.0 会话用途(chat / agent): 创建时确定, 列表可按用途分开查。
 *
 * <p>这组断言守的是接口契约, 而不是内部实现:
 * <ul>
 *   <li>创建时显式传 agent 就落 agent, 不传按 chat(收窄的一侧);</li>
 *   <li>{@code mode=chat} 只出对话会话, {@code mode=agent} 只出工作会话;</li>
 *   <li>不传 mode 时不过滤 —— 存量工作会话被回填成 agent 后,
 *       不传 mode 的旧客户端的列表内容不能凭空少掉一条。</li>
 * </ul>
 *
 * <p>用 H2 内存库跑(profile: test), 每个用例在事务里回滚。
 * 与 {@link SessionModeTest} 的分工: 那边只验 DTO 映射(纯单元), 这里验落库与查询(需要容器)。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SessionModeFilterTest {

    @Autowired
    private SessionManager sessionManager;

    /** 每个用例用独立 userId 隔离数据, 避免与同上下文里其他测试留下的会话相互干扰 */
    private String newUser() {
        return "u-mode-" + System.nanoTime();
    }

    @Test
    @DisplayName("创建: 显式传 agent 落 agent, 不传按 chat")
    void createSessionHonoursMode() {
        String uid = newUser();

        SessionDTO agent = sessionManager.createSession("改好这个脚本", null, uid,
                SessionSource.USER.code(), null, SessionMode.AGENT);
        SessionDTO chat = sessionManager.createSession("帮我解释一下这个报错", null, uid);

        assertEquals(SessionMode.AGENT.code(), agent.getMode());
        assertEquals(SessionMode.CHAT.code(), chat.getMode());
        // 落库后再读一遍: DTO 上的值可能是内存对象回填的, 要确认真的存进了 sessions.mode
        assertEquals(SessionMode.AGENT.code(), sessionManager.getSession(agent.getId()).getMode());
    }

    @Test
    @DisplayName("列表: mode 只出对应用途, 不传则两种都出")
    void listFiltersByMode() {
        String uid = newUser();
        sessionManager.createSession("聊天 A", null, uid);
        sessionManager.createSession("干活 A", null, uid,
                SessionSource.USER.code(), null, SessionMode.AGENT);
        sessionManager.createSession("聊天 B", null, uid);
        sessionManager.createSession("干活 B", null, uid,
                SessionSource.USER.code(), null, SessionMode.AGENT);

        List<String> sources = SessionSource.parseFilter(null);

        Set<String> chatTitles = titles(sessionManager.listSessions(uid, false, sources,
                SessionMode.parseFilter(SessionMode.CHAT.code())));
        Set<String> agentTitles = titles(sessionManager.listSessions(uid, false, sources,
                SessionMode.parseFilter(SessionMode.AGENT.code())));
        Set<String> allTitles = titles(sessionManager.listSessions(uid, false, sources,
                SessionMode.parseFilter(null)));

        assertEquals(Set.of("聊天 A", "聊天 B"), chatTitles);
        assertEquals(Set.of("干活 A", "干活 B"), agentTitles);
        assertEquals(4, allTitles.size(), "不传 mode 必须不过滤, 否则回填后的存量工作会话会从旧客户端里消失");
    }

    @Test
    @DisplayName("解析: 缺省按对话, 大写也认, 非法值 400")
    void parseMode() {
        assertEquals(SessionMode.CHAT, SessionMode.of(null));
        assertEquals(SessionMode.CHAT, SessionMode.of("  "));
        assertEquals(SessionMode.AGENT, SessionMode.of("AGENT"));
        assertEquals(SessionMode.CHAT, SessionMode.of("chat"));

        BusinessException e = assertThrows(BusinessException.class, () -> SessionMode.of("work"));
        assertEquals(400, e.getCode(), "非法用途不静默降级 —— 否则会表现为「选了工作模式却建出对话会话」");
    }

    @Test
    @DisplayName("解析: 列表默认不过滤, 与来源筛选默认 user 的取向相反")
    void parseFilterDefaultsToAllModes() {
        assertEquals(SessionMode.allCodes(), SessionMode.parseFilter(null));
        assertEquals(List.of(SessionMode.AGENT.code()), SessionMode.parseFilter("agent"));
        assertThrows(BusinessException.class, () -> SessionMode.parseFilter("plan"));
    }

    @Test
    @DisplayName("兼容: 定时任务 / 工作流会话建成 agent, 不会混进对话列表")
    void autoSessionsAreAgent() {
        String uid = newUser();
        sessionManager.createSession("定时任务 · 早报", null, uid,
                SessionSource.SCHEDULE.code(), "sched_mode", SessionMode.AGENT);

        List<SessionDTO> chatList = sessionManager.listSessions(uid, false,
                SessionSource.parseFilter(null), SessionMode.parseFilter(SessionMode.CHAT.code()));

        assertTrue(chatList.isEmpty(), "自动执行会话是工作会话, 不该出现在对话列表里");
    }

    private static Set<String> titles(List<SessionDTO> list) {
        return list.stream().map(SessionDTO::getTitle).collect(Collectors.toSet());
    }
}
