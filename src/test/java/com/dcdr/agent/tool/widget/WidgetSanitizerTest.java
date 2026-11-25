package com.dcdr.agent.tool.widget;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可视化组件白名单清洗（V4.0 批 5）。
 * <p>
 * 这里的用例都是"必须被拒/被剥掉"的东西，而不是"能不能画"：清洗器的价值在于它挡住了什么。
 * 与前端 {@code frontend/src/utils/widget.test.js} 是同一组口径（两层清洗，后端为准）。
 */
class WidgetSanitizerTest {

    @Test
    @DisplayName("脚本块: 连内容一起删, 不留 alert")
    void stripsScriptBlock() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(
                "<div>营收</div><script>alert(document.cookie)</script>");
        assertTrue(r.ok());
        assertFalse(r.html().contains("script"), "标签与内容都必须消失");
        assertFalse(r.html().contains("alert"), "脚本正文也不能当文本留下");
        assertTrue(r.html().contains("营收"));
    }

    @Test
    @DisplayName("事件属性: on* 一律剥掉")
    void stripsInlineEventHandlers() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(
                "<div onclick=\"steal()\" onmouseover=\"x()\">安全内容</div>");
        assertTrue(r.ok());
        assertFalse(r.html().toLowerCase().contains("onclick"));
        assertFalse(r.html().toLowerCase().contains("onmouseover"));
        assertTrue(r.html().contains("安全内容"));
    }

    @Test
    @DisplayName("外链资源: img 标签整个不在白名单里(a 的 href 也只剩锚点)")
    void dropsExternalResources() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(
                "<div><img src=\"https://attacker.example/beacon.gif\">"
                        + "<a href=\"https://attacker.example\">点我</a>"
                        + "<a href=\"#sec\">图例</a></div>");
        assertTrue(r.ok());
        assertFalse(r.html().contains("<img"), "img 可加载外链, 不在白名单里");
        assertFalse(r.html().contains("attacker.example"), "外链地址不能出现在输出里");
        assertTrue(r.html().contains("href=\"#sec\""), "文档内锚点无害, 允许保留");
        assertTrue(r.html().contains("点我"));
    }

    @Test
    @DisplayName("style: url() 会发起外链请求, 整个 style 属性剥掉")
    void dropsCssUrl() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(
                "<div style=\"background:url(https://attacker.example/x.png)\">图表</div>"
                        + "<div style=\"color:#333;font-size:12px\">说明</div>");
        assertTrue(r.ok());
        assertFalse(r.html().contains("url("));
        assertFalse(r.html().contains("attacker.example"));
        assertTrue(r.html().contains("color:#333"), "纯样式要保留, 否则图表样式全丢");
    }

    @Test
    @DisplayName("超过体积上限: 直接拒, 不截断(半个图比没有更误导)")
    void rejectsOversize() {
        String huge = "<div>" + "x".repeat(200) + "</div>";
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(huge, 100);
        assertFalse(r.ok());
        assertNotNull(r.reason());
        assertTrue(r.reason().contains("超过上限"));
    }

    @Test
    @DisplayName("清洗后什么都不剩: 拒绝, 并给出能回给模型的原因")
    void rejectsWhenNothingLeft() {
        assertFalse(WidgetSanitizer.sanitize(null).ok());
        assertFalse(WidgetSanitizer.sanitize("   ").ok());
        WidgetSanitizer.Result onlyScript = WidgetSanitizer.sanitize("<script>draw()</script>");
        assertFalse(onlyScript.ok(), "只剩脚本等于没有内容, 不能让前端画一张空白卡片");
        assertTrue(onlyScript.reason().contains("清空"));
    }

    @Test
    @DisplayName("SVG: 保留图形元素与大小写敏感属性(viewBox)")
    void keepsSvgCaseSensitiveAttributes() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize(
                "<svg viewBox=\"0 0 100 100\" width=\"100\" height=\"100\">"
                        + "<rect x=\"10\" y=\"10\" width=\"40\" height=\"40\" fill=\"#4a9eff\"/>"
                        + "<path d=\"M0 0 L50 50\"/></svg>");
        assertTrue(r.ok());
        assertTrue(r.html().contains("viewBox"), "属性名必须保持原样, 否则 SVG 直接不画");
        assertTrue(r.html().contains("<rect"));
        assertTrue(r.html().contains("<path"));
    }

    @Test
    @DisplayName("未知标签: 去掉标签但保留文本(不吞内容)")
    void dropsUnknownTagKeepsText() {
        WidgetSanitizer.Result r = WidgetSanitizer.sanitize("<marquee>滚动文字</marquee>");
        assertTrue(r.ok());
        assertFalse(r.html().contains("marquee"));
        assertTrue(r.html().contains("滚动文字"));
    }
}
