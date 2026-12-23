package com.docharbor.integration;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SignalUuidValidationTest {
    private static final String INSTANCE="da8d5f33-1b63-4f72-a397-fbf7693ac138";
    private static final String INCIDENT="e17017c4-56f3-47b3-a8f3-5e4fe35ba927";
    @TempDir Path temporary;
    private final ObjectMapper mapper=new ObjectMapper();

    private ObjectNode payload(){return Json.object().put("sourceInstanceId",INSTANCE).put("incidentId",INCIDENT).put("sourceRevision",1).put("target","api").put("monitorState","open").put("summary","timeout");}
    private Path settings(ObjectNode config)throws Exception{Path file=temporary.resolve("signal.json");Files.writeString(file,config.toString());return file;}

    @Test void instanceKeysAreValidatedAndCanonicalizedWithoutDisablingGoodInstances()throws Exception{
        ObjectNode config=Json.object();config.putObject("instances").putObject("bot-1").put("token","invalid-instance-token");
        config.withObject("instances").putObject(INSTANCE.toUpperCase(Locale.ROOT)).put("token","good-token").put("name","測試監控");
        var loaded=SignalConfiguration.load(mapper,settings(config).toString());
        assertFalse(loaded.path("instances").has("bot-1"));
        assertEquals("good-token",loaded.path("instances").path(INSTANCE).path("token").asText());
        assertEquals("測試監控",loaded.path("instances").path(INSTANCE).path("name").asText());
    }

    @Test void duplicateCanonicalInstanceKeysAreIgnoredInsteadOfOverwritingTokens()throws Exception{
        ObjectNode config=Json.object();var instances=config.putObject("instances");instances.putObject(INSTANCE).put("token","first-token");instances.putObject(INSTANCE.toUpperCase(Locale.ROOT)).put("token","second-token");
        assertFalse(SignalConfiguration.load(mapper,settings(config).toString()).path("instances").has(INSTANCE));
    }

    @Test void invalidIncidentIsRejectedAfterAuthenticationBeforeAnyDatabaseAccess()throws Exception{
        ObjectNode config=Json.object();config.putObject("instances").putObject(INSTANCE).put("token","test-token");
        var records=mock(RecordRepository.class);var manager=mock(PlatformTransactionManager.class);
        var controller=new SignalController(records,manager,mapper,settings(config).toString());
        ObjectNode malformed=payload().put("incidentId","1-1-1-1-1");
        assertEquals(401,assertThrows(ApiException.class,()->controller.incident("Bearer wrong",malformed)).status());
        assertEquals(422,assertThrows(ApiException.class,()->controller.incident("Bearer test-token",malformed)).status());
        verifyNoInteractions(records,manager);
    }

    @Test void incidentPolicyRejectsUuidAliasesAndCanonicalizesUppercase(){
        for(String invalid:new String[]{"incident","1-1-1-1-1",INCIDENT.replace("-","")," "+INCIDENT})assertEquals(422,assertThrows(ApiException.class,()->IncidentPolicy.sanitize(payload().put("incidentId",invalid))).status(),invalid);
        var canonical=IncidentPolicy.sanitize(payload().put("sourceInstanceId",INSTANCE.toUpperCase(Locale.ROOT)).put("incidentId",INCIDENT.toUpperCase(Locale.ROOT)));
        assertEquals(INSTANCE,canonical.path("sourceInstanceId").asText());assertEquals(INCIDENT,canonical.path("incidentId").asText());
    }
}
