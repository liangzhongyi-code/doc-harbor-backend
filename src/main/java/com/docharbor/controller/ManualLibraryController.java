package com.docharbor.controller;

import com.docharbor.core.ApiException;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.manuals.ManualLibraryService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ManualLibraryController {
    private final ManualLibraryService manuals;
    private final RecordRepository records;
    private final LifecycleService lifecycle;
    private final TxService tx;
    public ManualLibraryController(ManualLibraryService manuals,RecordRepository records,LifecycleService lifecycle,TxService tx){this.manuals=manuals;this.records=records;this.lifecycle=lifecycle;this.tx=tx;}
    @GetMapping("/api/projects/{id}/manuals")
    public ObjectNode list(@PathVariable String id){return manuals.view(id);}
    @PostMapping("/api/projects/{id}/manuals")
    public JsonNode save(@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"manuals:save:"+id,body,()->manuals.save(id,body));}
    @DeleteMapping("/api/projects/{id}/manuals/{nodeId}")
    public JsonNode trash(@PathVariable String id,@PathVariable String nodeId,@RequestBody ObjectNode body,HttpServletRequest request){return tx.write(RequestContext.from(request,body),"manuals:trash:"+nodeId,body,()->{records.lockProject(id);manuals.requireRevision(id,body);ObjectNode node=records.require("manual-node",nodeId);if(!id.equals(node.path("ownerProjectId").asText()))throw ApiException.missing();lifecycle.trash("manual-node",nodeId,node.path("revision").asLong());return manuals.view(id);});}
}
