package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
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
class PostgresWorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    private String csrf;
    private final String client=UUID.randomUUID().toString();

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        Path root=Path.of(".").toAbsolutePath().normalize();
        JsonNode config=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());
        registry.add("spring.datasource.username",()->config.path("username").asText());
        registry.add("spring.datasource.password",()->config.path("password").asText());
        registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());
        registry.add("CREDENTIAL_KEY_FILE",()->root.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("harbor.allowed-api-origins",()->"https://api.example.test");
    }
    @BeforeEach void prepare() throws Exception { csrf=json(mvc.perform(get("/api/me").header("Host","localhost:5180")).andReturn()).path("csrfToken").asText(); }
    private ObjectNode body(){return mapper.createObjectNode();}
    private MockHttpServletRequestBuilder headers(MockHttpServletRequestBuilder request,String key){return request.header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",key).contentType("application/json");}
    private MvcResult write(String method,String path,JsonNode input,String key)throws Exception{return mvc.perform(headers(switch(method){case "PATCH"->patch(path);case "DELETE"->delete(path);default->post(path);},key).content(input.toString())).andReturn();}
    private JsonNode ok(String method,String path,JsonNode input)throws Exception{MvcResult result=write(method,path,input,UUID.randomUUID().toString());assertTrue(result.getResponse().getStatus()<300,result.getResponse().getContentAsString());return json(result);}
    private JsonNode json(MvcResult result)throws Exception{return mapper.readTree(result.getResponse().getContentAsString());}
    private JsonNode project()throws Exception{return ok("POST","/api/projects",body().put("name","整合驗證 "+UUID.randomUUID()));}
    private JsonNode person()throws Exception{return ok("POST","/api/people",body().put("name","測試人員 "+UUID.randomUUID()));}

    @Test void UuidV2_requestAndActorIdentifiersRejectLooseFormatsBeforeDatabaseWrites()throws Exception{
        for(String field:List.of("X-Client-Id","Idempotency-Key"))for(String invalid:List.of("1-1-1-1-1","not-a-uuid",UUID.randomUUID().toString().replace("-",""))){
            var request=headers(post("/api/projects"),UUID.randomUUID().toString()).with(value->{value.removeHeader(field);value.addHeader(field,invalid);return value;});
            var result=mvc.perform(request.content(body().put("name","拒絕寬鬆格式").toString())).andReturn();
            assertEquals(422,result.getResponse().getStatus(),field+":"+invalid);
        }
        for(boolean header:List.of(false,true)){
            var input=body().put("name","拒絕非法自選人員");var request=headers(post("/api/projects"),UUID.randomUUID().toString());
            if(header)request.header("X-Actor-Person-Id","not-a-uuid");else input.put("actorPersonId","not-a-uuid");
            assertEquals(422,mvc.perform(request.content(input.toString())).andReturn().getResponse().getStatus());
        }
    }

    @Test void UuidV2_uppercaseRequestKeysReplayAndActorAuditAndEventsStayUnverified()throws Exception{
        String actor=person().path("id").asText(),key=UUID.randomUUID().toString(),requestClient="a2891ae2-72b0-4baa-ab10-cbc34b9351ac";
        var input=body().put("name","UUID冪等 "+key).put("actorPersonId",actor);
        var first=mvc.perform(headers(post("/api/projects"),key.toUpperCase(Locale.ROOT)).header("X-Actor-Person-Id",actor.toUpperCase(Locale.ROOT)).content(input.toString()).with(request->{request.removeHeader("X-Client-Id");request.addHeader("X-Client-Id",requestClient.toUpperCase(Locale.ROOT));return request;})).andReturn();
        var second=mvc.perform(headers(post("/api/projects"),key).header("X-Actor-Person-Id",actor).content(input.toString()).with(request->{request.removeHeader("X-Client-Id");request.addHeader("X-Client-Id",requestClient);return request;})).andReturn();
        assertEquals(200,first.getResponse().getStatus());assertEquals(200,second.getResponse().getStatus());assertEquals(json(first),json(second));
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM harbor_requests WHERE client_id=? AND request_key=?",Integer.class,requestClient,key));
        String project=json(first).path("id").asText();
        assertEquals(actor,jdbc.queryForObject("SELECT actor_person_id FROM harbor_audit WHERE resource_id=? AND action='project:create'",String.class,project));
        var taskInput=body().put("projectId",project).put("title","UUID事件").put("assigneeId",actor).put("actorPersonId",actor);
        var task=ok("POST","/api/issues",taskInput);
        var row=jdbc.queryForMap("SELECT project_id,person_id,actor_person_id FROM collaboration_events WHERE record_id=? ORDER BY created_at LIMIT 1",task.path("id").asText());
        assertEquals(project,row.get("project_id").toString());assertEquals(actor,row.get("person_id").toString());assertEquals(actor,row.get("actor_person_id").toString());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM harbor_audit WHERE actor_verified",Integer.class));
    }

    @Test void B08_originAndCsrfRejectCrossSiteWrites()throws Exception{
        var result=mvc.perform(post("/api/projects").header("Host","localhost:5180").header("Origin","https://evil.test").contentType("application/json").content("{\"name\":\"blocked\"}")).andReturn();
        assertEquals(403,result.getResponse().getStatus());
        assertEquals("ORIGIN_REJECTED",json(result).path("error").path("code").asText());
    }
    @Test void B09_sameIdempotencyKeyReplaysButChangedPayloadConflicts()throws Exception{
        String key=UUID.randomUUID().toString();ObjectNode input=body().put("name","冪等測試");
        var first=write("POST","/api/projects",input,key);var second=write("POST","/api/projects",input,key);
        assertEquals(200,first.getResponse().getStatus());assertEquals(json(first).path("id"),json(second).path("id"));
        assertEquals(409,write("POST","/api/projects",body().put("name","不同內容"),key).getResponse().getStatus());
    }

    @Test void T01_dailyUniquenessAndRevisionConflict()throws Exception{
        String person=person().path("id").asText();ObjectNode input=body().put("personId",person).put("date","2026-12-01").put("completed","手寫內容");JsonNode report=ok("POST","/api/reports",input);
        assertEquals(409,write("POST","/api/reports",input,UUID.randomUUID().toString()).getResponse().getStatus());
        String path="/api/reports/"+report.path("id").asText();ok("PATCH",path,body().put("revision",1).put("completed","新版"));
        assertEquals(409,write("PATCH",path,body().put("revision",1).put("completed","舊頁面"),UUID.randomUUID().toString()).getResponse().getStatus());
    }
    @Test void S01_S07_secretIsolationRecycleRestoreAndPurge()throws Exception{
        String project=project().path("id").asText();String secret="secret-"+UUID.randomUUID();
        JsonNode credential=ok("POST","/api/credentials",body().put("projectId",project).put("name","QA帳號").put("account","qa").put("password",secret));String id=credential.path("id").asText();
        assertFalse(credential.toString().contains(secret));
        String stored=jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,id);assertFalse(stored.contains(secret));
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM harbor_requests WHERE response::text LIKE ?",Integer.class,"%"+secret+"%"));
        MvcResult revealed=write("POST","/api/credentials/"+id+"/reveal",body(),UUID.randomUUID().toString());assertEquals(200,revealed.getResponse().getStatus());assertEquals(secret,json(revealed).path("password").asText());assertTrue(revealed.getResponse().getHeader("Cache-Control").contains("no-store"));
        JsonNode trash=ok("DELETE","/api/credentials/"+id,body().put("revision",1));assertEquals(409,write("POST","/api/credentials/"+id+"/reveal",body(),UUID.randomUUID().toString()).getResponse().getStatus());
        JsonNode restored=ok("POST","/api/trash/"+id+"/restore",body().put("revision",trash.path("revision").asLong()));assertFalse(restored.path("active").asBoolean());
        JsonNode enabled=ok("POST","/api/credentials/"+id+"/enable",body().put("revision",restored.path("revision").asLong()).put("confirm",true));
        JsonNode trashedAgain=ok("DELETE","/api/credentials/"+id,body().put("revision",enabled.path("revision").asLong()));
        ok("POST","/api/trash/"+id+"/purge",body().put("revision",trashedAgain.path("revision").asLong()).put("confirm",true));assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM credential_secrets WHERE credential_id=?",Integer.class,id));
    }
    @Test void C01_V01_parallelDraftsCannotPublishOverChangedBase()throws Exception{
        String projectId=project().path("id").asText();ObjectNode content=body().put("type","doc");content.putArray("content").add(body().put("type","paragraph").set("content",mapper.createArrayNode().add(body().put("type","text").put("text","初版"))));
        ObjectNode input=body().put("title","整合頁面").putNull("baseLatestVersionId");input.set("content",content);
        JsonNode draft=ok("POST","/api/projects/"+projectId+"/pages",input);String document=draft.path("document").path("id").asText(),v1=draft.path("version").path("id").asText();
        ok("POST","/api/versions/"+v1+"/publish",body().putNull("expectedLatestVersionId"));
        input.put("documentId",document).put("baseLatestVersionId",v1);
        String v2=ok("POST","/api/projects/"+projectId+"/pages",input).path("version").path("id").asText();String v3=ok("POST","/api/projects/"+projectId+"/pages",input).path("version").path("id").asText();
        ok("POST","/api/versions/"+v2+"/publish",body().put("expectedLatestVersionId",v1));
        assertEquals(409,write("POST","/api/versions/"+v3+"/publish",body().put("expectedLatestVersionId",v1),UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='version' AND parent_id=? AND data->>'status'='published'",Integer.class,document));
    }
    @Test void V02_concurrentPublicationHasExactlyOneWinner()throws Exception{
        String project=project().path("id").asText();ObjectNode input=body().put("title","併發發布").putNull("baseLatestVersionId");
        input.set("content",body().put("type","doc").set("content",mapper.createArrayNode()));
        JsonNode first=ok("POST","/api/projects/"+project+"/pages",input);String document=first.path("document").path("id").asText(),base=first.path("version").path("id").asText();
        ok("POST","/api/versions/"+base+"/publish",body().putNull("expectedLatestVersionId").put("confirmWarnings",true));
        input.put("documentId",document).put("baseLatestVersionId",base);
        String a=ok("POST","/api/projects/"+project+"/pages",input).path("version").path("id").asText(),b=ok("POST","/api/projects/"+project+"/pages",input).path("version").path("id").asText();
        try(var pool=Executors.newFixedThreadPool(2)){
            List<Callable<Integer>> calls=List.of(()->write("POST","/api/versions/"+a+"/publish",body().put("expectedLatestVersionId",base).put("confirmWarnings",true),UUID.randomUUID().toString()).getResponse().getStatus(),()->write("POST","/api/versions/"+b+"/publish",body().put("expectedLatestVersionId",base).put("confirmWarnings",true),UUID.randomUUID().toString()).getResponse().getStatus());
            var results=pool.invokeAll(calls);var statuses=List.of(results.get(0).get(),results.get(1).get());assertTrue(statuses.contains(200),statuses.toString());assertTrue(statuses.contains(409),statuses.toString());
        }
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='version' AND parent_id=? AND data->>'status'='published'",Integer.class,document));
    }
    @Test void V10_parentRestoreDoesNotResurrectPreviouslyTrashedIssue()throws Exception{
        String project=project().path("id").asText();JsonNode task=ok("POST","/api/issues",body().put("projectId",project).put("title","早先回收"));String id=task.path("id").asText();ok("DELETE","/api/issues/"+id,body().put("revision",1));
        JsonNode trashed=ok("DELETE","/api/projects/"+project,body().put("revision",1));ok("POST","/api/trash/"+project+"/restore",body().put("revision",trashed.path("revision").asLong()));
        assertEquals("trashed",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,id));
    }
    @Test void T12_archivedRequirementBlocksDocumentMetadataWrite()throws Exception{
        String project=project().path("id").asText();
        JsonNode requirement=ok("POST","/api/projects/"+project+"/requirements",body().put("title","封存需求"));
        String parent=requirement.path("id").asText();
        ObjectNode input=body().put("title","需求文件").putNull("baseLatestVersionId");
        input.set("content",body().put("type","doc").set("content",mapper.createArrayNode()));
        JsonNode document=ok("POST","/api/requirements/"+parent+"/pages",input).path("document");
        ok("PATCH","/api/requirements/"+parent,body().put("revision",1).put("archived",true));
        assertEquals(404,write("PATCH","/api/documents/"+document.path("id").asText(),body().put("revision",document.path("revision").asLong()).put("title","不可寫入"),UUID.randomUUID().toString()).getResponse().getStatus());
    }
    @Test void T12_archivingCancelsPendingJobsEvenIfProjectIsReopened()throws Exception{
        String project=project().path("id").asText(),queued=UUID.randomUUID().toString(),running=UUID.randomUUID().toString();
        for(String id:List.of(queued,running))jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'ai-review',?,?,?::jsonb)",id,project,project,body().put("status",id.equals(queued)?"queued":"running").toString());
        JsonNode archived=ok("PATCH","/api/projects/"+project,body().put("revision",1).put("archived",true));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind='ai-review' AND data->>'status'='cancelled'",Integer.class,project));
        ok("PATCH","/api/projects/"+project,body().put("revision",archived.path("revision").asLong()).put("archived",false));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind='ai-review' AND data->>'status'='cancelled'",Integer.class,project));
    }
}
