package com.docharbor.controller;

import com.docharbor.config.HarborProperties;
import com.docharbor.content.ImageService;
import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.TaskRetirement;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.documents.DocumentService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
public class AttachmentController {
    private final RecordRepository records;private final DocumentService documents;private final TxService tx;private final PrivateObjectStore objects;private final ImageService images;private final HarborProperties config;
    public AttachmentController(RecordRepository records,DocumentService documents,TxService tx,PrivateObjectStore objects,ImageService images,HarborProperties config){this.records=records;this.documents=documents;this.tx=tx;this.objects=objects;this.images=images;this.config=config;}
    @PostMapping(value="/api/projects/{id}/attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public JsonNode upload(@PathVariable String id,@RequestParam MultipartFile file,@RequestParam(defaultValue="richtext")String purpose,HttpServletRequest request)throws IOException{
        return uploadFor("project",id,file,purpose,request);
    }
    @PostMapping(value="/api/issues/{id}/attachments",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public JsonNode uploadIssue(@PathVariable String id,@RequestParam MultipartFile file,@RequestParam(defaultValue="screenshot")String purpose,HttpServletRequest request)throws IOException{
        if(!purpose.equals("screenshot"))throw ApiException.invalid("問題附件只接受工作截圖。");
        return uploadFor("issue",id,file,purpose,request);
    }
    private JsonNode uploadFor(String ownerKind,String id,MultipartFile file,String purpose,HttpServletRequest request)throws IOException{
        ObjectNode owner=documents.active(ownerKind,id);String project=ownerKind.equals("project")?id:Json.nullable(owner,"ownerProjectId");
        if(!purpose.equals("richtext")&&!purpose.equals("screenshot"))throw ApiException.invalid("不支援此圖片用途。");ObjectNode input=Json.object().put("purpose",purpose);RequestContext context=RequestContext.from(request,input);
        PrivateObjectStore.StoredObject staged;try(InputStream stream=file.getInputStream()){staged=objects.put(stream,config.maxAttachmentBytes());}queue(staged.key());
        ImageService.ProcessedImage image=images.process(objects.resolve(staged.key()),file.getContentType(),file.getOriginalFilename(),purpose.equals("richtext"));PrivateObjectStore.StoredObject stored=objects.put(new ByteArrayInputStream(image.bytes()),config.maxAttachmentBytes());queue(stored.key());input.put("hash",staged.hash()).put("filename",file.getOriginalFilename()).put("mime",file.getContentType());
        return tx.write(context,"attachment:create:"+ownerKind+":"+id,input,()->{
            if(project!=null)records.lockProject(project);
            if(!records.lock(ownerKind,id).path("state").asText().equals("active"))throw ApiException.missing();
            String attachmentId=Json.id();ObjectNode data=Json.object().put("token",attachmentId).put("projectId",project).put("mime",image.mime()).put("filename",image.filename()).put("width",image.width()).put("height",image.height()).put("bytes",stored.bytes()).put("hash",stored.hash()).put("storageKey",stored.key()).put("purpose",purpose);
            if(ownerKind.equals("issue"))data.put("ownerKind",ownerKind).put("ownerId",id);
            ObjectNode result=records.insert("attachment",attachmentId,project,id,data);result.remove("storageKey");return result;
        });
    }
    private void queue(String key){records.jdbc().update("INSERT INTO cleanup_jobs(id,object_keys) VALUES(?,?::jsonb)",Json.id(),Json.object().putArray("keys").add(key).toString());}
    @GetMapping("/api/attachments/{id}/content") public ResponseEntity<InputStreamResource> content(@PathVariable String id){ObjectNode row=documents.active("attachment",id);if(row.hasNonNull("ownerId"))documents.active(row.path("ownerKind").asText(),row.path("ownerId").asText());Long all=records.jdbc().queryForObject("SELECT count(*) FROM attachment_refs WHERE attachment_id=?",Long.class,id);Long live=records.jdbc().queryForObject("SELECT count(*) FROM attachment_refs a JOIN harbor_records owner ON owner.id=a.owner_id WHERE a.attachment_id=? AND a.state='active' AND owner.state='active' AND "+TaskRetirement.visibleSql("owner"),Long.class,id);if(all!=null&&all>0&&(live==null||live==0))throw ApiException.missing();return ResponseEntity.ok().contentType(MediaType.parseMediaType(row.path("mime").asText())).header("Content-Disposition",ContentDisposition.inline().filename(row.path("filename").asText("image"),StandardCharsets.UTF_8).build().toString()).header("Content-Security-Policy","default-src 'none'; sandbox").body(new InputStreamResource(objects.read(row.path("storageKey").asText())));}
}
