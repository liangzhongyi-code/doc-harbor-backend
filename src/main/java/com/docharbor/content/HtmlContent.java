package com.docharbor.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Attribute;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.owasp.html.HtmlPolicyBuilder;
import org.owasp.html.PolicyFactory;

final class HtmlContent {
    private static final Set<String> ACTIVE = words("script iframe object embed frame frameset applet portal audio video source track base link meta input textarea select option button");
    private static final Set<String> BLOCK = words("p div section article main header footer aside nav address details summary figure figcaption");
    private static final Set<String> INLINE = words("span a strong b em i u s del ins mark small sub sup abbr br wbr time kbd samp cite q code");
    private static final Set<String> STRUCTURAL = words("html head body title style h1 h2 h3 h4 h5 h6 ul ol li table thead tbody tfoot tr th td caption colgroup col pre blockquote hr img");
    private static final Set<String> SVG = words("svg g path rect circle ellipse line polyline polygon text tspan defs lineargradient radialgradient stop clippath title desc textpath");
    private static final Set<String> SVG_ATTRS = words("id class style role aria-label xmlns viewbox preserveaspectratio width height x y x1 x2 y1 y2 cx cy r rx ry d points transform fill fill-opacity fill-rule stroke stroke-width stroke-linecap stroke-linejoin stroke-dasharray stroke-dashoffset stroke-opacity opacity font-family font-size font-weight text-anchor dominant-baseline dx dy offset stop-color stop-opacity gradientunits gradienttransform spreadmethod clippathunits clip-path textlength lengthadjust");
    private static final Set<String> PAINT = words("fill stroke clip-path stop-color color");
    private static final PolicyFactory HTML_POLICY = new HtmlPolicyBuilder()
            .allowElements("p", "div", "section", "article", "main", "header", "footer", "aside", "nav", "address", "details", "summary", "figure", "figcaption", "span", "a", "strong", "b", "em", "i", "u", "s", "del", "ins", "mark", "small", "sub", "sup", "abbr", "br", "wbr", "time", "kbd", "samp", "cite", "q", "code", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "li", "table", "thead", "tbody", "tfoot", "tr", "th", "td", "caption", "colgroup", "col", "pre", "blockquote", "hr", "img")
            .allowWithoutAttributes("span", "a", "img")
            .allowAttributes("id", "class", "title", "alt", "role", "aria-label", "lang", "dir", "width", "height", "start", "reversed", "type", "value", "colspan", "rowspan", "scope", "target", "rel", "referrerpolicy", "data-colwidth", "data-attachment-id", "data-attachment-token", "data-safe-figure").globally()
            .allowAttributes("style").matching((element, attribute, value) -> value).globally()
            .allowUrlProtocols("https", "data")
            .allowAttributes("href").onElements("a")
            .allowAttributes("src").onElements("img")
            .toFactory();
    private final AnalysisContext context;
    private final SafeCss css;
    private final boolean rich;
    private boolean documentStyles;

    HtmlContent(AnalysisContext context, boolean rich) { this.context = context; this.rich = rich; css = new SafeCss(context); }

    ObjectNode analyze(Document document) {
        document.outputSettings().prettyPrint(false);
        context.result.put("title", document.title());
        clean(document, false, 0);
        if (documentStyles) context.warn("UNSUPPORTED_STRUCTURE", "文件樣式可能包含顏色或版面語意，請一併檢查保留外觀模式。");
        for (Element heading : document.select("h1,h2,h3,h4,h5,h6")) {
            String id = context.headingId(heading.id());
            heading.attr("id", id);
            context.headings.addObject().put("id", id).put("text", heading.text()).put("level", Integer.parseInt(heading.normalName().substring(1)));
        }
        blocks(document.body(), context.nodes);
        separateFigures(context.nodes);
        if (context.result.path("title").asText().isBlank()) {
            context.result.put("title", context.headings.isEmpty() ? "" : context.headings.get(0).path("text").asText());
        }
        String text = document.body().wholeText();
        context.result.put("text", text);
        if (context.nodes.isEmpty() || text.isBlank() && document.select("img,svg").isEmpty()) context.warn("UNSUPPORTED_STRUCTURE", "未找到可完整轉換的可讀內容。");
        // SVG 使用有限幾何驗證器。一般 HTML 再通過 OWASP policy，避免 SVG 命名空間被通用 HTML 規則誤改。
        Document preview = document.clone();
        List<String> figures = new ArrayList<>();
        for (Element svg : preview.select("svg")) {
            if (svg.parent() == null || svg.parents().stream().anyMatch(p -> p.normalName().equals("svg"))) continue;
            int index = figures.size(); figures.add(svg.outerHtml());
            svg.replaceWith(new Element("span").attr("data-safe-figure", String.valueOf(index)));
        }
        String filtered = HTML_POLICY.sanitize(preview.body().html());
        Document safe = Jsoup.parseBodyFragment(filtered);
        safe.outputSettings().prettyPrint(false);
        for (Element placeholder : safe.select("span[data-safe-figure]")) {
            int index = Integer.parseInt(placeholder.attr("data-safe-figure"));
            placeholder.before(figures.get(index)); placeholder.remove();
        }
        for (Attribute attr : document.body().attributes()) safe.body().attr(attr.getKey(), attr.getValue());
        for (Element style : document.head().select("style")) safe.head().appendChild(style.clone());
        safe.head().prependElement("meta").attr("charset", "utf-8");
        context.result.put("sanitizedHtml", "<!doctype html>" + safe.outerHtml());
        return context.result;
    }

    private void clean(Node node, boolean inSvg, int depth) {
        context.visit(depth, 128);
        if (node instanceof Comment) { node.remove(); return; }
        if (!(node instanceof Element element)) return;
        String tag = element.normalName();
        boolean svg = inSvg || tag.equals("svg");
        if (ACTIVE.contains(tag) || svg && !SVG.contains(tag)) {
            context.warn(svg ? "UNSAFE_SVG_REMOVED" : "ACTIVE_CONTENT_REMOVED", "主動內容或不安全元素已移除。");
            element.remove(); return;
        }
        if (tag.equals("style")) {
            if (svg) { element.remove(); context.warn("UNSAFE_SVG_REMOVED", "SVG 內嵌樣式已移除。"); return; }
            String value = css.stylesheet(element.data());
            documentStyles = documentStyles || !value.isBlank();
            element.empty().appendChild(new DataNode(value));
            element.clearAttributes();
            return;
        }
        boolean known = svg || BLOCK.contains(tag) || INLINE.contains(tag) || STRUCTURAL.contains(tag) || tag.equals("#root");
        if (!known) context.warn("UNSUPPORTED_STRUCTURE", "不支援的 HTML 結構已改為可讀內容。");
        for (Attribute attr : element.attributes().asList()) {
            String name = attr.getKey().toLowerCase(Locale.ROOT), value = attr.getValue();
            boolean keep = true;
            if (name.equals("style")) {
                String cleaned = css.declarations(value, svg);
                element.attr(name, cleaned);
                if (!rich && cleaned.matches("(?is).*(?:color|background|fill|stroke):.*")) context.warn("UNSUPPORTED_STRUCTURE", "顏色可能具有語意，請檢查保留外觀模式。");
                continue;
            }
            if (svg) {
                if ((name.equals("href") || name.equals("xlink:href")) && tag.equals("textpath")) keep = AnalysisContext.fragment(value);
                else if (!SVG_ATTRS.contains(name)) keep = false;
                else if (name.equals("xmlns")) keep = value.equals("http://www.w3.org/2000/svg");
                else if (PAINT.contains(name)) {
                    String cleaned = css.declarations(name + ":" + value, true);
                    if (cleaned.isEmpty()) keep = false;
                    else element.attr(name, cleaned.substring(cleaned.indexOf(':') + 1).replaceFirst(";$", ""));
                } else keep = value.length() <= 16_000 && value.matches("[\\p{L}\\p{N}\\s#.,%+_:/()\\-]*") && !value.toLowerCase(Locale.ROOT).contains("url(");
            } else if (name.equals("href") && tag.equals("a")) {
                if (AnalysisContext.https(value)) {
                    context.result.withArray("extractedLinks").addObject().put("href", value).put("text", element.text());
                    keep = rich || !context.result.path("sourceFormat").asText().equals("html");
                    if (keep) element.attr("target", "_blank").attr("rel", "noopener noreferrer").attr("referrerpolicy", "no-referrer");
                } else keep = AnalysisContext.fragment(value);
            } else if (name.equals("src") && tag.equals("img")) {
                keep = rich && value.matches("/api/attachments/[A-Za-z0-9_-]{1,128}/content") || validDataImage(value);
            } else if (name.startsWith("data-attachment-") || name.equals("data-colwidth")) keep = rich;
            else if (Set.of("id", "class", "title", "alt", "role", "aria-label", "lang").contains(name)) keep = value.length() <= 2048;
            else if (name.equals("dir")) keep = Set.of("ltr", "rtl", "auto").contains(value);
            else if (Set.of("width", "height", "colspan", "rowspan", "start", "value").contains(name)) keep = value.matches("[0-9]{1,6}%?");
            else if (name.equals("reversed")) keep = tag.equals("ol");
            else if (name.equals("type")) keep = tag.equals("ol") && Set.of("1", "a", "A", "i", "I").contains(value);
            else if (name.equals("scope")) keep = Set.of("row", "col", "rowgroup", "colgroup").contains(value);
            else if (Set.of("target", "rel", "referrerpolicy").contains(name)) keep = rich && tag.equals("a");
            else keep = false;
            if (!keep) {
                element.removeAttr(attr.getKey());
                context.warn(svg ? "UNSAFE_SVG_REMOVED" : name.equals("src") || name.equals("href") ? "REMOTE_DEPENDENCY" : "ACTIVE_CONTENT_REMOVED", "不安全或不支援的屬性已移除。");
            }
        }
        if (tag.equals("img") && !element.hasAttr("src")) {
            element.replaceWith(new TextNode(element.attr("alt"))); return;
        }
        for (Node child : new ArrayList<>(element.childNodes())) clean(child, svg, depth + 1);
        if (!known && element.parent() != null) element.unwrap();
    }

    private boolean validDataImage(String value) {
        if (!value.matches("(?i)data:image/(png|jpeg|gif|webp);base64,[A-Za-z0-9+/]+={0,2}")) return false;
        int comma = value.indexOf(',');
        String encoded = value.substring(comma + 1);
        if (encoded.length() % 4 != 0) return false;
        try {
            byte[] prefix = Base64.getDecoder().decode(encoded.substring(0, Math.min(64, encoded.length())));
            String mime = ImageService.detectMime(prefix);
            return mime != null && value.substring(5, value.indexOf(';')).equalsIgnoreCase(mime);
        } catch (IllegalArgumentException exception) { return false; }
    }

    private void blocks(Element parent, ArrayNode output) {
        ArrayNode pending = context.mapper.createArrayNode();
        for (Node child : parent.childNodes()) {
            if (child instanceof Element element && isBlock(element)) {
                flush(pending, output);
                String tag = element.normalName();
                if (tag.equals("svg")) output.add(context.mapper.createObjectNode().put("type", "figure").put("html", element.outerHtml()).put("text", element.text()));
                else if (tag.equals("img")) output.add(image(element));
                else if (tag.equals("table")) output.add(table(element));
                else if (tag.equals("ul") || tag.equals("ol")) output.add(list(element));
                else if (tag.equals("pre")) output.add(context.mapper.createObjectNode().put("type", "code").put("text", element.wholeText()).put("language", element.select("code").attr("class").replaceFirst("^language-", "")));
                else if (tag.equals("blockquote")) { ObjectNode quote = context.mapper.createObjectNode().put("type", "blockquote"); blocks(element, quote.putArray("children")); output.add(quote); }
                else if (tag.matches("h[1-6]")) {
                    ObjectNode heading = context.mapper.createObjectNode().put("type", "heading").put("id", element.id()).put("level", Integer.parseInt(tag.substring(1))).put("text", element.text());
                    inline(element, heading.putArray("children"), context.mapper.createObjectNode()); align(element, heading); output.add(heading);
                } else if (tag.equals("hr")) output.add(context.mapper.createObjectNode().put("type", "paragraph").put("text", "—"));
                else {
                    ArrayNode inner = context.mapper.createArrayNode();
                    if (element.children().stream().anyMatch(this::isBlock)) blocks(element, inner);
                    else {
                        ObjectNode paragraph = context.mapper.createObjectNode().put("type", "paragraph").put("text", element.wholeText());
                        inline(element, paragraph.putArray("children"), context.mapper.createObjectNode()); align(element, paragraph);
                        if (!paragraph.path("children").isEmpty() || tag.equals("p")) inner.add(paragraph);
                    }
                    output.addAll(inner);
                }
            } else if (child instanceof TextNode text) addText(pending, text.getWholeText(), context.mapper.createObjectNode());
            else if (child instanceof Element element) inlineElement(element, pending, context.mapper.createObjectNode());
        }
        flush(pending, output);
    }

    private boolean isBlock(Element element) { String tag = element.normalName(); return BLOCK.contains(tag) || tag.matches("h[1-6]") || Set.of("svg", "img", "ul", "ol", "table", "pre", "blockquote", "hr").contains(tag); }

    private void separateFigures(ArrayNode nodes) {
        ArrayNode replaced = context.mapper.createArrayNode();
        for (JsonNode node : nodes) {
            if (node.path("type").asText().equals("paragraph") && node.path("children").isArray()) {
                ArrayNode pending = context.mapper.createArrayNode();
                for (JsonNode child : node.path("children")) {
                    if (child.path("type").asText().equals("figure")) { flush(pending, replaced); replaced.add(child); }
                    else pending.add(child);
                }
                boolean containsFigure = false;
                for (JsonNode child : node.path("children")) if (child.path("type").asText().equals("figure")) containsFigure = true;
                if (containsFigure) flush(pending, replaced); else replaced.add(node);
            } else replaced.add(node);
        }
        nodes.removeAll().addAll(replaced);
    }

    private void inline(Element element, ArrayNode output, ObjectNode marks) {
        for (Node child : element.childNodes()) {
            if (child instanceof TextNode text) addText(output, text.getWholeText(), marks);
            else if (child instanceof Element childElement) inlineElement(childElement, output, marks);
        }
    }

    private void inlineElement(Element element, ArrayNode output, ObjectNode inherited) {
        String tag = element.normalName();
        if (tag.equals("br")) { addText(output, "\n", inherited); return; }
        if (tag.equals("img")) { output.add(image(element)); return; }
        if (tag.equals("svg")) { output.add(context.mapper.createObjectNode().put("type", "figure").put("html", element.outerHtml()).put("text", element.text())); return; }
        ObjectNode marks = inherited.deepCopy();
        switch (tag) {
            case "b", "strong" -> marks.put("bold", true);
            case "em", "i" -> marks.put("italic", true);
            case "u" -> marks.put("underline", true);
            case "s", "del" -> marks.put("strike", true);
            case "code" -> marks.put("code", true);
            case "a" -> { if (AnalysisContext.https(element.attr("href"))) marks.put("href", element.attr("href")); }
            default -> { }
        }
        for (String declaration : element.attr("style").split(";")) {
            String[] pair = declaration.split(":", 2);
            if (pair.length == 2 && pair[0].trim().equals("color")) marks.put("color", pair[1].trim());
        }
        inline(element, output, marks);
    }

    private void addText(ArrayNode output, String value, ObjectNode marks) {
        if (value.isEmpty()) return;
        ObjectNode text = context.mapper.createObjectNode().put("type", "text").put("text", value);
        if (!marks.isEmpty()) text.set("marks", marks.deepCopy());
        if (marks.path("bold").asBoolean()) text.put("emphasis", "strong");
        else if (marks.path("italic").asBoolean()) text.put("emphasis", "em");
        output.add(text);
    }

    private void flush(ArrayNode pending, ArrayNode output) {
        if (pending.isEmpty()) return;
        StringBuilder text = new StringBuilder();
        pending.forEach(node -> text.append(node.path("text").asText()));
        if (!text.toString().isBlank() || pending.size() > 1) {
            ObjectNode paragraph = context.mapper.createObjectNode().put("type", "paragraph").put("text", text.toString());
            paragraph.set("children", pending.deepCopy()); output.add(paragraph);
        }
        pending.removeAll();
    }

    private ObjectNode image(Element element) {
        ObjectNode image = context.mapper.createObjectNode().put("type", "image").put("src", element.attr("src")).put("alt", element.attr("alt"));
        if (element.hasAttr("data-attachment-id")) image.put("attachmentId", element.attr("data-attachment-id")).put("attachmentToken", element.attr("data-attachment-token"));
        return image;
    }

    private ObjectNode list(Element element) {
        ObjectNode list = context.mapper.createObjectNode().put("type", "list").put("ordered", element.normalName().equals("ol"));
        if (element.hasAttr("start")) list.put("start", Integer.parseInt(element.attr("start")));
        list.put("reversed", element.hasAttr("reversed"));
        if (element.hasAttr("type")) list.put("listType", element.attr("type"));
        ArrayNode items = list.putArray("children");
        for (Element li : element.children()) {
            if (!li.normalName().equals("li")) continue;
            ObjectNode item = context.mapper.createObjectNode().put("type", "paragraph").put("text", li.wholeText());
            if (li.hasAttr("value")) item.put("value", Integer.parseInt(li.attr("value")));
            ArrayNode content = item.putArray("children");
            blocks(li, content);
            items.add(item);
        }
        return list;
    }

    private ObjectNode table(Element element) {
        ObjectNode table = context.mapper.createObjectNode().put("type", "table");
        if (!element.select("caption").isEmpty()) table.put("text", element.select("caption").first().text());
        ArrayNode rows = table.putArray("rows"), headers = table.putArray("headers"), cells = table.putArray("cells"), attrs = table.putArray("cellAttrs");
        for (Element row : element.select("tr")) {
            if (row.closest("table") != element) continue;
            ArrayNode values = rows.addArray(), flags = headers.addArray(), contents = cells.addArray(), properties = attrs.addArray();
            for (Element cell : row.children()) {
                if (!Set.of("th", "td").contains(cell.normalName())) continue;
                values.add(cell.wholeText()); flags.add(cell.normalName().equals("th"));
                ArrayNode content = contents.addArray(); inline(cell, content, context.mapper.createObjectNode());
                ObjectNode property = properties.addObject().put("colspan", integerAttr(cell, "colspan", 1)).put("rowspan", integerAttr(cell, "rowspan", 1));
                if (cell.hasAttr("data-colwidth")) {
                    try { property.set("colwidth", context.mapper.readTree(cell.attr("data-colwidth"))); }
                    catch (Exception exception) { throw AnalysisContext.invalid("表格欄寬無效。"); }
                }
            }
        }
        return table;
    }

    private int integerAttr(Element element, String name, int fallback) { try { return Integer.parseInt(element.attr(name)); } catch (NumberFormatException exception) { return fallback; } }
    private void align(Element element, ObjectNode node) {
        for (String declaration : element.attr("style").split(";")) {
            String[] pair = declaration.split(":", 2);
            if (pair.length == 2 && pair[0].trim().equals("text-align")) node.put("textAlign", pair[1].trim());
        }
    }
    private static Set<String> words(String value) { return new HashSet<>(Arrays.asList(value.split(" "))); }
}
