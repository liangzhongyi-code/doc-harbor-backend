package com.docharbor.backup;

import com.docharbor.core.TxService;
import com.docharbor.core.DomainRules;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BackupCanonicalJsonTest {
    @Test void matchesFixedJavascriptChecksumsWithoutChangingLiteralEscapes()throws Exception{
        ObjectMapper mapper=new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        for(String name:new String[]{"v1-control-characters.json","v1-javascript-numbers.json"}){
            ObjectNode manifest;
            try(InputStream input=getClass().getResourceAsStream("/backup/"+name)){assertNotNull(input);manifest=(ObjectNode)mapper.readTree(input);}
            String expected=manifest.remove("manifestHash").asText(),canonical=BackupCanonicalJson.canonical(manifest);
            assertEquals(expected,TxService.sha256(canonical.getBytes(StandardCharsets.UTF_8)),name);
            assertEquals(expected,BackupCanonicalJson.sha256(manifest),name);
            assertEquals(manifest.path("comments").get(0).path("body"),mapper.readTree(canonical).path("comments").get(0).path("body"),name);
        }
    }

    @Test void streamingHashMatchesCanonicalUtf8ForUnicodeEscapesAndNumbers()throws Exception{
        ObjectNode value=new ObjectMapper().createObjectNode().put("字串","繁體中文😀\n\"\\\u0001");
        value.put("unpaired",Character.toString((char)0xD800)).put("double",0.0000001);
        value.putArray("numbers").add(new BigDecimal("1e-7")).add(new BigDecimal("1e21")).add(new BigDecimal("-0.000000"));
        assertEquals(TxService.sha256(BackupCanonicalJson.canonical(value).getBytes(StandardCharsets.UTF_8)),BackupCanonicalJson.sha256(value));
        assertEquals(TxService.sha256(DomainRules.canonical(value).getBytes(StandardCharsets.UTF_8)),BackupCanonicalJson.legacyJavaSha256(value));
    }
}
