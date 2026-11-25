package com.dcdr.agent.tool.widget;

import com.dcdr.agent.tool.ToolInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * show_widget 的返回形状（V4.0 批 5）。
 * <p>
 * 关键点是"两条通道": 组件 HTML 只走 {@link ToolInfo#getWidget()} 给前端,
 * content 只留一句给模型。写反了(把 HTML 塞进 content)下一轮模型就会把它当上下文重读一遍。
 */
class ShowWidgetToolTest {

    @Test
    @DisplayName("正常组件: content 只说已渲染, HTML 走独立通道")
    void returnsWidgetOnSeparateChannel() {
        ShowWidgetTool tool = new ShowWidgetTool();
        String svg = "<svg viewBox=\"0 0 10 10\"><rect x=\"1\" y=\"1\" width=\"5\" height=\"5\"/></svg>";

        ToolInfo info = tool.executeWithInfo(Map.of("html", svg));

        assertNotNull(info.getWidget());
        assertTrue(info.getWidget().contains("<svg"));
        assertTrue(info.getContent().contains("已渲染"));
        assertFalse(info.getContent().contains("<svg"),
                "HTML 不能进 content: 它会随工具结果回灌模型, 下一轮白烧几 k token");
    }

    @Test
    @DisplayName("超限: 不给组件, 给模型一句能照着改的话")
    void rejectsOversizeWithoutWidget() {
        ShowWidgetTool tool = new ShowWidgetTool();
        String huge = "<div>" + "x".repeat(WidgetSanitizer.DEFAULT_MAX_BYTES + 10) + "</div>";

        ToolInfo info = tool.executeWithInfo(Map.of("html", huge));

        assertNull(info.getWidget());
        assertTrue(info.getContent().contains("图表未渲染"));
        assertTrue(info.getContent().contains("不要原样重发"),
                "要让模型换一种做法, 否则它会一直重试到轮次上限");
    }

    @Test
    @DisplayName("被清洗空: 同样不渲染")
    void rejectsWhenSanitizedEmpty() {
        ShowWidgetTool tool = new ShowWidgetTool();
        ToolInfo info = tool.executeWithInfo(Map.of("html", "<script>alert(1)</script>"));
        assertNull(info.getWidget());
        assertTrue(info.getContent().contains("图表未渲染"));
    }

    @Test
    @DisplayName("纯文本 execute(非流式路径)也只返回短文案")
    void plainExecuteStaysShort() {
        ShowWidgetTool tool = new ShowWidgetTool();
        String out = tool.execute(Map.of("html", "<div>一句话</div>"));
        assertFalse(out.contains("<div>"));
    }

    @Test
    @DisplayName("默认关: 开关名与缺省值钉在注解上(关掉 = 工具不注册 = 行为等于批 4)")
    void registrationGatedBySwitch() {
        ConditionalOnProperty cond = ShowWidgetTool.class.getAnnotation(ConditionalOnProperty.class);
        assertNotNull(cond, "没有条件注解的话, 这个工具会在所有部署里被注册并暴露给模型");
        assertEquals("agent.widget.enabled", cond.name()[0]);
        assertEquals("true", cond.havingValue());
        assertFalse(cond.matchIfMissing(), "默认必须是关: 没写配置就不注册");
    }
}
