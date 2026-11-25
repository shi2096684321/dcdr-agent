package com.dcdr.agent.agent.interject;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 长任务中途插话的排队盒（V4.0 批 5）。
 *
 * <h2>为什么是"队列 + 轮次边界"，而不是"打断再重发"</h2>
 * 打断再重发会把已经跑完的工具全部重跑一遍：文件被重复写、命令被重复执行、清单从头再来。
 * 用户看到的是一句"它怎么又开始了"，而成本是双份的。这里只做一件事：把用户这句话<b>排队</b>，
 * 父循环在下一次轮次边界（本轮工具执行完、下一轮模型调用之前）取出来插进 history，
 * 模型下一轮自然看到它，已完成的步骤与清单状态一步都不丢。
 *
 * <h2>为什么不能直接往 history 里写</h2>
 * {@code history} 正在被流式链路读（每轮把它整个发给模型）。从 HTTP 线程往里 add，
 * 模型这一轮可能读到"只有半条"的列表 —— 表现为随机丢工具消息或 400。排队的写者是
 * 模型流所在的那条链（轮次边界），唯一的读者也是它，不存在并发读写。
 *
 * <h2>为什么合并成一条</h2>
 * 用户等待时常常连发两三句（"顺便看下 xx""算了先做 yy"）。一轮看到五条碎片，
 * 模型会把它当成五次独立的转向，反而更容易跑偏。按到达顺序合并成一条，语义就是
 * "等待期间用户补充了这些"。
 *
 * <h2>标记为什么写在正文首行</h2>
 * 见 {@link #MARKER}：它必须是 user 消息的一部分，而不是另起一条 system —— 中段 system
 * 会被 {@code MessageNormalizer} 折进前一条 user 并加上"由系统注入，不是用户输入"的包裹，
 * 那恰好把"这是用户说的"说反了。前端用同一个前缀识别并剥离展示。
 *
 * <p><b>线程模型</b>：入队来自 HTTP 线程，出队来自模型链路，两者不在同一线程 ——
 * 所以底层用 {@link ConcurrentLinkedQueue}；"合并"只发生在出队那一刻（单线程内），不需要加锁。
 */
public class InterjectionQueue {

    /**
     * 插话标记（正文首行）。前端 {@code frontend/src/utils/interject.js} 用同一个字面前缀识别，
     * 改这里必须同步改那边 —— 否则界面上会多出一行"系统话术"。
     */
    public static final String MARKER =
            "[等待期间补充·任务仍在进行，请并入当前任务继续，不要重新开始]";

    /** 单条插话字符上限（超出直接拒绝，由接口层返回 400，不静默截断） */
    public static final int MAX_ENTRY_CHARS = 2000;

    /**
     * 队列条数上限。到顶后丢弃<b>最新</b>一条并返回 false，让接口层如实回"没排上"。
     * 丢弃最新的而不是最旧的：先说的话才是用户在等待期间真正想补充的。
     */
    public static final int MAX_ENTRIES = 10;

    /**
     * 合并后正文上限（含标记）。超出的部分截断并留一句提示 ——
     * 插话是"补一句"，不是"再发一篇需求"，无限长会挤掉本轮的工具结果。
     */
    public static final int MAX_MERGED_CHARS = 4000;

    private final Queue<String> pending = new ConcurrentLinkedQueue<>();

    /**
     * 入队。
     *
     * @return false 表示没排上（空白内容 / 超出条数上限），调用方据此如实反馈，不假装成功
     */
    public boolean offer(String raw) {
        if (raw == null) {
            return false;
        }
        String text = raw.trim();
        if (text.isEmpty()) {
            return false;
        }
        if (text.length() > MAX_ENTRY_CHARS) {
            text = text.substring(0, MAX_ENTRY_CHARS) + "…（内容过长已截断）";
        }
        if (pending.size() >= MAX_ENTRIES) {
            return false;
        }
        return pending.offer(text);
    }

    public boolean isEmpty() {
        return pending.isEmpty();
    }

    public int size() {
        return pending.size();
    }

    /**
     * 取出并合并全部待并入的插话（会清空队列）。
     *
     * @return 带标记的正文；队列为空返回 {@code null}（调用方据此"什么都不做"）
     */
    public String drainMarked() {
        List<String> texts = new ArrayList<>();
        String one;
        // poll 到空为止: 只取一次 size 再循环的话，边取边进的新插话会被漏到下一轮
        while ((one = pending.poll()) != null) {
            texts.add(one);
        }
        if (texts.isEmpty()) {
            return null;
        }
        return mark(String.join("\n\n", texts));
    }

    /** 回合结束（完成 / 中断 / 断开）时丢弃残留 —— 残留会让下一个问题莫名多出一段用户发言 */
    public void clear() {
        pending.clear();
    }

    /** 加标记并夹到上限；纯函数，便于单测直接断言形状 */
    static String mark(String merged) {
        String body = merged.length() > MAX_MERGED_CHARS
                ? merged.substring(0, MAX_MERGED_CHARS) + "…（补充内容过长已截断）"
                : merged;
        return MARKER + "\n" + body;
    }
}
