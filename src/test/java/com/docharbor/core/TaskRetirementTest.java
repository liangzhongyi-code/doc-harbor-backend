package com.docharbor.core;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskRetirementTest {
    @Test void rejectsRemovedFieldsEvenWhenTheyAreEmptyOrNull() {
        for (String field : List.of("taskId", "taskIds", "mergedEventIds")) {
            assertEquals(422, assertThrows(ApiException.class, () -> TaskRetirement.rejectTaskFields(Json.object().putNull(field))).status());
            var input = Json.object();input.putArray(field);
            assertEquals(422, assertThrows(ApiException.class, () -> TaskRetirement.rejectTaskFields(input)).status());
        }
    }

    @Test void hidesLegacyReportAndIssueFieldsWithoutChangingStoredData() {
        var report = Json.object().put("kind", "report").put("completed", "手寫內容");
        report.putArray("taskIds").add("舊任務");report.putArray("mergedEventIds").add("舊事件");
        var visible = TaskRetirement.publicData(report);
        assertEquals("手寫內容", visible.path("completed").asText());assertFalse(visible.has("taskIds"));assertFalse(visible.has("mergedEventIds"));
        assertTrue(report.has("taskIds"));assertTrue(report.has("mergedEventIds"));
        var snapshot = Json.object().put("taskId", "舊任務").put("title", "問題");
        assertFalse(TaskRetirement.publicData(snapshot, "issue").has("taskId"));assertTrue(snapshot.has("taskId"));
    }

    @Test void doesNotRewriteDocumentsAnalysisOrOtherArbitraryNestedJson() {
        var response = Json.object().put("kind", "version");
        var sample = Json.object().put("kind", "report");sample.putArray("taskIds").add("文件中的範例");
        response.set("content", sample);response.set("analysis", sample.deepCopy());
        assertEquals(response, TaskRetirement.publicData(response));
        var page = Json.object();ArrayNode items = page.putArray("items");items.add(response);
        assertEquals(page, TaskRetirement.publicPage(page));
    }

    @Test void retiresOnlyTasksAndTaskDiscussionAndKeepsVersionComments() {
        assertTrue(TaskRetirement.retired(Json.object().put("kind", "task")));
        assertTrue(TaskRetirement.retired(Json.object().put("kind", "comment").put("scope", "task")));
        assertFalse(TaskRetirement.retired(Json.object().put("kind", "comment")));
        for (String kind : List.of("report", "duty", "delegation", "issue", "document"))
            assertDoesNotThrow(() -> TaskRetirement.requireAvailable(Json.object().put("kind", kind)));
    }
}
