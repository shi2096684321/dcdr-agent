package com.dcdr.agent.workspace;

import com.dcdr.agent.agent.memory.ChatMemory;
import com.dcdr.agent.agent.memory.Message;
import com.dcdr.agent.common.exception.BusinessException;
import com.dcdr.agent.dto.ChatChunk;
import com.dcdr.agent.entity.ExecApprovalRequestEntity;
import com.dcdr.agent.entity.WorkspaceEntity;
import com.dcdr.agent.repository.ExecApprovalRequestRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 命令审批 B 形态的状态与恢复(V4.0 批 3)。
 *
 * <h2>它解决什么</h2>
 * A 形态(<see>批 2</see>)要求用户在本轮 SSE 里答复 —— 网关 60s 级断流, 想 5 分钟后再点允许是常态。
 * 这里把"等待确认"从连接里搬到表里: 挂起时本轮主动结束, 用户点允许时从<b>落库的原始参数</b>直接执行,
 * 再把结果作为 tool 消息补进历史并继续生成 —— **不重新问模型"要不要执行"**。
 *
 * <h2>三个必须守住的点</h2>
 * <ol>
 *   <li><b>只执行一次</b>: 状态机 CAS({@code pending → approved/denied → consumed})。
 *       双击 / 多实例并发时, 只有一条请求能把 pending 改掉, 另一条拿到 409。</li>
 *   <li><b>只执行落库的那条命令</b>: 恢复不接受前端传来的命令文本, 并且重算
 *       {@code sha256(命令 + cwd)} 与落库哈希比对 —— 库被改过就拒绝恢复。</li>
 *   <li><b>不重复已执行的工具调用</b>: 挂起发生在<b>执行之前</b>, 且同一轮的所有调用都不执行
 *       (见 {@link #haltIfNeeded})。若先执行一部分再挂起, 恢复时模型无法分辨哪些做过, 必然重跑。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ExecApprovalRequestService {

    public static final String STATUS_PENDING = "pending";
    public static final String STATUS_APPROVED = "approved";
    public static final String STATUS_DENIED = "denied";
    /** 终态: 决定已落地(执行完 / 拒绝完)。库里只留这一条, 不再有第二次消费 */
    public static final String STATUS_CONSUMED = "consumed";
    /** 终态: 用户允许了, 但执行被闸拒绝或执行体报错 */
    public static final String STATUS_FAILED = "failed";

    private static final int MAX_ERROR_CHARS = 1000;

    private final ExecApprovalRequestRepository repository;
    private final ExecApprovalProperties approvalProperties;
    private final WorkspaceProperties workspaceProperties;
    private final WorkspaceContextResolver contextResolver;
    private final WorkspaceService workspaceService;
    private final WorkspaceExecService execService;
    private final ChatMemory memory;
    private final ObjectMapper mapper;

    /**
     * 挂起判定结果。
     *
     * @param toolCallId  哪一次工具调用在等确认(其余调用本轮不执行)
     * @param modelResult 那条调用的工具结果(带待确认标记, 给模型看的)
     * @param items       审批卡片项(带 id, 前端点"允许"时用它定位这一行)
     */
    public record Halt(String toolCallId, String modelResult, List<Map<String, Object>> items) {

        public static Halt none() {
            return new Halt(null, null, List.of());
        }

        public boolean halted() {
            return toolCallId != null;
        }
    }

    /** 待确认项(前端刷新后靠它把卡片画回来) */
    public record PendingView(Long id, String toolCallId, String command, String cwd, String hash,
                              int timeoutSeconds, String createdAt) {
    }

    /**
     * 列表 + 形态。
     * <p>
     * 形态必须随列表一起下发: 前端要在两种答复通道里选一种(发消息 / 调恢复接口)。
     * 让它自己猜会把"该发消息却调了恢复"变成一次 404。
     */
    public record PendingList(String mode, List<PendingView> items) {
    }

    /** 恢复结果: 前端不需要它, 但编排层要靠 toolCallId 确认补写到了哪一条 */
    public record Resumed(String toolCallId, String resultText, boolean allowed) {
    }

    /** 当前审批形态 */
    public ExecApprovalMode mode() {
        return approvalProperties.mode();
    }

    // ======================= 挂起 =======================

    /**
     * 本轮是否要挂起(B 形态); 需要挂起时<b>不执行任何调用</b>并落一条 pending。
     *
     * <p>为什么只登记第一条: MVP 先保证"单条挂起"这条闭环正确 —— 多挂起合并会让"恢复哪一条 /
     * 其余怎么办"变成第二次设计。多条同时待确认时, 其余按"本轮未执行"如实回灌, 用户确认完
     * 第一条后模型会重新发起它们, 各自再走一次审批。
     *
     * <p>为什么用 {@link WorkspaceContextHolder} 而不是参数: 它已经在 {@code executeTools} 的
     * 同线程里注入(会话 → 空间由绑定关系懒解析), 与工具侧判定同源, 不接受模型传空间 ID。
     */
    public Halt haltIfNeeded(List<ChatChunk> calls) {
        if (!mode().isResume() || calls == null || calls.isEmpty()) return Halt.none();

        WorkspaceEntity workspace;
        try {
            workspace = contextResolver.current();
        } catch (Exception e) {
            // 没绑空间 / 空间已删: 让工具原样返回"未选择工作区"的报错, 比在这里挂起更清楚
            return Halt.none();
        }

        boolean deployRequire = workspaceProperties.getExec().isRequireApproval();
        boolean spaceRequire = !Boolean.FALSE.equals(workspace.getExecRequireApproval());
        if (!ExecApprovalGate.requiresApproval(deployRequire, spaceRequire)) return Halt.none();

        for (ChatChunk tc : calls) {
            if (!WorkspaceAccess.EXEC_TOOL_NAME.equals(tc.getTool())) continue;
            Map<String, Object> params = parseArgs(tc.getArgs());
            String command = str(params.get("command"));
            if (command == null || command.isBlank()) continue;

            String hash = ExecApprovalGate.hash(command, workspace.getRootPath());
            // 已批准/已拒绝的走工具自身的既有分支(A 形态路径), 这里不重复挂起
            if (ExecApprovalHolder.approved(hash) || ExecApprovalHolder.denied(hash)) continue;

            int timeoutSeconds = timeoutOf(params);
            ExecApprovalRequestEntity row = persist(workspace, tc.getId(), command.strip(), hash, timeoutSeconds);
            Map<String, Object> item = ExecApprovalGate.payload(command, hash, workspace.getRootPath(), timeoutSeconds);
            // 卡片项带上主键: A 形态靠哈希回传, B 形态靠这一行定位"恢复哪一条"
            item.put("id", row.getId());
            log.info("会话 {} 命令挂起等待确认: id={}, hash={}", row.getSessionId(), row.getId(), hash);
            return new Halt(tc.getId(),
                    ExecApprovalGate.neededResult(command, hash, workspace.getRootPath(), timeoutSeconds),
                    List.of(item));
        }
        return Halt.none();
    }

    private ExecApprovalRequestEntity persist(WorkspaceEntity workspace, String toolCallId, String command,
                                              String hash, int timeoutSeconds) {
        String sessionId = WorkspaceContextHolder.sessionId();
        // 同一会话同一工具调用只挂一次: 重试 / 重复拦截不该多出一张卡片
        Optional<ExecApprovalRequestEntity> existing = repository
                .findFirstBySessionIdAndToolCallIdAndStatus(sessionId, toolCallId, STATUS_PENDING);
        if (existing.isPresent()) return existing.get();

        ExecApprovalRequestEntity e = new ExecApprovalRequestEntity();
        e.setSessionId(sessionId);
        e.setWorkspaceId(workspace.getId());
        e.setToolCallId(toolCallId);
        e.setCommand(clip(command, 2000));
        e.setCwd(workspace.getRootPath());
        e.setCommandHash(hash);
        e.setTimeoutSeconds(timeoutSeconds);
        e.setStatus(STATUS_PENDING);
        e.setCreatedAt(LocalDateTime.now());
        return repository.save(e);
    }

    // ======================= 查询 =======================

    /** 待确认列表; inline 形态下恒为空(批 2 的卡片走 SSE + 消息回放) */
    public PendingList pending(String sessionId) {
        ExecApprovalMode current = mode();
        if (!current.isResume()) return new PendingList(current.name().toLowerCase(), List.of());
        List<PendingView> items = new ArrayList<>();
        for (ExecApprovalRequestEntity e : repository
                .findBySessionIdAndStatusOrderByCreatedAtDesc(sessionId, STATUS_PENDING)) {
            items.add(new PendingView(e.getId(), e.getToolCallId(), e.getCommand(), e.getCwd(),
                    e.getCommandHash(), e.getTimeoutSeconds(), format(e.getCreatedAt())));
        }
        return new PendingList(current.name().toLowerCase(), items);
    }

    // ======================= 恢复 =======================

    /**
     * 用户做出选择并应用结果。
     *
     * <p>顺序是刻意的: <b>先 CAS 再执行</b>。反过来(先执行再改状态)会让并发双击的两条请求
     * 都执行一次, 而 CAS 只有一条能赢 —— 安全边界在执行之前就必须确定下来。
     *
     * @param decision {@code allow} / {@code deny}
     * @return 补写进历史的工具结果文本
     */
    public Resumed decide(String sessionId, Long approvalId, String decision, String userId, boolean admin) {
        boolean allow = parseDecision(decision);
        ExecApprovalRequestEntity row = repository.findByIdAndSessionId(approvalId, sessionId)
                .orElseThrow(() -> new BusinessException(404, "审批请求不存在或不属于该会话"));

        // 防库被改: 恢复只能按"用户当初看到的那条命令"执行
        String recomputed = ExecApprovalGate.hash(row.getCommand(), row.getCwd());
        if (!recomputed.equals(row.getCommandHash())) {
            log.warn("审批记录哈希不一致, 拒绝恢复: id={}, stored={}, recomputed={}",
                    approvalId, row.getCommandHash(), recomputed);
            throw new BusinessException(409, "审批记录与命令原文不一致, 已拒绝恢复; 请让模型重新发起这条命令");
        }

        LocalDateTime now = LocalDateTime.now();
        String target = allow ? STATUS_APPROVED : STATUS_DENIED;
        if (repository.compareAndSetStatus(row.getId(), STATUS_PENDING, target, now, userId) == 0) {
            throw new BusinessException(409, "这条命令已经处理过了（同一次确认只能生效一次）");
        }

        String text;
        try {
            if (allow) {
                text = executeApproved(row, userId, admin);
            } else {
                text = ExecApprovalGate.deniedResult(row.getCommand());
                repository.finish(row.getId(), STATUS_DENIED, STATUS_CONSUMED, null);
            }
        } catch (RuntimeException e) {
            // 执行/授权在"补历史"之前就失败了(如空间被删、库异常)。此时状态已是 FAILED,
            // 但历史里那条结果仍停在「待确认」—— 模型下一轮会以为还在等确认, 而前端待确认列表
            // 已经查不到它(卡片消失), 两边看到的事实不一致。补一条"未执行"结果再抛出。
            safeApplyFailure(sessionId, row.getToolCallId(), e);
            throw e;
        }
        applyToHistory(sessionId, row.getToolCallId(), text);
        return new Resumed(row.getToolCallId(), text, allow);
    }

    /**
     * 失败路径的历史补写。
     * <p>补写本身失败不能掩盖原始错误(那才是用户需要看到的), 所以这里只记日志。
     */
    private void safeApplyFailure(String sessionId, String toolCallId, RuntimeException cause) {
        String reason = cause.getMessage() == null ? "审批处理失败" : cause.getMessage();
        try {
            applyToHistory(sessionId, toolCallId, "【命令未执行】" + reason + "\n"
                    + "这条命令没有执行。请如实告诉用户发生了什么, 不要假设它已经执行。");
        } catch (Exception e) {
            log.warn("审批失败后补写历史失败(session={}, toolCallId={}): {}",
                    sessionId, toolCallId, e.getMessage());
        }
    }

    /**
     * 执行已批准的命令。
     * <p>
     * 必须把凭证放进 {@link ExecApprovalHolder}: 执行体第 3.5 道闸会再校一次凭证(防绕过路径),
     * 这里补上的就是那次校验要的东西 —— 用户刚刚同意过, 凭证真实存在。
     */
    private String executeApproved(ExecApprovalRequestEntity row, String userId, boolean admin) {
        WorkspaceEntity workspace;
        try {
            workspace = workspaceService.requireOwned(row.getWorkspaceId(), userId, admin);
        } catch (BusinessException e) {
            repository.finish(row.getId(), STATUS_APPROVED, STATUS_FAILED, clip(e.getMessage(), MAX_ERROR_CHARS));
            throw e;
        }
        if (!row.getCwd().equals(workspace.getRootPath())) {
            // 空间根被改过: 落库的 cwd 已不是当前执行目录, 哈希校验也就失去意义
            String error = "空间根目录已变更, 无法恢复这条命令";
            repository.finish(row.getId(), STATUS_APPROVED, STATUS_FAILED, error);
            return "【命令未执行】" + error + "。请让模型在当前目录下重新发起。";
        }

        Set<String> approved = new LinkedHashSet<>();
        approved.add(row.getCommandHash());
        WorkspaceContextHolder.set(userId, row.getSessionId());
        ExecApprovalHolder.set(approved, Set.of());
        try {
            // 超时用落库的原始值(用户在卡片上看到的就是它), 不重新解析模型参数
            WorkspaceExecService.ExecResult result = execService.execute(
                    workspace, row.getCommand(), row.getTimeoutSeconds());
            repository.finish(row.getId(), STATUS_APPROVED, STATUS_CONSUMED, null);
            return WorkspaceExecService.renderResult(row.getCommand(), result);
        } catch (BusinessException e) {
            // 闸拒绝 / 超时 / 启动失败都不是"系统故障": 如实回灌, 模型据此收尾
            repository.finish(row.getId(), STATUS_APPROVED, STATUS_FAILED, clip(e.getMessage(), MAX_ERROR_CHARS));
            log.warn("恢复命令被拒绝或失败: id={}, {}", row.getId(), e.getMessage());
            return "【命令未执行】" + e.getMessage()
                    + "\n不要换一种写法重试同一件事; 请向用户说明原因, 或询问接下来怎么办。";
        } catch (Exception e) {
            repository.finish(row.getId(), STATUS_APPROVED, STATUS_FAILED, clip(e.toString(), MAX_ERROR_CHARS));
            log.error("恢复命令失败: id={}", row.getId(), e);
            return "【命令未执行】执行失败: " + e.getMessage()
                    + "\n不要换一种写法重试同一件事; 请向用户说明原因。";
        } finally {
            ExecApprovalHolder.clear();
            WorkspaceContextHolder.clear();
        }
    }

    /**
     * 把结果补写成那条 tool 消息。
     * <p>
     * 优先<b>改写</b>已经落库的"未执行/待确认"结果: 三种状态互斥, 同一事实不该存两处。
     * 找不到才新增一条 —— 只有历史被手工删过才会走到这里, 那时补一条也比让模型看不到结果好。
     */
    private void applyToHistory(String sessionId, String toolCallId, String text) {
        boolean exists;
        try {
            exists = memory.load(sessionId).stream()
                    .anyMatch(m -> "tool".equals(m.getRole()) && toolCallId.equals(m.getToolCallId()));
        } catch (Exception e) {
            log.warn("读取会话历史失败, 直接按新增处理: session={}, {}", sessionId, e.getMessage());
            exists = false;
        }
        try {
            if (exists) {
                memory.updateToolResult(sessionId, toolCallId, text);
            } else {
                Message m = new Message();
                m.setRole("tool");
                m.setToolCallId(toolCallId);
                m.setName(WorkspaceAccess.EXEC_TOOL_NAME);
                m.setContent(text);
                memory.save(sessionId, m);
            }
        } catch (Exception e) {
            // 补写失败 → 模型下一轮看不到结果会重发命令, 那会再挂起一次。必须留日志, 但不能再抛:
            // 命令已经执行完了, 这时候报错会让用户以为没执行
            log.error("补写命令结果失败: session={}, toolCallId={}", sessionId, toolCallId, e);
        }
    }

    // ======================= 内部 =======================

    private static boolean parseDecision(String raw) {
        String v = raw == null ? "" : raw.strip().toLowerCase();
        if ("allow".equals(v)) return true;
        if ("deny".equals(v)) return false;
        throw new BusinessException(400, "decision 只能是 allow 或 deny");
    }

    private Map<String, Object> parseArgs(String args) {
        if (args == null || args.isBlank()) return Map.of();
        try {
            return mapper.readValue(args, Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private int timeoutOf(Map<String, Object> params) {
        Object raw = params.get("timeoutSeconds");
        if (raw instanceof Number n) return n.intValue();
        if (raw instanceof String s) {
            try {
                return Integer.parseInt(s.strip());
            } catch (NumberFormatException ignored) {
                // 落到默认值
            }
        }
        return workspaceProperties.getExec().getTimeoutSeconds();
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static String clip(String text, int max) {
        if (text == null) return null;
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String format(LocalDateTime at) {
        return at == null ? null : at.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
    }
}
