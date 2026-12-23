package com.docharbor.manuals;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.UuidIdentifiers;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 手冊只管理一般文件的導航位置，文件、版本及原始閱讀網址維持原有父層。
 */
@Service
public class ManualLibraryService {
    public static final int MAX_NODES=5000;
    public static final int MAX_DEPTH=16;
    private final RecordRepository records;
    public ManualLibraryService(RecordRepository records){this.records=records;}

    private void activeProject(String project){ObjectNode row=records.require("project",project);if(!row.path("state").asText().equals("active"))throw ApiException.missing();}
    private ObjectNode header(String project){var rows=records.jdbc().queryForList("SELECT id FROM harbor_records WHERE kind='manual-library' AND project_id=? AND state='active'",String.class,project);return rows.isEmpty()?null:records.get("manual-library",rows.getFirst());}
    public long revision(String project){ObjectNode row=header(project);return row==null?0:row.path("revision").asLong();}
    public void requireRevision(String project,JsonNode body){JsonNode value=body.get("revision");if(value==null||!value.isIntegralNumber()||!value.canConvertToLong()||value.asLong()<0)throw ApiException.invalid("請提供有效手冊 revision。");DomainRules.validateRevision(value.asLong(),revision(project));}
    public void changed(String project){ObjectNode row=header(project);if(row==null)records.insert("manual-library",Json.id(),project,project,Json.object().put("title","手冊總覽"));else records.update("manual-library",row.path("id").asText(),row.path("revision").asLong(),row);}
    private List<ObjectNode> activeNodes(String project){return records.projectRecords("manual-node",project,"active");}
    private boolean available(ObjectNode document,String project){return document!=null&&document.path("state").asText().equals("active")&&project.equals(document.path("ownerProjectId").asText())&&project.equals(document.path("parentId").asText())&&!document.hasNonNull("requirementId");}
    private String navigationParent(ObjectNode row,String project){String parent=Json.nullable(row,"parentId");return project.equals(parent)?null:parent;}
    private ObjectNode publicNode(ObjectNode row,String project,Map<String,ObjectNode> documents){ObjectNode node=Json.object().put("id",row.path("id").asText()).put("type",row.path("type").asText()).put("title",row.path("title").asText()).put("parentId",navigationParent(row,project)).put("sortOrder",row.path("sortOrder").asInt());if(row.path("type").asText().equals("document")){String documentId=Json.nullable(row,"documentId");node.put("documentId",documentId).put("available",documents.containsKey(documentId));if(documents.containsKey(documentId))node.put("title",documents.get(documentId).path("title").asText());}return node;}

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ObjectNode view(String project){
        activeProject(project);ObjectNode result=Json.object().put("revision",revision(project));var nodes=result.putArray("nodes");var docs=result.putArray("documents");Map<String,ObjectNode> documents=new LinkedHashMap<>();
        for(ObjectNode doc:records.projectRecords("document",project,"active"))if(available(doc,project)){documents.put(doc.path("id").asText(),doc);docs.add(Json.object().put("id",doc.path("id").asText()).put("title",doc.path("title").asText()).put("type",doc.path("type").asText()).put("revision",doc.path("revision").asLong()).put("latestVersionId",Json.nullable(doc,"latestVersionId")));}
        activeNodes(project).stream().sorted(Comparator.comparingInt((ObjectNode row)->row.path("sortOrder").asInt()).thenComparing(row->row.path("id").asText())).forEach(row->nodes.add(publicNode(row,project,documents)));return result;
    }

    public ObjectNode save(String project,ObjectNode body){
        records.lockProject(project);requireRevision(project,body);JsonNode raw=body.get("nodes");if(raw==null||!raw.isArray()||raw.size()>MAX_NODES)throw ApiException.invalid("手冊節點必須是陣列，且最多 5000 個。");
        Map<String,ObjectNode> existing=new HashMap<>();for(ObjectNode row:activeNodes(project))existing.put(row.path("id").asText(),row);Map<String,ObjectNode> nodes=new LinkedHashMap<>();
        for(JsonNode value:raw){
            if(!value.isObject())throw ApiException.invalid("手冊節點格式無效。");String id=Json.nullable(value,"id"),type=Json.nullable(value,"type"),parent=Json.nullable(value,"parentId");
            if(!UuidIdentifiers.isCanonical(id)||parent!=null&&!UuidIdentifiers.isCanonical(parent)||!Set.of("manual","chapter","document").contains(type==null?"":type))throw ApiException.invalid("手冊節點識別碼或種類無效。");
            if(nodes.containsKey(id))throw ApiException.invalid("手冊節點識別碼重複。");JsonNode order=value.get("sortOrder");if(order==null||!order.isIntegralNumber()||!order.canConvertToInt()||order.asInt()<0)throw ApiException.invalid("請提供非負整數排序。");
            if(!existing.containsKey(id)&&!records.jdbc().queryForList("SELECT id FROM harbor_records WHERE id=?",String.class,id).isEmpty())throw ApiException.invalid("節點識別碼已使用；回收節點請由回收桶還原。");
            ObjectNode clean=Json.object().put("id",id).put("type",type).put("title",Json.text(value,"title",200)).put("parentId",parent).put("sortOrder",order.asInt());ObjectNode old=existing.get(id);
            if(old!=null&&!old.path("type").asText().equals(type))throw ApiException.invalid("既有節點不可變更種類。");
            if(type.equals("document")){
                String documentId=Json.nullable(value,"documentId");if(!UuidIdentifiers.isCanonical(documentId))throw ApiException.invalid("請提供有效文件識別碼。");ObjectNode document=records.get("document",documentId);
                if(old!=null&&!Objects.equals(Json.nullable(old,"documentId"),documentId))throw ApiException.invalid("既有文件節點不可改連其他文件，請先回收再新增。");
                if((old==null||!Objects.equals(Json.nullable(old,"documentId"),documentId))&&!available(document,project))throw ApiException.invalid("只能加入本專案有效的一般文件。");
                clean.put("documentId",documentId);
            }else if(value.hasNonNull("documentId"))throw ApiException.invalid("手冊與章節不可指定文件。");nodes.put(id,clean);
        }
        if(!nodes.keySet().containsAll(existing.keySet()))throw ApiException.invalid("既有節點不可省略；請使用回收操作。");validateTree(nodes);
        for(ObjectNode node:nodes.values()){
            String id=node.path("id").asText(),parent=Json.nullable(node,"parentId");String physicalParent=parent==null?project:parent;ObjectNode old=existing.get(id);ObjectNode data=node.deepCopy().put("projectId",project);
            if(old==null)records.insert("manual-node",id,project,physicalParent,data);else{records.jdbc().update("UPDATE harbor_records SET parent_id=? WHERE id=? AND kind='manual-node'",physicalParent,id);records.update("manual-node",id,old.path("revision").asLong(),data);}
        }
        changed(project);return view(project);
    }

    private void validateTree(Map<String,ObjectNode> nodes){
        if(nodes.size()>MAX_NODES)throw ApiException.invalid("手冊最多 5000 個節點。");Set<String> documentIds=new HashSet<>();
        for(ObjectNode node:nodes.values()){
            String id=node.path("id").asText(),type=node.path("type").asText(),parent=Json.nullable(node,"parentId");
            if(type.equals("manual")){if(parent!=null)throw ApiException.invalid("手冊必須位於最上層。");}else{ObjectNode above=nodes.get(parent);if(above==null||above.path("type").asText().equals("document"))throw ApiException.invalid("章節及文件必須位於手冊或章節內。");}
            if(type.equals("document")&&!documentIds.add(node.path("documentId").asText()))throw ApiException.invalid("同一文件只能有一個有效手冊位置。");
            Set<String> visited=new HashSet<>();String cursor=id;int depth=0;
            while(cursor!=null){if(!visited.add(cursor))throw ApiException.invalid("手冊章節不可形成循環。");if(++depth>MAX_DEPTH)throw ApiException.invalid("手冊層級最多 16 層。");ObjectNode ancestor=nodes.get(cursor);if(ancestor==null)throw ApiException.invalid("手冊父層不存在。");cursor=Json.nullable(ancestor,"parentId");}
        }
    }

    /**
     * 回收桶還原只恢復導航；失效文件顯示不可用，且不得重新啟用原文件。
     */
    public void validateRestored(String project){
        if(!records.require("project",project).path("state").asText().equals("active"))throw new ApiException(409,"MANUAL_RESTORE_CONFLICT","請先取消封存專案。");
        Map<String,ObjectNode> nodes=new LinkedHashMap<>();for(ObjectNode row:activeNodes(project))nodes.put(row.path("id").asText(),row.deepCopy().put("parentId",navigationParent(row,project)));
        try{validateTree(nodes);}catch(ApiException failure){throw new ApiException(409,"MANUAL_RESTORE_CONFLICT","手冊位置已被使用或父層不可用，請先調整目前手冊。");}
    }
}
