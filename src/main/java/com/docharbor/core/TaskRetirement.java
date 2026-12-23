package com.docharbor.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

public final class TaskRetirement {
    private TaskRetirement() {}

    public static boolean retired(JsonNode row) {
        return row.path("kind").asText().equals("task")
                || row.path("kind").asText().equals("comment") && row.path("scope").asText().equals("task");
    }

    public static void requireAvailable(JsonNode row) {
        if (retired(row)) throw ApiException.missing();
    }

    public static void rejectTaskFields(ObjectNode input) {
        for (String field : List.of("taskId", "taskIds", "mergedEventIds")) {
            if (input.has(field)) throw ApiException.invalid("任務功能已移除，請移除任務關聯欄位。");
        }
    }

    public static String visibleSql(String alias) {
        return alias + ".kind<>'task' AND NOT (" + alias + ".kind='comment' AND coalesce("
                + alias + ".data->>'scope','version')='task')";
    }

    public static JsonNode publicData(JsonNode source) {
        if (source == null) return null;
        JsonNode result = source.deepCopy();
        if (result instanceof ObjectNode object) stripFields(object, object.path("kind").asText());
        return result;
    }

    public static JsonNode publicData(JsonNode source, String kind) {
        JsonNode result = publicData(source);
        if (result instanceof ObjectNode object) stripFields(object, kind);
        return result;
    }

    private static void stripFields(ObjectNode object, String kind) {
        if (kind.equals("report")) object.remove(List.of("taskIds", "mergedEventIds"));
        if (kind.equals("issue")) object.remove("taskId");
    }

    public static JsonNode publicPage(JsonNode source) {
        ObjectNode result = source.deepCopy();
        var items = result.withArray("items");
        for (int index = 0; index < items.size(); index++) items.set(index, publicData(items.get(index)));
        return result;
    }
}
