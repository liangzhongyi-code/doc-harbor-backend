package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import javax.imageio.ImageIO;
import org.springframework.mock.web.MockMultipartFile;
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
class PostgresDomainWorkflowTest {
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

    @Test void Uuid_invalidPathAndBodyReferencesReturnNotFound()throws Exception{
        var getResult=mvc.perform(get("/api/projects/not-a-uuid").header("Host","localhost:5180")).andReturn();
        assertEquals(404,getResult.getResponse().getStatus());assertEquals("NOT_FOUND",json(getResult).path("error").path("code").asText());
        for(String method:List.of("PATCH","DELETE"))assertEquals(404,write(method,"/api/projects/not-a-uuid",body().put("revision",1).put("name","非法識別碼"),UUID.randomUUID().toString()).getResponse().getStatus(),method);
        assertEquals(404,write("POST","/api/issues",body().put("projectId","not-a-uuid").put("title","非法參照"),UUID.randomUUID().toString()).getResponse().getStatus());
    }

    @Test void Uuid_aliasIdsCannotBypassJsonReferenceOrCredentialRules()throws Exception{
        String person=person().path("id").asText(),project=project().path("id").asText();
        ok("POST","/api/reports",body().put("personId",person).put("date","2029-01-01"));
        for(String alias:List.of(person.replace("-",""),person.toUpperCase(Locale.ROOT)))if(!alias.equals(person)){
            assertEquals(404,write("POST","/api/reports",body().put("personId",alias).put("date","2029-01-01"),UUID.randomUUID().toString()).getResponse().getStatus());
        }
        assertEquals(404,write("POST","/api/credentials",body().put("projectId",project.replace("-","")).put("name","別名不得用於加密").put("password","test-only"),UUID.randomUUID().toString()).getResponse().getStatus());
        assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='credential' AND project_id=?",Integer.class,project));
    }

    @Test void Uuid_existingDutyAndDelegationCanBeEditedWithoutSelfOverlap()throws Exception{
        String project=project().path("id").asText(),first=person().path("id").asText(),second=person().path("id").asText();
        ObjectNode input=body().put("projectId",project).put("personId",first).put("scope","self-edit").put("startAt","2028-01-01T00:00:00Z").put("endAt","2028-01-02T00:00:00Z");
        JsonNode duty=ok("POST","/api/duties",input);UUID.fromString(duty.path("id").asText());
        JsonNode updatedDuty=ok("PATCH","/api/duties/"+duty.path("id").asText(),body().put("revision",duty.path("revision").asLong()).put("notes","既有值班可修改"));
        assertEquals(duty.path("id"),updatedDuty.path("id"));
        assertEquals("既有值班可修改",updatedDuty.path("notes").asText());
        JsonNode delegation=ok("POST","/api/delegations",input.deepCopy().put("delegatePersonId",second).put("status","accepted"));
        JsonNode updatedDelegation=ok("PATCH","/api/delegations/"+delegation.path("id").asText(),body().put("revision",delegation.path("revision").asLong()).put("endAt","2028-01-02T01:00:00Z"));
        assertEquals(delegation.path("id"),updatedDelegation.path("id"));
        assertEquals("2028-01-02T01:00:00Z",updatedDelegation.path("endAt").asText());
    }

    private JsonNode page(String project,String title)throws Exception{ObjectNode content=body().put("type","doc");content.putArray("content").add(body().put("type","paragraph").set("content",mapper.createArrayNode().add(body().put("type","text").put("text","測試內容"))));ObjectNode input=body().put("title",title).putNull("baseLatestVersionId");input.set("content",content);return ok("POST","/api/projects/"+project+"/pages",input);}
    @Test void L06_V08_countsAndRequirementRecyclePreserveGeneralDocuments()throws Exception{
        String project=project().path("id").asText();
        JsonNode general=page(project,"一般一"),other=page(project,"一般二");
        JsonNode requirement=ok("POST","/api/projects/"+project+"/requirements",body().put("title","三份需求文件"));
        String parent=requirement.path("id").asText();
        for(int index=0;index<3;index++){
            ObjectNode input=body().put("title","需求文件 "+index).putNull("baseLatestVersionId");input.set("content",body().put("type","doc").set("content",mapper.createArrayNode()));
            ok("POST","/api/requirements/"+parent+"/pages",input);
        }
        JsonNode counts=json(mvc.perform(get("/api/projects").param("q",jdbc.queryForObject("SELECT data->>'name' FROM harbor_records WHERE id=?",String.class,project)).header("Host","localhost:5180")).andReturn()).path("items").get(0);
        assertEquals(5,counts.path("documentCount").asInt());assertEquals(1,counts.path("requirementCount").asInt());
        String generalId=general.path("document").path("id").asText();
        ok("PATCH","/api/documents/"+generalId,body().put("revision",1).put("archived",true));
        counts=json(mvc.perform(get("/api/projects").param("q",jdbc.queryForObject("SELECT data->>'name' FROM harbor_records WHERE id=?",String.class,project)).header("Host","localhost:5180")).andReturn()).path("items").get(0);
        assertEquals(4,counts.path("documentCount").asInt());
        JsonNode trash=ok("DELETE","/api/requirements/"+parent,body().put("revision",1));
        assertEquals("active",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,other.path("document").path("id").asText()));
        assertEquals("archived",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,generalId));
        assertEquals(3,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE parent_id=? AND kind='document' AND state='trashed'",Integer.class,parent));
        ok("POST","/api/trash/"+parent+"/restore",body().put("revision",trash.path("revision").asLong()));
        assertEquals(3,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE parent_id=? AND kind='document' AND state='active'",Integer.class,parent));
    }

    @Test void A03_apiWorkspaceIdentityRemainsReservedUntilPurge()throws Exception{
        String project=project().path("id").asText();String route="/api/projects/"+project+"/api-workspace";JsonNode first=ok("POST",route,body().put("url","https://api.example.test/#/project/one"));JsonNode trash=ok("DELETE",route,body().put("revision",1));assertEquals(409,write("POST",route,body().put("url","https://api.example.test/#/project/two"),UUID.randomUUID().toString()).getResponse().getStatus());ok("POST","/api/trash/"+first.path("id").asText()+"/purge",body().put("revision",trash.path("revision").asLong()).put("confirm",true));JsonNode second=ok("POST",route,body().put("url","https://api.example.test/#/project/two"));assertNotEquals(first.path("id"),second.path("id"));
    }
    @Test void A03_legacyWorkspaceReadNormalizesWithoutWriting()throws Exception{
        String project=project().path("id").asText(),workspace=UUID.randomUUID().toString(),route="/api/projects/"+project+"/api-workspace";
        ObjectNode data=body().put("url","https://api.example.test/#/project/legacy").put("label","原入口").put("configured",true);
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,state,data) VALUES(?,'api-workspace',?,?,'active',?::jsonb)",workspace,project,project,data.toString());
        String before=jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,workspace);
        JsonNode first=json(mvc.perform(get(route).header("Host","localhost:5180")).andReturn()),second=json(mvc.perform(get(route).header("Host","localhost:5180")).andReturn());
        assertEquals(first,second);assertEquals(workspace,first.path("defaultEntryId").asText());assertEquals(workspace,first.path("entries").get(0).path("id").asText());assertTrue(first.path("entries").get(0).path("enabled").asBoolean());
        assertEquals(before,jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,workspace));assertEquals(1,jdbc.queryForObject("SELECT revision FROM harbor_records WHERE id=?",Integer.class,workspace));
    }
    @Test void A03_multipleWorkspacesRetainLegacyCompatibilityCasAndRecycle()throws Exception{
        String project=project().path("id").asText(),route="/api/projects/"+project+"/api-workspace";
        JsonNode original=ok("POST",route,body().put("url","https://api.example.test/#/project/common").put("label","共用"));
        String first=original.path("defaultEntryId").asText(),second=UUID.randomUUID().toString();
        ObjectNode input=body().put("revision",original.path("revision").asLong()).put("defaultEntryId",second.toUpperCase(Locale.ROOT));
        input.putArray("entries").add(body().put("id",first).put("label","共用").put("url","https://api.example.test/#/project/common").put("enabled",false)).add(body().put("id",second.toUpperCase(Locale.ROOT)).put("label","後台").put("url","https://api.example.test/#/project/admin"));
        String key=UUID.randomUUID().toString();JsonNode expanded=json(write("PATCH",route,input,key)),replayed=json(write("PATCH",route,input,key));
        assertEquals(expanded,replayed);assertEquals(second,expanded.path("defaultEntryId").asText());assertEquals(2,expanded.path("entries").size());assertEquals("後台",expanded.path("label").asText());
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind='api-workspace'",Integer.class,project));
        assertEquals(409,write("PATCH",route,body().put("revision",1).put("url","https://api.example.test/stale"),UUID.randomUUID().toString()).getResponse().getStatus());
        JsonNode saved=ok("POST",route,body().put("revision",expanded.path("revision").asLong()).put("url","https://api.example.test/#/project/admin-updated").put("label","管理後台"));
        assertEquals(expanded.path("entries").get(0),saved.path("entries").get(0));assertEquals(2,saved.path("entries").size());assertEquals(second,saved.path("defaultEntryId").asText());
        JsonNode recycled=ok("DELETE",route,body().put("revision",saved.path("revision").asLong()));
        assertFalse(json(mvc.perform(get(route).header("Host","localhost:5180")).andReturn()).path("configured").asBoolean());
        JsonNode restored=ok("POST","/api/trash/"+saved.path("id").asText()+"/restore",body().put("revision",recycled.path("revision").asLong()));
        assertEquals(saved.path("entries"),restored.path("entries"));assertEquals(second,restored.path("defaultEntryId").asText());
    }
    @Test void A03_workspaceEntryValidationDoesNotPartiallySave()throws Exception{
        String project=project().path("id").asText(),route="/api/projects/"+project+"/api-workspace";
        JsonNode original=ok("POST",route,body().put("url","https://api.example.test/#/project/common"));
        String first=original.path("defaultEntryId").asText(),second=UUID.randomUUID().toString();
        ObjectNode input=body().put("revision",original.path("revision").asLong()).put("defaultEntryId",first);
        input.putArray("entries").add(body().put("id",first).put("label","共用").put("url","https://api.example.test/#/project/common").put("enabled",true)).add(body().put("id",second).put("label","後台").put("url","https://evil.test/disabled").put("enabled",false));
        assertEquals(422,write("PATCH",route,input,UUID.randomUUID().toString()).getResponse().getStatus());
        ObjectNode missing=input.deepCopy();((ObjectNode)missing.path("entries").get(0)).put("id",UUID.randomUUID().toString());((ObjectNode)missing.path("entries").get(1)).put("url","https://api.example.test/admin");missing.put("defaultEntryId",missing.path("entries").get(0).path("id").asText());
        assertEquals(422,write("PATCH",route,missing,UUID.randomUUID().toString()).getResponse().getStatus());
        JsonNode after=json(mvc.perform(get(route).header("Host","localhost:5180")).andReturn());assertEquals(original,after);
    }
    @Test void C04_crossProjectAttachmentMapIsRejectedWithoutVisibleDraft()throws Exception{
        String first=project().path("id").asText(),second=project().path("id").asText();ByteArrayOutputStream output=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",output);MockMultipartFile file=new MockMultipartFile("file","test.png","image/png",output.toByteArray());MvcResult upload=mvc.perform(multipart("/api/projects/"+first+"/attachments").file(file).header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",UUID.randomUUID().toString())).andReturn();assertEquals(200,upload.getResponse().getStatus(),upload.getResponse().getContentAsString());String attachment=json(upload).path("id").asText();
        ObjectNode content=body().put("type","doc");ObjectNode image=body().put("type","image");image.putObject("attrs").put("attachmentId",attachment).put("src","attachment:"+attachment);content.putArray("content").add(image);ObjectNode input=body().put("title","非法跨專案圖片").putNull("baseLatestVersionId");input.set("content",content);input.putObject("sourceAttachmentMap").put(attachment,attachment);assertEquals(422,write("POST","/api/projects/"+second+"/pages",input,UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='document' AND project_id=?",Integer.class,second));
    }
    @Test void V10_commentRepliesRecycleAndRestoreAsOneBatch()throws Exception{
        String project=project().path("id").asText(),version=page(project,"留言回收").path("version").path("id").asText();JsonNode first=ok("POST","/api/versions/"+version+"/comments",body().put("body","上層留言"));JsonNode reply=ok("POST","/api/versions/"+version+"/comments",body().put("body","回覆").put("replyTo",first.path("id").asText()));JsonNode trash=ok("DELETE","/api/comments/"+first.path("id").asText(),body().put("revision",1));assertEquals("trashed",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,reply.path("id").asText()));ok("POST","/api/trash/"+first.path("id").asText()+"/restore",body().put("revision",trash.path("revision").asLong()));assertEquals("active",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,reply.path("id").asText()));
    }
    @Test void L08_T16_archivedProjectIsReadableButDocumentsAndWritesAreBlocked()throws Exception{
        String project=project().path("id").asText();JsonNode draft=page(project,"封存頁面");String document=draft.path("document").path("id").asText();JsonNode task=ok("POST","/api/issues",body().put("projectId",project).put("title","封存問題"));JsonNode archived=ok("PATCH","/api/projects/"+project,body().put("revision",1).put("archived",true));assertEquals(200,mvc.perform(get("/api/projects/"+project).header("Host","localhost:5180")).andReturn().getResponse().getStatus());assertEquals(200,mvc.perform(get("/api/issues/"+task.path("id").asText()).header("Host","localhost:5180")).andReturn().getResponse().getStatus());assertEquals(404,mvc.perform(get("/api/documents/"+document).header("Host","localhost:5180")).andReturn().getResponse().getStatus());assertTrue(write("POST","/api/issues",body().put("projectId",project).put("title","不允許新增"),UUID.randomUUID().toString()).getResponse().getStatus()>=400);ok("PATCH","/api/projects/"+project,body().put("revision",archived.path("revision").asLong()).put("archived",false));assertEquals(200,mvc.perform(get("/api/documents/"+document).header("Host","localhost:5180")).andReturn().getResponse().getStatus());
    }

    @Test void T08_scheduleOverlapAndConcurrentDelegationCycleAreRejected()throws Exception{
        String project=project().path("id").asText(),first=person().path("id").asText(),second=person().path("id").asText();ObjectNode duty=body().put("projectId",project).put("personId",first).put("scope","service").put("startAt","2027-01-01T00:00:00Z").put("endAt","2027-01-02T00:00:00Z");ok("POST","/api/duties",duty);assertEquals(409,write("POST","/api/duties",duty.deepCopy().put("personId",second),UUID.randomUUID().toString()).getResponse().getStatus());ObjectNode delegation=duty.deepCopy().put("delegatePersonId",second).put("status","accepted");ok("POST","/api/delegations",delegation);assertEquals(422,write("POST","/api/delegations",delegation.deepCopy().put("personId",second).put("delegatePersonId",first),UUID.randomUUID().toString()).getResponse().getStatus());
    }
}
