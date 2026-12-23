package com.docharbor.leave;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.teamwork.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

@Service
public class LeaveService {
    private final RecordRepository records;
    private final TxService tx;
    private final TeamService team;
    private final LeaveNotificationService notifications;
    private final ObjectMapper mapper;

    public LeaveService(RecordRepository records, TxService tx, TeamService team, LeaveNotificationService notifications, ObjectMapper mapper) {
        this.records = records; this.tx = tx; this.team = team; this.notifications = notifications; this.mapper = mapper;
    }

    public ObjectNode list(int page, int pageSize, String personId, String status, String search) {
        int current = Math.max(1, page), size = Math.max(1, Math.min(100, pageSize));
        StringBuilder where = new StringBuilder("kind='leave' AND state='active'"); List<Object> params = new ArrayList<>();
        if (personId != null && !personId.isBlank()) { where.append(" AND data->>'personId'=?"); params.add(personId); }
        if (status != null && !status.isBlank()) {
            if (!List.of("submitted", "cancelled").contains(status)) throw ApiException.invalid("請假狀態無效。");
            where.append(" AND data->>'status'=?"); params.add(status);
        }
        if (search != null && !search.isBlank()) {
            where.append(" AND (data->>'personName' ILIKE ? ESCAPE '~' OR data->>'delegateName' ILIKE ? ESCAPE '~')");
            String term = "%" + search.replace("~", "~~").replace("%", "~%").replace("_", "~_") + "%"; params.add(term); params.add(term);
        }
        long total = records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE " + where, Long.class, params.toArray());
        params.add(size); params.add((current - 1) * size);
        var ids = records.jdbc().queryForList("SELECT id FROM harbor_records WHERE " + where + " ORDER BY updated_at DESC,id LIMIT ? OFFSET ?", String.class, params.toArray());
        ObjectNode result = Json.object().put("page", current).put("pageSize", size).put("total", total); var items = result.putArray("items");
        for (String id : ids) items.add(get(id));
        return result;
    }

    public ObjectNode get(String id) { return notifications.view(records.require("leave", id)); }

    public JsonNode save(String id, ObjectNode input, RequestContext context) {
        ObjectNode values = LeaveRules.input(input);
        JsonNode result = tx.write(context, "leave.save:" + (id == null ? "new" : id), input, () -> {
            lockSchedules();
            ObjectNode previous = id == null ? null : records.lock("leave", id);
            if (previous != null) {
                if (!previous.path("state").asText().equals("active")) throw ApiException.missing();
                DomainRules.validateRevision(Json.revision(input), previous.path("revision").asLong());
                if (!previous.path("status").asText().equals("submitted")) throw ApiException.invalid("已取消的假單不能編輯，請另建假單。");
            }
            var names = people(values);
            overlap(id, values);
            if (previous != null && LeaveRules.same(previous, values)) return previous;
            String recordId = id == null ? Json.id() : id;
            ObjectNode data = values.deepCopy().put("status", "submitted").put("actorVerified", false)
                    .put("personName", names.get(0)).put("delegateName", names.get(1));
            String delegationId = previous == null ? Json.id() : previous.path("delegationId").asText();
            if (delegationId.isBlank()) throw ApiException.conflict();
            data.put("delegationId", delegationId);
            ObjectNode saved = previous == null ? records.insert("leave", recordId, null, null, data)
                    : records.update("leave", recordId, Json.revision(input), data);
            syncDelegation(saved, context, previous == null);
            event(saved, previous == null ? "create" : "edit", context);
            notifications.enqueue(saved, previous == null ? "leave.created" : "leave.updated");
            return saved;
        });
        return notifications.view((ObjectNode) result);
    }

    public JsonNode cancel(String id, ObjectNode input, RequestContext context) {
        if (input.fieldNames().hasNext()) input.fieldNames().forEachRemaining(field -> {
            if (!List.of("revision", "actorPersonId").contains(field)) throw ApiException.invalid("取消假單只接受版本識別。");
        });
        JsonNode result = tx.write(context, "leave.cancel:" + id, input, () -> {
            lockSchedules(); ObjectNode leave = records.lock("leave", id);
            if (!leave.path("state").asText().equals("active")) throw ApiException.missing();
            DomainRules.validateRevision(Json.revision(input), leave.path("revision").asLong());
            if (leave.path("status").asText().equals("cancelled")) return leave;
            leave.put("status", "cancelled"); ObjectNode saved = records.update("leave", id, Json.revision(input), leave);
            syncDelegation(saved, context, false); event(saved, "cancel", context); notifications.enqueue(saved, "leave.cancelled");
            return saved;
        });
        return notifications.view((ObjectNode) result);
    }

    private List<String> people(JsonNode data) {
        String person = data.path("personId").asText(), delegate = data.path("delegatePersonId").asText();
        List<String> ids = List.of(person, delegate).stream().sorted().toList();
        for (String id : ids) {
            ObjectNode row = records.lock("person", id);
            if (!row.path("state").asText().equals("active") || !row.path("active").asBoolean(true)) throw ApiException.invalid("請假人員與代理人必須是有效人員。");
        }
        return List.of(name(records.get("person", person)), name(records.get("person", delegate)));
    }

    private String name(JsonNode row) { String name=row.path("name").asText().replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ").strip();if(name.isBlank())throw ApiException.invalid("人員名稱不可空白。");return name; }

    private void overlap(String id, JsonNode value) {
        Long count = records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE kind='leave' AND state='active' AND data->>'status'='submitted' AND data->>'personId'=? AND id<>CAST(? AS UUID) AND (data->>'startAt')::timestamptz<? AND (data->>'endAt')::timestamptz>?", Long.class,
                value.path("personId").asText(), id == null ? "00000000-0000-0000-0000-000000000000" : id,
                Timestamp.from(LeaveRules.instant(value, "endAt")), Timestamp.from(LeaveRules.instant(value, "startAt")));
        if (count != null && count > 0) throw new ApiException(409, "LEAVE_OVERLAP", "同一人員已有重疊的有效假單。");
    }

    private void syncDelegation(ObjectNode leave, RequestContext context, boolean create) {
        String id = leave.path("delegationId").asText();
        ObjectNode delegation = Json.object().put("leaveId", leave.path("id").asText()).put("source", "leave")
                .put("personId", leave.path("personId").asText()).put("delegatePersonId", leave.path("delegatePersonId").asText())
                .put("startAt", leave.path("startAt").asText()).put("endAt", leave.path("endAt").asText())
                .put("scope", "請假代理").put("status", leave.path("status").asText().equals("submitted") ? "accepted" : "rejected")
                .putNull("projectId").put("actorVerified", false);
        ObjectNode saved;
        if (create) {
            delegation.put("id", id).put("kind", "delegation"); team.validateRestore(delegation);
            delegation.remove(List.of("id", "kind")); saved = records.insert("delegation", id, null, leave.path("id").asText(), delegation);
        } else {
            ObjectNode previous = records.lock("delegation", id);
            if (!previous.path("state").asText().equals("active") || !Objects.equals(previous.path("parentId").asText(), leave.path("id").asText())) throw ApiException.conflict();
            delegation.put("id", id).put("kind", "delegation"); team.validateRestore(delegation);
            delegation.remove(List.of("id", "kind")); saved = records.update("delegation", id, previous.path("revision").asLong(), delegation);
        }
        event(saved, create ? "leave-linked" : "leave-sync", context);
    }

    public void validateRestore(ObjectNode row) {
        if (!row.path("kind").asText().equals("leave") || !row.path("status").asText().equals("submitted")) return;
        lockSchedules(); LeaveRules.validate(row); people(row); overlap(row.path("id").asText(), row);
    }

    public void lifecycle(ObjectNode row, boolean restored) {
        if (!row.path("kind").asText().equals("leave")) return;
        row=records.get("leave",row.path("id").asText());
        event(row, restored ? "restore" : "trash", new RequestContext("leave-lifecycle", "", null));
        if (row.path("status").asText().equals("submitted")) notifications.enqueue(row, restored ? "leave.restored" : "leave.cancelled");
    }

    public static boolean managed(JsonNode row) { return row.path("kind").asText().equals("delegation") && row.path("source").asText().equals("leave") && row.hasNonNull("leaveId"); }
    public static void rejectManaged(JsonNode row) { if (managed(row)) throw ApiException.invalid("此代理由請假單連動，請從請假單操作。"); }
    public void lockSchedules() { records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('schedule-rules',0))"); }

    private void event(ObjectNode row, String action, RequestContext context) {
        records.jdbc().update("INSERT INTO collaboration_events(id,record_id,person_id,actor_person_id,client_id,action,snapshot) VALUES(?,?,?,?,?,?,?::jsonb)",
                Json.id(), row.path("id").asText(), row.path("personId").asText(null), context.actorPersonId(), context.clientId(), action, row.toString());
    }
}
