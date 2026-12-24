package com.docharbor.repository;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.TaskRetirement;
import com.docharbor.core.UuidIdentifiers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RecordRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public RecordRepository(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc=jdbc; this.mapper=mapper; }
    /**
     * 拒絕 UUID 別名，避免資料庫正規化後與 JSON 參照及加密 AAD 使用不同字串。
     */
    private static boolean canonicalId(String id){return UuidIdentifiers.isCanonical(id);}
    private static void requireId(String id){if(!canonicalId(id))throw ApiException.missing();}
    private static void optionalId(String id){if(id!=null)requireId(id);}
    private ObjectNode row(ResultSet rs, int index) throws SQLException {
        try {
            ObjectNode value=(ObjectNode)mapper.readTree(rs.getString("data"));
            value.put("id",rs.getString("id")).put("kind",rs.getString("kind")).put("revision",rs.getLong("revision")).put("state",rs.getString("state"));
            value.put("ownerProjectId",rs.getString("project_id")).put("parentId",rs.getString("parent_id"));
            value.put("createdAt",rs.getTimestamp("created_at").toInstant().toString()).put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
            return value;
        } catch (SQLException e) { throw e; } catch (Exception e) { throw new SQLException("Invalid record",e); }
    }
    public ObjectNode get(String kind,String id) { if(!canonicalId(id))return null;var rows=jdbc.query("SELECT * FROM harbor_records WHERE kind=? AND id=?",this::row,kind,id);return rows.isEmpty()?null:rows.getFirst(); }
    public ObjectNode require(String kind,String id) { ObjectNode r=get(kind,id);if(r==null||!isLive(r))throw ApiException.missing();return r; }
    public ObjectNode lock(String kind,String id) { requireId(id);var rows=jdbc.query("SELECT * FROM harbor_records WHERE kind=? AND id=? FOR UPDATE",this::row,kind,id);if(rows.isEmpty())throw ApiException.missing();return rows.getFirst(); }
    public static boolean isLive(ObjectNode record) { return List.of("active","archived").contains(record.path("state").asText()); }
    public String projectOf(String id) { requireId(id);var rows=jdbc.queryForList("SELECT project_id FROM harbor_records WHERE id=?",String.class,id);if(rows.isEmpty())throw ApiException.missing();return rows.getFirst(); }
    public ObjectNode insert(String kind,String id,String projectId,String parentId,ObjectNode value) {
        requireId(id);optionalId(projectId);optionalId(parentId);
        ObjectNode data=value.deepCopy();data.put("id",id);String state=data.path("state").asText("active");
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,state,document_scope,version_number,data) VALUES(?,?,?,?,?,?,?,?::jsonb)",id,kind,projectId,parentId,state,kind.equals("document")?Json.nullable(data,"scope"):null,kind.equals("version")&&data.hasNonNull("number")?data.get("number").intValue():null,data.toString());return get(kind,id);
    }
    public ObjectNode update(String kind,String id,long expectedRevision,ObjectNode value) {
        requireId(id);
        int count=jdbc.update("UPDATE harbor_records SET data=?::jsonb,revision=revision+1,state=?,version_number=?,updated_at=CURRENT_TIMESTAMP WHERE kind=? AND id=? AND revision=?",value.toString(),value.path("state").asText("active"),kind.equals("version")&&value.hasNonNull("number")?value.get("number").intValue():null,kind,id,expectedRevision);
        if(count!=1)throw ApiException.conflict();return get(kind,id);
    }
    public ObjectNode list(String kind,String projectId,String parentId,String state,String search,int page,int pageSize) {
        optionalId(projectId);optionalId(parentId);
        if(state!=null&&!List.of("active","archived").contains(state))throw ApiException.invalid("不支援此清單狀態。");
        page=Math.max(1,page);pageSize=Math.max(1,Math.min(100,pageSize));StringBuilder where=new StringBuilder(" WHERE kind=?");List<Object> args=new ArrayList<>();args.add(kind);
        if(projectId!=null){where.append(" AND project_id=?");args.add(projectId);}if(parentId!=null){where.append(" AND parent_id=?");args.add(parentId);}
        if(state==null){where.append(" AND state IN ('active','archived')");}else{where.append(" AND state=?");args.add(state);}
        if(search!=null&&!search.isBlank()){where.append(" AND (coalesce(data->>'title','') ILIKE ? ESCAPE '~' OR coalesce(data->>'name','') ILIKE ? ESCAPE '~')");String q="%"+search.replace("~","~~").replace("%","~%").replace("_","~_")+"%";args.add(q);args.add(q);}
        Long total=jdbc.queryForObject("SELECT count(*) FROM harbor_records"+where,Long.class,args.toArray());args.add(pageSize);args.add((page-1)*pageSize);
        var rows=jdbc.query("SELECT * FROM harbor_records"+where+" ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",this::row,args.toArray());ObjectNode result=Json.object().put("total",total).put("page",page).put("pageSize",pageSize);result.set("items",mapper.valueToTree(rows));return result;
    }
    public ObjectNode listCredentials(String projectId,String environmentId,String search,int page,int pageSize) {
        optionalId(projectId);
        if(environmentId!=null&&!environmentId.isBlank())requireId(environmentId);
        page=Math.max(1,page);pageSize=Math.max(1,Math.min(100,pageSize));
        StringBuilder where=new StringBuilder(" WHERE kind='credential' AND state IN ('active','archived')");
        List<Object> args=new ArrayList<>();
        if(projectId!=null){where.append(" AND project_id=?");args.add(projectId);}
        if(environmentId!=null&&!environmentId.isBlank()){where.append(" AND data->>'environmentId'=?");args.add(environmentId);}
        if(search!=null&&!search.isBlank()){
            String q="%"+search.replace("~","~~").replace("%","~%").replace("_","~_")+"%";
            where.append(" AND (coalesce(data->>'name','') ILIKE ? ESCAPE '~' OR coalesce(data->>'role','') ILIKE ? ESCAPE '~' OR coalesce(data->>'loginUrl','') ILIKE ? ESCAPE '~' OR EXISTS (SELECT 1 FROM harbor_records e WHERE e.kind='environment' AND e.state IN ('active','archived') AND e.id::text=harbor_records.data->>'environmentId' AND coalesce(e.data->>'name','') ILIKE ? ESCAPE '~'))");
            args.add(q);args.add(q);args.add(q);args.add(q);
        }
        Long total=jdbc.queryForObject("SELECT count(*) FROM harbor_records"+where,Long.class,args.toArray());
        args.add(pageSize);args.add((page-1)*pageSize);
        var rows=jdbc.query("SELECT * FROM harbor_records"+where+" ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",this::row,args.toArray());
        ObjectNode result=Json.object().put("total",total).put("page",page).put("pageSize",pageSize);
        result.set("items",mapper.valueToTree(rows));
        return result;
    }
    public ObjectNode listByType(String kind,String projectId,String parentId,String state,String search,String type,int page,int pageSize) {
        optionalId(projectId);optionalId(parentId);
        if(type==null||type.isBlank())return list(kind,projectId,parentId,state,search,page,pageSize);
        if(state!=null&&!List.of("active","archived").contains(state))throw ApiException.invalid("不支援此清單狀態。");
        page=Math.max(1,page);pageSize=Math.max(1,Math.min(100,pageSize));String where=" WHERE kind=? AND project_id=? AND parent_id=? AND state=? AND data->>'type'=?";var args=new ArrayList<Object>(List.of(kind,projectId,parentId,state,type));
        if(search!=null&&!search.isBlank()){where+=" AND data->>'title' ILIKE ? ESCAPE '~'";args.add("%"+search.replace("~","~~").replace("%","~%").replace("_","~_")+"%");}
        Long total=jdbc.queryForObject("SELECT count(*) FROM harbor_records"+where,Long.class,args.toArray());args.add(pageSize);args.add((page-1)*pageSize);var rows=jdbc.query("SELECT * FROM harbor_records"+where+" ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",this::row,args.toArray());ObjectNode result=Json.object().put("total",total).put("page",page).put("pageSize",pageSize);result.set("items",mapper.valueToTree(rows));return result;
    }
    public ObjectNode trashList(String project,int page,int size){optionalId(project);page=Math.max(1,page);size=Math.max(1,Math.min(100,size));String where=" WHERE "+TaskRetirement.visibleSql("r")+" AND r.state='trashed' AND NOT EXISTS (SELECT 1 FROM harbor_records parent WHERE parent.id=r.parent_id AND parent.state='trashed' AND parent.trash_batch=r.trash_batch)";var args=new ArrayList<Object>();if(project!=null){where+=" AND r.project_id=?";args.add(project);}Long total=jdbc.queryForObject("SELECT count(*) FROM harbor_records r"+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);var rows=jdbc.query("SELECT r.* FROM harbor_records r"+where+" ORDER BY r.deleted_at DESC,r.id LIMIT ? OFFSET ?",this::row,args.toArray());for(ObjectNode row:rows){row.remove("storageKey");row.remove("analysisKey");if(row.path("kind").asText().equals("report"))row.remove(List.of("taskIds","mergedEventIds"));if(row.path("kind").asText().equals("issue"))row.remove("taskId");}return Json.object().put("total",total).put("page",page).put("pageSize",size).set("items",mapper.valueToTree(rows));}
    public List<ObjectNode> children(String parentId,String kind) { requireId(parentId);return jdbc.query("SELECT * FROM harbor_records WHERE parent_id=? AND kind=? AND state IN ('active','archived') ORDER BY created_at DESC,id LIMIT 100",this::row,parentId,kind); }
    public List<ObjectNode> projectRecords(String kind,String projectId,String state) { requireId(projectId);if(!List.of("active","archived","trashed","purged").contains(state))throw ApiException.invalid("不支援此紀錄狀態。");return jdbc.query("SELECT * FROM harbor_records WHERE kind=? AND project_id=? AND state=? ORDER BY created_at,id",this::row,kind,projectId,state); }
    public void lockProject(String projectId) { var project=lock("project",projectId);if(!project.path("state").asText().equals("active"))throw ApiException.missing(); }
    public List<ObjectNode> subtree(String rootId) { requireId(rootId);return jdbc.query("WITH RECURSIVE tree AS (SELECT * FROM harbor_records WHERE id=? UNION SELECT r.* FROM harbor_records r JOIN tree t ON (r.parent_id=t.id OR (r.kind='comment' AND r.data->>'replyTo'=t.id::text)) WHERE r.id<>r.parent_id) SELECT * FROM tree",this::row,rootId); }
    public List<ObjectNode> trashBatch(String batch) { requireId(batch);return jdbc.query("SELECT * FROM harbor_records WHERE trash_batch=? AND state='trashed' ORDER BY created_at,id",this::row,batch); }
    public void setTrashBatch(String id,String batch) { requireId(id);optionalId(batch);jdbc.update("UPDATE harbor_records SET trash_batch=?,deleted_at=CASE WHEN CAST(? AS TEXT) IS NULL THEN NULL ELSE CURRENT_TIMESTAMP END WHERE id=?",batch,batch,id); }
    public JdbcTemplate jdbc() { return jdbc; }
}
