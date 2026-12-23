package com.docharbor.leave;

import com.docharbor.core.UuidIdentifiers;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

public record LeaveNotificationConfiguration(String sourceInstanceId, URI endpoint, String token) {
    public static LeaveNotificationConfiguration load(ObjectMapper mapper, String filename) {
        if (filename == null || filename.isBlank()) return null;
        try {
            Path path = Path.of(filename);
            if (Files.size(path) > 65536) return null;
            try (Reader reader = Files.newBufferedReader(path)) {
                JsonNode root = mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(reader);
                String source = root.path("sourceInstanceId").asText(), target = root.path("outboundEndpoint").asText(), token = root.path("outboundToken").asText();
                if (!UuidIdentifiers.isUuid(source) || token.isBlank() || token.length() > 4096 || token.matches("(?s).*[\\r\\n].*")) return null;
                URI uri = URI.create(target);
                if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null) return null;
                return new LeaveNotificationConfiguration(UuidIdentifiers.canonical(source), uri, token);
            }
        } catch (Exception failure) { return null; }
    }
}
