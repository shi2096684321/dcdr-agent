package com.dcdr.agent.tool.widget;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 受限可视化组件的白名单清洗（V4.0 批 5）。
 *
 * <h2>这一层到底在防什么</h2>
 * 组件内容是<b>模型生成的 HTML/SVG</b>，而模型可能是被提示注入的。前端用
 * {@code <iframe sandbox srcdoc>} 渲染（不给 {@code allow-scripts} / {@code allow-same-origin}），
 * 已经挡住了"脚本执行"和"读父页面"。这里挡的是 sandbox <b>挡不住</b>的那一类：
 * <ul>
 *   <li><b>外链资源</b>：{@code <img src="https://attacker/x">} 不会执行脚本，但会把用户的
 *       IP、打开时间、Referer 送到第三方 —— sandbox 不会阻止浏览器去加载一张图。
 *       所以 {@code src/href} 只认文档内锚点与内联 {@code data:image/*}。</li>
 *   <li><b>{@code <style>} 里的 {@code url()}</b>：同理，且 CSS 外链更难被发现，整块删掉。</li>
 *   <li><b>体积</b>：组件内容会随 {@code tool_calls.arguments} 落库并参与上下文，100KB 是上限。</li>
 * </ul>
 *
 * <h2>为什么自己写而不是用 jsoup 的 Safelist</h2>
 * jsoup 的清理器会把标签与属性名统一小写，SVG 的 {@code viewBox} 变成 {@code viewbox} 后
 * 图形直接不画 —— 一个"安全但什么都不显示"的清理器等于没做。这里按白名单逐标签重建，
 * 属性名保持原样（只把比较时用的键转小写）。
 *
 * <h2>为什么前端还要再洗一遍</h2>
 * 这一层是<b>权威</b>（下发给前端、落库、刷新回放三者共用同一份干净内容），但它不是唯一入口：
 * 刷新后前端从 {@code toolInvocations.arguments} 重建组件，那条路径不经过这里。
 * 见 {@code frontend/src/utils/widget.js}。
 *
 * <p>纯函数，不依赖 Spring / 不碰 IO —— 单测直接断言输入输出。
 */
public final class WidgetSanitizer {

    /** 默认字节上限（100KB）。够画一张几十节点的 SVG/表格；再大就不是"图表"了 */
    public static final int DEFAULT_MAX_BYTES = 102_400;

    /**
     * 清洗结果。
     *
     * @param ok     false 表示拒绝渲染（前端显示"图表无法渲染"，同时把 reason 回给模型让它改）
     * @param html   清洗后的 HTML（ok=true 时才有值）
     * @param reason 拒绝原因（给模型的一句话，不带技术细节）
     */
    public record Result(boolean ok, String html, String reason) {
        static Result reject(String reason) {
            return new Result(false, null, reason);
        }

        static Result ok(String html) {
            return new Result(true, html, null);
        }
    }

    /** 允许的标签：排版 + 表格 + SVG 绘图元素。刻意不含 img/video/iframe/form/meta/link/base */
    private static final Set<String> TAGS = Set.of(
            "a", "abbr", "article", "b", "blockquote", "br", "caption", "code", "dd", "div", "dl", "dt",
            "em", "figcaption", "figure", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr",
            "i", "label", "li", "mark", "ol", "p", "pre", "s", "section", "small", "span", "strong",
            "sub", "sup", "table", "tbody", "td", "tfoot", "th", "thead", "time", "tr", "u", "ul",
            // SVG
            "circle", "clippath", "defs", "desc", "ellipse", "g", "line", "lineargradient", "mask",
            "path", "pattern", "polygon", "polyline", "radialgradient", "rect", "stop", "svg", "symbol",
            "text", "title", "tspan", "use");

    /** 允许的属性（键一律小写比较，写回文档时保留模型原来的大小写，见类注释） */
    private static final Set<String> ATTRS = Set.of(
            "align", "class", "title", "role", "style", "width", "height", "lang", "colspan",
            "rowspan", "aria-label", "aria-hidden", "xmlns", "href", "src", "xlink:href",
            // SVG 几何与样式
            "viewbox", "preserveaspectratio", "d", "points", "x", "y", "x1", "y1", "x2", "y2",
            "cx", "cy", "r", "rx", "ry", "fx", "fy", "dx", "dy", "refx", "refy", "transform",
            "fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-opacity",
            "stroke-linecap", "stroke-linejoin", "stroke-dasharray", "stroke-dashoffset",
            "stroke-miterlimit", "opacity", "clip-path", "clip-rule", "mask", "marker-start",
            "marker-mid", "marker-end", "font-family", "font-size", "font-weight", "text-anchor",
            "dominant-baseline", "offset", "stop-color", "stop-opacity", "gradientunits",
            "gradienttransform", "patternunits", "spreadmethod", "textlength", "lengthadjust");

    /** 整块删除（含内容）：这些标签里的东西删掉才安全，留下文本也没有意义 */
    private static final Pattern DANGEROUS_BLOCK = Pattern.compile(
            "(?is)<(script|style|iframe|object|embed|template|noscript|form|frameset|applet)\\b[^>]*>.*?</\\1\\s*>");

    /** 落单的危险标签（没有闭合标签的情况）：单独删标签本身，内容按普通文本处理 */
    private static final Pattern DANGEROUS_TAG = Pattern.compile(
            "(?is)</?(script|style|iframe|object|embed|template|noscript|form|meta|link|base|frameset|applet)\\b[^>]*>");

    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");

    /** 标签token（含属性区、自闭合斜杠），属性区允许引号内出现 {@code >} */
    private static final Pattern TAG = Pattern.compile(
            "<(/?)([a-zA-Z][a-zA-Z0-9:_-]*)((?:\"[^\"]*\"|'[^']*'|[^>\"'])*)(/?)>", Pattern.DOTALL);

    private static final Pattern ATTR = Pattern.compile(
            "([a-zA-Z_:][-a-zA-Z0-9_:.]*)(?:\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'`=<>]+)))?");

    /** 有它就算"有内容"：纯 SVG 图形本来就没有文字 */
    private static final Pattern DRAWING = Pattern.compile(
            "(?is)<(svg|path|rect|circle|ellipse|line|polyline|polygon|table|canvas)\\b");

    private WidgetSanitizer() {
    }

    public static Result sanitize(String raw) {
        return sanitize(raw, DEFAULT_MAX_BYTES);
    }

    /**
     * @param raw      模型给的原始 HTML/SVG
     * @param maxBytes 字节上限（按 UTF-8 计）；<=0 时退回 {@link #DEFAULT_MAX_BYTES}
     */
    public static Result sanitize(String raw, int maxBytes) {
        if (raw == null || raw.isBlank()) {
            return Result.reject("组件内容为空");
        }
        int limit = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        int bytes = raw.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > limit) {
            // 超限直接拒: 截断一半的 SVG 只会画出半个图, 而"看起来画了"比"没画"更容易误导人
            return Result.reject("组件体积 " + (bytes / 1024) + "KB 超过上限 " + (limit / 1024) + "KB");
        }

        String html = COMMENT.matcher(raw).replaceAll("");
        html = DANGEROUS_BLOCK.matcher(html).replaceAll("");
        html = DANGEROUS_TAG.matcher(html).replaceAll("");
        html = TAG.matcher(html).replaceAll(m -> rebuildTag(m.group(1), m.group(2), m.group(3), m.group(4)));

        if (!hasVisibleContent(html)) {
            return Result.reject("内容被安全策略清空（可能只有脚本或外链资源）");
        }
        return Result.ok(html.trim());
    }

    /** 按白名单重建一个标签；不在白名单里的标签直接去掉（其内部文本保留） */
    private static String rebuildTag(String slash, String name, String rawAttrs, String selfClose) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (!TAGS.contains(lower)) {
            return "";
        }
        if (!slash.isEmpty()) {
            return "</" + name + ">";
        }
        StringBuilder sb = new StringBuilder("<").append(name);
        Matcher m = ATTR.matcher(rawAttrs == null ? "" : rawAttrs);
        while (m.find()) {
            String attrName = m.group(1);
            if (attrName == null) {
                continue;
            }
            String key = attrName.toLowerCase(Locale.ROOT);
            // 事件处理器先挡: 即使某个 on* 名字将来被误加进白名单, 也不该出现在输出里
            if (key.startsWith("on")) {
                continue;
            }
            if (!ATTRS.contains(key)) {
                continue;
            }
            String value = m.group(2) != null ? m.group(2)
                    : m.group(3) != null ? m.group(3)
                    : m.group(4) != null ? m.group(4) : "";
            if (!safeValue(key, value)) {
                continue;
            }
            sb.append(' ').append(attrName).append("=\"").append(escapeAttr(value)).append('"');
        }
        // 统一输出无斜杠的开启标签: HTML 的 void 标签与 SVG 的图形元素都接受这种写法
        return sb.append('>').toString();
    }

    /**
     * 属性值是否允许保留。规则是"白名单 + 拒绝外链"，不是"黑名单猜坏词"：
     * 能发起网络请求的属性只有 url 类，{@code style} 里的 {@code url()} 是唯一隐蔽入口。
     */
    private static boolean safeValue(String key, String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.isEmpty()) {
            return true;
        }
        if (v.contains("javascript:") || v.contains("vbscript:") || v.contains("data:text/html")
                || v.contains("expression(") || v.contains("@import")) {
            return false;
        }
        // style 只留纯样式: 一旦出现 url(...) 就是在加载外部资源(字体/背景图/光标)
        if ("style".equals(key) && v.contains("url(")) {
            return false;
        }
        if ("src".equals(key) || "href".equals(key) || "xlink:href".equals(key)) {
            return v.startsWith("#") || v.startsWith("data:image/");
        }
        return true;
    }

    private static String escapeAttr(String value) {
        return value.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
    }

    /** 清洗后还有没有可看的东西：文字，或纯图形元素 */
    private static boolean hasVisibleContent(String html) {
        if (DRAWING.matcher(html).find()) {
            return true;
        }
        String text = html.replaceAll("(?s)<[^>]*>", "")
                .replaceAll("&[a-zA-Z#0-9]+;", "")
                .trim();
        return !text.isEmpty();
    }
}
