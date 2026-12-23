package com.docharbor.content;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.jsoup.Jsoup;
import org.jsoup.UncheckedIOException;
import org.jsoup.nodes.Document;

/**
 * 後端可信內容入口；原件永不改寫，衍生結果和相容警告由伺服器產生。
 */
public class ContentService {
    private final ObjectMapper mapper;
    private final long maxSourceBytes;
    private final Semaphore parserSlots = new Semaphore(1);

    public ContentService(ObjectMapper mapper) { this(mapper, 64L * 1024 * 1024); }
    public ContentService(ObjectMapper mapper, long maxSourceBytes) {
        if (maxSourceBytes <= 0 || maxSourceBytes > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("文件限制必須為有效的有限值。");
        this.maxSourceBytes = maxSourceBytes;
        this.mapper = mapper.copy().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        this.mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(100).maxStringLength((int) maxSourceBytes).build());
    }

    public ObjectNode analyze(String format, Path path, Map<String, String> sourceAttachmentMap) {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw AnalysisContext.invalid("原件檔案無效。");
            if (Files.size(path) > maxSourceBytes) throw tooLarge();
            try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { return analyzeInput(format, input, sourceAttachmentMap); }
        } catch (IOException exception) { throw AnalysisContext.invalid("原件無法讀取或不是有效 UTF-8。"); }
    }

    public ObjectNode analyze(String format, byte[] bytes) { return analyze(format, bytes, Map.of()); }
    public ObjectNode analyze(String format, byte[] bytes, Map<String, String> sourceAttachmentMap) {
        if (bytes == null || bytes.length == 0) throw AnalysisContext.invalid("原件不可為空。");
        if (bytes.length > maxSourceBytes) throw tooLarge();
        return analyzeInput(format, new ByteArrayInputStream(bytes), sourceAttachmentMap);
    }

    private ObjectNode analyzeInput(String format, InputStream input, Map<String, String> attachments) {
        String effectiveFormat = format == null ? "html" : format;
        if (!Set.of("html", "text", "markdown", "richtext").contains(effectiveFormat)) throw AnalysisContext.invalid("不支援的原件格式。");
        if (!parserSlots.tryAcquire()) throw new ContentException(429, "CONTENT_PARSER_BUSY", "其他文件正在解析，請稍後再試。");
        AnalysisContext context = new AnalysisContext(mapper, effectiveFormat);
        try (Reader reader = new InputStreamReader(new LimitedInput(input), StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))) {
            Document document;
            switch (effectiveFormat) {
                case "richtext" -> {
                    JsonNode source = mapper.readTree(reader);
                    document = new RichTextContent(context, attachments == null ? Map.of() : attachments).parse(source);
                    context.count = 0;
                }
                case "html" -> document = org.jsoup.parser.Parser.htmlParser().parseInput(reader, "");
                case "markdown" -> {
                    var extensions = List.of(TablesExtension.create());
                    var parsed = Parser.builder().extensions(extensions).build().parseReader(reader);
                    parsed.accept(new AbstractVisitor() {
                        public void visit(HtmlBlock block) { context.warn("UNSUPPORTED_STRUCTURE", "Markdown 原始 HTML 以文字顯示，不會執行。"); }
                        public void visit(HtmlInline inline) { context.warn("UNSUPPORTED_STRUCTURE", "Markdown 原始 HTML 以文字顯示，不會執行。"); }
                        public void visit(Image image) { context.warn("REMOTE_DEPENDENCY", "Markdown 圖片依賴未自動下載。"); super.visit(image); }
                        public void visit(Link link) { if (!AnalysisContext.https(link.getDestination()) && !AnalysisContext.fragment(link.getDestination())) context.warn("REMOTE_DEPENDENCY", "不安全連結已停用。"); super.visit(link); }
                    });
                    String rendered = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build().render(parsed);
                    document = Jsoup.parseBodyFragment(rendered);
                }
                default -> {
                    document = Document.createShell("");
                    var pre = document.body().appendElement("pre");
                    char[] buffer = new char[8192];
                    boolean nonblank = false;
                    for (int read; (read = reader.read(buffer)) != -1;) {
                        String part = new String(buffer, 0, read);
                        if (part.indexOf('\0') >= 0) throw AnalysisContext.invalid("文字原件含 NUL 字元。");
                        nonblank |= !part.isBlank(); pre.appendText(part);
                    }
                    if (!nonblank) throw AnalysisContext.invalid("文字原件不可為空白。");
                }
            }
            if (document.outerHtml().isBlank() || document.body().wholeText().isBlank() && document.select("img,svg,script,canvas").isEmpty()) {
                if (!effectiveFormat.equals("richtext")) throw AnalysisContext.invalid("原件不可為空白。");
            }
            return new HtmlContent(context, effectiveFormat.equals("richtext")).analyze(document);
        } catch (ContentException exception) { throw exception; }
        catch (IOException | UncheckedIOException | IllegalArgumentException exception) { throw AnalysisContext.invalid("原件編碼、JSON 或格式無效。"); }
        finally { parserSlots.release(); }
    }

    public ObjectNode editable(String format, Path path, Map<String, String> sourceAttachmentMap) {
        if (!Set.of("text", "markdown", "richtext").contains(format)) throw AnalysisContext.invalid("此原件格式不可轉換為編輯頁面。");
        ObjectNode analyzed = analyze(format, path, sourceAttachmentMap);
        if (format.equals("richtext")) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                ObjectNode editable=(ObjectNode) RichTextContent.unwrap(mapper.readTree(reader)).deepCopy();
                localizeEditableImages(editable,sourceAttachmentMap);
                return editable;
            }
            catch (IOException exception) { throw AnalysisContext.invalid("富文字原件無法讀取。"); }
        }
        ObjectNode document = mapper.createObjectNode().put("type", "doc");
        ArrayNode content = document.putArray("content");
        for (JsonNode node : analyzed.path("nodes")) content.add(toEditable(node));
        return document;
    }

    /**
     * 編輯用衍生內容採本機附件 ID；不可改寫已儲存原件中的來源 token。
     */
    private void localizeEditableImages(JsonNode node,Map<String,String> attachments) {
        if(node.path("type").asText().equals("image")){
            ObjectNode attrs=(ObjectNode)node.path("attrs");
            String local=attachments.get(attrs.path("attachmentId").asText());
            attrs.put("attachmentId",local).put("src","attachment:"+local);
        }
        for(JsonNode child:node.path("content"))localizeEditableImages(child,attachments);
    }

    private ObjectNode toEditable(JsonNode node) {
        String type = node.path("type").asText();
        ObjectNode result = mapper.createObjectNode();
        switch (type) {
            case "text" -> {
                result.put("type", "text").put("text", node.path("text").asText());
                JsonNode marks = node.path("marks");
                ArrayNode converted = result.putArray("marks");
                for (String mark : List.of("bold", "italic", "underline", "strike", "code")) if (marks.path(mark).asBoolean()) converted.addObject().put("type", mark);
                if (marks.has("href")) converted.addObject().put("type", "link").putObject("attrs").put("href", marks.get("href").asText());
                if (converted.isEmpty()) result.remove("marks");
                return result;
            }
            case "heading" -> { result.put("type", "heading"); result.putObject("attrs").put("level", node.path("level").asInt(1)); }
            case "code" -> {
                result.put("type", "codeBlock");
                if (!node.path("language").asText().isBlank()) result.putObject("attrs").put("language", node.path("language").asText());
                if (!node.path("text").asText().isEmpty()) result.putArray("content").addObject().put("type", "text").put("text", node.path("text").asText());
                return result;
            }
            case "list" -> {
                result.put("type", node.path("ordered").asBoolean() ? "orderedList" : "bulletList");
                if (node.path("ordered").asBoolean()) result.putObject("attrs").put("start", node.path("start").asInt(1));
                ArrayNode items = result.putArray("content");
                for (JsonNode item : node.path("children")) {
                    ObjectNode listItem = items.addObject().put("type", "listItem");
                    ArrayNode children = listItem.putArray("content");
                    for (JsonNode child : item.path("children")) children.add(toEditable(child));
                    if (children.isEmpty()) children.addObject().put("type", "paragraph");
                }
                return result;
            }
            case "table" -> {
                result.put("type", "table"); ArrayNode rows = result.putArray("content");
                for (int row = 0; row < node.path("rows").size(); row++) {
                    ArrayNode cells = rows.addObject().put("type", "tableRow").putArray("content");
                    for (int col = 0; col < node.path("rows").get(row).size(); col++) {
                        ObjectNode cell = cells.addObject().put("type", node.path("headers").get(row).get(col).asBoolean() ? "tableHeader" : "tableCell");
                        cell.putObject("attrs").put("colspan", 1).put("rowspan", 1).putNull("colwidth");
                        ArrayNode text = cell.putArray("content").addObject().put("type", "paragraph").putArray("content");
                        for (JsonNode child : node.path("cells").get(row).get(col)) text.add(toEditable(child));
                    }
                }
                return result;
            }
            case "blockquote" -> result.put("type", "blockquote");
            default -> result.put("type", "paragraph");
        }
        ArrayNode children = result.putArray("content");
        for (JsonNode child : node.path("children")) children.add(toEditable(child));
        if (children.isEmpty() && !node.path("text").asText().isEmpty()) children.addObject().put("type", "text").put("text", node.path("text").asText());
        return result;
    }

    private final class LimitedInput extends FilterInputStream {
        private long count;
        LimitedInput(InputStream input) { super(input); }
        private void consumed(int size) { if (size > 0 && (count += size) > maxSourceBytes) throw tooLarge(); }
        public int read() throws IOException { int value = in.read(); consumed(value < 0 ? 0 : 1); return value; }
        public int read(byte[] buffer, int offset, int length) throws IOException { int size = in.read(buffer, offset, length); consumed(size); return size; }
    }
    private ContentException tooLarge() { return new ContentException(413, "CONTENT_TOO_LARGE", "原件超出設定大小限制。"); }
}
