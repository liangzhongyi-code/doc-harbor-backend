package com.docharbor.controller;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.TaskRetirement;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.documents.DocumentService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.List;
import org.springframework.web.bind.annotation.*;

@RestController
public class DiscussionController {
    private final RecordRepository records;private final TxService tx;private final DocumentService documents;private final LifecycleService lifecycle;
    public DiscussionController(RecordRepository records,TxService tx,DocumentService documents,LifecycleService lifecycle){this.records=records;this.tx=tx;this.documents=documents;this.lifecycle=lifecycle;}
    @GetMapping("/api/versions/{id}/comments") public ObjectNode comments(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="100")int pageSize){documents.active("version",id);return records.list("comment",null,id,"active",null,page,pageSize);}
    @PostMapping("/api/versions/{id}/comments") public JsonNode comment(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){RequestContext context=RequestContext.from(request,body);return tx.write(context,"comment:create:"+id,body,()->{ObjectNode version=documents.active("version",id);records.lockProject(version.path("ownerProjectId").asText());documents.active("version",id);String reply=Json.nullable(body,"replyTo");if(reply!=null){ObjectNode parent=records.require("comment",reply);if(!id.equals(parent.path("parentId").asText()))throw ApiException.invalid("回覆留言不屬於此版本。");}ObjectNode data=Json.object().put("versionId",id).put("body",Json.text(body,"body",10000)).put("quote",body.path("quote").asText("")).put("replyTo",reply).put("resolved",false).put("decision",false).put("actorPersonId",context.actorPersonId()).put("authorName",context.actorPersonId()==null?"未選人":records.require("person",context.actorPersonId()).path("name").asText()).put("actorVerified",false);if(data.path("quote").asText().length()>4000)throw ApiException.invalid("引用文字過長。");return records.insert("comment",Json.id(),version.path("ownerProjectId").asText(),id,data);});}
    @PatchMapping("/api/comments/{id}") public JsonNode patchComment(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"comment:patch:"+id,body,()->{ObjectNode row=records.require("comment",id);TaskRetirement.requireAvailable(row);records.lockProject(row.path("ownerProjectId").asText());documents.active("version",row.path("parentId").asText());row=records.lock("comment",id);if(!RecordRepository.isLive(row))throw ApiException.missing();if(body.has("body"))row.put("body",Json.text(body,"body",10000));for(String key:List.of("resolved","decision"))if(body.has(key))row.put(key,body.path(key).asBoolean());return records.update("comment",id,Json.revision(body),row);});}
    @DeleteMapping("/api/comments/{id}") public JsonNode deleteComment(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"comment:trash:"+id,body,()->{if(records.require("comment",id).path("scope").asText().equals("task"))throw ApiException.missing();return lifecycle.trash("comment",id,Json.revision(body));});}
    @GetMapping("/api/projects/{id}/links") public ObjectNode projectLinks(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="100")int pageSize){documents.active("project",id);return records.list("link",id,id,"active",null,page,pageSize);}
    @GetMapping("/api/requirements/{id}/links") public ObjectNode requirementLinks(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="100")int pageSize){documents.active("requirement",id);return records.list("link",null,id,"active",null,page,pageSize);}
    @PostMapping("/api/projects/{id}/links") public JsonNode createProjectLink(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return createLink("project",id,body,request);}
    @PostMapping("/api/requirements/{id}/links") public JsonNode createRequirementLink(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return createLink("requirement",id,body,request);}
    private JsonNode createLink(String kind,String id,ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"link:create:"+id,body,()->{ObjectNode parent=documents.active(kind,id);String project=kind.equals("project")?id:parent.path("ownerProjectId").asText();records.lockProject(project);documents.active(kind,id);ObjectNode data=linkData(body);data.put("projectId",kind.equals("project")?id:null).put("requirementId",kind.equals("requirement")?id:null);return records.insert("link",Json.id(),project,id,data);});}
    private ObjectNode linkData(ObjectNode body){String url=Json.text(body,"url",2048);try{URI uri=URI.create(url);if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)throw new IllegalArgumentException();}catch(Exception e){throw ApiException.invalid("請使用有效的 HTTPS 網址。");}return Json.object().put("name",Json.text(body,"name",150)).put("url",url).put("description",body.path("description").asText("")).put("sort",body.path("sort").asInt());}
    @PatchMapping("/api/links/{id}") public JsonNode patchLink(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"link:patch:"+id,body,()->{ObjectNode row=records.require("link",id);records.lockProject(row.path("ownerProjectId").asText());if(row.hasNonNull("requirementId"))documents.active("requirement",row.path("requirementId").asText());ObjectNode combined=row.deepCopy();body.fields().forEachRemaining(e->combined.set(e.getKey(),e.getValue()));ObjectNode data=linkData(combined);row.setAll(data);return records.update("link",id,Json.revision(body),row);});}
    @DeleteMapping("/api/links/{id}") public JsonNode deleteLink(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"link:trash:"+id,body,()->lifecycle.trash("link",id,Json.revision(body)));}
}
