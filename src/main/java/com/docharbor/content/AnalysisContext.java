package com.docharbor.content;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.HashSet;
import java.util.Set;

final class AnalysisContext {
    final ObjectMapper mapper;
    final ObjectNode result;
    final ArrayNode nodes;
    final ArrayNode headings;
    final ArrayNode warnings;
    final Set<String> ids = new HashSet<>();
    int count;

    AnalysisContext(ObjectMapper mapper, String format) {
        this.mapper = mapper;
        result = mapper.createObjectNode().put("sourceFormat", format).put("complete", true);
        nodes = result.putArray("nodes");
        headings = result.putArray("headings");
        warnings = result.putArray("warnings");
        result.putArray("attachmentTokens");
        result.putArray("extractedLinks");
    }

    void warn(String code, String message) {
        for (var warning : warnings) if (warning.path("code").asText().equals(code) && warning.path("message").asText().equals(message)) return;
        warnings.addObject().put("code", code).put("message", message);
        result.put("complete", false);
    }

    void visit(int depth, int maximumDepth) {
        if (++count > 20_000 || depth > maximumDepth) throw new ContentException(413, "CONTENT_COMPLEXITY_LIMIT", "文件節點數量或巢狀深度超出限制。");
    }

    String headingId(String requested) {
        String base = requested.matches("[A-Za-z_][A-Za-z0-9_.:-]{0,100}") ? requested : "heading-" + (headings.size() + 1);
        String candidate = base;
        for (int suffix = 2; !ids.add(candidate); suffix++) candidate = base + "-" + suffix;
        return candidate;
    }

    static boolean https(String value) {
        if (value == null || value.length() > 4096 || value.chars().anyMatch(c -> c <= 32 || c == 127 || c == '\\')) return false;
        try {
            URI uri = new URI(value);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() >= 1 && uri.getPort() <= 65535);
        } catch (URISyntaxException exception) { return false; }
    }

    static boolean fragment(String value) { return value != null && value.matches("#[A-Za-z_][A-Za-z0-9_.:-]{0,100}"); }
    static ContentException invalid(String message) { return new ContentException(422, "INVALID_CONTENT", message); }
}
