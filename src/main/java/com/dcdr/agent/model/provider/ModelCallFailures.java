package com.dcdr.agent.model.provider;

import java.net.SocketTimeoutException;
import java.nio.channels.ClosedByInterruptException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型调用中断/超时的统一判定与日志口径。
 * <p>
 * 各 Provider 原本各写一份 {@code isTimeout}/{@code isInterrupted}, 判定范围和日志文案不一致,
 * 排查时同一类中断在不同模型上会显示成不同原因。这里只做异常链分类, 不改变任何调用行为。
 * <p>
 * 只把<b>类型</b>写进日志: 异常 message 可能带上游 URI 与请求细节, 不适合直接作为原因文案。
 * <p>
 * 唯一的例外是「余额不足」: 这类失败的处置动作(充值是人工操作)决定日志必须带上游原话与
 * {@code request_id}, 否则值班只看到"上游异常", 既不能判断是不是欠费, 也无法向厂商举证。
 * 故 {@link #upstreamBrief} / {@link #upstreamRequestId} 只用于<b>日志取证</b>,
 * 不参与 {@link #reason} 的原因文案。
 */
public final class ModelCallFailures {

    /**
     * 上游"余额不足 / 欠费"的措辞(小写匹配)。
     * <p>各家不同, 但都是同一件事: <b>充值之前重试多少次都不会成功</b>。
     * 记关键字而不是只认 402 —— 402 虽是 OpenAI 兼容网关的通行约定, 实际仍有网关回 400/429
     * 并在 body 里写原因(DashScope 的 {@code Arrearage}、部分国内网关的中文"余额不足")。
     */
    private static final List<String> BALANCE_KEYWORDS = List.of(
            "insufficient_balance", "insufficient balance", "insufficient_quota",
            "arrearage", "in arrears", "credit balance is too low",
            "余额不足", "欠费", "请充值", "payment required");

    /** 上游错误体里的 request_id(JSON 形态) */
    private static final Pattern REQUEST_ID_JSON = Pattern.compile("\"request_id\"\\s*:\\s*\"([^\"]{1,64})\"");
    /** 上游错误体里的 request_id(夹在 message 文本里的形态, 如 {@code Insufficient Balance (request_id: xxx)}) */
    private static final Pattern REQUEST_ID_TEXT = Pattern.compile("request_id\\s*[:=]\\s*([A-Za-z0-9_.\\-]{4,64})");
    /** 上游错误类型/错误码({@code "type"} 或 {@code "code"} 字段) */
    private static final Pattern ERROR_TYPE = Pattern.compile("\"(?:type|code)\"\\s*:\\s*\"([^\"]{1,64})\"");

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
        if (isInsufficientBalance(e)) {
            return "上游账户余额不足";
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

    /**
     * 上游是否因「账户余额不足 / 欠费」拒绝服务。
     * <p>
     * 判定两条线: ① HTTP <b>402</b>(Payment Required) —— OpenAI 兼容网关的通行约定,
     * 框架会把状态码与响应体一起包进 {@code HttpException}; ② 错误体/错误消息里的关键字 ——
     * 同一件事各家措辞不同, 且并非人人遵守 402。
     * <p>
     * <b>为什么值得单独判一次</b>: 它不是瞬时故障。重试、换轮次、熔断半开、换 prompt 都不会成功,
     * 唯一出路是充值; 混在"上游抖动"里时, 值班同学只能靠人肉读异常栈才能看出是欠费。
     */
    public static boolean isInsufficientBalance(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof dev.langchain4j.exception.HttpException http && http.statusCode() == 402) {
                return true;
            }
            if (containsBalanceSignal(t.getMessage())) {
                return true;
            }
            if (t.getCause() == t) {
                break;   // 自引用防护: 个别包装器会把自己设为 cause
            }
        }
        return false;
    }

    /**
     * 上游错误体里的 {@code request_id} (取不到返回 null)。
     * <p>它是与厂商对账 / 提工单时唯一能对上的凭据, 所以既进日志也进用户可见文案。
     */
    public static String upstreamRequestId(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String id = firstGroup(REQUEST_ID_JSON, t.getMessage());
            if (id == null) {
                id = firstGroup(REQUEST_ID_TEXT, t.getMessage());
            }
            if (id != null) {
                return id;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }

    /**
     * 上游错误类型 / 错误码(如 {@code insufficient_balance_error} / {@code Arrearage}), 取不到返回 null。
     * <p>
     * 同一个响应体里可能同时有 {@code "type"} 与 {@code "code"}, 而 {@code "code"} 常常只是通用分类
     * (欠费也被归进 {@code invalid_request_error} —— 4xx 的兜底码)。两处都命中时<b>优先返回带余额语义的那个</b>,
     * 否则日志里只剩一句"参数错误", 值班看不出其实是欠费; 只有通用码时才退回去用它。
     */
    public static String upstreamErrorType(Throwable e) {
        String generic = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            String message = t.getMessage();
            if (message != null && !message.isEmpty()) {
                Matcher m = ERROR_TYPE.matcher(message);
                while (m.find()) {
                    String candidate = m.group(1);
                    if (containsBalanceSignal(candidate)) {
                        return candidate;   // 余额语义的码才是这次要的答案
                    }
                    if (generic == null) {
                        generic = candidate;
                    }
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return generic;
    }

    /**
     * 上游错误原文(单行、截断), 只用于日志取证。
     * <p>取异常链<b>最内层</b>的消息: 框架在外层包的是 {@code InvalidRequestException} 之类的分类名,
     * 真正的 code / message / request_id 在根因(HttpException)的响应体里。
     */
    public static String upstreamBrief(Throwable e, int maxChars) {
        String message = null;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t.getMessage() != null && !t.getMessage().isBlank()) {
                message = t.getMessage();   // 一路往内层走, 最后一次非空即最接近上游原文
            }
            if (t.getCause() == t) {
                break;
            }
        }
        if (message == null) {
            return "-";
        }
        String single = message.replaceAll("\\s+", " ").trim();
        return single.length() <= maxChars ? single : single.substring(0, maxChars) + "…(截断)";
    }

    private static boolean containsBalanceSignal(String message) {
        if (message == null || message.isBlank()) {
            return false;
        }
        // Locale.ROOT: 关键字里有英文, 用默认 Locale 时(土耳其语 i/İ)会匹配不到
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        for (String keyword : BALANCE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static String firstGroup(Pattern pattern, String message) {
        if (message == null || message.isEmpty()) {
            return null;
        }
        Matcher m = pattern.matcher(message);
        return m.find() ? m.group(1) : null;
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
