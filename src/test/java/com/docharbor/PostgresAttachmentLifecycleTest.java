package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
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
class PostgresAttachmentLifecycleTest {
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
    private String project()throws Exception{return ok("POST","/api/projects",body().put("name","圖片回收 "+UUID.randomUUID())).path("id").asText();}
    private JsonNode upload(String route)throws Exception{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",bytes);
        var result=mvc.perform(multipart(route).file(new MockMultipartFile("file","screen.png","image/png",bytes.toByteArray())).param("purpose","screenshot").header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",UUID.randomUUID().toString())).andReturn();
        assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);
    }
    private int imageStatus(String id)throws Exception{return mvc.perform(get("/api/attachments/"+id+"/content").header("Host","localhost:5180")).andReturn().getResponse().getStatus();}
    private JsonNode screenshotIssue(String project,String attachment)throws Exception{ObjectNode input=body().put("projectId",project).put("title","含截圖問題");input.putArray("attachmentIds").add(attachment);return ok("POST","/api/issues",input);}
    private void purgeIssue(JsonNode task)throws Exception{String id=task.path("id").asText();JsonNode trash=ok("DELETE","/api/issues/"+id,body().put("revision",task.path("revision").asLong()));ok("POST","/api/trash/"+id+"/purge",body().put("revision",trash.path("revision").asLong()).put("confirm",true));}

    @Test void V11_lastOwnerPurgeDoesNotReopenImageAndQueuesItsObject()throws Exception{
        String project=project(),image=upload("/api/projects/"+project+"/attachments").path("id").asText();
        String key=jdbc.queryForObject("SELECT data->>'storageKey' FROM harbor_records WHERE id=?",String.class,image);
        JsonNode task=screenshotIssue(project,image);assertEquals(200,imageStatus(image));purgeIssue(task);
        assertEquals(404,imageStatus(image));assertEquals("purged",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,image));
        assertNull(jdbc.queryForObject("SELECT data->>'storageKey' FROM harbor_records WHERE id=?",String.class,image));
        assertTrue(jdbc.queryForObject("SELECT count(*) FROM cleanup_jobs WHERE object_keys::text LIKE ?",Integer.class,"%"+key+"%")>0);
    }

    @Test void V11_sharedImageRemainsUntilAllActiveAndRecycledOwnersArePurged()throws Exception{
        String project=project(),image=upload("/api/projects/"+project+"/attachments").path("id").asText();JsonNode first=screenshotIssue(project,image),second=screenshotIssue(project,image);
        JsonNode secondTrash=ok("DELETE","/api/issues/"+second.path("id").asText(),body().put("revision",1));
        purgeIssue(first);assertEquals(404,imageStatus(image));
        assertNotEquals("purged",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,image));
        JsonNode restored=ok("POST","/api/trash/"+second.path("id").asText()+"/restore",body().put("revision",secondTrash.path("revision").asLong()));assertEquals(200,imageStatus(image));
        purgeIssue(restored);assertEquals(404,imageStatus(image));
    }

    @Test void V11_removedCurrentAttachmentKeepsHistoricalReferenceAndFollowsOwnerRecycle()throws Exception{
        String project=project(),image=upload("/api/projects/"+project+"/attachments").path("id").asText();JsonNode task=screenshotIssue(project,image);String id=task.path("id").asText();
        ObjectNode update=body().put("revision",1);update.putArray("attachmentIds");JsonNode changed=ok("PATCH","/api/issues/"+id,update);
        assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM attachment_refs WHERE owner_id=? AND attachment_id=?",Integer.class,id,image));assertEquals(200,imageStatus(image));
        JsonNode trashed=ok("DELETE","/api/issues/"+id,body().put("revision",changed.path("revision").asLong()));assertEquals(404,imageStatus(image));
        JsonNode restored=ok("POST","/api/trash/"+id+"/restore",body().put("revision",trashed.path("revision").asLong()));assertEquals(200,imageStatus(image));
        purgeIssue(restored);assertEquals(404,imageStatus(image));
    }

    @Test void C11_globalIssueOwnsItsScreenshotWithoutAllowingOtherOwnerToBorrowIt()throws Exception{
        JsonNode issue=ok("POST","/api/issues",body().put("title","全站問題")),other=ok("POST","/api/issues",body().put("title","另一問題"));String id=issue.path("id").asText();
        JsonNode image=upload("/api/issues/"+id+"/attachments");String attachment=image.path("id").asText();assertTrue(image.path("ownerProjectId").isNull());
        ObjectNode bind=body().put("revision",1);bind.putArray("attachmentIds").add(attachment);JsonNode saved=ok("PATCH","/api/issues/"+id,bind);assertEquals(200,imageStatus(attachment));
        assertEquals(422,write("PATCH","/api/issues/"+other.path("id").asText(),bind).getResponse().getStatus());
        ObjectNode task=body().put("projectId",project()).put("title","不允許借用");task.putArray("attachmentIds").add(attachment);assertEquals(422,write("POST","/api/issues",task).getResponse().getStatus());
        JsonNode trashed=ok("DELETE","/api/issues/"+id,body().put("revision",saved.path("revision").asLong()));assertEquals(404,imageStatus(attachment));
        ok("POST","/api/trash/"+id+"/purge",body().put("revision",trashed.path("revision").asLong()).put("confirm",true));assertEquals(404,imageStatus(attachment));
    }

    @Test void T08_acceptingPendingDelegationRechecksDisabledDelegate()throws Exception{
        String project=project(),person=ok("POST","/api/people",body().put("name","請假人員")).path("id").asText(),delegate=ok("POST","/api/people",body().put("name","代理人員")).path("id").asText();
        JsonNode pending=ok("POST","/api/delegations",body().put("projectId",project).put("personId",person).put("delegatePersonId",delegate).put("scope","system").put("startAt","2027-01-01T00:00:00Z").put("endAt","2027-01-02T00:00:00Z").put("status","pending"));
        ok("PATCH","/api/people/"+delegate,body().put("revision",1).put("active",false));
        assertEquals(422,write("PATCH","/api/delegations/"+pending.path("id").asText(),body().put("revision",1).put("status","accepted")).getResponse().getStatus());
    }

    @Test void C11_issueScopedProjectImageCannotBeBorrowedByDocument()throws Exception{
        String project=project(),issue=ok("POST","/api/issues",body().put("projectId",project).put("title","專案問題")).path("id").asText();
        String attachment=upload("/api/issues/"+issue+"/attachments").path("id").asText();
        ObjectNode page=body().put("title","不可借用問題圖片").putNull("baseLatestVersionId");
        ObjectNode content=body().put("type","doc");content.putArray("content").add(body().put("type","paragraph"));page.set("content",content);
        page.putObject("sourceAttachmentMap").put(attachment,attachment);
        assertEquals(422,write("POST","/api/projects/"+project+"/pages",page).getResponse().getStatus());
        String shared=upload("/api/projects/"+project+"/attachments").path("id").asText();
        page.putObject("sourceAttachmentMap").put(shared,shared);
        assertEquals(200,write("POST","/api/projects/"+project+"/pages",page).getResponse().getStatus());
    }

}
