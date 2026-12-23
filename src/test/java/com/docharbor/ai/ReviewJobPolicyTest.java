package com.docharbor.ai;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReviewJobPolicyTest {
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void runningJobExpiresAndRequiresConfirmationInsteadOfAutomaticRetry() {
        var job = Json.object().put("status", "running").put("leaseUntil", "2026-11-30T23:59:59Z");
        assertTrue(ReviewJobPolicy.leaseExpired(job, now));
        job.put("status", "queued");
        assertFalse(ReviewJobPolicy.leaseExpired(job, now));
        job.put("status", "running").remove("leaseUntil");
        assertTrue(ReviewJobPolicy.leaseExpired(job, now));
    }

    @Test
    void cancelledExpiredOrDifferentLeaseNeverAcceptsLateResult() {
        var job = Json.object().put("status", "running").put("leaseId", "a").put("leaseUntil", "2026-12-01T00:02:00Z").put("state", "active");
        assertTrue(ReviewJobPolicy.acceptsResult(job, "a", now));
        assertFalse(ReviewJobPolicy.acceptsResult(job, "b", now));
        job.put("status", "cancelled");
        assertFalse(ReviewJobPolicy.acceptsResult(job, "a", now));
        job.put("status", "running").put("state", "trashed");
        assertFalse(ReviewJobPolicy.acceptsResult(job, "a", now));
    }

    @Test
    void providerSuggestionsHaveFiniteSchemaAndCannotInjectCommands() {
        var response = Json.object();
        response.putArray("suggestions").addObject().put("title", "狀態缺漏").put("description", "補上錯誤狀態。");
        assertEquals(1, ReviewJobPolicy.suggestions(response).size());
        ((ObjectNode)response.path("suggestions").get(0)).put("command", "curl https://evil.test");
        assertThrows(ApiException.class, () -> ReviewJobPolicy.suggestions(response));
        response.putArray("suggestions").add("arbitrary");
        assertThrows(ApiException.class, () -> ReviewJobPolicy.suggestions(response));
    }
}
