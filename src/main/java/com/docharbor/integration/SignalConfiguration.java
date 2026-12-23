package com.docharbor.integration;

import com.docharbor.core.Json;
import com.docharbor.core.UuidIdentifiers;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.HashSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class SignalConfiguration {
    private static final Logger LOG=LoggerFactory.getLogger(SignalConfiguration.class);
    private SignalConfiguration() {}
    record Destination(URI uri, String token) {}
    static JsonNode load(ObjectMapper mapper, String filename) {
        if (filename == null || filename.isBlank()) return Json.object();
        try {
            Path path = Path.of(filename);
            if (Files.size(path) > 65536) return Json.object();
            try (Reader reader = Files.newBufferedReader(path)) {
                JsonNode config=mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(reader);
                if(!(config instanceof ObjectNode object)||!config.path("instances").isObject())return Json.object();
                ObjectNode normalized=object.deepCopy();ObjectNode instances=normalized.putObject("instances");
                Set<String> conflicts=new HashSet<>();
                var fields=config.path("instances").fields();
                while(fields.hasNext()){
                    var field=fields.next();
                    if(!UuidIdentifiers.isUuid(field.getKey())||!field.getValue().isObject()){
                        LOG.warn("SignalHarbor instance ignored: key must be a full UUID and value must be an object.");continue;
                    }
                    String id=UuidIdentifiers.canonical(field.getKey());
                    if(conflicts.contains(id))continue;
                    if(instances.has(id)){
                        instances.remove(id);conflicts.add(id);LOG.warn("SignalHarbor instance ignored: duplicate canonical UUID keys.");continue;
                    }
                    instances.set(id,field.getValue());
                }
                return normalized;
            }
        }catch(Exception exception){LOG.warn("SignalHarbor configuration unavailable; integration disabled; category={}",exception.getClass().getSimpleName());return Json.object();}
    }

    static Destination destination(JsonNode config, String instance) {
        if(!UuidIdentifiers.isUuid(instance))return null;
        JsonNode item = config.path("instances").path(UuidIdentifiers.canonical(instance));
        String address = item.path("outboundEndpoint").asText(), token = item.path("outboundToken").asText();
        if (address.isBlank() || token.isBlank() || token.length() > 4096 || token.matches("(?s).*[\\r\\n].*")) return null;
        try {
            URI uri = URI.create(address);
            if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getFragment() != null) return null;
            return new Destination(uri, token);
        } catch (IllegalArgumentException exception) { return null; }
    }
}
