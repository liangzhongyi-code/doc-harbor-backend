package com.docharbor.leave;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LeaveRulesTest {
    private ObjectNode input() {
        return Json.object().put("personId", "10000000-0000-4000-8000-000000000001")
                .put("delegatePersonId", "10000000-0000-4000-8000-000000000002").put("allDay", false)
                .put("startAt", "2026-11-20T17:00:00+08:00").put("endAt", "2026-11-20T18:00:00+08:00");
    }
    @Test void timedInputNormalizesToUtcAndAllowsExactlyTouchingPeriods() {
        var result = LeaveRules.input(input());
        assertEquals("2026-11-20T09:00:00Z", result.path("startAt").asText());
        assertEquals("2026-11-20T10:00:00Z", result.path("endAt").asText());
        assertTrue(LeaveRules.same(result, LeaveRules.input(result.deepCopy())));
    }
    @Test void allDayRequiresTaipeiMidnightsWithExclusiveEnd() {
        ObjectNode value = input().put("allDay", true).put("startAt", "2027-01-17T16:00:00Z").put("endAt", "2027-01-22T16:00:00Z");
        assertDoesNotThrow(() -> LeaveRules.input(value));
        value.put("endAt", "2027-01-22T17:00:00Z");
        assertThrows(ApiException.class, () -> LeaveRules.input(value));
    }
    @Test void missingFieldsEqualPeopleInvalidIntervalsAndReasonsAreRejected() {
        ObjectNode missing = input(); missing.remove("allDay"); assertThrows(ApiException.class, () -> LeaveRules.input(missing));
        assertThrows(ApiException.class, () -> LeaveRules.input(input().put("delegatePersonId", input().path("personId").asText())));
        assertThrows(ApiException.class, () -> LeaveRules.input(input().put("endAt", input().path("startAt").asText())));
        assertThrows(ApiException.class, () -> LeaveRules.input(input().put("reason", "不應收集")));
        assertThrows(ApiException.class, () -> LeaveRules.input(input().put("status", "approved")));
    }
    @Test void notificationRetryHonorsRetryAfterAndStopsTerminalFailures() {
        Instant now = Instant.parse("2026-12-03T01:00:00Z");
        assertEquals(Duration.ofSeconds(120), LeaveNotificationService.delay(1, "120", now));
        assertEquals(Duration.ofSeconds(3600), LeaveNotificationService.delay(1, "999999", now));
        assertEquals(Duration.ofSeconds(5), LeaveNotificationService.delay(1, "invalid", now));
        assertFalse(LeaveNotificationService.terminal(429, 2)); assertFalse(LeaveNotificationService.terminal(500, 7));
        assertTrue(LeaveNotificationService.terminal(401, 1)); assertTrue(LeaveNotificationService.terminal(200, 8));
    }
}
