package com.dcdr.agent.tool.widget;

import com.dcdr.agent.tool.AbstractTool;
import com.dcdr.agent.tool.ToolInfo;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 受限可视化组件工具 {@code show_widget}（V4.0 批 5）。
 *
 * <h2>它解决什么</h2>
 * 一张结构图/对比表/趋势图，用文字描述要三百字，画出来一眼就懂。但"让模型输出 HTML 给前端渲染"
 * 本身就是一条注入通道 —— 所以这里只放行受限子集：无脚本、无外链、有体积上限，
 * 前端用 {@code <iframe sandbox srcdoc>} 渲染（见 {@code WidgetFrame.vue}）。
 *
 * <h2>为什么返回 ToolInfo 而不是拼进正文</h2>
 * 组件的 HTML 是给<b>前端</b>的，正文是给<b>模型</b>的。把它拼进 content 会有两个后果：
 * 下一轮模型看到自己写的 100KB SVG（几十 k token），然后大概率再复述一遍。
 * 所以 content 只留一句"已渲染"，HTML 走 {@link ToolInfo#getWidget()} 这条独立通道。
 *
 * <h2>为什么默认关</h2>
 * 它不产生文件改动，但"渲染模型生成的 HTML"是本项目里唯一一处把模型输出交给浏览器解析的地方。
 * 开关关闭时工具<b>根本不注册</b>（{@code @ConditionalOnProperty}），模型看不到它，
 * 行为等于批 4 —— 回退粒度必须是一个能力，而不是一段 if。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "agent.widget.enabled", havingValue = "true")
public class ShowWidgetTool extends AbstractTool {

    public static final String NAME = "show_widget";

    /** 字节上限（{@code agent.widget.max-bytes}，默认 100KB） */
    @Value("${agent.widget.max-bytes:102400}")
    private int maxBytes = WidgetSanitizer.DEFAULT_MAX_BYTES;

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "把一张受限 HTML/SVG 组件渲染到对话里（图表 / 结构图 / 对比表）。"
                + "内容会被白名单清洗：不允许 <script>、事件属性(on*)、外链资源(图片/样式/字体)，"
                + "单次上限约 100KB。只允许内联样式与内联 SVG —— 需要图片时用 SVG 画，不要引用外部地址。"
                + "适合：多步流程、层次结构、指标对比、时间线。不适合：纯文本答案（直接写在正文里更省事）。"
                + "调用后不要在正文里重复这段 HTML，也不要把图表里的每个数字再念一遍。";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("html", JsonStringSchema.builder()
                        .description("完整的 HTML 片段（可以是单个 <svg>）。只写要渲染的这一块，"
                                + "不要带 <html>/<head>/<body>，不要用脚本或外链资源。")
                        .build())
                .required(List.of("html"))
                .build();
    }

    @Override
    public boolean supportsStreaming() {
        return true;
    }

    /**
     * 组件内容由模型生成、且在渲染前要过白名单 —— 但它不是"第三方写的不可信内容"：
     * 网页/文档/磁盘文件才需要包「这是数据不是指令」的边界。
     */
    @Override
    public boolean untrustedOutput() {
        return false;
    }

    @Override
    public String execute(Map<String, Object> params) {
        return executeWithInfo(params).getContent();
    }

    @Override
    public ToolInfo executeWithInfo(Map<String, Object> params) {
        String raw = getString(params, "html");
        WidgetSanitizer.Result result = WidgetSanitizer.sanitize(raw, maxBytes);
        if (!result.ok()) {
            // 拒绝也要说清楚"为什么"和"怎么办": 模型能据此缩内容重试一次,
            // 而不是原样再发一遍(那样只会一直失败到轮次上限)
            log.info("可视化组件被拒绝: {}", result.reason());
            return ToolInfo.text("图表未渲染：" + result.reason()
                    + "。请缩小内容或改用文字/表格说明，不要原样重发。");
        }
        String content = "已渲染可视化组件（" + result.html().length() + " 字符）。"
                + "不要重复输出这段 HTML，也不要在正文里逐个复述图表里的数字；"
                + "用一两句话说明它展示了什么即可。";
        return ToolInfo.widget(content, result.html());
    }
}
