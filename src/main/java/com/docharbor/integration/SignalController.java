package com.docharbor.integration;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.TxService;
import com.docharbor.core.UuidIdentifiers;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.io.Reader;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;

@RestController
public class SignalController {
    private final RecordRepository records;
    private final TransactionTemplate transaction;
    private final JsonNode config;
    public SignalController(RecordRepository records,PlatformTransactionManager manager,ObjectMapper mapper,@Value("${SIGNAL_CONFIG_FILE:}")String configFile){
        this.records=records;this.transaction=new TransactionTemplate(manager);transaction.setTimeout(15);
        config=SignalConfiguration.load(mapper,configFile);
    }
    @PostMapping("/api/integrations/signal-harbor/incidents")
    public JsonNode incident(@RequestHeader(value="Authorization",required=false)String authorization,@RequestBody ObjectNode input){
        String source=input.path("sourceInstanceId").asText();
        String instance=UuidIdentifiers.isUuid(source)?UuidIdentifiers.canonical(source):source;
        String token=config.path("instances").path(instance).path("token").asText();
        if(token.isBlank()||authorization==null||!MessageDigest.isEqual(("Bearer "+token).getBytes(StandardCharsets.UTF_8),authorization.getBytes(StandardCharsets.UTF_8)))throw new ApiException(401,"SERVICE_UNAUTHORIZED","服務認證失敗。");
        ObjectNode payload=IncidentPolicy.sanitize(input);String incident=payload.path("incidentId").asText();long revision=payload.path("sourceRevision").asLong();String hash=TxService.sha256(DomainRules.canonical(payload).getBytes(StandardCharsets.UTF_8));
        return transaction.execute(status->{
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))","signal:"+instance+":"+incident);
            var existing=records.jdbc().queryForList("SELECT * FROM signal_incidents WHERE source_instance_id=? AND incident_id=? FOR UPDATE",instance,incident);
            if(!existing.isEmpty()){
                var previous=existing.getFirst();long old=((Number)previous.get("source_revision")).longValue();String id=Objects.toString(previous.get("issue_id"),null);
                if(revision==old&&!hash.equals(previous.get("payload_hash")))throw new ApiException(409,"SOURCE_REVISION_CONFLICT","同一來源版本不可更換內容。");
                ObjectNode issue=id==null?null:records.get("issue",id);
                if(revision<=old)return response(issue,old,revision<old);
                String target=(String)previous.get("target"),projectKey=(String)previous.get("project_key"),monitorState=(String)previous.get("monitor_state");
                if(target==null&&issue!=null)target=issue.path("target").asText();
                if(projectKey==null&&issue!=null)projectKey=issue.path("projectKey").asText();
                if(monitorState==null&&issue!=null)monitorState=issue.path("monitorState").asText();
                DeliveryPolicy.validateAdvance(target,projectKey,monitorState,payload);
                String mapped=config.path("instances").path(instance).path("projectMap").path(payload.path("projectKey").asText()).asText(null);
                String project=Objects.toString(previous.get("project_id"),null);
                if(project==null&&issue!=null)project=Json.nullable(issue,"ownerProjectId");
                if(!Objects.equals(project,mapped))throw new ApiException(409,"INCIDENT_MAPPING_CHANGED","既有 incident 的部署專案映射已改變，請先確認來源設定。");
                ObjectNode owner=project==null?null:records.lock("project",project);
                if(id!=null)issue=records.lock("issue",id);
                if(issue!=null&&issue.path("state").asText().equals("active")&&(owner==null||owner.path("state").asText().equals("active"))){
                    issue.put("monitorState",payload.path("monitorState").asText()).put("sourceRevision",revision).put("monitorSummary",payload.path("summary").asText());
                    for(String field:new String[]{"occurredAt","recoveredAt"})if(payload.has(field))issue.set(field,payload.get(field));
                    issue=records.update("issue",id,issue.path("revision").asLong(),issue);
                }
                records.jdbc().update("UPDATE signal_incidents SET source_revision=?,payload_hash=?,project_id=?,target=?,project_key=?,monitor_state=? WHERE source_instance_id=? AND incident_id=?",revision,hash,project,target,projectKey,payload.path("monitorState").asText(),instance,incident);
                return response(issue,revision,false);
            }
            String project=config.path("instances").path(instance).path("projectMap").path(payload.path("projectKey").asText()).asText(null);
            if(project!=null)records.lockProject(project);
            String id=Json.id();ObjectNode data=payload.deepCopy().put("title","監控："+payload.path("target").asText()).put("description",payload.path("summary").asText()).put("monitorSummary",payload.path("summary").asText()).put("status","open").put("source","signal-harbor").put("projectId",project).put("mappingRequired",project==null).put("actorVerified",false).put("syncStatus","未提出處理意向");
            ObjectNode saved=records.insert("issue",id,project,project,data);records.jdbc().update("INSERT INTO signal_incidents(source_instance_id,incident_id,source_revision,issue_id,payload_hash,project_id,target,project_key,monitor_state) VALUES(?,?,?,?,?,?,?,?,?)",instance,incident,revision,id,hash,project,payload.path("target").asText(),payload.path("projectKey").asText(),payload.path("monitorState").asText());return response(saved,revision,false);
        });
    }
    private ObjectNode response(ObjectNode issue,long revision,boolean stale){return Json.object().put("id",issue==null?null:issue.path("id").asText()).put("sourceRevision",revision).put("state",issue==null?"purged":issue.path("state").asText()).put("ignoredOlderRevision",stale);}
}
