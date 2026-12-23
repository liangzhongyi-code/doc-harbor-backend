package com.docharbor.leave;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.UuidIdentifiers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Set;

public final class LeaveRules {
    public static final ZoneId ZONE = ZoneId.of("Asia/Taipei");
    public static final Set<String> FIELDS = Set.of("personId", "delegatePersonId", "allDay", "startAt", "endAt");
    private LeaveRules() {}

    public static ObjectNode input(ObjectNode input) {
        input.fieldNames().forEachRemaining(field -> {
            if (!FIELDS.contains(field) && !Set.of("revision", "actorPersonId", "status").contains(field))
                throw ApiException.invalid("假單含不支援的欄位。");
        });
        if (input.has("status") && !input.path("status").asText().equals("submitted"))
            throw ApiException.invalid("假單送出狀態由系統管理，取消請使用取消操作。");
        ObjectNode result = Json.object();
        for (String field : FIELDS) {
            if (!input.hasNonNull(field)) throw ApiException.invalid("請完整填寫請假人員、代理人與期間。");
            result.set(field, input.get(field));
        }
        validate(result);
        result.put("startAt",instant(result,"startAt").toString()).put("endAt",instant(result,"endAt").toString());
        return result;
    }

    public static void validate(JsonNode value) {
        for (String field : Set.of("personId", "delegatePersonId")) {
            if (!value.path(field).isTextual() || !UuidIdentifiers.isCanonical(value.path(field).asText()))
                throw ApiException.invalid("請選擇有效人員。");
        }
        if (value.path("personId").equals(value.path("delegatePersonId"))) throw ApiException.invalid("代理人不得與請假人員相同。");
        if (!value.path("allDay").isBoolean()) throw ApiException.invalid("全天欄位格式無效。");
        Instant start = instant(value, "startAt"), end = instant(value, "endAt");
        if (!start.isBefore(end)) throw ApiException.invalid("請假結束時間必須晚於開始時間。");
        if (value.path("allDay").asBoolean() && (!start.atZone(ZONE).toLocalTime().equals(LocalTime.MIDNIGHT)
                || !end.atZone(ZONE).toLocalTime().equals(LocalTime.MIDNIGHT)))
            throw ApiException.invalid("全天請假期間必須使用台北時間午夜，結束時間為最後請假日的翌日午夜。");
    }

    public static Instant instant(JsonNode value, String field) {
        try {
            if (!value.path(field).isTextual()) throw new IllegalArgumentException();
            return Instant.parse(value.path(field).asText());
        } catch (Exception failure) { throw ApiException.invalid("請提供含時區的有效請假時間。"); }
    }

    public static boolean same(JsonNode previous, JsonNode next) {
        for (String field : FIELDS) if (!previous.path(field).equals(next.path(field))) return false;
        return true;
    }
}
