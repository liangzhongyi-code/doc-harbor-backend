package com.docharbor.integration;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeliveryPolicyTest {
    @Test
    void websiteIntentHasStableEventIdAndCannotClaimMatrixIdentity() {
        var source = Json.object().put("eventId", "6aec9c52-9364-4d51-8d1a-84da876d4b6b").put("incidentId", "e17017c4-56f3-47b3-a8f3-5e4fe35ba927").put("sourceInstanceId", "da8d5f33-1b63-4f72-a397-fbf7693ac138")
                .put("action", "progress").put("status", "in_progress").put("actorPersonId", "70780392-d9b6-4e30-b5f2-fac7a5fd75e8").put("actorVerified", true).put("sender", "@admin:matrix").put("url", "https://evil.test");
        var result = DeliveryPolicy.outbound(source);
        assertEquals("6aec9c52-9364-4d51-8d1a-84da876d4b6b", result.path("eventId").asText());
        assertFalse(result.path("actorVerified").asBoolean());
        assertFalse(result.has("sender"));
        assertFalse(result.has("url"));
    }

    @Test
    void deliveryRequiresAcknowledgementAndStopsAfterBudgetOrAuthFailure() {
        assertEquals("delivered", DeliveryPolicy.status(1, 200, true));
        assertEquals("pending", DeliveryPolicy.status(1, 200, false));
        assertEquals("pending_attention", DeliveryPolicy.status(8, 503, false));
        assertEquals("pending_attention", DeliveryPolicy.status(1, 401, false));
        assertTrue(DeliveryPolicy.delay(3, "120").compareTo(Duration.ofSeconds(120)) >= 0);
        assertTrue(DeliveryPolicy.delay(200, "999999999").compareTo(Duration.ofHours(1)) <= 0);
    }

    @Test
    void producerCannotMoveIncidentOrReverseRecovery() {
        var next = Json.object().put("target", "target").put("projectKey", "project").put("monitorState", "recovered");
        assertDoesNotThrow(() -> DeliveryPolicy.validateAdvance("target", "project", "open", next));
        next.put("target", "other");
        assertThrows(ApiException.class, () -> DeliveryPolicy.validateAdvance("target", "project", "open", next));
        next.put("target", "target").put("monitorState", "open");
        assertThrows(ApiException.class, () -> DeliveryPolicy.validateAdvance("target", "project", "recovered", next));
    }
}
