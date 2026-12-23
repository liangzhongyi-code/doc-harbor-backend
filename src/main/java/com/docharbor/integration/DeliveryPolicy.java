package com.docharbor.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.UuidIdentifiers;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

final class DeliveryPolicy {
    static ObjectNode outbound(JsonNode stored) {
        ObjectNode result = Json.object();
        for(String field:new String[]{"eventId","incidentId","sourceInstanceId"}){
            if(!stored.path(field).isTextual()||!UuidIdentifiers.isUuid(stored.path(field).textValue()))throw ApiException.invalid("監控處理意向識別碼必須是完整 UUID。");
            result.put(field,UuidIdentifiers.canonical(stored.path(field).textValue()));
        }
        for (String field : new String[]{"action", "status"}) result.put(field, Json.text(stored, field, 200));
        if (!Set.of("progress", "claim", "release", "close").contains(result.path("action").asText())) throw ApiException.invalid("不支援的監控處理意向。");
        result.put("actorVerified", false).put("actorSource", "docharbor-unverified");
        if(stored.hasNonNull("actorPersonId")){
            if(!stored.path("actorPersonId").isTextual()||!UuidIdentifiers.isUuid(stored.path("actorPersonId").textValue()))throw ApiException.invalid("自選人員識別碼格式無效。");
            result.put("actorPersonId",UuidIdentifiers.canonical(stored.path("actorPersonId").textValue()));
        }
        return result;
    }
    static String status(int attempts, int httpStatus, boolean acknowledged) {
        if (httpStatus >= 200 && httpStatus < 300 && acknowledged) return "delivered";
        if (attempts >= 8 || httpStatus == 401 || httpStatus == 403 || httpStatus >= 400 && httpStatus < 500 && httpStatus != 408 && httpStatus != 429) return "pending_attention";
        return "pending";
    }
    static Duration delay(int attempts, String retryAfter) {
        long seconds = Math.min(1800, 5L << Math.min(8, Math.max(0, attempts - 1)));
        long requested = 0;
        try { requested = Long.parseLong(retryAfter); }
        catch (Exception exception) {
            try { requested = Duration.between(Instant.now(), ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds(); }
            catch (Exception ignored) { }
        }
        seconds = Math.max(seconds, Math.min(3600, requested));
        return Duration.ofSeconds(Math.min(3600, seconds + ThreadLocalRandom.current().nextLong(1, 6)));
    }
    static void validateAdvance(String target, String projectKey, String monitorState, JsonNode next) {
        if (!Objects.equals(target, next.path("target").asText()) || !Objects.equals(projectKey, next.path("projectKey").asText())) {
            throw new ApiException(409, "INCIDENT_SCOPE_CHANGED", "既有 incident 不可改變目標或專案來源。");
        }
        if ("recovered".equals(monitorState) && !next.path("monitorState").asText().equals("recovered")) {
            throw new ApiException(409, "INCIDENT_STATE_REGRESSION", "已恢復 incident 不可回到異常；新的異常必須使用新的 incidentId。");
        }
    }
}
