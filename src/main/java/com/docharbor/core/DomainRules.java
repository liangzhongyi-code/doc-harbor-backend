package com.docharbor.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Objects;
import java.util.Set;

public final class DomainRules {
    private DomainRules() { }
    public static void validateParent(String projectId, String requirementId) {
        if ((projectId == null || projectId.isBlank()) == (requirementId == null || requirementId.isBlank())) throw ApiException.invalid("文件必須指定唯一的專案或需求父層。");
    }
    public static void validatePublish(String base, String expected, String current) {
        if (!Objects.equals(base, current) || !Objects.equals(expected, current)) throw ApiException.conflict();
    }
    public static void validateRevision(long expected, long current) { if (expected != current) throw ApiException.conflict(); }
    public static String apiUrl(String raw, Set<String> origins) {
        try {
            if (raw == null || raw.length() > 2048 || raw.chars().anyMatch(c -> c < 32 || c == 127)) throw new IllegalArgumentException();
            URI uri = URI.create(raw);
            String origin = uri.getScheme() + "://" + uri.getHost() + (uri.getPort() == -1 || uri.getPort() == 443 ? "" : ":" + uri.getPort());
            String decoded = URLDecoder.decode(raw, StandardCharsets.UTF_8).toLowerCase();
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || !origins.contains(origin)
                    || decoded.matches("(?s).*(?:[?&#;]|^)(?:access[_-]?token|token|api[_-]?key|password|secret|authorization)=.*")) throw new IllegalArgumentException();
            return raw;
        } catch (RuntimeException e) { throw ApiException.invalid("請使用部署允許的 HTTPS ApiFlow 網址，且不可含帳密或 Token。"); }
    }
    public static String canonical(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode();
            var keys = new ArrayList<String>(); node.fieldNames().forEachRemaining(keys::add); Collections.sort(keys);
            for (String key : keys) result.set(key, canonicalNode(node.get(key)));
            return result.toString();
        }
        return canonicalNode(node).toString();
    }
    private static JsonNode canonicalNode(JsonNode node) {
        if (node.isObject()) {
            ObjectNode result = JsonNodeFactory.instance.objectNode(); var keys = new ArrayList<String>(); node.fieldNames().forEachRemaining(keys::add); Collections.sort(keys);
            for (String key : keys) result.set(key, canonicalNode(node.get(key))); return result;
        }
        if (node.isArray()) { var result = JsonNodeFactory.instance.arrayNode(); node.forEach(child -> result.add(canonicalNode(child))); return result; }
        return node;
    }
}
