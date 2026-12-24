package com.docharbor.credentials;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/credentials")
public class CredentialController {
    private final CredentialService credentials;
    private final RecordRepository records;
    private final LifecycleService lifecycle;
    private final TxService tx;
    public CredentialController(CredentialService credentials, RecordRepository records, LifecycleService lifecycle, TxService tx) {
        this.credentials = credentials; this.records = records; this.lifecycle = lifecycle; this.tx = tx;
    }
    @GetMapping public JsonNode list(@RequestParam(required=false) String projectId, @RequestParam(required=false) String environmentId, @RequestParam(required=false) String search, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="50") int pageSize) {
        if(projectId!=null)records.require("project",projectId);
        if(environmentId!=null&&!environmentId.isBlank()){
            ObjectNode env=records.require("environment",environmentId);
            if(projectId!=null&&!projectId.equals(env.path("ownerProjectId").asText()))throw ApiException.invalid("環境必須屬於同一專案。");
        }
        return records.listCredentials(projectId,environmentId,search,page,pageSize).put("configured", credentials.configured());
    }
    @GetMapping("/{id}") public ObjectNode get(@PathVariable String id){ObjectNode row=records.require("credential",id);records.require("project",row.path("ownerProjectId").asText());return row;}
    @PostMapping public JsonNode create(@RequestBody ObjectNode body, HttpServletRequest request) { return credentials.save(null, body, RequestContext.from(request,body)); }
    @PatchMapping("/{id}") public JsonNode update(@PathVariable String id, @RequestBody ObjectNode body, HttpServletRequest request) { return credentials.save(id, body, RequestContext.from(request,body)); }
    @PostMapping("/{id}/enable") public JsonNode enable(@PathVariable String id, @RequestBody ObjectNode body, HttpServletRequest request) { return credentials.enable(id, body, RequestContext.from(request,body)); }
    @PostMapping("/{id}/reveal") public ResponseEntity<ObjectNode> reveal(@PathVariable String id, @RequestBody(required=false) ObjectNode body, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore().cachePrivate()).body(credentials.reveal(id, RequestContext.from(request, body == null ? Json.object() : body)));
    }
    @DeleteMapping("/{id}") public JsonNode trash(@PathVariable String id, @RequestBody ObjectNode body, HttpServletRequest request) {
        return tx.write(RequestContext.from(request,body),"credential.trash:"+id,body,()->lifecycle.trash("credential",id,Json.revision(body)));
    }
}
