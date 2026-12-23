package com.docharbor.integration;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class IncidentPolicyTest {
    @Test void T18_acceptsOnlyNarrowRedactedPayload() {
        var input=Json.object().put("sourceInstanceId","da8d5f33-1b63-4f72-a397-fbf7693ac138").put("incidentId","e17017c4-56f3-47b3-a8f3-5e4fe35ba927").put("sourceRevision",1).put("target","api").put("projectKey","doc").put("monitorState","open").put("summary","HTTP timeout token=secret-value");
        var result=IncidentPolicy.sanitize(input);
        assertFalse(result.path("summary").asText().contains("secret-value"));
        assertEquals(1,result.path("sourceRevision").asInt());
    }
    @Test void T18_rejectsArbitraryLogAndCommandPayload() {
        var input=Json.object().put("sourceInstanceId","da8d5f33-1b63-4f72-a397-fbf7693ac138").put("incidentId","e17017c4-56f3-47b3-a8f3-5e4fe35ba927").put("sourceRevision",1).put("monitorState","open").put("target","api").put("summary","error").put("rawLog","sensitive full log");
        assertThrows(ApiException.class,()->IncidentPolicy.sanitize(input));
    }
    @Test void T18_rejectsInvalidSourceRevision() {
        assertThrows(ApiException.class,()->IncidentPolicy.sanitize(Json.object().put("sourceRevision",0)));
    }
    @Test void T18_rejectsOverflowAndStructuredProjectKeys() {
        var input=Json.object().put("sourceInstanceId","da8d5f33-1b63-4f72-a397-fbf7693ac138").put("incidentId","e17017c4-56f3-47b3-a8f3-5e4fe35ba927").put("sourceRevision",new BigInteger("18446744073709551617")).put("monitorState","open").put("target","api").put("summary","error");
        assertThrows(ApiException.class,()->IncidentPolicy.sanitize(input));
        input.put("sourceRevision",1).putArray("projectKey").add("cross-scope");
        assertThrows(ApiException.class,()->IncidentPolicy.sanitize(input));
    }
    @Test void T18_masksQuotedSecretsAndCredentialUrls() {
        var input=Json.object().put("sourceInstanceId","da8d5f33-1b63-4f72-a397-fbf7693ac138").put("incidentId","e17017c4-56f3-47b3-a8f3-5e4fe35ba927").put("sourceRevision",1).put("monitorState","open").put("target","api").put("summary","{\"password\":\"private phrase\",\"api_key\":\"abc-secret\"} https://name:credential@internal/path");
        String summary=IncidentPolicy.sanitize(input).path("summary").asText();
        assertFalse(summary.contains("private phrase"));
        assertFalse(summary.contains("abc-secret"));
        assertFalse(summary.contains("name:credential"));
    }
}
