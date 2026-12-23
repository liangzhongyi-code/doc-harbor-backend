package com.docharbor.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresSignalIntegrationTest {
    private static final String PROJECT="c1e70d29-0464-4f4e-a8dc-559ff97b688c";
    private static final String INSTANCE="da8d5f33-1b63-4f72-a397-fbf7693ac138";
    private static final String TOKEN="local-signal-integration-token";
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired SignalOutbox sender;
    private String csrf;
    private final String client=UUID.randomUUID().toString();

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();
        ObjectMapper mapper=new ObjectMapper();
        JsonNode config=mapper.readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());
        registry.add("spring.datasource.username",()->config.path("username").asText());
        registry.add("spring.datasource.password",()->config.path("password").asText());
        registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());
        registry.add("CREDENTIAL_KEY_FILE",()->root.resolve("deploy/secrets/credential-key.json").toString());
        ObjectNode signals=mapper.createObjectNode();
        ObjectNode instance=signals.putObject("instances").putObject(INSTANCE).put("token",TOKEN);
        instance.putObject("projectMap").put("mapped",PROJECT);
        signals.withObject("instances").putObject("invalid-display-name").put("token","must-be-ignored");
        Path filename=root.resolve("work/signal-integration-config.json");
        Files.writeString(filename,signals.toString());
        registry.add("SIGNAL_CONFIG_FILE",filename::toString);
        registry.add("AI_CONFIG_FILE",()->"");
    }

    @BeforeEach void setup()throws Exception{
        jdbc.update("INSERT INTO harbor_records(id,kind,state,data) VALUES(?,'project','active',?::jsonb) ON CONFLICT(id) DO NOTHING",PROJECT,body().put("name","Signal 整合測試專案").toString());
        csrf=json(mvc.perform(get("/api/me").header("Host","localhost:5180")).andReturn()).path("csrfToken").asText();
    }
    private ObjectNode body(){return mapper.createObjectNode();}
    private ObjectNode incident(){return body().put("sourceInstanceId",INSTANCE).put("incidentId",UUID.randomUUID().toString()).put("sourceRevision",1).put("target","test-target").put("projectKey","mapped").put("monitorState","open").put("summary","HTTP timeout token=never-store-this");}
    private MvcResult receive(ObjectNode input,String token)throws Exception{
        return mvc.perform(post("/api/integrations/signal-harbor/incidents").header("Host","localhost:5180").header("Authorization","Bearer "+token).contentType("application/json").content(input.toString())).andReturn();
    }
    private JsonNode received(ObjectNode input)throws Exception{MvcResult result=receive(input,TOKEN);assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private JsonNode json(MvcResult result)throws Exception{return mapper.readTree(result.getResponse().getContentAsString());}
    private MvcResult write(String method,String path,ObjectNode input,String key)throws Exception{
        MockHttpServletRequestBuilder request=switch(method){case "DELETE"->delete(path);case "PATCH"->patch(path);default->post(path);};
        return mvc.perform(request.header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",key).contentType("application/json").content(input.toString())).andReturn();
    }
    private JsonNode ok(String method,String path,ObjectNode input)throws Exception{MvcResult result=write(method,path,input,UUID.randomUUID().toString());assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}

    @Test void T18_invalidIncidentDoesNotWriteAndInvalidConfiguredInstanceDoesNotBlockReady()throws Exception{
        long incidents=jdbc.queryForObject("SELECT count(*) FROM signal_incidents",Long.class);
        long issues=jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='issue'",Long.class);
        ObjectNode invalid=incident().put("incidentId","1-1-1-1-1");
        assertEquals(401,receive(invalid,"wrong").getResponse().getStatus());
        assertEquals(422,receive(invalid,TOKEN).getResponse().getStatus());
        assertEquals(incidents,jdbc.queryForObject("SELECT count(*) FROM signal_incidents",Long.class));
        assertEquals(issues,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='issue'",Long.class));
        assertEquals(401,receive(incident().put("sourceInstanceId","invalid-display-name"),"must-be-ignored").getResponse().getStatus());
        assertEquals(200,mvc.perform(get("/api/health/ready").header("Host","localhost:5180")).andReturn().getResponse().getStatus());
    }

    @Test void T18_uppercaseUuidReplaysTheSameIncidentAndAdvancesItsRevision()throws Exception{
        ObjectNode input=incident();JsonNode first=received(input);
        ObjectNode uppercase=input.deepCopy().put("sourceInstanceId",INSTANCE.toUpperCase(Locale.ROOT)).put("incidentId",input.path("incidentId").asText().toUpperCase(Locale.ROOT));
        assertEquals(first.path("id"),received(uppercase).path("id"));
        assertEquals(2,received(uppercase.put("sourceRevision",2)).path("sourceRevision").asLong());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM signal_incidents WHERE source_instance_id=? AND incident_id=?",Integer.class,INSTANCE,input.path("incidentId").asText()));
    }

    @Test void T18_requiresConfiguredProducerCredentialWithoutBrowserCsrf()throws Exception{
        ObjectNode input=incident();
        assertEquals(401,receive(input,"wrong").getResponse().getStatus());
        assertEquals(401,receive(input.deepCopy().put("sourceInstanceId","forged-producer"),TOKEN).getResponse().getStatus());
        String id=received(input).path("id").asText();
        String stored=jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,id);
        assertFalse(stored.contains("never-store-this"));
        assertEquals(PROJECT,jdbc.queryForObject("SELECT project_id FROM harbor_records WHERE id=?",String.class,id));
    }

    @Test void T18_sameRevisionReplaysButDifferentPayloadConflicts()throws Exception{
        ObjectNode input=incident();JsonNode first=received(input),second=received(input);
        assertEquals(first.path("id"),second.path("id"));
        assertEquals(409,receive(input.deepCopy().put("summary","different visible content"),TOKEN).getResponse().getStatus());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM signal_incidents WHERE source_instance_id=? AND incident_id=?",Integer.class,INSTANCE,input.path("incidentId").asText()));
    }

    @Test void T18_olderRecoveryDoesNotOverwriteAndNewRecoveryCannotRegress()throws Exception{
        ObjectNode input=incident().put("sourceRevision",2);String id=received(input).path("id").asText();
        JsonNode older=received(input.deepCopy().put("sourceRevision",1).put("monitorState","recovered"));
        assertTrue(older.path("ignoredOlderRevision").asBoolean());
        assertEquals("open",jdbc.queryForObject("SELECT data->>'monitorState' FROM harbor_records WHERE id=?",String.class,id));
        received(input.deepCopy().put("sourceRevision",3).put("monitorState","recovered"));
        assertEquals(409,receive(input.deepCopy().put("sourceRevision",4),TOKEN).getResponse().getStatus());
        assertEquals(409,receive(input.deepCopy().put("sourceRevision",4).put("target","other").put("monitorState","recovered"),TOKEN).getResponse().getStatus());
    }

    @Test void T18_trashAndPermanentDeletionKeepDedupTombstone()throws Exception{
        ObjectNode input=incident();String id=received(input).path("id").asText();
        JsonNode trashed=ok("DELETE","/api/issues/"+id,body().put("revision",1));
        assertEquals("trashed",received(input.deepCopy().put("sourceRevision",2)).path("state").asText());
        ok("POST","/api/trash/"+id+"/purge",body().put("revision",trashed.path("revision").asLong()).put("confirm",true));
        JsonNode after=received(input.deepCopy().put("sourceRevision",3).put("monitorState","recovered"));
        assertEquals(id,after.path("id").asText());assertEquals("purged",after.path("state").asText());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM signal_incidents WHERE incident_id=?",Integer.class,input.path("incidentId").asText()));
    }

    @Test void T18_unknownMappingRemainsGlobalAndNeverGuessesAProject()throws Exception{
        ObjectNode input=incident().put("projectKey","unknown");String id=received(input).path("id").asText();
        assertNull(jdbc.queryForObject("SELECT project_id FROM harbor_records WHERE id=?",String.class,id));
        assertEquals("true",jdbc.queryForObject("SELECT data->>'mappingRequired' FROM harbor_records WHERE id=?",String.class,id));
    }

    @Test void T19_updateAndOutboxCommitTogetherAndRemainUnverifiedWithoutDestination()throws Exception{
        String id=received(incident()).path("id").asText();String key=UUID.randomUUID().toString();
        ObjectNode input=body().put("revision",1).put("status","in_progress").put("actorVerified",true).put("sender","@forged:matrix");
        assertEquals(200,write("PATCH","/api/issues/"+id,input,key).getResponse().getStatus());
        assertEquals(200,write("PATCH","/api/issues/"+id,input,key).getResponse().getStatus());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM signal_outbox WHERE issue_id=?",Integer.class,id));
        JsonNode payload=mapper.readTree(jdbc.queryForObject("SELECT payload::text FROM signal_outbox WHERE issue_id=?",String.class,id));
        assertFalse(payload.path("actorVerified").asBoolean());assertFalse(payload.has("sender"));
        assertEquals(409,write("PATCH","/api/issues/"+id,input,UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM signal_outbox WHERE issue_id=?",Integer.class,id));
        sender.processOne();
        assertEquals("pending",jdbc.queryForObject("SELECT status FROM signal_outbox WHERE issue_id=?",String.class,id));
        assertEquals(0,jdbc.queryForObject("SELECT attempts FROM signal_outbox WHERE issue_id=?",Integer.class,id));
        JsonNode current=json(mvc.perform(get("/api/issues/"+id).header("Host","localhost:5180")).andReturn());
        assertTrue(current.path("syncStatus").asText().contains("未驗證"));
        assertEquals(2,current.path("revision").asLong());
    }

}
