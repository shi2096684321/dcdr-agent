package com.dcdr.agent.tool;

import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 子智能体工具 {@code task}（V4.0 批 4）。
 *
 * <h2>它是什么</h2>
 * 父智能体把一件独立的子任务交给"子智能体"：子智能体在<b>全新上下文</b>里读文件、改文件，
 * 干完只回一份结案报告。中间那些 {@code read} / {@code search} 往返一条都不进父会话历史。
 *
 * <h2>为什么这个类里没有循环</h2>
 * 子任务的工具循环<b>不在这里</b>执行，而是在 {@code AgentOrchestrator} 的工具循环里被特判
 * （见 {@code runSubagentRound}）。理由与 {@code ask_user} 相同：{@code Tool.execute} 是同步的，
 * 塞进 {@code executeTools} 的 for 循环会有三个后果 ——
 * <ol>
 *   <li>用户点"停止"打不断它（同步调用没有取消点）；</li>
 *   <li>一条长任务把 boundedElastic 线程占到跑完；</li>
 *   <li>中间过程无法以 SSE 块的形式反馈给界面。</li>
 * </ol>
 * 所以本类只负责"让模型看见这个工具"（名称 / 描述 / 参数 schema），执行走编排层的异步子链路。
 *
 * <h2>开关</h2>
 * {@code agent.subagent.enabled}（默认 false）。关掉时这个 bean 不存在，工具不注册，
 * 编排层也不会特判 —— 行为等于批 3。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "agent.subagent.enabled", havingValue = "true", matchIfMissing = false)
public class TaskTool extends AbstractTool {

    /**
     * 工具名。
     * <p>不叫 {@code subagent} / {@code Agent}：本仓库 {@code agent} 这个词已经被
     * {@code AgentOrchestrator}、{@code agent} 包、{@code agent_*} 表占满，再加一个只知道"是 agent"
     * 的名字，日志里分不清谁是谁。
     */
    public static final String NAME = "task";

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "把一个独立的子任务交给子智能体执行。子智能体在全新上下文里自己读文件、改文件，"
                + "只回一份结案报告（结论 / 改了哪些文件 / 没做完的部分）。"
                + "适合：需要翻很多文件才能定位的活（例如「搞清楚 X 模块的调用链」「把这 5 个文件的日志格式统一」）。"
                + "不适合：一句话能答的问题；需要执行命令的事（子智能体没有命令能力）；需要用户拍板的事"
                + "（子智能体看不到用户，也不能提问）。"
                + "注意：子智能体看不到本对话，prompt 必须自包含 —— 说清改哪个文件、要达到什么结果、怎么算做完。"
                + "同一回合只会真正启动一个子任务（串行），多个调用请分回合发起。";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("description", JsonStringSchema.builder()
                        .description("3–12 字的短标题，给用户看的（界面上显示为「子任务：xxx」）")
                        .build())
                .addProperty("prompt", JsonStringSchema.builder()
                        .description("完整的任务说明书，必须自包含：改哪个文件、要达到什么结果、怎么验收。"
                                + "子智能体看不到本对话，少一句它就只能猜。")
                        .build())
                .required(List.of("description", "prompt"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    /**
     * 报告由子智能体（同一平台的模型）产出，不是第三方内容 → 不包「外部数据」边界。
     * <p>包了反而有害：父模型读到一段被声明为"不可信数据"的自家报告，会开始质疑自己的子任务结论。
     */
    @Override
    public boolean untrustedOutput() {
        return false;
    }

    /**
     * 只在"非对话回合"的路径上会走到这里（工作流节点、按名直调）。
     * <p>不抛异常、也不假装执行：回一句模型/调用方看得懂的说明。
     * 静默返回空串最糟 —— 调用方会当成"子任务做完了但没什么可说"。
     */
    @Override
    public String execute(Map<String, Object> params) {
        log.info("task 在工作流/直调路径上被调用，未执行（该路径没有可中断的子链路）");
        return "子任务未执行：task 只能由对话编排层在一个回合内派发 —— "
                + "它需要一条可中断、可累加 token 的嵌套工具循环，工作流节点与按名直调都没有这条通道。"
                + "请改用普通工具直接完成这项工作。";
    }
}
