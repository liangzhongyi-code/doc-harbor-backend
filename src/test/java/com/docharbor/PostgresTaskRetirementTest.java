package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.docharbor.repository.RecordRepository;
import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.List;
import java.util.Map;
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
class PostgresTaskRetirementTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordRepository records;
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
    private String person()throws Exception{return ok("POST","/api/people",body().put("name","保留功能測試人員")).path("id").asText();}
    private JsonNode read(String path)throws Exception{MvcResult response=mvc.perform(get(path).header("Host","localhost:5180")).andReturn();assertEquals(200,response.getResponse().getStatus(),response.getResponse().getContentAsString());return json(response);}
    private ObjectNode oldTask(String project){return records.insert("task",Json.id(),project,project,body().put("title","歷史任務").put("status","open"));}
    private ObjectNode oldComment(String project,String task){return records.insert("comment",Json.id(),project,task,body().put("scope","task").put("taskId",task).put("body","舊討論"));}
    private void legacyLinks(String kind,String id){
        String fields=kind.equals("report")?"{\"taskIds\":[\"legacy-task\"],\"mergedEventIds\":[\"legacy-event\"]}":"{\"taskId\":\"legacy-task\"}";
        jdbc.update("UPDATE harbor_records SET data=data||?::jsonb WHERE id=?",fields,id);
        ObjectNode snapshot=body().put("title","沒有kind的舊歷程");
        if(kind.equals("report")){snapshot.putArray("taskIds").add("legacy-task");snapshot.putArray("mergedEventIds").add("legacy-event");}else snapshot.put("taskId","legacy-task");
        jdbc.update("INSERT INTO collaboration_events(id,record_id,client_id,action,snapshot) VALUES(?,?,?,?,?::jsonb)",Json.id(),id,client,"legacy",snapshot.toString());
    }
    private void noTaskFields(JsonNode value){assertFalse(value.has("taskId"),value.toString());assertFalse(value.has("taskIds"),value.toString());assertFalse(value.has("mergedEventIds"),value.toString());}

    @Test void removedRoutesReturn404WithoutCreatingRecords()throws Exception{
        String id=Json.id();long before=jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='task'",Long.class);
        for(String path:List.of("/api/tasks","/api/tasks/"+id,"/api/tasks/"+id+"/comments","/api/tasks/"+id+"/history"))
            assertEquals(404,mvc.perform(get(path).header("Host","localhost:5180")).andReturn().getResponse().getStatus(),path);
        for(String path:List.of("/api/tasks","/api/tasks/"+id+"/claim","/api/tasks/"+id+"/transition","/api/tasks/"+id+"/comments","/api/reports/preview","/api/reports/"+id+"/merge","/api/ai-reviews/"+id+"/adopt"))
            assertEquals(404,write("POST",path,body()).getResponse().getStatus(),path);
        for(String method:List.of("PATCH","DELETE"))for(String path:List.of("/api/tasks/"+id,"/api/task-comments/"+id))
            assertEquals(404,write(method,path,body().put("revision",1)).getResponse().getStatus(),method+path);
        assertEquals(before,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='task'",Long.class));
    }

    @Test void reportAndIssueRejectRemovedFieldsIncludingNullAndEmptyArrays()throws Exception{
        String person=person();JsonNode report=ok("POST","/api/reports",body().put("personId",person).put("date","2035-01-01").put("completed","手寫保留"));
        JsonNode issue=ok("POST","/api/issues",body().put("title","本站問題"));
        for(String field:List.of("taskIds","mergedEventIds")){
            ObjectNode create=body().put("personId",person).put("date","2035-01-02").putNull(field);assertEquals(422,write("POST","/api/reports",create).getResponse().getStatus());
            ObjectNode patch=body().put("revision",1);patch.putArray(field);assertEquals(422,write("PATCH","/api/reports/"+report.path("id").asText(),patch).getResponse().getStatus());
        }
        assertEquals(422,write("POST","/api/issues",body().put("title","拒絕舊欄位").putNull("taskId")).getResponse().getStatus());
        assertEquals(422,write("PATCH","/api/issues/"+issue.path("id").asText(),body().put("revision",1).put("taskId",Json.id())).getResponse().getStatus());
        assertEquals(1,records.require("report",report.path("id").asText()).path("revision").asLong());
    }

    @Test void oldLinksStayStoredButNeverReturnThroughListsHistoryWritesOrTrash()throws Exception{
        String person=person();JsonNode report=ok("POST","/api/reports",body().put("personId",person).put("date","2035-02-01").put("completed","原手寫"));
        JsonNode issue=ok("POST","/api/issues",body().put("title","保留原問題"));
        for(var entry:Map.of("report",report,"issue",issue).entrySet()){
            String kind=entry.getKey(),id=entry.getValue().path("id").asText(),collection=kind+"s";legacyLinks(kind,id);
            noTaskFields(read("/api/"+collection+"/"+id));
            for(JsonNode row:read("/api/"+collection+"?pageSize=100").path("items"))noTaskFields(row);
            for(JsonNode event:read("/api/"+collection+"/"+id+"/history").path("items"))noTaskFields(event.path("snapshot"));
            ObjectNode edit=body().put("revision",1);if(kind.equals("report"))edit.put("completed","新手寫");else edit.put("description","補充問題");
            JsonNode changed=ok("PATCH","/api/"+collection+"/"+id,edit);noTaskFields(changed);
            assertTrue(records.get(kind,id).has(kind.equals("report")?"taskIds":"taskId"));
            JsonNode trash=ok("DELETE","/api/"+collection+"/"+id,body().put("revision",changed.path("revision").asLong()));noTaskFields(trash);
            for(JsonNode row:read("/api/trash?pageSize=100").path("items"))if(row.path("id").asText().equals(id))noTaskFields(row);
            noTaskFields(ok("POST","/api/trash/"+id+"/restore",body().put("revision",trash.path("revision").asLong())));
        }
    }

    @Test void taskAndDiscussionCannotReturnThroughTrashOrProjectBatchRestore()throws Exception{
        String project=project();ObjectNode task=oldTask(project),comment=oldComment(project,task.path("id").asText());
        JsonNode issue=ok("POST","/api/issues",body().put("projectId",project).put("title","仍可還原的問題"));
        JsonNode trash=ok("DELETE","/api/projects/"+project,body().put("revision",1));
        for(String id:List.of(task.path("id").asText(),comment.path("id").asText())){
            for(String action:List.of("restore","purge"))assertEquals(404,write("POST","/api/trash/"+id+"/"+action,body().put("revision",2).put("confirm",true)).getResponse().getStatus());
        }
        ok("POST","/api/trash/"+project+"/restore",body().put("revision",trash.path("revision").asLong()));
        assertEquals("active",records.require("issue",issue.path("id").asText()).path("state").asText());
        assertEquals("trashed",records.get("task",task.path("id").asText()).path("state").asText());assertEquals("trashed",records.get("comment",comment.path("id").asText()).path("state").asText());
        JsonNode list=read("/api/trash?projectId="+project+"&pageSize=100");assertEquals(0,list.path("total").asInt());
        for(String id:List.of(task.path("id").asText(),comment.path("id").asText()))assertEquals(404,write("POST","/api/trash/"+id+"/restore",body().put("revision",2)).getResponse().getStatus());
    }

    @Test void taskOnlyImageIsHiddenAndProjectRestoreDoesNotReactivateItsReference()throws Exception{
        String project=project(),image=upload("/api/projects/"+project+"/attachments").path("id").asText();ObjectNode task=oldTask(project);
        jdbc.update("INSERT INTO attachment_refs(id,attachment_id,owner_id) VALUES(?,?,?)",Json.id(),image,task.path("id").asText());assertEquals(404,imageStatus(image));
        JsonNode issue=ok("POST","/api/issues",body().put("projectId",project).put("title","共用截圖"));ObjectNode bind=body().put("revision",1);bind.putArray("attachmentIds").add(image);JsonNode bound=ok("PATCH","/api/issues/"+issue.path("id").asText(),bind);assertEquals(200,imageStatus(image));
        JsonNode recycled=ok("DELETE","/api/issues/"+issue.path("id").asText(),body().put("revision",bound.path("revision").asLong()));assertEquals(404,imageStatus(image));
        JsonNode projectTrash=ok("DELETE","/api/projects/"+project,body().put("revision",1));ok("POST","/api/trash/"+project+"/restore",body().put("revision",projectTrash.path("revision").asLong()));assertEquals(404,imageStatus(image));
        assertEquals("trashed",jdbc.queryForObject("SELECT state FROM attachment_refs WHERE owner_id=?",String.class,task.path("id").asText()));
        ok("POST","/api/trash/"+issue.path("id").asText()+"/restore",body().put("revision",recycled.path("revision").asLong()));assertEquals(200,imageStatus(image));
    }

    @Test void handwrittenReportsSchedulesDelegationsAndIssueVerificationRemainAvailable()throws Exception{
        String person=person(),delegate=person();JsonNode report=ok("POST","/api/reports",body().put("personId",person).put("date","2035-03-01").put("completed","手寫今日完成").put("nextPlan","手寫明日計畫"));assertEquals("手寫今日完成",report.path("completed").asText());
        ObjectNode schedule=body().put("personId",person).put("scope",Json.id()).put("startAt","2035-03-01T00:00:00Z").put("endAt","2035-03-02T00:00:00Z");
        JsonNode duty=ok("POST","/api/duties",schedule),delegation=ok("POST","/api/delegations",schedule.deepCopy().put("delegatePersonId",delegate).put("status","accepted"));
        assertEquals("duty",read("/api/duties/"+duty.path("id").asText()).path("kind").asText());assertEquals("accepted",delegation.path("status").asText());
        JsonNode issue=ok("POST","/api/issues",body().put("title","本站問題").put("description","保留回報與驗證"));String path="/api/issues/"+issue.path("id").asText();
        issue=ok("PATCH",path,body().put("revision",1).put("status","verification"));issue=ok("PATCH",path,body().put("revision",issue.path("revision").asLong()).put("status","closed"));assertEquals("closed",issue.path("status").asText());
    }
}
