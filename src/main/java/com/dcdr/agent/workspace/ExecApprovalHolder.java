package com.dcdr.agent.workspace;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * 本轮工具执行的命令审批凭证(V4.0 批 2)。
 * <p>
 * 与 {@code WorkspaceContextHolder} 同一模式: 工具接口 {@code execute(params)} 只有模型给的参数,
 * 而"用户批过哪几条命令"必须由编排层注入。线程模型也相同 —— 工具在 boundedElastic 上同步执行,
 * 注入与读取同线程; 由编排层在 {@code finally} 里 clear, 防止线程池复用导致批准泄漏到下一轮。
 * <p>
 * <b>为什么批准集是"取走即失效"</b>: 一次批准只应对应一次执行。若只判存在不消费,
 * 模型下一轮可以拿同一份批准再跑一次同一条命令 —— 用户点的是"允许这一条", 不是"以后都允许"。
 */
public final class ExecApprovalHolder {

    /** 本轮请求里用户批准的哈希(会被 {@link #consume} 逐个取走) */
    private static final ThreadLocal<Set<String>> APPROVED = new ThreadLocal<>();

    /** 本轮请求里用户拒绝过的哈希(不消费: 同一命令再发一次直接拒绝) */
    private static final ThreadLocal<Set<String>> DENIED = new ThreadLocal<>();

    /**
     * 注入本轮凭证。
     * <p>
     * <b>刻意不复制集合</b>: 一次请求会经过多轮工具调用, 每轮都会重新 set。若每轮复制一份,
     * 第 1 轮消费掉的批准会在第 2 轮"复活"—— 同一份批准被执行两次, 而用户只点过一次。
     * 所以这里持有调用方那份可变集合的引用, {@link #consume} 的删除对后续轮次可见。
     */
    public static void set(Set<String> approved, Set<String> denied) {
        APPROVED.set(approved == null ? new HashSet<>() : approved);
        DENIED.set(denied == null ? Collections.emptySet() : denied);
    }

    /** 该哈希是否已被用户批准(不消费; 真正执行前用 {@link #consume}) */
    public static boolean approved(String hash) {
        Set<String> set = APPROVED.get();
        return hash != null && set != null && set.contains(hash);
    }

    /** 取走一份批准: 同一凭证不会被第二次执行使用 */
    public static boolean consume(String hash) {
        Set<String> set = APPROVED.get();
        return hash != null && set != null && set.remove(hash);
    }

    public static boolean denied(String hash) {
        Set<String> set = DENIED.get();
        return hash != null && set != null && set.contains(hash);
    }

    public static void clear() {
        APPROVED.remove();
        DENIED.remove();
    }

    private ExecApprovalHolder() {
    }
}
