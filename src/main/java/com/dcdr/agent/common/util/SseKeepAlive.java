package com.dcdr.agent.common.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.time.Duration;

/**
 * SSE 空转保活: 在业务流之上叠加周期性注释帧。
 *
 * <p><b>为什么需要</b>: 对话流在模型长时间思考期间可以连续几分钟不吐一个字节, 而链路上
 * 每一跳都可能把"长时间没有字节"当成死连接切掉 ——
 * 浏览器侧是本项目自己的空闲看门狗({@code frontend/src/api/stream.js} 的
 * {@code STREAM_IDLE_TIMEOUT_MS}), 中间侧是 nginx 的 {@code proxy_read_timeout}(默认 60s)、
 * Cloudflare(100s) 这类反代。症状是后端日志里只剩一句
 * "客户端断开 SSE(下游取消订阅)", 而用户什么都没点 —— 排查方向会全跑到"谁取消了",
 * 真实原因却是"根本没有数据在流"。
 *
 * <p><b>为什么发注释帧而不是数据块</b>: {@code ":keep-alive"} 不进任何 chunk 回调 ——
 * 前端解析器只认 {@code data:} 行, 因此不会污染正文、时间线与状态提示, 只起传输层保活作用。
 *
 * <p><b>为什么不能简单 merge 一个 interval</b>: 那样业务流结束(或报错)后心跳还在发,
 * SSE 连接永远不会关闭, 前端发送按钮会卡在"取消"。这里用 {@code takeUntilOther} 让心跳
 * 跟着业务流的终止信号一起停。
 */
@Slf4j
@Component
public class SseKeepAlive {

    /** 心跳间隔(秒)。<=0 表示关闭, 行为回到"没有任何保活"的上一版。 */
    private final long intervalSeconds;

    public SseKeepAlive(@Value("${agent.stream.sse-heartbeat-seconds:15}") long intervalSeconds) {
        this.intervalSeconds = intervalSeconds;
        if (intervalSeconds <= 0) {
            log.info("SSE 心跳已关闭(agent.stream.sse-heartbeat-seconds=0): 长时间无输出的流会被反代/前端看门狗判为空闲");
        }
    }

    /**
     * 给一条 SSE 流叠加心跳。业务流完成 / 取消 / 报错时, 心跳随之停止。
     *
     * @param body 业务流(已映射成 {@link ServerSentEvent})
     */
    public <T> Flux<ServerSentEvent<T>> wrap(Flux<ServerSentEvent<T>> body) {
        if (intervalSeconds <= 0) {
            return body;
        }
        Duration interval = Duration.ofSeconds(intervalSeconds);
        // publish: 让"数据流"与"观测业务流终止"的 takeUntilOther 共用同一次上游订阅,
        // 否则业务流被订阅两次, 一轮对话会真的跑两遍。
        return body.publish(shared -> Flux.merge(
                shared,
                Flux.interval(interval)
                        .map(tick -> ServerSentEvent.<T>builder().comment("keep-alive").build())
                        // onErrorComplete: 业务流报错时由上面的 merge 分支负责传播, 这里只负责停心跳
                        .takeUntilOther(shared.ignoreElements().onErrorComplete())));
    }
}
