package com.dcdr.agent.model.provider;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
