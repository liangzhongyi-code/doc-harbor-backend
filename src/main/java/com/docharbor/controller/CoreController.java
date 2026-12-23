package com.docharbor.controller;

import com.docharbor.config.HarborProperties;
import com.docharbor.config.HealthReadiness;
import com.docharbor.config.RequestSecurity;
import com.docharbor.core.ApiException;
import com.docharbor.core.ApiWorkspacePolicy;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.documents.DocumentService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class CoreController {
    private final HealthReadiness readiness;private final RecordRepository records;private final TxService tx;private final DocumentService documents;private final LifecycleService lifecycle;private final HarborProperties config;private final RequestSecurity security;private final PrivateObjectStore objects;private final ObjectMapper mapper;
    public CoreController(RecordRepository records,TxService tx,DocumentService documents,LifecycleService lifecycle,HarborProperties config,RequestSecurity security,PrivateObjectStore objects,ObjectMapper mapper,HealthReadiness readiness){this.readiness=readiness;this.records=records;this.tx=tx;this.documents=documents;this.lifecycle=lifecycle;this.config=config;this.security=security;this.objects=objects;this.mapper=mapper;}
    @GetMapping("/api/health/live") public ObjectNode live(){return Json.object().put("live",true);}
    @GetMapping({"/health","/api/health/ready"}) public ResponseEntity<ObjectNode> health(){boolean ready=readiness.ready();return ResponseEntity.status(ready?200:503).body(Json.object().put("ready",ready));}
    @GetMapping("/api/me") public ObjectNode me(){ObjectNode out=Json.object().put("accessMode","open").put("actorVerified",false).put("csrfToken",security.csrfToken());out.set("config",Json.object().put("maxDocumentBytes",config.maxDocumentBytes()).put("maxAttachmentBytes",config.maxAttachmentBytes()).put("maxImagePixels",config.maxImagePixels()).put("maxConcurrentUploads",config.maxConcurrentUploads()).put("reservedFreeBytes",config.reservedFreeBytes()).set("allowedApiOrigins",mapper.valueToTree(config.allowedApiOrigins())));return out;}
    @GetMapping("/api/projects") public ObjectNode projects(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize,@RequestParam(required=false)String q,@RequestParam(defaultValue="active")String state){ObjectNode result=records.list("project",null,null,state,q,page,pageSize);for(JsonNode row:result.path("items")){ObjectNode project=(ObjectNode)row;String id=project.path("id").asText();project.put("requirementCount",records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE project_id=? AND kind='requirement' AND state='active'",Long.class,id));project.put("documentCount",records.jdbc().queryForObject("SELECT count(*) FROM harbor_records d JOIN harbor_records parent ON parent.id=d.parent_id WHERE d.project_id=? AND d.kind='document' AND d.state='active' AND parent.state='active'",Long.class,id));}return result;}
    @GetMapping("/api/projects/{id}") public ObjectNode project(@PathVariable String id){return records.require("project",id);}
    @PostMapping("/api/projects") public JsonNode createProject(@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"project:create",body,()->{String id=Json.id();return records.insert("project",id,id,null,Json.object().put("name",Json.text(body,"name",150)).put("description",body.path("description").asText("")));});}
    @PatchMapping("/api/projects/{id}") public JsonNode patchProject(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return patch("project",id,body,request);}
    @DeleteMapping("/api/projects/{id}") public JsonNode deleteProject(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return trash("project",id,body,request);}
    @GetMapping("/api/projects/{id}/requirements") public ObjectNode requirements(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize,@RequestParam(required=false)String q,@RequestParam(defaultValue="active")String state){documents.active("project",id);return records.list("requirement",id,id,state,q,page,pageSize);}
    @GetMapping("/api/requirements/{id}") public ObjectNode requirement(@PathVariable String id){ObjectNode row=documents.active("requirement",id);row.set("documents",records.list("document",row.path("ownerProjectId").asText(),id,"active",null,1,100).path("items"));return row;}
    @PostMapping("/api/projects/{id}/requirements") public JsonNode createRequirement(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"requirement:create:"+id,body,()->{records.lockProject(id);return records.insert("requirement",Json.id(),id,id,Json.object().put("title",Json.text(body,"title",200)).put("projectId",id).put("description",body.path("description").asText("")));});}
    @PatchMapping("/api/requirements/{id}") public JsonNode patchRequirement(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return patch("requirement",id,body,request);}
    @DeleteMapping("/api/requirements/{id}") public JsonNode deleteRequirement(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return trash("requirement",id,body,request);}
    @GetMapping("/api/projects/{id}/documents") public ObjectNode generalDocuments(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize,@RequestParam(required=false)String q,@RequestParam(required=false)String type,@RequestParam(defaultValue="active")String state){documents.active("project",id);return documentList(id,id,state,q,type,page,pageSize);}
    @GetMapping("/api/requirements/{id}/documents") public ObjectNode requirementDocuments(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize,@RequestParam(required=false)String q,@RequestParam(required=false)String type,@RequestParam(defaultValue="active")String state){ObjectNode req=documents.active("requirement",id);return documentList(req.path("ownerProjectId").asText(),id,state,q,type,page,pageSize);}
    private ObjectNode documentList(String project,String parent,String state,String q,String type,int page,int size){return records.listByType("document",project,parent,state,q,type,page,size);}
    @GetMapping("/api/documents/{id}") public ObjectNode document(@PathVariable String id){ObjectNode row=documents.active("document",id);var versions=mapper.createArrayNode();records.children(id,"version").forEach(v->versions.add(documents.publicVersion(v)));row.set("versions",versions);return row;}
    @GetMapping("/api/documents/{id}/versions") public ObjectNode versions(@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize){documents.active("document",id);ObjectNode result=records.list("version",null,id,"active",null,page,pageSize);result.withArray("items").forEach(v->{((ObjectNode)v).remove("storageKey");((ObjectNode)v).remove("analysisKey");});return result;}
    @PatchMapping("/api/documents/{id}") public JsonNode patchDocument(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){if(records.require("document",id).hasNonNull("requirementId")&&body.has("archived"))throw ApiException.invalid("請由需求入口整批歸檔。");return patch("document",id,body,request);}
    @DeleteMapping("/api/documents/{id}") public JsonNode deleteDocument(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){if(records.require("document",id).hasNonNull("requirementId"))throw ApiException.invalid("請由需求入口移至回收桶。");return trash("document",id,body,request);}
    @PostMapping("/api/projects/{id}/pages") public JsonNode projectPage(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return documents.page("project",id,RequestContext.from(request,body),body);}
    @PostMapping("/api/requirements/{id}/pages") public JsonNode requirementPage(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return documents.page("requirement",id,RequestContext.from(request,body),body);}
    @PostMapping(value="/api/projects/{id}/documents",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public JsonNode projectUpload(@PathVariable String id,@RequestParam MultipartFile file,@RequestParam Map<String,String> fields,HttpServletRequest request){ObjectNode body=uploadFields(fields);return documents.upload("project",id,RequestContext.from(request,body),body,file);}
    @PostMapping(value="/api/requirements/{id}/documents",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public JsonNode requirementUpload(@PathVariable String id,@RequestParam MultipartFile file,@RequestParam Map<String,String> fields,HttpServletRequest request){ObjectNode body=uploadFields(fields);return documents.upload("requirement",id,RequestContext.from(request,body),body,file);}
    private ObjectNode uploadFields(Map<String,String> fields){ObjectNode body=Json.object();fields.forEach((key,value)->{if(key.equals("baseLatestVersionId")&&(value.isBlank()||value.equals("null")))body.putNull(key);else body.put(key,value);});return body;}
    @GetMapping("/api/versions/{id}") public ObjectNode version(@PathVariable String id){return documents.publicVersion(documents.active("version",id));}
    @GetMapping("/api/versions/{id}/content") public ObjectNode content(@PathVariable String id){return documents.analysis(id);}
    @GetMapping("/api/versions/{id}/editable") public ObjectNode editable(@PathVariable String id){return documents.editable(id);}
    @GetMapping("/api/versions/{id}/preview") public ResponseEntity<String> preview(@PathVariable String id){if(!documents.active("version",id).path("sourceFormat").asText("html").equals("html"))throw ApiException.invalid("此格式不提供保留外觀模式。");return ResponseEntity.ok().header("Content-Security-Policy","sandbox; default-src 'none'; img-src data: 'self'; style-src 'unsafe-inline'; font-src 'none'; frame-ancestors 'self'").contentType(MediaType.TEXT_HTML).body(documents.analysis(id).path("sanitizedHtml").asText());}
    @GetMapping("/api/versions/{id}/download") public ResponseEntity<InputStreamResource> download(@PathVariable String id){ObjectNode version=documents.active("version",id);String filename=version.path("originalFilename").asText("document.txt").replace('\\','_').replace('/','_').replace('\r','_').replace('\n','_');return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(filename,StandardCharsets.UTF_8).build().toString()).contentType(MediaType.APPLICATION_OCTET_STREAM).body(new InputStreamResource(documents.original(id)));}
    @PostMapping("/api/versions/{id}/publish") public JsonNode publish(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"version:publish:"+id,body,()->documents.publish(id,body));}
    @DeleteMapping("/api/versions/{id}") public JsonNode deleteVersion(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"version:trash:"+id,body,()->{ObjectNode version=documents.active("version",id);records.lockProject(version.path("ownerProjectId").asText());version=records.lock("version",id);if(!version.path("status").asText().equals("draft"))throw ApiException.invalid("已發布歷史不可單獨刪除。");return lifecycle.trash("version",id,Json.revision(body));});}
    @PostMapping("/api/documents/{id}/restore") public JsonNode revert(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"document:revert:"+id,body,()->documents.revert(id,body));}
    @GetMapping("/api/people") public ObjectNode people(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="100")int pageSize){return records.list("person",null,null,"active",null,page,pageSize);}
    @PostMapping("/api/people") public JsonNode createPerson(@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"person:create",body,()->records.insert("person",Json.id(),null,null,Json.object().put("name",Json.text(body,"name",100)).put("active",true)));}
    @PatchMapping("/api/people/{id}") public JsonNode patchPerson(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return patch("person",id,body,request);}
    private JsonNode patch(String kind,String id,ObjectNode body,HttpServletRequest request){
        return tx.write(RequestContext.from(request,body),kind+":patch:"+id,body,()->{
            String project=records.projectOf(id);
            if(project!=null){
                if(kind.equals("project"))records.lock("project",project);
                else records.lockProject(project);
            }
            ObjectNode row=records.lock(kind,id);
            if(!RecordRepository.isLive(row))throw ApiException.missing();
            if(kind.equals("document")&&row.hasNonNull("requirementId"))documents.active("requirement",row.path("requirementId").asText());
            for(String key:List.of("title","name","type","description"))if(body.has(key)){
                if(key.equals("description")){
                    if(!body.get(key).isTextual()||body.path(key).asText().length()>5000)throw ApiException.invalid("描述格式無效或過長。");
                    row.put(key,body.path(key).asText());
                }else row.put(key,Json.text(body,key,200));
            }
            if(kind.equals("person")&&body.has("active"))row.put("active",body.path("active").asBoolean());
            if(body.has("archived"))row.put("state",body.path("archived").asBoolean()?"archived":"active");
            ObjectNode result=records.update(kind,id,Json.revision(body),row);
            if(kind.equals("project")&&row.path("state").asText().equals("archived")){
                records.jdbc().update("UPDATE harbor_records SET data=jsonb_set(data,'{status}','\"cancelled\"'::jsonb),revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE project_id=? AND kind='ai-review' AND state='active' AND data->>'status' IN ('queued','running')",id);
            }
            return result;
        });
    }
    private JsonNode trash(String kind,String id,ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),kind+":trash:"+id,body,()->lifecycle.trash(kind,id,Json.revision(body)));}
    @GetMapping("/api/trash") public ObjectNode trashList(@RequestParam(required=false)String projectId,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="25")int pageSize){return records.trashList(projectId,page,pageSize);}
    private String trashKind(String id){var kinds=records.jdbc().queryForList("SELECT kind FROM harbor_records WHERE id=? AND state='trashed'",String.class,id);if(kinds.isEmpty())throw ApiException.missing();return kinds.getFirst();}
    @PostMapping("/api/trash/{id}/restore") public JsonNode restoreTrash(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"trash:restore:"+id,body,()->lifecycle.restore(trashKind(id),id,Json.revision(body)));}
    @PostMapping("/api/trash/{id}/purge") public JsonNode purgeTrash(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"trash:purge:"+id,body,()->lifecycle.purge(trashKind(id),id,Json.revision(body),body.path("confirm").asBoolean()));}
    private ObjectNode currentWorkspace(String project){JsonNode items=records.list("api-workspace",project,project,"active",null,1,1).path("items");return items.isEmpty()?null:(ObjectNode)items.get(0);}
    @GetMapping("/api/projects/{id}/api-workspace") public ObjectNode apiWorkspace(@PathVariable String id){documents.active("project",id);ObjectNode record=currentWorkspace(id);return record==null||!RecordRepository.isLive(record)?Json.object().put("configured",false):ApiWorkspacePolicy.view(record);}
    @RequestMapping(value="/api/projects/{id}/api-workspace",method={RequestMethod.POST,RequestMethod.PATCH}) public JsonNode setApiWorkspace(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"api-workspace:set:"+id,body,()->{records.lockProject(id);ObjectNode current=currentWorkspace(id);if(current!=null&&!RecordRepository.isLive(current))throw ApiException.conflict();String recordId=current==null?Json.id():current.path("id").asText();ObjectNode data=ApiWorkspacePolicy.input(body,current,recordId,config.allowedApiOrigins());return current==null?records.insert("api-workspace",recordId,id,id,data):records.update("api-workspace",recordId,Json.revision(body),data);});}
    @DeleteMapping("/api/projects/{id}/api-workspace") public JsonNode deleteApiWorkspace(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){ObjectNode current=currentWorkspace(id);if(current==null)throw ApiException.missing();return trash("api-workspace",current.path("id").asText(),body,request);}
}
