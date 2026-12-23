package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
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
class PostgresDeploymentBoundaryTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    private String csrf;
    private final String client=UUID.randomUUID().toString();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();JsonNode config=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());registry.add("spring.datasource.username",()->config.path("username").asText());registry.add("spring.datasource.password",()->config.path("password").asText());
        registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());registry.add("CREDENTIAL_KEY_FILE",()->root.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("AI_CONFIG_FILE",()->"");registry.add("SIGNAL_CONFIG_FILE",()->"");
    }
    @BeforeEach void setup()throws Exception{csrf=json(mvc.perform(get("/api/me").header("Host","localhost:5180")).andReturn()).path("csrfToken").asText();}
    private ObjectNode body(){return mapper.createObjectNode();}
    private JsonNode json(MvcResult result)throws Exception{return mapper.readTree(result.getResponse().getContentAsString());}
    private MvcResult write(String method,String path,ObjectNode input)throws Exception{
        MockHttpServletRequestBuilder request=switch(method){case "DELETE"->delete(path);case "PATCH"->patch(path);default->post(path);};
        return mvc.perform(request.header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",UUID.randomUUID().toString()).contentType("application/json").content(input.toString())).andReturn();
    }
    private JsonNode ok(String method,String path,ObjectNode input)throws Exception{MvcResult result=write(method,path,input);assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private String project()throws Exception{return ok("POST","/api/projects",body().put("name","驗收邊界 "+UUID.randomUUID())).path("id").asText();}
    private String person()throws Exception{return ok("POST","/api/people",body().put("name","驗收人員")).path("id").asText();}
    private ObjectNode page(String title,String text){ObjectNode input=body().put("title",title).putNull("baseLatestVersionId");ObjectNode doc=body().put("type","doc"),paragraph=body().put("type","paragraph");paragraph.putArray("content").add(body().put("type","text").put("text",text));doc.putArray("content").add(paragraph);input.set("content",doc);return input;}
    private JsonNode read(String kind,String id)throws Exception{MvcResult result=mvc.perform(get("/api/"+kind+"/"+id).header("Host","localhost:5180")).andReturn();assertEquals(200,result.getResponse().getStatus());return json(result);}
    private long count(String project,String kind){return jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind=?",Long.class,project,kind);}
    private String stored(String id){return jdbc.queryForObject("SELECT jsonb_build_object('state',state,'revision',revision,'data',data)::text FROM harbor_records WHERE id=?",String.class,id);}
    private long events(String id){return jdbc.queryForObject("SELECT count(*) FROM collaboration_events WHERE record_id=?",Long.class,id);}

    @Test void healthHasSeparateLivenessReadinessAndCompatibleAlias()throws Exception{
        assertEquals(200,mvc.perform(get("/api/health/live")).andReturn().getResponse().getStatus());
        assertEquals(200,mvc.perform(get("/api/health/ready")).andReturn().getResponse().getStatus());
        assertEquals(200,mvc.perform(get("/health")).andReturn().getResponse().getStatus());
    }
    @Test void readinessDetectsMissingBusinessTableWithoutBreakingLiveness()throws Exception{
        jdbc.execute("ALTER TABLE collaboration_events RENAME TO collaboration_events_health_probe");
        try{assertEquals(503,mvc.perform(get("/health")).andReturn().getResponse().getStatus());assertEquals(200,mvc.perform(get("/api/health/live")).andReturn().getResponse().getStatus());}
        finally{jdbc.execute("ALTER TABLE collaboration_events_health_probe RENAME TO collaboration_events");}
    }
}
