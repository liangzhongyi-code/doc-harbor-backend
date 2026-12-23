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
class PostgresAcceptanceBoundaryTest {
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


    @Test void L05_wrongAndMissingParentsLeaveNoVisibleDocumentsOrVersions()throws Exception{
        String project=project(),other=project(),requirement=ok("POST","/api/projects/"+project+"/requirements",body().put("title","不同父層")).path("id").asText();
        JsonNode draft=ok("POST","/api/projects/"+project+"/pages",page("既有文件","不應異動"));String document=draft.path("document").path("id").asText(),before=stored(document);
        ObjectNode wrong=page("不允許搬父層","不能新增版本").put("documentId",document);
        assertEquals(404,write("POST","/api/requirements/"+requirement+"/pages",wrong).getResponse().getStatus());
        assertEquals(404,write("POST","/api/projects/"+other+"/pages",wrong).getResponse().getStatus());
        assertEquals(404,write("POST","/api/requirements/"+UUID.randomUUID()+"/pages",page("不存在父層","不應保存")).getResponse().getStatus());
        assertEquals(before,stored(document));assertEquals(1,count(project,"document"));assertEquals(1,count(project,"version"));assertEquals(0,count(other,"document"));assertEquals(0,count(other,"version"));
    }

    @Test void V10_dailyRestoreConflictKeepsBothOriginalTrashAndReplacementUntouched()throws Exception{
        String person=person(),date="2027-02-01";JsonNode original=ok("POST","/api/reports",body().put("personId",person).put("date",date).put("completed","原日報"));String oldId=original.path("id").asText();
        JsonNode trash=ok("DELETE","/api/reports/"+oldId,body().put("revision",1));JsonNode replacement=ok("POST","/api/reports",body().put("personId",person).put("date",date).put("completed","替代日報"));String newId=replacement.path("id").asText(),oldBefore=stored(oldId),newBefore=stored(newId);
        assertEquals(409,write("POST","/api/trash/"+oldId+"/restore",body().put("revision",trash.path("revision").asLong())).getResponse().getStatus());
        assertEquals(oldBefore,stored(oldId));assertEquals(newBefore,stored(newId));assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='report' AND state='active' AND data->>'personId'=? AND data->>'date'=?",Integer.class,person,date));
    }


    @Test void T06_environmentRejectsForeignAndDisabledCredentialsWithoutChangingExistingLinks()throws Exception{
        String project=project(),other=project();String own=ok("POST","/api/credentials",body().put("projectId",project).put("name","本專案測試帳號").put("account","local").put("password","fixture-only")).path("id").asText();String foreign=ok("POST","/api/credentials",body().put("projectId",other).put("name","其他專案帳號").put("account","other").put("password","fixture-only")).path("id").asText();
        ObjectNode environment=body().put("projectId",project).put("name","QA").put("url","https://qa.example.test");environment.putArray("credentialIds").add(own);String id=ok("POST","/api/environments",environment).path("id").asText(),before=stored(id);long eventCount=events(id);
        ObjectNode cross=body().put("revision",1);cross.putArray("credentialIds").add(foreign);assertEquals(422,write("PATCH","/api/environments/"+id,cross).getResponse().getStatus());assertEquals(before,stored(id));assertEquals(eventCount,events(id));
        ok("PATCH","/api/credentials/"+own,body().put("revision",1).put("active",false));assertEquals(422,write("POST","/api/environments",environment.deepCopy().put("name","不允許停用引用")).getResponse().getStatus());assertEquals(1,count(project,"environment"));
        ObjectNode unsafe=body().put("projectId",project).put("name","不得自動登入").put("url","https://user:password@example.test");assertEquals(422,write("POST","/api/environments",unsafe).getResponse().getStatus());assertEquals(1,count(project,"environment"));
    }


    @Test void T10_unconfiguredProviderCannotQueueEvenWithConfirmedValidPreview()throws Exception{
        String project=project(),version=ok("POST","/api/projects/"+project+"/pages",page("安全文件","請檢查流程")).path("version").path("id").asText();JsonNode preview=ok("POST","/api/ai-reviews/preview",body().put("versionId",version));assertFalse(preview.path("providerConfigured").asBoolean());assertFalse(preview.path("canSubmit").asBoolean());
        assertEquals(503,write("POST","/api/ai-reviews",body().put("versionId",version).put("confirm",true).put("sourceHash",preview.path("sourceHash").asText())).getResponse().getStatus());assertEquals(0,count(project,"ai-review"));assertEquals(1,count(project,"version"));
    }

    @Test void T10_secretPreviewRequiresRemovalAndDoesNotCreateAiWork()throws Exception{
        String project=project(),version=ok("POST","/api/projects/"+project+"/pages",page("需移除秘密","password=fixture-secret-only")).path("version").path("id").asText();String before=stored(version);
        JsonNode preview=ok("POST","/api/ai-reviews/preview",body().put("versionId",version));assertFalse(preview.path("canSubmit").asBoolean());assertTrue(preview.path("warnings").size()>0);assertEquals(0,count(project,"ai-review"));assertEquals(before,stored(version));
    }
}
