package com.docharbor.content;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContentServiceTest {
    @TempDir Path directory;
    private final ContentService service = new ContentService(new ObjectMapper(), 1024 * 1024);
    private ObjectNode analyze(String type, String source) {
        return service.analyze(type, source.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void C05_textIsLiteralAndPreservesLineBreaks() {
        var result = analyze("text", "  alpha\n<script>alert(1)</script>\n第二行");
        assertFalse(result.path("sanitizedHtml").asText().contains("<script>"));
        assertTrue(result.path("text").asText().contains("<script>alert(1)</script>"));
        assertTrue(result.path("text").asText().contains("\n"));
        assertTrue(result.path("complete").asBoolean());
    }

    @Test
    void C06_markdownTablesRenderButRawHtmlAndRemoteImagesDoNotExecute() {
        var result = analyze("markdown", "# 標題\n\n| API | 結果 |\n| --- | --- |\n| GET | OK |\n\n<script>bad()</script>\n\n[危險](javascript:alert(1)) ![遠端](https://evil.invalid/a.png)");
        String html = result.path("sanitizedHtml").asText();
        assertTrue(html.contains("<table"));
        assertFalse(html.contains("<script>"));
        assertFalse(html.contains("src=\"https://"));
        assertFalse(html.contains("href=\"javascript:"));
        assertFalse(result.path("complete").asBoolean());
        assertTrue(result.path("warnings").size() > 0);
    }

    @Test
    void C07_rejectsEmptyMalformedUtf8UnknownFormatAndOversize() {
        assertEquals(422, assertThrows(ContentException.class, () -> analyze("text", " \n ")).status());
        assertEquals(422, assertThrows(ContentException.class, () -> service.analyze("text", new byte[]{(byte) 0xc3, 0x28})).status());
        assertEquals(422, assertThrows(ContentException.class, () -> analyze("pdf", "valid")).status());
        assertEquals(413, assertThrows(ContentException.class, () -> new ContentService(new ObjectMapper(), 4).analyze("text", "12345".getBytes(StandardCharsets.UTF_8))).status());
    }

    @Test
    void C09_removesActiveHtmlAndExternalDependencies() {
        var result = analyze("html", "<html><head><base href='https://evil.invalid'><style>@import 'https://evil.invalid/a.css';p{color:#f00;background:url(https://evil.invalid/x)}</style></head><body onload='bad()'><h1 id='same'>安全</h1><script>bad()</script><iframe src='https://evil.invalid'></iframe><form><input>表單文字</form><a href='https://example.com/manual'>手冊</a><a href='#same'>同頁</a><p onclick='bad()' style='color:#112233'>正文</p></body></html>");
        String html = result.path("sanitizedHtml").asText();
        assertFalse(html.matches("(?s).*(<script|<iframe|onload=|onclick=|<input|<base|@import|evil.invalid).*"));
        assertTrue(html.contains("#112233"));
        assertTrue(result.path("text").asText().contains("表單文字"));
        assertFalse(result.path("complete").asBoolean());
    }

    @Test
    void C09_preservesSafeSvgGeometryAndRejectsReferences() {
        var result = analyze("html", "<svg viewBox='0 0 100 50'><defs><linearGradient id='g'><stop offset='0' stop-color='#00ff00'/></linearGradient></defs><rect width='100' height='50' fill='url(#g)'/><text x='10' y='20'>拒絕</text><foreignObject><iframe src='https://evil.invalid'></iframe></foreignObject><image href='https://evil.invalid/a.svg'/></svg>");
        String html = result.path("sanitizedHtml").asText();
        assertTrue(html.contains("#00ff00"));
        assertTrue(html.contains("url(#g)"));
        assertTrue(result.path("text").asText().contains("拒絕"));
        assertFalse(html.toLowerCase().contains("foreignobject"));
        assertFalse(html.contains("evil.invalid"));
        assertFalse(result.path("complete").asBoolean());
    }

    @Test
    void C01_richtextPreservesAllowedMarksTablesAndAlignment() {
        String json = """
            {"schemaVersion":1,"document":{"type":"doc","content":[
              {"type":"heading","attrs":{"level":2,"textAlign":"center"},"content":[{"type":"text","text":"標題","marks":[{"type":"bold"},{"type":"underline"}]}]},
              {"type":"paragraph","content":[{"type":"text","text":"手冊","marks":[{"type":"link","attrs":{"href":"https://example.com/manual"}}]}]},
              {"type":"table","content":[{"type":"tableRow","content":[{"type":"tableHeader","attrs":{"colspan":1,"rowspan":1,"colwidth":null},"content":[{"type":"paragraph","content":[{"type":"text","text":"欄位"}]}]}]}]}
            ]}}
            """;
        var result = analyze("richtext", json);
        assertTrue(result.path("complete").asBoolean());
        assertTrue(result.path("sanitizedHtml").asText().contains("<u>"));
        assertEquals("center", result.path("nodes").get(0).path("textAlign").asText());
        assertEquals("table", result.path("nodes").get(2).path("type").asText());
    }

    @Test
    void C03_rejectsUnknownSchemaNodesAttrsAndUnsafeLinks() {
        for (String json : new String[]{
                "{\"schemaVersion\":2,\"document\":{\"type\":\"doc\",\"content\":[]}}",
                "{\"type\":\"doc\",\"content\":[{\"type\":\"script\"}]}",
                "{\"type\":\"doc\",\"attrs\":{\"onclick\":\"bad\"}}",
                "{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"x\",\"marks\":[{\"type\":\"link\",\"attrs\":{\"href\":\"javascript:bad()\"}}]}]}]}"}) {
            assertEquals(422, assertThrows(ContentException.class, () -> analyze("richtext", json)).status());
        }
    }

    @Test
    void C04_attachmentsAreResolvedOnlyThroughVersionMap() {
        String json = "{\"type\":\"doc\",\"content\":[{\"type\":\"image\",\"attrs\":{\"attachmentId\":\"source-token\",\"src\":\"attachment:source-token\",\"alt\":\"示範\"}}]}";
        var result = service.analyze("richtext", json.getBytes(StandardCharsets.UTF_8), Map.of("source-token", "local-id"));
        assertEquals("/api/attachments/local-id/content", result.path("nodes").get(0).path("src").asText());
        assertEquals("source-token", result.path("attachmentTokens").get(0).asText());
        assertThrows(ContentException.class, () -> analyze("richtext", json));
    }

    @Test
    void C03_depthLimitAndHtmlDuplicateHeadingsAreBounded() {
        String deep = "{\"type\":\"paragraph\",\"content\":[".repeat(34) + "{\"type\":\"text\",\"text\":\"x\"}" + "]}".repeat(34);
        assertThrows(ContentException.class, () -> analyze("richtext", "{\"type\":\"doc\",\"content\":[" + deep + "]}"));
        var result = analyze("html", "<h2 id='same'>第一</h2><h2 id='same'>第二</h2>");
        assertNotEquals(result.path("headings").get(0).path("id").asText(), result.path("headings").get(1).path("id").asText());
    }

    @Test
    void C08_streamedMarkdownConvertsToEditableDocument() throws Exception {
        Path file = directory.resolve("source.md");
        Files.writeString(file, "# 標題\n\n**重要**\n\n- 第一\n- 第二", StandardCharsets.UTF_8);
        assertEquals("markdown", service.analyze("markdown", file, Map.of()).path("sourceFormat").asText());
        var document = service.editable("markdown", file, Map.of());
        assertEquals("doc", document.path("type").asText());
        assertEquals("heading", document.path("content").get(0).path("type").asText());
        assertEquals("bold", document.path("content").get(1).path("content").get(0).path("marks").get(0).path("type").asText());
        assertThrows(ContentException.class, () -> service.editable("html", file, Map.of()));
    }

    @Test
    void C09_cssEscapesAndTableCellMeaningMatchLegacyFixtures() {
        var result = analyze("html", "<style>body{font-family:\"Segoe UI\"}.state::before{content:\"禁止\"}</style><svg><rect fill=\"u\\72l(&quot;#safe&quot;)\" style=\"fill:u\\72l('https://evil.test/x')\"/></svg><table><tr><td>允許</td><td><strong>禁止</strong></td></tr><tr><th>狀態</th><td><em>需核准</em></td></tr></table><ol start='5' reversed type='A'><li value='8'>核對</li><li>完成</li></ol>");
        String html = result.path("sanitizedHtml").asText();
        assertFalse(html.contains("evil.test"));
        assertTrue(html.contains("#safe"));
        assertTrue(html.contains("Segoe UI"));
        assertFalse(result.path("complete").asBoolean());
        JsonNode table = result.path("nodes").get(1);
        assertEquals("table", table.path("type").asText());
        assertTrue(table.path("headers").get(1).get(0).asBoolean());
        assertEquals("strong", table.path("cells").get(0).get(1).get(0).path("emphasis").asText());
        assertEquals(5, result.path("nodes").get(2).path("start").asInt());
        assertEquals(8, result.path("nodes").get(2).path("children").get(0).path("value").asInt());
    }

    @Test
    void C07_allFormatsRejectMalformedUtf8AndJsonDuplicates() {
        for (String format : new String[]{"text", "markdown", "html", "richtext"}) {
            assertEquals(422, assertThrows(ContentException.class, () -> service.analyze(format, new byte[]{(byte) 0xc3, 0x28})).status(), format);
        }
        assertThrows(ContentException.class, () -> analyze("richtext", "{\"type\":\"script\",\"type\":\"doc\"}"));
        assertThrows(ContentException.class, () -> analyze("richtext", "{\"type\":\"doc\"} {\"type\":\"doc\"}"));
    }

    @Test
    void C09_nestedFiguresAndTextRemainInSourceOrder() {
        var result = analyze("html", "<p>前文<span><svg><text>圖說</text></svg></span>後文</p>");
        assertEquals(3, result.path("nodes").size());
        assertEquals("前文", result.path("nodes").get(0).path("text").asText());
        assertEquals("figure", result.path("nodes").get(1).path("type").asText());
        assertEquals("後文", result.path("nodes").get(2).path("text").asText());
    }

    @Test
    void C12_configuredLargeTextUsesPathAndKeepsOriginalBytes() throws Exception {
        Path path = directory.resolve("large.txt");
        try (var output = Files.newOutputStream(path)) {
            byte[] chunk = "文件內容與空白  \n".repeat(400).getBytes(StandardCharsets.UTF_8);
            for (int index = 0; index < 1600; index++) output.write(chunk);
        }
        long size = Files.size(path);
        assertTrue(size > 10L * 1024 * 1024);
        var large = new ContentService(new ObjectMapper(), size);
        assertTrue(large.analyze("text", path, Map.of()).path("complete").asBoolean());
        assertEquals(size, Files.size(path));
        assertEquals(413, assertThrows(ContentException.class, () -> new ContentService(new ObjectMapper(), size - 1).analyze("text", path, Map.of())).status());
    }
}
