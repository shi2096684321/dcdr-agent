package com.dcdr.agent.model.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 中断原因的统一判定。
 * <p>
 * 重点是 {@link SocketTimeoutException}：它同时属于 {@code InterruptedIOException} 家族,
 * 判定顺序写反会把它报成"用户取消", 排查时会往错误方向找。
 */
class ModelCallFailuresTest {

    @Test
    @DisplayName("InterruptedException: 识别为取消, 原因不含异常 message")
    void detectsInterrupt() {
        RuntimeException wrapped = new RuntimeException(new InterruptedException("sleep interrupted"));
        assertTrue(ModelCallFailures.isInterrupted(wrapped));
        assertFalse(ModelCallFailures.isTimeout(wrapped));
        assertTrue(ModelCallFailures.reason(wrapped).contains("调用被取消"));
    }

    @Test
    @DisplayName("超时: 包装在 cause 链里也能识别")
    void detectsTimeout() {
        RuntimeException wrapped = new RuntimeException("block timeout", new TimeoutException("timeout"));
        assertTrue(ModelCallFailures.isTimeout(wrapped));
        assertEquals("调用超时", ModelCallFailures.reason(wrapped));
    }

    @Test
    @DisplayName("SocketTimeoutException 是超时, 不是用户取消")
    void socketTimeoutIsNotInterrupt() {
        SocketTimeoutException e = new SocketTimeoutException("Read timed out");
        assertTrue(ModelCallFailures.isTimeout(e));
        assertFalse(ModelCallFailures.isInterrupted(e));
        assertEquals("调用超时", ModelCallFailures.reason(e));
    }

    @Test
    @DisplayName("IOException: 归为上游连接中断")
    void ioExceptionIsConnectionBroken() {
        RuntimeException e = new RuntimeException(new IOException("closed"));
        assertTrue(ModelCallFailures.reason(e).startsWith("上游连接中断"));
    }

    @Test
    @DisplayName("普通异常: 归为上游异常, 只带根因类型")
    void otherExceptionIsUpstreamError() {
        assertEquals("上游异常(IllegalStateException)", ModelCallFailures.reason(new IllegalStateException("bad")));
    }

    @Test
    @DisplayName("余额不足: 402 + 错误体可识别, 并取出 request_id 与错误类型")
    void detectsInsufficientBalanceByStatus() {
        String body = "{\"error\":{\"message\":\"Insufficient Balance (request_id: d0595ebb-d057-4e7a-af1d-040bed3d8585)\","
                + "\"type\":\"insufficient_balance_error\",\"param\":null}}";
        RuntimeException wrapped = new RuntimeException("stream failed",
                new dev.langchain4j.exception.HttpException(402, body));

        assertTrue(ModelCallFailures.isInsufficientBalance(wrapped));
        assertEquals("上游账户余额不足", ModelCallFailures.reason(wrapped));
        assertEquals("d0595ebb-d057-4e7a-af1d-040bed3d8585", ModelCallFailures.upstreamRequestId(wrapped));
        assertEquals("insufficient_balance_error", ModelCallFailures.upstreamErrorType(wrapped));
        assertTrue(ModelCallFailures.upstreamBrief(wrapped, 500).contains("Insufficient Balance"));
    }

    @Test
    @DisplayName("余额不足: 非 402 时按错误体关键字识别(各家措辞不同)")
    void detectsInsufficientBalanceByBody() {
        RuntimeException e = new RuntimeException(
                "{\"code\":\"Arrearage\",\"message\":\"账户欠费, 请充值后再试\",\"request_id\":\"abc123def\"}");

        assertTrue(ModelCallFailures.isInsufficientBalance(e));
        assertEquals("Arrearage", ModelCallFailures.upstreamErrorType(e));
        assertEquals("abc123def", ModelCallFailures.upstreamRequestId(e));
    }

    @Test
    @DisplayName("余额不足: code 只是通用的 invalid_request_error 时, 仍按 message 判出欠费")
    void balanceDetectedWhenCodeIsGeneric() {
        String body = "{\"code\":\"invalid_request_error\","
                + "\"message\":\"Insufficient Balance (request_id: d0595ebb-d057-4e7a-af1d-040bed3d8585)\"}";
        RuntimeException e = new RuntimeException(new dev.langchain4j.exception.HttpException(400, body));

        // 判定的主依据是 message 与 402, 不看 code —— 欠费被归进 4xx 兜底码是常态
        assertTrue(ModelCallFailures.isInsufficientBalance(e));
        assertEquals("d0595ebb-d057-4e7a-af1d-040bed3d8585", ModelCallFailures.upstreamRequestId(e));
        assertEquals("invalid_request_error", ModelCallFailures.upstreamErrorType(e));
    }

    @Test
    @DisplayName("错误码: code 是通用码、type 是余额语义时, 优先取余额语义那个")
    void prefersBalanceSpecificErrorType() {
        String body = "{\"code\":\"invalid_request_error\",\"type\":\"insufficient_balance_error\","
                + "\"message\":\"Insufficient Balance (request_id: abc123def456)\"}";
        RuntimeException e = new RuntimeException(new dev.langchain4j.exception.HttpException(400, body));

        assertEquals("insufficient_balance_error", ModelCallFailures.upstreamErrorType(e));
    }

    @Test
    @DisplayName("普通 400: 不能误判成余额不足")
    void plainBadRequestIsNotBalance() {
        RuntimeException e = new RuntimeException("call failed", new dev.langchain4j.exception.HttpException(400,
                "{\"error\":{\"message\":\"model not found\",\"type\":\"invalid_request_error\"}}"));

        assertFalse(ModelCallFailures.isInsufficientBalance(e));
        assertNull(ModelCallFailures.upstreamRequestId(e));
        assertEquals("上游异常(HttpException)", ModelCallFailures.reason(e));
        assertEquals("-", ModelCallFailures.upstreamBrief(new IllegalStateException(), 500));
    }
}
