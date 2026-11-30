package com.dcdr.agent.model.provider;

import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;

/**
 * 模型调用中断/超时的统一判定与日志口径。
 * <p>
 * 各 Provider 原本各写一份 {@code isTimeout}/{@code isInterrupted}, 判定范围和日志文案不一致,
 * 排查时同一类中断在不同模型上会显示成不同原因。这里只做异常链分类, 不改变任何调用行为。
 * <p>
 * 只把<b>类型</b>写进日志: 异常 message 可能带上游 URI 与请求细节, 不适合直接作为原因文案。
 */
public final class ModelCallFailures {

    private ModelCallFailures() {
    }

    /** 调用被取消/线程被中断(Reactor 取消阻塞调用、应用关闭等) */
    public static boolean isInterrupted(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException
                    || t instanceof ClosedByInterruptException
                    || t instanceof CancellationException) {
                return true;
            }
        }
        // 部分框架只置中断标志、不把 InterruptedException 包进异常链
        return Thread.currentThread().isInterrupted();
    }

    /** 调用超时(框架/Reactor/JDK HTTP 客户端的各种 TimeoutException) */
    public static boolean isTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException
                    || t instanceof dev.langchain4j.exception.TimeoutException
                    || t instanceof java.net.http.HttpTimeoutException
                    || t instanceof SocketTimeoutException) {
                return true;
            }
        }
        return false;
    }

    /**
     * 中断原因(中文一句话)。
     * <p>判定顺序: 超时优先于中断 —— {@link SocketTimeoutException} 也属于
     * {@link java.io.InterruptedIOException} 家族, 先判中断会把它误报成"用户取消"。
     */
    public static String reason(Throwable e) {
        if (isTimeout(e)) {
            return "调用超时";
        }
        if (isInterrupted(e)) {
            return "调用被取消(用户停止/连接断开/应用关闭)";
        }
        Throwable root = rootCause(e);
        if (root == null) {
            return "上游异常(unknown)";
        }
        if (root instanceof java.io.IOException) {
            return "上游连接中断(" + root.getClass().getSimpleName() + ")";
        }
        return "上游异常(" + root.getClass().getSimpleName() + ")";
    }

    /** 根因(只用于分类, 不带 message) */
    private static Throwable rootCause(Throwable e) {
        Throwable root = e;
        while (root != null && root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }
}
