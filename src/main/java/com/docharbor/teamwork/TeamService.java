package com.docharbor.teamwork;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.core.TaskRetirement;
import com.docharbor.leave.LeaveService;
import com.docharbor.core.UuidIdentifiers;
import com.docharbor.credentials.CredentialService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class TeamService {
    private static final Map<String, Set<String>> FIELDS = Map.of(
        "report", Set.of("personId","date","completed","nextPlan","blockers","status","projectIds","attachmentIds"),
        "environment", Set.of("name","url","purpose","ownerPersonId","notes","credentialIds"),
        "release", Set.of("version","releasedAt","title","changes","operatorId","status"),
        "duty", Set.of("personId","startAt","endAt","scope","notes"),
        "delegation", Set.of("personId","delegatePersonId","startAt","endAt","scope","status"),
        "issue", Set.of("title","description","occurredAt","steps","expected","actual","priority","status","assigneeId","sourcePath","attachmentIds")
    );
    private final RecordRepository records;
    private final TxService tx;
    private final ObjectMapper mapper;
    public TeamService(RecordRepository records, TxService tx, ObjectMapper mapper) { this.records=records; this.tx=tx; this.mapper=mapper; }

    /**
     * 日報日期與明細使用相同篩選條件，避免日期列與檢視內容不一致。
     */
    private ReportFilter reportFilter(String projectId, String search, String personId, String date, String assigneeId, String status) {
        StringBuilder where = new StringBuilder("kind='report' AND state IN ('active','archived')");
        List<Object> args = new ArrayList<>();
        if (projectId != null) { where.append(" AND project_id=?"); args.add(projectId); }
        for (var entry : Map.of("personId", personId == null ? "" : personId,
                "date", date == null ? "" : date, "assigneeId", assigneeId == null ? "" : assigneeId,
                "status", status == null ? "" : status).entrySet()) {
            if (!entry.getValue().isBlank()) { where.append(" AND data->>?=?"); args.add(entry.getKey()); args.add(entry.getValue()); }
        }
        if (search != null && !search.isBlank()) {
            String term = "%" + search.replace("~", "~~").replace("%", "~%").replace("_", "~_") + "%";
            where.append(" AND (coalesce(data->>'completed','') ILIKE ? ESCAPE '~' OR coalesce(data->>'nextPlan','') ILIKE ? ESCAPE '~')");
            args.add(term); args.add(term);
        }
        return new ReportFilter(where.toString(), args);
    }

    private record ReportFilter(String where, List<Object> args) {}

    public ObjectNode reportDays(String projectId, String search, String personId, String date, int page, int pageSize) {
        ReportFilter filter = reportFilter(projectId, search, personId, date, null, null);
        String where = filter.where() + " AND data->>'date' IS NOT NULL AND btrim(data->>'date')<>''";
        long total = records.jdbc().queryForObject("SELECT count(DISTINCT data->>'date') FROM harbor_records WHERE " + where,
                Long.class, filter.args().toArray());
        int current = Math.max(1, page), size = Math.max(1, Math.min(100, pageSize));
        List<Object> args = new ArrayList<>(filter.args()); args.add(size); args.add((long) (current - 1) * size);
        var groups = records.jdbc().queryForList("SELECT data->>'date' AS day,count(*) AS report_count FROM harbor_records WHERE "
                + where + " GROUP BY data->>'date' ORDER BY day DESC LIMIT ? OFFSET ?", args.toArray());
        ObjectNode result = Json.object().put("total", total).put("page", current).put("pageSize", size);
        var items = result.putArray("items");
        for (var group : groups) items.add(Json.object().put("date", group.get("day").toString())
                .put("reportCount", ((Number) group.get("report_count")).longValue()));
        return result;
    }

    public ObjectNode reports(String projectId, String search, String personId, String date, String assigneeId, String status, int page, int pageSize) {
        ReportFilter filter = reportFilter(projectId, search, personId, date, assigneeId, status);
        long total = records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE " + filter.where(),
                Long.class, filter.args().toArray());
        int current = Math.max(1, page), size = Math.max(1, Math.min(100, pageSize));
        List<Object> args = new ArrayList<>(filter.args()); args.add(size); args.add((long) (current - 1) * size);
        var ids = records.jdbc().queryForList("SELECT id FROM harbor_records WHERE " + filter.where()
                + " ORDER BY updated_at DESC,id LIMIT ? OFFSET ?", String.class, args.toArray());
        ObjectNode result = Json.object().put("total", total).put("page", current).put("pageSize", size);
        var items = result.putArray("items");
        for (String id : ids) items.add(TaskRetirement.publicData(records.require("report", id)));
        return result;
    }

    /**
     * 依專案、日期、狀態與關鍵字（版本號、主旨、更新內容）分頁列出正式站更新紀錄。
     */
    public ObjectNode releases(String projectId, String search, String date, String status, int page, int pageSize) {
        StringBuilder where = new StringBuilder("kind='release' AND state IN ('active','archived')");
        List<Object> args = new ArrayList<>();
        if (projectId != null) { where.append(" AND project_id=?"); args.add(projectId); }
        if (date != null && !date.isBlank()) { where.append(" AND data->>'releasedAt'=?"); args.add(date); }
        if (status != null && !status.isBlank()) { where.append(" AND data->>'status'=?"); args.add(status); }
        if (search != null && !search.isBlank()) {
            String term = "%" + search.replace("~", "~~").replace("%", "~%").replace("_", "~_") + "%";
            where.append(" AND (coalesce(data->>'version','') ILIKE ? ESCAPE '~' OR coalesce(data->>'title','') ILIKE ? ESCAPE '~' OR coalesce(data->>'changes','') ILIKE ? ESCAPE '~')");
            args.add(term); args.add(term); args.add(term);
        }
        long total = records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE " + where, Long.class, args.toArray());
        int current = Math.max(1, page), size = Math.max(1, Math.min(100, pageSize));
        args.add(size); args.add((long) (current - 1) * size);
        var ids = records.jdbc().queryForList(
                "SELECT id FROM harbor_records WHERE " + where + " ORDER BY coalesce(data->>'releasedAt','') DESC, updated_at DESC, id LIMIT ? OFFSET ?",
                String.class, args.toArray());
        ObjectNode result = Json.object().put("total", total).put("page", current).put("pageSize", size);
        var items = result.putArray("items");
        for (String id : ids) items.add(TaskRetirement.publicData(records.require("release", id)));
        return result;
    }

    public JsonNode save(String kind,String id,ObjectNode input,RequestContext context) {
        if (!FIELDS.containsKey(kind)) throw ApiException.missing();
        TaskRetirement.rejectTaskFields(input);
        for(String field:List.of("personId","delegatePersonId","assigneeId","ownerPersonId","operatorId"))if(input.hasNonNull(field)&&!input.get(field).isTextual())throw ApiException.invalid("識別碼格式無效。");
        for(String field:List.of("projectIds","credentialIds","attachmentIds"))if(input.has(field)){if(!input.get(field).isArray()||input.get(field).size()>500)throw ApiException.invalid("關聯清單格式無效或過長。");for(JsonNode value:input.get(field))if(!value.isTextual())throw ApiException.invalid("關聯識別碼格式無效。");}
        return tx.write(context,kind+".save:"+(id==null?"new":id),input,()->{
            ObjectNode previous=id==null?Json.object():records.require(kind,id);
            if(kind.equals("delegation")){LeaveService.rejectManaged(previous);if(input.has("leaveId")||input.has("source"))throw ApiException.invalid("代理來源由系統管理。");}
            if(kind.equals("duty")||kind.equals("delegation"))records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('schedule-rules',0))");
            String projectId=id==null?Json.nullable(input,"projectId"):Json.nullable(previous,"ownerProjectId");
            if ((kind.equals("environment") || kind.equals("release")) && (projectId==null || projectId.isBlank())) throw ApiException.invalid("請選擇專案。");
            if(projectId!=null&&!projectId.isBlank()) records.lockProject(projectId); else projectId=null;
            lockPeople(kind,input,previous);
            if(id!=null){previous=records.lock(kind,id);if(!previous.path("state").asText().equals("active"))throw ApiException.missing();DomainRules.validateRevision(Json.revision(input),previous.path("revision").asLong());}
            ObjectNode data=previous.deepCopy();
            for(String field:FIELDS.get(kind)) if(input.has(field)){if(input.get(field).isTextual()&&input.get(field).asText().length()>32000)throw ApiException.invalid("欄位過長。");data.set(field,input.get(field));}
            data.put("projectId",projectId).put("actorVerified",false);
            if(id==null)data.put("status",kind.equals("report")?input.path("status").asText("draft"):kind.equals("delegation")?input.path("status").asText("pending"):kind.equals("release")?input.path("status").asText("released"):"open");
            if(kind.equals("report")) validateReport(data,previous);
            if(kind.equals("environment")) validateEnvironment(data,projectId);
            if(kind.equals("release")) validateRelease(data);
            if(kind.equals("duty")||kind.equals("delegation")) validateSchedule(kind,id,data);
            if(kind.equals("issue")) validateIssue(data,previous);
            String recordId=id==null?Json.id():id;
            ObjectNode saved=id==null?records.insert(kind,recordId,projectId,projectId,data):records.update(kind,id,Json.revision(input),data);
            syncAttachments(saved);
            event(saved,id==null?"create":"edit",context);
            if(saved.path("source").asText().equals("signal-harbor")) outbox(saved,context,"progress");
            return saved;
        });
    }

    public JsonNode history(String kind,String id) {
        var rows=records.jdbc().queryForList("SELECT id,actor_person_id,client_id,action,snapshot,created_at FROM collaboration_events WHERE record_id=? ORDER BY created_at DESC,id LIMIT 200",id);
        var result=Json.object().putArray("items");for(var row:rows){try{ObjectNode event=Json.object().put("id",Objects.toString(row.get("id"),null)).put("actorPersonId",Objects.toString(row.get("actor_person_id"),null)).put("actorVerified",false).put("action",(String)row.get("action")).put("createdAt",row.get("created_at").toString());event.set("snapshot",TaskRetirement.publicData(mapper.readTree(row.get("snapshot").toString()),kind));result.add(event);}catch(Exception e){throw new IllegalStateException(e);}}
        return Json.object().set("items",result);
    }

    private void activePerson(String id){ObjectNode person=records.lock("person",id);if(!RecordRepository.isLive(person)||!person.path("active").asBoolean(true))throw ApiException.invalid("所選人員已停用。");}
    private void lockPeople(String kind,ObjectNode input,ObjectNode previous){List<String> ids=new ArrayList<>();boolean accepting=kind.equals("delegation")&&input.path("status").asText(previous.path("status").asText()).equals("accepted");for(String field:List.of("personId","delegatePersonId","assigneeId","ownerPersonId","operatorId")){String id=Json.nullable(input,field);if(accepting&&Set.of("personId","delegatePersonId").contains(field)&&!input.has(field))id=Json.nullable(previous,field);if(id!=null&&!id.isBlank()&&(accepting||!id.equals(Json.nullable(previous,field))))ids.add(id);}ids.stream().distinct().sorted().forEach(this::activePerson);}
    private void sameProject(String kind,String id,String project){if(id==null||id.isBlank())return;ObjectNode ref=records.require(kind,id);if(!ref.path("state").asText().equals("active"))throw ApiException.invalid("關聯資料已封存。");if(!Objects.equals(Json.nullable(ref,"ownerProjectId"),project))throw ApiException.invalid("關聯資料必須屬於同一專案。");}
    private void validateReport(ObjectNode data,ObjectNode previous){
        Json.text(data,"personId",80);parseDate(Json.text(data,"date",10));
        if(!Set.of("draft","submitted").contains(data.path("status").asText()))throw ApiException.invalid("日報狀態無效。");
        Set<String> existing=new HashSet<>();previous.path("projectIds").forEach(id->existing.add(id.asText()));
        for(JsonNode id:data.path("projectIds"))if(!existing.contains(id.asText()))records.require("project",id.asText());
    }
    private LocalDate parseDate(String date){try{return LocalDate.parse(date);}catch(Exception e){throw ApiException.invalid("日期格式應為 YYYY-MM-DD。");}}
    private void validateEnvironment(ObjectNode data,String project){Json.text(data,"name",200);String url=Json.nullable(data,"url");if(url!=null&&!url.isBlank())CredentialService.validateUrl(url);for(JsonNode id:data.path("credentialIds")){sameProject("credential",id.asText(),project);if(!records.require("credential",id.asText()).path("active").asBoolean())throw ApiException.invalid("不可關聯停用帳密。");}}
    private void validateRelease(ObjectNode data){
        Json.text(data,"version",80);
        parseDate(Json.text(data,"releasedAt",10));
        Json.text(data,"changes",32000);
        String title=Json.nullable(data,"title");
        if(title!=null&&title.length()>200)throw ApiException.invalid("更新主旨過長。");
        String status=data.path("status").asText("released");
        if(!Set.of("released","rolled_back").contains(status))throw ApiException.invalid("發版狀態無效。");
        data.put("status",status);
    }
    private void validateSchedule(String kind,String id,ObjectNode data){
        Instant start,end;try{start=Instant.parse(Json.text(data,"startAt",40));end=Instant.parse(Json.text(data,"endAt",40));}catch(Exception e){throw ApiException.invalid("請提供含時區的開始及結束時間。");}
        String person=Json.text(data,"personId",80),delegate=Json.nullable(data,"delegatePersonId");TeamRules.interval(person,delegate,start,end);data.put("startAt",start.toString()).put("endAt",end.toString());
        if(kind.equals("delegation")){Json.text(data,"delegatePersonId",80);if(data.path("scope").asText("").isBlank())data.put("scope","請假代理");if(!Set.of("pending","accepted","rejected").contains(data.path("status").asText()))throw ApiException.invalid("代理狀態無效。");}
        records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('schedule-rules',0))");
        var others=records.jdbc().queryForList("SELECT id,data::text FROM harbor_records WHERE kind=? AND state='active' AND coalesce(data->>'projectId','')=? AND coalesce(data->>'scope','')=? AND (data->>'startAt')::timestamptz < ? AND (data->>'endAt')::timestamptz > ?",kind,data.path("projectId").asText(""),data.path("scope").asText(""),Timestamp.from(end),Timestamp.from(start));
        for(var row:others){if(Objects.equals(Objects.toString(row.get("id"),null),id))continue;try{JsonNode other=mapper.readTree((String)row.get("data"));if(!TeamRules.overlaps(start,end,Instant.parse(other.path("startAt").asText()),Instant.parse(other.path("endAt").asText())))continue;
            boolean scope=data.path("projectId").asText("").equals(other.path("projectId").asText(""))&&data.path("scope").asText("").equals(other.path("scope").asText(""));
            if(kind.equals("duty")&&scope)throw new ApiException(409,"SCHEDULE_OVERLAP","同範圍的值班期間重疊。");
            if(kind.equals("delegation")&&data.path("status").asText().equals("accepted")&&other.path("status").asText().equals("accepted")&&scope&&person.equals(other.path("personId").asText()))throw new ApiException(409,"SCHEDULE_OVERLAP","相同人員已有有效代理。");
        }catch(ApiException e){throw e;}catch(Exception e){throw new IllegalStateException(e);}}
        if(kind.equals("delegation")&&data.path("status").asText().equals("accepted")){
            List<JsonNode> edges=new ArrayList<>();for(var row:others){if(Objects.equals(Objects.toString(row.get("id"),null),id))continue;try{edges.add(mapper.readTree((String)row.get("data")));}catch(Exception e){throw new IllegalStateException(e);}}
            detectCycle(person,delegate,start,end,edges,new HashSet<>());

        }
    }
    private void detectCycle(String origin,String current,Instant start,Instant end,List<JsonNode> edges,Set<String> path){
        if(origin.equals(current)||!path.add(current)||path.size()>32)throw ApiException.invalid("代理安排不可形成循環或超過32層。");
        for(JsonNode edge:edges){if(!edge.path("status").asText().equals("accepted")||!edge.path("personId").asText().equals(current))continue;Instant edgeStart=Instant.parse(edge.path("startAt").asText()),edgeEnd=Instant.parse(edge.path("endAt").asText());if(TeamRules.overlaps(start,end,edgeStart,edgeEnd))detectCycle(origin,edge.path("delegatePersonId").asText(),start.isAfter(edgeStart)?start:edgeStart,end.isBefore(edgeEnd)?end:edgeEnd,edges,new HashSet<>(path));}
    }
    private void validateIssue(ObjectNode data,ObjectNode previous){
        Json.text(data,"title",300);String status=data.path("status").asText();
        if(!Set.of("open","in_progress","verification","closed").contains(status))throw ApiException.invalid("問題狀態無效。");
        if(status.equals("closed")&&!Set.of("verification","closed").contains(previous.path("status").asText()))throw ApiException.invalid("問題必須先進入待驗證再關閉。");
        String path=Json.nullable(data,"sourcePath");if(path!=null)data.put("sourcePath",path.split("[?#]",2)[0]);
    }
    public void validateRestore(ObjectNode row){String kind=row.path("kind").asText();if(kind.equals("duty")||kind.equals("delegation"))validateSchedule(kind,row.path("id").asText(),row);}
    private void syncAttachments(ObjectNode owner){
        JsonNode requested=owner.path("attachmentIds");if(!requested.isMissingNode()&&!requested.isArray())throw ApiException.invalid("圖片清單格式無效。");Set<String> ids=new HashSet<>();String project=Json.nullable(owner,"ownerProjectId");
        for(JsonNode item:requested){if(!item.isTextual())throw ApiException.invalid("圖片識別碼格式無效。");ids.add(item.asText());}
        for(String id:ids.stream().sorted().toList()){
            ObjectNode attachment=records.lock("attachment",id);if(!attachment.path("state").asText().equals("active"))throw ApiException.invalid("圖片不可用。");
            String attachmentProject=Json.nullable(attachment,"ownerProjectId"),specificOwner=Json.nullable(attachment,"ownerId");
            if(specificOwner!=null){if(!specificOwner.equals(owner.path("id").asText())||!attachment.path("ownerKind").asText().equals(owner.path("kind").asText()))throw ApiException.invalid("圖片僅供原問題使用。");}
            else if(project!=null){if(!project.equals(attachmentProject))throw ApiException.invalid("圖片不屬於此專案。");}
            else {boolean found=false;for(JsonNode allowed:owner.path("projectIds"))if(allowed.asText().equals(attachmentProject))found=true;if(!found)throw ApiException.invalid("請先選擇圖片所屬專案。");}
            if(attachment.path("mime").asText().equals("image/gif"))throw ApiException.invalid("工作截圖不接受 GIF。");
        }
        // 歷史事件仍可能包含已移除的圖片；引用與 owner 一起回收及永久清除。
        for(String id:ids)records.jdbc().update("INSERT INTO attachment_refs(id,attachment_id,owner_id) VALUES(?,?,?) ON CONFLICT(attachment_id,owner_id) DO NOTHING",Json.id(),id,owner.path("id").asText());
    }
    private void event(ObjectNode data,String action,RequestContext context){
        String project=eventReference(Json.nullable(data,"ownerProjectId")),person=eventReference(Json.nullable(data,"assigneeId")),actor=eventReference(context.actorPersonId());
        records.jdbc().update("INSERT INTO collaboration_events(id,record_id,project_id,person_id,actor_person_id,client_id,action,snapshot) VALUES(?,?,?,?,?,?,?,?::jsonb)",Json.id(),data.path("id").asText(),project,person,actor,context.clientId(),action,data.toString());
    }
    private String eventReference(String value){
        if(value==null)return null;
        if(!UuidIdentifiers.isUuid(value))throw ApiException.invalid("協作紀錄識別碼格式無效。");
        return UuidIdentifiers.canonical(value);
    }
    private void outbox(ObjectNode issue,RequestContext context,String action){
        records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('signal-outbox-capacity',0))");
        Long queued=records.jdbc().queryForObject("SELECT count(*) FROM signal_outbox WHERE status<>'delivered'",Long.class);
        if(queued!=null&&queued>=10000)throw new ApiException(429,"SIGNAL_OUTBOX_FULL","監控同步佇列已滿，請先處理待送意向。");
        String id=Json.id();ObjectNode payload=Json.object().put("eventId",id).put("incidentId",issue.path("incidentId").asText()).put("sourceInstanceId",issue.path("sourceInstanceId").asText()).put("action",action).put("actorVerified",false).put("actorPersonId",context.actorPersonId()).put("status",issue.path("status").asText());records.jdbc().update("INSERT INTO signal_outbox(id,issue_id,payload) VALUES(?,?,?::jsonb)",id,issue.path("id").asText(),payload.toString());
    }

    public ObjectNode projectSignalStatus(ObjectNode issue){
        if(!issue.path("source").asText().equals("signal-harbor"))return issue;
        ObjectNode result=issue.deepCopy();
        var states=records.jdbc().queryForList("SELECT status FROM signal_outbox WHERE issue_id=? ORDER BY created_at DESC,id DESC LIMIT 1",String.class,issue.path("id").asText());
        String state=states.isEmpty()?"none":states.getFirst();
        result.put("syncStatus",switch(state){case "pending","running"->"同步中（未驗證處理意向）";case "delivered"->"已送達處理意向（未驗證）";case "pending_attention"->"同步需處理，尚未確認送達";default->"未提出處理意向";});
        return result;
    }
}
