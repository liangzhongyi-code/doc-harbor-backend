package com.docharbor.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.docharbor.core.ApiException;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Set;

final class ReviewJobPolicy {
    static boolean leaseExpired(JsonNode job, Instant now) {
        if (!job.path("status").asText().equals("running")) return false;
        try { return !Instant.parse(job.path("leaseUntil").asText()).isAfter(now); }
        catch (DateTimeException exception) { return true; }
    }
    static boolean acceptsResult(JsonNode job, String leaseId, Instant now) {
        return job.path("state").asText().equals("active") && job.path("status").asText().equals("running")
                && job.path("leaseId").asText().equals(leaseId) && !leaseExpired(job, now);
    }
    static JsonNode suggestions(JsonNode response) {
        if (!response.isObject() || response.size() != 1 || !response.path("suggestions").isArray() || response.path("suggestions").size() > 50) throw invalid();
        for (JsonNode item : response.path("suggestions")) {
            if (!item.isObject() || item.size() != 2 || !item.path("title").isTextual() || !item.path("description").isTextual()
                    || item.path("title").asText().isBlank() || item.path("title").asText().length() > 300
                    || item.path("description").asText().isBlank() || item.path("description").asText().length() > 4000) throw invalid();
        }
        return response.path("suggestions").deepCopy();
    }
    private static ApiException invalid() { return new ApiException(422, "INVALID_AI_RESPONSE", "AI 回應不符合建議格式，請確認後重試。"); }
}
