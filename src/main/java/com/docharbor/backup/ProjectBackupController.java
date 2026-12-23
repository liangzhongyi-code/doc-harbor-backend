package com.docharbor.backup;

import com.docharbor.core.ApiException;
import com.docharbor.core.RequestContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProjectBackupController {
    private final ProjectBackupService backups;private final BackupLimits limits;private final ObjectMapper mapper;private final ObjectMapper legacyMapper;
    public ProjectBackupController(ProjectBackupService backups,BackupLimits limits,ObjectMapper mapper){this.backups=backups;this.limits=limits;this.mapper=mapper.copy();this.mapper.getFactory().setStreamReadConstraints(StreamReadConstraints.builder().maxStringLength((int)limits.maxBytes()).maxNestingDepth(24).maxNameLength(256).build());this.legacyMapper=this.mapper.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);}
    @GetMapping("/api/backup-config") public ObjectNode configuration(){return backups.configuration();}
    @GetMapping("/api/projects/{id}/export") public ResponseEntity<ObjectNode> exportProject(@PathVariable String id){return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL,"no-store").header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=project-documents.json").body(backups.exportProject(id));}
    @PostMapping("/api/import-backup") public JsonNode importBackup(HttpServletRequest request)throws IOException{
        long requestLimit=limits.maxBytes()+4096;
        if(request.getContentLengthLong()>requestLimit)throw new ApiException(413,"BACKUP_TOO_LARGE","備份檔超出設定容量。");
        byte[] bytes=request.getInputStream().readNBytes((int)requestLimit+1);
        if(bytes.length>requestLimit)throw new ApiException(413,"BACKUP_TOO_LARGE","備份檔超出設定容量。");
        JsonNode parsed;try{parsed=mapper.readTree(bytes);JsonNode source=parsed!=null&&parsed.has("manifest")?parsed.path("manifest"):parsed;if(source!=null&&source.path("schemaVersion").asInt()==1)parsed=legacyMapper.readTree(bytes);}catch(IOException failure){throw ApiException.invalid("備份不是有效 JSON。");}
        if(!(parsed instanceof ObjectNode input))throw ApiException.invalid("備份必須是 JSON 物件。");
        JsonNode manifest=input.has("manifest")?input.path("manifest"):input;BackupJsonSize.requireWithin(mapper,manifest,limits.maxBytes());
        return backups.importBackup(input,RequestContext.from(request,input));
    }
}
