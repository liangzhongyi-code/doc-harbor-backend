package com.docharbor.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

final class RichTextContent {
    private static final Set<String> PALETTE = Set.of("#e6eaf0", "#96a0b0", "#5c8df6", "#e06c75", "#d6b86a", "#75b798");
    private static final Set<String> BLOCKS = Set.of("paragraph", "heading", "bulletList", "orderedList", "blockquote", "codeBlock", "table", "image", "horizontalRule");
    private final AnalysisContext context;
    private final Map<String, String> attachments;

    RichTextContent(AnalysisContext context, Map<String, String> attachments) { this.context = context; this.attachments = attachments; }

    Document parse(JsonNode source) {
        JsonNode doc = unwrap(source);
        if (!doc.path("type").asText().equals("doc")) throw AnalysisContext.invalid("富文字根節點必須為 doc。");
        Document html = Document.createShell("");
        render(doc, html.body(), 0, "root");
        return html;
    }

    static JsonNode unwrap(JsonNode source) {
        if (source == null || !source.isObject()) throw AnalysisContext.invalid("富文字必須為 JSON 物件。");
        if (source.has("schemaVersion")) {
            keys(source, Set.of("schemaVersion", "document"));
            if (!source.path("schemaVersion").isIntegralNumber() || source.path("schemaVersion").asInt() != 1 || !source.path("document").isObject()) {
                throw AnalysisContext.invalid("不支援此富文字 schemaVersion。");
            }
            return source.get("document");
        }
        return source;
    }

    private void render(JsonNode node, Element parent, int depth, String parentType) {
        context.visit(depth, 32);
        if (!node.isObject()) throw AnalysisContext.invalid("富文字節點必須為物件。");
        keys(node, Set.of("type", "attrs", "content", "text", "marks"));
        String type = node.path("type").asText();
        validChild(parentType, type);
        JsonNode attrs = node.path("attrs");
        if (!attrs.isMissingNode() && !attrs.isObject()) throw AnalysisContext.invalid("節點 attrs 必須為物件。");
        Set<String> allowedAttrs = switch (type) {
            case "heading" -> Set.of("level", "textAlign");
            case "paragraph" -> Set.of("textAlign");
            case "orderedList" -> Set.of("start", "type");
            case "codeBlock" -> Set.of("language");
            case "image" -> Set.of("src", "attachmentId", "alt", "title");
            case "tableCell", "tableHeader" -> Set.of("colspan", "rowspan", "colwidth");
            default -> Set.of();
        };
        keys(attrs, allowedAttrs);
        if (!type.equals("text") && node.has("text")) throw AnalysisContext.invalid("只有文字節點可以含 text。");
        if (!type.equals("text") && node.has("marks") && !node.path("marks").isEmpty()) throw AnalysisContext.invalid("只有文字節點可以含 marks。");
        if (type.equals("text")) {
            if (!node.path("text").isTextual() || node.has("content") || node.path("text").asText().isEmpty()) throw AnalysisContext.invalid("文字節點內容無效。");
            Element marked = marks(node.path("marks"), parent);
            marked.appendText(node.get("text").asText());
            return;
        }
        if (type.equals("image")) {
            if (node.has("content")) throw AnalysisContext.invalid("圖片不可含子節點。");
            String token = text(attrs, "attachmentId", 128, false);
            String src = text(attrs, "src", 150, false);
            if (!token.matches("[A-Za-z0-9_-]{1,128}") || !src.equals("attachment:" + token)) throw AnalysisContext.invalid("圖片必須使用有效附件 token。");
            String local = attachments.get(token);
            if (local == null || !local.matches("[A-Za-z0-9_-]{1,128}")) throw AnalysisContext.invalid("圖片未存在於本版本附件對應。");
            Element image = parent.appendElement("img").attr("src", "/api/attachments/" + local + "/content")
                    .attr("data-attachment-id", local).attr("data-attachment-token", token);
            image.attr("alt", text(attrs, "alt", 1024, true)).attr("title", text(attrs, "title", 1024, true));
            var tokens = context.result.withArray("attachmentTokens");
            boolean found = false;
            for (JsonNode existing : tokens) if (existing.asText().equals(token)) found = true;
            if (!found) tokens.add(token);
            return;
        }
        String tag = switch (type) {
            case "doc" -> "";
            case "paragraph" -> "p";
            case "heading" -> "h" + integer(attrs, "level", 1, 6, 1);
            case "bulletList" -> "ul";
            case "orderedList" -> "ol";
            case "listItem" -> "li";
            case "blockquote" -> "blockquote";
            case "codeBlock" -> "pre";
            case "hardBreak" -> "br";
            case "horizontalRule" -> "hr";
            case "table" -> "table";
            case "tableRow" -> "tr";
            case "tableCell" -> "td";
            case "tableHeader" -> "th";
            default -> throw AnalysisContext.invalid("不支援的富文字節點：" + type);
        };
        Element current = tag.isEmpty() ? parent : parent.appendElement(tag);
        if (attrs.hasNonNull("textAlign")) {
            String align = text(attrs, "textAlign", 20, false);
            if (!Set.of("left", "center", "right", "justify").contains(align)) throw AnalysisContext.invalid("不支援的文字對齊。");
            current.attr("style", "text-align:" + align);
        }
        if (type.equals("orderedList")) {
            current.attr("start", String.valueOf(integer(attrs, "start", 1, 1_000_000, 1)));
            if (attrs.hasNonNull("type")) {
                String listType = text(attrs, "type", 1, false);
                if (!Set.of("1", "a", "A", "i", "I").contains(listType)) throw AnalysisContext.invalid("清單編號格式無效。");
                current.attr("type", listType);
            }
        }
        if (type.equals("codeBlock")) {
            current = current.appendElement("code");
            String language = text(attrs, "language", 64, true);
            if (!language.matches("[A-Za-z0-9_+.-]{0,64}")) throw AnalysisContext.invalid("程式語言標記無效。");
            if (!language.isBlank()) current.attr("class", "language-" + language);
        }
        if (type.equals("tableCell") || type.equals("tableHeader")) {
            int colspan = integer(attrs, "colspan", 1, 100, 1);
            current.attr("colspan", String.valueOf(colspan)).attr("rowspan", String.valueOf(integer(attrs, "rowspan", 1, 100, 1)));
            if (attrs.hasNonNull("colwidth")) {
                JsonNode widths = attrs.get("colwidth");
                if (!widths.isArray() || widths.size() != colspan) throw AnalysisContext.invalid("表格欄寬格式無效。");
                for (var width : widths) if (!width.isIntegralNumber() || width.asInt() < 1 || width.asInt() > 10000) throw AnalysisContext.invalid("表格欄寬超出限制。");
                current.attr("data-colwidth", widths.toString());
            }
        }
        JsonNode children = node.path("content");
        if (!children.isMissingNode() && !children.isArray()) throw AnalysisContext.invalid("content 必須為陣列。");
        if (Set.of("hardBreak", "horizontalRule").contains(type) && !children.isMissingNode()) throw AnalysisContext.invalid("此節點不可含 content。");
        for (JsonNode child : children) render(child, current, depth + 1, type);
    }

    private Element marks(JsonNode marks, Element parent) {
        if (marks.isMissingNode()) return parent;
        if (!marks.isArray()) throw AnalysisContext.invalid("marks 必須為陣列。");
        Set<String> used = new HashSet<>();
        for (JsonNode mark : marks) {
            keys(mark, Set.of("type", "attrs"));
            String type = mark.path("type").asText();
            if (!used.add(type)) throw AnalysisContext.invalid("重複的富文字標記。");
            JsonNode attrs = mark.path("attrs");
            keys(attrs, switch (type) { case "link" -> Set.of("href", "target", "rel", "class"); case "textStyle" -> Set.of("color"); default -> Set.of(); });
            switch (type) {
                case "bold" -> parent = parent.appendElement("strong");
                case "italic" -> parent = parent.appendElement("em");
                case "underline" -> parent = parent.appendElement("u");
                case "strike" -> parent = parent.appendElement("s");
                case "code" -> parent = parent.appendElement("code");
                case "textStyle" -> {
                    String color = text(attrs, "color", 7, false).toLowerCase();
                    if (!PALETTE.contains(color)) throw AnalysisContext.invalid("顏色不在允許色票內。");
                    parent = parent.appendElement("span").attr("style", "color:" + color);
                }
                case "link" -> {
                    String href = text(attrs, "href", 4096, false);
                    if (!AnalysisContext.https(href)) throw AnalysisContext.invalid("連結必須是有效的 HTTPS 網址。");
                    if (attrs.hasNonNull("target") && !Set.of("_blank", "_self").contains(attrs.get("target").asText())) throw AnalysisContext.invalid("連結開啟方式無效。");
                    if (attrs.hasNonNull("class")) throw AnalysisContext.invalid("不接受自訂連結 class。");
                    if (attrs.hasNonNull("rel") && !attrs.get("rel").asText().matches("(?:noopener|noreferrer|nofollow| )*")) throw AnalysisContext.invalid("連結 rel 無效。");
                    parent = parent.appendElement("a").attr("href", href).attr("target", "_blank").attr("rel", "noopener noreferrer").attr("referrerpolicy", "no-referrer");
                }
                default -> throw AnalysisContext.invalid("不支援的富文字標記：" + type);
            }
        }
        return parent;
    }

    private static void validChild(String parent, String type) {
        boolean valid = switch (parent) {
            case "root" -> type.equals("doc");
            case "doc", "blockquote", "listItem", "tableCell", "tableHeader" -> BLOCKS.contains(type);
            case "paragraph", "heading" -> Set.of("text", "hardBreak", "image").contains(type);
            case "codeBlock" -> type.equals("text");
            case "bulletList", "orderedList" -> type.equals("listItem");
            case "table" -> type.equals("tableRow");
            case "tableRow" -> type.equals("tableCell") || type.equals("tableHeader");
            default -> false;
        };
        if (!valid) throw AnalysisContext.invalid("富文字節點層級無效：" + parent + " / " + type);
    }

    private static void keys(JsonNode node, Set<String> allowed) {
        if (node.isMissingNode()) return;
        if (!node.isObject()) throw AnalysisContext.invalid("屬性必須是物件。");
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) if (!allowed.contains(fields.next())) throw AnalysisContext.invalid("富文字含未知屬性。");
    }

    private static String text(JsonNode node, String key, int maximum, boolean optional) {
        JsonNode value = node.path(key);
        if (optional && (value.isMissingNode() || value.isNull())) return "";
        if (!value.isTextual() || value.asText().length() > maximum || value.asText().indexOf('\0') >= 0) throw AnalysisContext.invalid("文字屬性無效：" + key);
        return value.asText();
    }

    private static int integer(JsonNode attrs, String key, int minimum, int maximum, int fallback) {
        JsonNode value = attrs.path(key);
        if (value.isMissingNode()) return fallback;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.asInt() < minimum || value.asInt() > maximum) throw AnalysisContext.invalid("數值屬性無效：" + key);
        return value.asInt();
    }
}
