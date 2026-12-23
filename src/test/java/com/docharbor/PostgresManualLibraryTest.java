package com.docharbor;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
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
class PostgresManualLibraryTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired RecordRepository records;
    private String csrf;
    private final String client=Json.id();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();JsonNode config=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());registry.add("spring.datasource.username",()->config.path("username").asText());registry.add("spring.datasource.password",()->config.path("password").asText());
        registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());registry.add("CREDENTIAL_KEY_FILE",()->root.resolve("deploy/secrets/credential-key.json").toString());registry.add("AI_CONFIG_FILE",()->"");registry.add("SIGNAL_CONFIG_FILE",()->"");
    }
    @BeforeEach void setup()throws Exception{csrf=read("/api/me").path("csrfToken").asText();}
    private JsonNode json(MvcResult response)throws Exception{return mapper.readTree(response.getResponse().getContentAsString());}
    private JsonNode read(String path)throws Exception{var result=mvc.perform(get(path).header("Host","localhost:5180")).andReturn();assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private MvcResult write(String method,String path,JsonNode data,String key)throws Exception{MockHttpServletRequestBuilder request=method.equals("DELETE")?delete(path):post(path);return mvc.perform(request.header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",key).contentType("application/json").content(data.toString())).andReturn();}
    private JsonNode ok(String method,String path,JsonNode data)throws Exception{var result=write(method,path,data,Json.id());assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private String project()throws Exception{return ok("POST","/api/projects",Json.object().put("name","手冊測試 "+UUID.randomUUID())).path("id").asText();}
    private String doc(String project){String id=Json.id();records.insert("document",id,project,project,Json.object().put("scope","project").put("projectId",project).put("title","一般文件").put("type","development"));return id;}
    private ObjectNode node(String id,String type,String parent,int order){return Json.object().put("id",id).put("type",type).put("parentId",parent).put("title",type+" 標題").put("sortOrder",order);}
    private ObjectNode input(long revision,JsonNode...nodes){ArrayNode array=mapper.createArrayNode();for(JsonNode node:nodes)array.add(node);return Json.object().put("revision",revision).set("nodes",array);}

    @Test void emptyReadDoesNotWriteAndFullTreePersistsOrderingWithoutMovingDocuments()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",document=doc(project),manual=Json.id(),chapter=Json.id(),nested=Json.id(),link=Json.id(),second=Json.id();
        assertEquals(0,read(path).path("revision").asLong());assertEquals(0,records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind='manual-library'",Integer.class,project));
        JsonNode result=ok("POST",path,input(0,node(manual,"manual",null,0),node(second,"manual",null,1),node(chapter,"chapter",manual,0),node(nested,"chapter",chapter,0),node(link,"document",nested,0).put("documentId",document)));
        assertEquals(1,result.path("revision").asLong());assertEquals(5,result.path("nodes").size());assertEquals(project,records.get("document",document).path("parentId").asText());
        JsonNode moved=ok("POST",path,input(1,node(manual,"manual",null,1),node(second,"manual",null,0),node(chapter,"chapter",manual,0),node(nested,"chapter",chapter,0),node(link,"document",second,0).put("documentId",document)));
        assertEquals(2,moved.path("revision").asLong());assertEquals(second,records.get("manual-node",link).path("parentId").asText());assertEquals(1,records.get("document",document).path("revision").asLong());
        assertEquals(409,write("POST",path,input(1),Json.id()).getResponse().getStatus());
    }

    @Test void rejectsCyclesMissingNodesCrossProjectDocumentsAndDuplicatePlacementsAtomically()throws Exception{
        String project=project(),other=project(),path="/api/projects/"+project+"/manuals",manual=Json.id(),chapter=Json.id(),document=doc(project);
        var root=node(manual,"manual",null,0);var child=node(chapter,"chapter",manual,0);ok("POST",path,input(0,root,child));
        assertEquals(422,write("POST",path,input(1,root),Json.id()).getResponse().getStatus());
        assertEquals(422,write("POST",path,input(1,root,node(chapter,"chapter",chapter,0)),Json.id()).getResponse().getStatus());
        assertEquals(422,write("POST",path,input(1,root,child,node(Json.id(),"document",chapter,0).put("documentId",doc(other))),Json.id()).getResponse().getStatus());
        assertEquals(422,write("POST",path,input(1,root,child,node(Json.id(),"document",chapter,0).put("documentId",document),node(Json.id(),"document",manual,0).put("documentId",document)),Json.id()).getResponse().getStatus());
        assertEquals(1,read(path).path("revision").asLong());assertEquals(2,read(path).path("nodes").size());
    }

    @Test void trashRestorePurgeOnlyNavigationAndAllChangesInvalidateLibraryRevision()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",manual=Json.id(),chapter=Json.id(),link=Json.id(),document=doc(project);
        var root=node(manual,"manual",null,0);var child=node(chapter,"chapter",manual,0);var ref=node(link,"document",chapter,0).put("documentId",document);ok("POST",path,input(0,root,child,ref));
        JsonNode deleted=ok("DELETE",path+"/"+chapter,Json.object().put("revision",1));assertEquals(2,deleted.path("revision").asLong());assertEquals(1,deleted.path("nodes").size());assertEquals("active",records.get("document",document).path("state").asText());
        JsonNode trash=records.get("manual-node",chapter);ok("POST","/api/trash/"+chapter+"/restore",Json.object().put("revision",trash.path("revision").asLong()));assertEquals(3,read(path).path("revision").asLong());assertEquals(3,read(path).path("nodes").size());
        assertEquals(409,write("POST",path,input(2,root,child,ref),Json.id()).getResponse().getStatus());
        ok("DELETE",path+"/"+manual,Json.object().put("revision",3));trash=records.get("manual-node",manual);ok("POST","/api/trash/"+manual+"/purge",Json.object().put("revision",trash.path("revision").asLong()).put("confirm",true));
        assertEquals(5,read(path).path("revision").asLong());assertEquals("active",records.get("document",document).path("state").asText());
        assertEquals(422,write("POST",path,input(5,root),Json.id()).getResponse().getStatus());
    }

    @Test void unavailableReferencesRemainSafeAndRestoringNeverRevivesDocument()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",manual=Json.id(),document=doc(project),link=Json.id();var root=node(manual,"manual",null,0);var ref=node(link,"document",manual,0).put("documentId",document);ok("POST",path,input(0,root,ref));
        ok("DELETE",path+"/"+manual,Json.object().put("revision",1));ObjectNode original=records.get("document",document);original.put("state","archived");records.update("document",document,1,original);
        ok("POST","/api/trash/"+manual+"/restore",Json.object().put("revision",records.get("manual-node",manual).path("revision").asLong()));
        JsonNode result=read(path);assertEquals("archived",records.get("document",document).path("state").asText());assertTrue(result.path("nodes").findValues("available").stream().anyMatch(value->!value.asBoolean()));
        ok("POST",path,input(result.path("revision").asLong(),root,ref));
    }

    @Test void rejectsDepthOverflowAndReplaysIdenticalTreeWrite()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",root=Json.id();ObjectNode request=input(0,node(root,"manual",null,0));String parent=root;
        for(int depth=2;depth<=17;depth++){String id=Json.id();request.withArray("nodes").add(node(id,"chapter",parent,0));parent=id;}
        assertEquals(422,write("POST",path,request,Json.id()).getResponse().getStatus());assertEquals(0,read(path).path("revision").asLong());
        request=input(0,node(root,"manual",null,0));String key=Json.id();var first=write("POST",path,request,key);var second=write("POST",path,request,key);assertEquals(200,first.getResponse().getStatus());assertEquals(json(first),json(second));assertEquals(1,read(path).path("revision").asLong());
    }

    @Test void restorationRequiresParentAndDuplicatePlacementConflictRollsBackWholeBatch()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",manual=Json.id(),chapter=Json.id(),link=Json.id(),document=doc(project);var root=node(manual,"manual",null,0);var child=node(chapter,"chapter",manual,0);var ref=node(link,"document",chapter,0).put("documentId",document);ok("POST",path,input(0,root,child,ref));
        ok("DELETE",path+"/"+link,Json.object().put("revision",1));ok("DELETE",path+"/"+chapter,Json.object().put("revision",2));
        assertEquals(409,write("POST","/api/trash/"+link+"/restore",Json.object().put("revision",records.get("manual-node",link).path("revision").asLong()),Json.id()).getResponse().getStatus());
        ok("POST","/api/trash/"+chapter+"/restore",Json.object().put("revision",records.get("manual-node",chapter).path("revision").asLong()));assertEquals("trashed",records.get("manual-node",link).path("state").asText());
        String replacement=Json.id();ok("POST",path,input(4,root,child,node(replacement,"document",manual,0).put("documentId",document)));
        long revision=read(path).path("revision").asLong();assertEquals(409,write("POST","/api/trash/"+link+"/restore",Json.object().put("revision",records.get("manual-node",link).path("revision").asLong()),Json.id()).getResponse().getStatus());
        assertEquals(revision,read(path).path("revision").asLong());assertEquals("trashed",records.get("manual-node",link).path("state").asText());assertEquals(3,read(path).path("nodes").size());
    }

    @Test void documentCatalogueIncludesAllPagesAndRejectedChangesDoNotTouchAnyNode()throws Exception{
        String project=project(),path="/api/projects/"+project+"/manuals",manual=Json.id(),chapter=Json.id();for(int index=0;index<115;index++)doc(project);
        assertEquals(115,read(path).path("documents").size());var root=node(manual,"manual",null,0);var child=node(chapter,"chapter",manual,0);ok("POST",path,input(0,root,child));
        long nodeRevision=records.get("manual-node",manual).path("revision").asLong();var changed=root.deepCopy().put("title","不可提交的改名");
        assertEquals(422,write("POST",path,input(1,changed,child,node(Json.id(),"chapter",Json.id(),0)),Json.id()).getResponse().getStatus());
        assertEquals(nodeRevision,records.get("manual-node",manual).path("revision").asLong());assertEquals(root.path("title"),records.get("manual-node",manual).path("title"));assertEquals(1,read(path).path("revision").asLong());
    }
}
