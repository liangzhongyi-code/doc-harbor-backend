package com.docharbor.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.UUID;

public final class Json {
    private Json() { }
    public static ObjectNode object() { return JsonNodeFactory.instance.objectNode(); }
    public static String id() { return UUID.randomUUID().toString(); }
    public static String now() { return Instant.now().toString(); }
    public static String nullable(JsonNode node, String key) { return node.hasNonNull(key) ? node.get(key).asText() : null; }
    public static String text(JsonNode node, String key, int max) {
        if (!node.hasNonNull(key) || !node.get(key).isTextual()) throw ApiException.invalid("缺少欄位：" + key);
        String value = node.get(key).asText().strip();
        if (value.isEmpty() || value.length() > max) throw ApiException.invalid("欄位長度不合法：" + key); return value;
    }
    public static long revision(JsonNode node) {
        if (!node.has("revision") || !node.get("revision").isIntegralNumber() || !node.get("revision").canConvertToLong() || node.get("revision").asLong() < 1) throw ApiException.invalid("請提供有效 revision。");
        return node.get("revision").asLong();
    }
}
