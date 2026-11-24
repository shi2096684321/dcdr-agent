package com.dcdr.agent.agent.subagent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 子任务取消通道的单元测试（V4.0 批 4）。
 *
 * <p>守的是"父回合被中断时子任务必须真的停"这条判据里最容易漏的一半：
 * <b>置标志只能挡住"下一轮"</b>，正在跑的模型请求得靠登记进来的句柄 dispose 掉。
 * 两者缺一：只置标志 → 界面上已经停了，那条请求还在跑；只 dispose → 同步执行的文件操作
 * 结束后又会若无其事地发起下一轮。
 */
class SubagentRunTest {

    @Test
    @DisplayName("cancel(): 置标志 + 立刻 dispose 在途请求")
    void cancelDisposesInFlight() {
        SubagentRun run = new SubagentRun("sub_1", "s1");
        AtomicBoolean disposed = new AtomicBoolean(false);
        Disposable handle = () -> disposed.set(true);

        run.track(handle);
        assertFalse(run.isCancelled());

        run.cancel();

        assertTrue(run.isCancelled());
        assertTrue(disposed.get(), "在途请求必须被 cancel, 否则父回合停了它还在跑");
    }

    @Test
    @DisplayName("clearInFlight(): 一轮结束后不再保留句柄, 避免 cancel 去取消已完成的订阅")
    void clearInFlightDropsHandle() {
        SubagentRun run = new SubagentRun("sub_2", "s1");
        AtomicBoolean disposed = new AtomicBoolean(false);

        run.track(() -> disposed.set(true));
        run.clearInFlight();
        run.cancel();

        assertTrue(run.isCancelled(), "标志仍要置上: 下一轮不该再启动");
        assertFalse(disposed.get(), "已完成的订阅不该被再取消一次");
    }

    @Test
    @DisplayName("幂等: 重复 cancel / 没有在途句柄都不报错")
    void cancelIsIdempotent() {
        SubagentRun run = new SubagentRun("sub_3", "s1");
        run.cancel();
        run.cancel();
        run.track(null);
        run.cancel();
        assertTrue(run.isCancelled());
    }
}
