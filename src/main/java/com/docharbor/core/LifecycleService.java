package com.docharbor.core;

import com.docharbor.repository.RecordRepository;
import com.docharbor.leave.LeaveService;
import com.docharbor.manuals.ManualLibraryService;
import org.springframework.beans.factory.annotation.Autowired;
import com.docharbor.teamwork.TeamService;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class LifecycleService {
    private final RecordRepository records;private final TeamService team;private final LeaveService leaves;private final ManualLibraryService manuals;
    @Autowired
    public LifecycleService(RecordRepository records,TeamService team,LeaveService leaves,ManualLibraryService manuals){this.records=records;this.team=team;this.leaves=leaves;this.manuals=manuals;}
    public LifecycleService(RecordRepository records,TeamService team,LeaveService leaves){this(records,team,leaves,null);}
    public LifecycleService(RecordRepository records,TeamService team){this(records,team,null);}
    private ObjectNode lockRoot(String kind,String id,long revision){if(Set.of("leave","delegation","duty").contains(kind))records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('schedule-rules',0))");String project=records.projectOf(id);if(project!=null)records.lock("project",project);ObjectNode root=records.lock(kind,id);TaskRetirement.requireAvailable(root);LeaveService.rejectManaged(root);DomainRules.validateRevision(revision,root.path("revision").asLong());return root;}
    public ObjectNode trash(String kind,String id,long revision){ObjectNode root=lockRoot(kind,id,revision);if(!RecordRepository.isLive(root))throw ApiException.missing();Long inactive=records.jdbc().queryForObject("WITH RECURSIVE ancestors AS (SELECT parent_id FROM harbor_records WHERE id=? UNION ALL SELECT r.parent_id FROM harbor_records r JOIN ancestors a ON r.id=a.parent_id) SELECT count(*) FROM ancestors a JOIN harbor_records r ON r.id=a.parent_id WHERE r.state<>'active'",Long.class,id);if(inactive!=null&&inactive>0)throw new ApiException(409,"PARENT_READ_ONLY","父層已封存或回收。");String batch=Json.id();for(ObjectNode row:records.subtree(id)){if(!RecordRepository.isLive(row))continue;row.put("previousState",row.path("state").asText()).put("state","trashed").put("trashBatch",batch).put("deletedAt",Json.now());records.update(row.path("kind").asText(),row.path("id").asText(),row.path("revision").asLong(),row);records.setTrashBatch(row.path("id").asText(),batch);records.jdbc().update("UPDATE attachment_refs SET state='trashed',trash_batch=? WHERE owner_id=? AND state='active'",batch,row.path("id").asText());}if(leaves!=null)for(ObjectNode row:records.trashBatch(batch))leaves.lifecycle(row,false);if(manuals!=null&&kind.equals("manual-node"))manuals.changed(root.path("ownerProjectId").asText());return records.get(kind,id);}
    public ObjectNode restore(String kind,String id,long revision){ObjectNode root=lockRoot(kind,id,revision);if(!root.path("state").asText().equals("trashed"))throw ApiException.conflict();String parent=Json.nullable(root,"parentId");String batch=Json.nullable(root,"trashBatch");if(!UuidIdentifiers.isUuid(batch))throw ApiException.missing();batch=UuidIdentifiers.canonical(batch);String reply=Json.nullable(root,"replyTo");if(reply!=null){ObjectNode replied=records.get("comment",reply);if(replied==null||!RecordRepository.isLive(replied))throw new ApiException(409,"PARENT_TRASHED","請先還原上層留言。");}if(parent!=null){var rows=records.jdbc().queryForList("SELECT state,trash_batch FROM harbor_records WHERE id=?",parent);if(rows.isEmpty()||!Set.of("active","archived").contains(rows.getFirst().get("state")))throw new ApiException(409,"PARENT_TRASHED","請先還原父層資料。");}
        var restored=records.trashBatch(batch).stream().filter(row->!TaskRetirement.retired(row)).toList();for(ObjectNode row:restored){row.put("state",row.path("previousState").asText("active"));row.remove("deletedAt");row.remove("trashBatch");if(row.path("kind").asText().equals("credential"))row.put("active",false);records.update(row.path("kind").asText(),row.path("id").asText(),row.path("revision").asLong(),row);records.setTrashBatch(row.path("id").asText(),null);}for(ObjectNode row:restored){if(leaves!=null)leaves.validateRestore(row);team.validateRestore(row);}if(manuals!=null){Set<String> manualProjects=new HashSet<>();for(ObjectNode row:restored)if(row.path("kind").asText().equals("manual-node"))manualProjects.add(row.path("ownerProjectId").asText());for(String manualProject:manualProjects){manuals.validateRestored(manualProject);manuals.changed(manualProject);}}if(leaves!=null)for(ObjectNode row:restored)leaves.lifecycle(row,true);records.jdbc().update("UPDATE attachment_refs a SET state='active',trash_batch=NULL WHERE a.trash_batch=? AND EXISTS (SELECT 1 FROM harbor_records owner WHERE owner.id=a.owner_id AND owner.state IN ('active','archived') AND "+TaskRetirement.visibleSql("owner")+")",batch);return records.get(kind,id);}
    public ObjectNode purge(String kind,String id,long revision,boolean confirmed){
        if(!confirmed)throw ApiException.invalid("請再次確認永久清除。");
        ObjectNode root=lockRoot(kind,id,revision);if(!root.path("state").asText().equals("trashed"))throw ApiException.conflict();
        Set<String> keys=new HashSet<>(),attachments=new HashSet<>();var subtree=records.subtree(id);
        for(ObjectNode row:subtree){
            if(!row.path("state").asText().equals("trashed"))continue;
            attachments.addAll(records.jdbc().queryForList("SELECT attachment_id FROM attachment_refs WHERE owner_id=?",String.class,row.path("id").asText()));
            if(row.path("kind").asText().equals("attachment"))attachments.add(row.path("id").asText());
        }
        // 與新增引用共用附件列鎖，避免最後引用清除與重新引用同時提交。
        attachments.stream().sorted().forEach(attachment->records.lock("attachment",attachment));
        for(ObjectNode row:subtree)if(row.path("state").asText().equals("trashed"))records.jdbc().update("DELETE FROM attachment_refs WHERE owner_id=?",row.path("id").asText());
        for(ObjectNode row:subtree){
            if(!row.path("state").asText().equals("trashed"))continue;
            if(row.path("kind").asText().equals("attachment"))continue;
            if(row.path("kind").asText().equals("credential"))records.jdbc().update("DELETE FROM credential_secrets WHERE credential_id=?",row.path("id").asText());
            tombstone(row,keys);
        }
        for(String attachmentId:attachments.stream().sorted().toList()){
            ObjectNode attachment=records.lock("attachment",attachmentId);
            Long refs=records.jdbc().queryForObject("SELECT count(*) FROM attachment_refs WHERE attachment_id=?",Long.class,attachmentId);
            if(refs!=null&&refs>0){
                // 專案清除不可留下指向已清除父層的共享附件。
                if(attachment.path("state").asText().equals("trashed")&&subtree.stream().anyMatch(row->row.path("id").asText().equals(attachmentId)))throw new ApiException(409,"ATTACHMENT_REFERENCED","圖片仍有引用，請先清除引用資料。");
                continue;
            }
            if(!attachment.path("state").asText().equals("purged"))tombstone(attachment,keys);
        }
        var array=Json.object().putArray("keys");keys.forEach(array::add);records.jdbc().update("INSERT INTO cleanup_jobs(id,object_keys) VALUES(?,?::jsonb)",Json.id(),array.toString());if(manuals!=null&&kind.equals("manual-node"))manuals.changed(root.path("ownerProjectId").asText());return Json.object().put("id",id).put("state","purged");
    }
    private void tombstone(ObjectNode row,Set<String> keys){
        String key=Json.nullable(row,"storageKey");if(key!=null)keys.add(key);String analysisKey=Json.nullable(row,"analysisKey");if(analysisKey!=null)keys.add(analysisKey);
        ObjectNode value=Json.object().put("state","purged").put("purgedAt",Json.now()).put("title",row.path("title").asText());
        records.update(row.path("kind").asText(),row.path("id").asText(),row.path("revision").asLong(),value);
        records.setTrashBatch(row.path("id").asText(),null);
    }
}
