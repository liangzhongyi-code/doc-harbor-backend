package com.docharbor.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ImportedImageEditingTest {
    @TempDir Path root;
    @Test void editableUsesImportedLocalImageWithoutChangingSourceBytes()throws Exception{
        var mapper=new ObjectMapper();var service=new ContentService(mapper,1024*1024);
        String token="old-image-token",local="new-local-image";
        byte[] original=("{\"schemaVersion\":1,\"document\":{\"type\":\"doc\",\"content\":[{\"type\":\"blockquote\",\"content\":[{\"type\":\"image\",\"attrs\":{\"attachmentId\":\""+token+"\",\"src\":\"attachment:"+token+"\",\"alt\":\"原圖\"}}]}]}}").getBytes(StandardCharsets.UTF_8);
        Path path=root.resolve("original.json");Files.write(path,original);
        var editable=service.editable("richtext",path,Map.of(token,local));var attrs=editable.path("content").get(0).path("content").get(0).path("attrs");
        assertEquals(local,attrs.path("attachmentId").asText());assertEquals("attachment:"+local,attrs.path("src").asText());assertEquals("原圖",attrs.path("alt").asText());assertArrayEquals(original,Files.readAllBytes(path));
        var analysis=service.analyze("richtext",mapper.writeValueAsBytes(editable),Map.of(local,local));assertTrue(analysis.path("sanitizedHtml").asText().contains("/api/attachments/"+local+"/content"));assertFalse(analysis.path("sanitizedHtml").asText().contains(token));
    }
}
