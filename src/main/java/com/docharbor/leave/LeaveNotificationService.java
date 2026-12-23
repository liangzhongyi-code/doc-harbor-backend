package com.docharbor.leave;

import com.docharbor.core.Json;
import com.docharbor.integration.BoundedHttp;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpRequest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 假單通知先持久入列，再於交易外交給機器人；accepted 僅表示機器人接收。
 */
@Service
public class LeaveNotificationService {
    private final RecordRepository records;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;
    private final LeaveNotificationConfiguration config;
    private final Clock clock;
    private final BoundedHttp http = new BoundedHttp();

    @Autowired
    public LeaveNotificationService(RecordRepository records, ObjectMapper mapper, PlatformTransactionManager manager,
                                    @Value("${LEAVE_NOTIFICATION_CONFIG_FILE:}") String filename) {
        this(records, mapper, manager, filename, Clock.systemUTC());
    }

    public LeaveNotificationService(RecordRepository records, ObjectMapper mapper, PlatformTransactionManager manager,
                                    String filename, Clock clock) {
        this.records = records; this.mapper = mapper; this.clock = clock;
        this.config = LeaveNotificationConfiguration.load(mapper, filename);
        transaction = new TransactionTemplate(manager); transaction.setTimeout(15);
    }

    public static ObjectNode snapshot(JsonNode row) {
        return Json.object().put("leaveId", row.path("id").asText()).put("revision", row.path("revision").asLong())
                .put("personName", row.path("personName").asText()).put("delegateName", row.path("delegateName").asText())
                .put("allDay", row.path("allDay").asBoolean()).put("startAt", row.path("startAt").asText())
                .put("endAt", row.path("endAt").asText()).put("status", row.path("status").asText());
    }

    public void enqueue(ObjectNode row, String eventType) {
        if (!Set.of("leave.created", "leave.updated", "leave.cancelled", "leave.restored").contains(eventType)) throw new IllegalArgumentException("Unknown leave event");
        String id = Json.id(), leaveId = row.path("id").asText();
        ObjectNode leave = snapshot(row);
        if (eventType.equals("leave.cancelled")) leave.put("status", "cancelled");
        ObjectNode payload = envelope(id, eventType); payload.set("leave", leave);
        // An unsent older revision must not announce stale information after a correction or cancellation.
        records.jdbc().update("UPDATE leave_notification_outbox SET status='superseded',last_error=NULL WHERE leave_id=? AND status IN ('pending','waiting_config','pending_attention') AND (payload->'leave'->>'revision')::bigint<?", leaveId, row.path("revision").asLong());
        insert(id, leaveId, eventType, leaveId + ":" + row.path("revision").asLong() + ":" + eventType, payload, null, null, null);
    }

    private ObjectNode envelope(String id, String type) {
        return Json.object().put("schemaVersion", 1).put("eventId", id).put("eventType", type).put("occurredAt", clock.instant().toString());
    }

    private void insert(String id, String leave, String type, String key, ObjectNode payload, LocalDate day, Integer part, Instant expires) {
        records.jdbc().update("INSERT INTO leave_notification_outbox(id,leave_id,event_type,logical_key,payload,status,daily_date,part,expires_at) VALUES(?,?,?,?,?::jsonb,?,?,?,?) ON CONFLICT(logical_key) DO NOTHING",
                id, leave, type, key, payload.toString(), config == null ? "waiting_config" : "pending", day, part, expires == null ? null : Timestamp.from(expires));
    }

    public ObjectNode view(ObjectNode row) {
        ObjectNode result = row.deepCopy();
        var states = records.jdbc().queryForList("SELECT status FROM leave_notification_outbox WHERE leave_id=? AND status<>'superseded' ORDER BY created_at DESC,id DESC LIMIT 1", String.class, row.path("id").asText());
        String status = states.isEmpty() ? "none" : states.getFirst();
        result.put("notifyStatus", status).put("notifyMessage", switch (status) {
            case "accepted" -> "機器人已接收；群組送達由機器人確認";
            case "waiting_config" -> "通知待設定";
            case "pending" -> "通知待傳送";
            case "running" -> "通知傳送中";
            case "pending_attention" -> "通知需處理，尚未確認接收";
            default -> "尚無通知";
        });
        return result;
    }

    @Scheduled(cron = "0 0 9 * * *", zone = "Asia/Taipei")
    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    public void queueToday() {
        ZonedDateTime now = clock.instant().atZone(LeaveRules.ZONE);
        if (now.toLocalTime().isBefore(LocalTime.of(9, 0))) return;
        LocalDate day = now.toLocalDate();
        transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            records.jdbc().queryForList("SELECT pg_advisory_xact_lock(hashtextextended('schedule-rules',0))");
            if (records.jdbc().queryForObject("SELECT count(*) FROM leave_daily_runs WHERE day=?", Long.class, day) > 0) return null;
            Instant start = day.atStartOfDay(LeaveRules.ZONE).toInstant(), end = day.plusDays(1).atStartOfDay(LeaveRules.ZONE).toInstant();
            var ids = records.jdbc().queryForList("SELECT id FROM harbor_records WHERE kind='leave' AND state='active' AND data->>'status'='submitted' AND (data->>'startAt')::timestamptz<? AND (data->>'endAt')::timestamptz>? ORDER BY data->>'startAt',id", String.class, Timestamp.from(end), Timestamp.from(start));
            int inserted = records.jdbc().update("INSERT INTO leave_daily_runs(day,entry_count) VALUES(?,?) ON CONFLICT(day) DO NOTHING", day, ids.size());
            if (inserted == 0) return null;
            int parts = (ids.size() + 19) / 20;
            for (int part = 1; part <= parts; part++) {
                String id = Json.id(); ObjectNode payload = envelope(id, "leave.daily").put("date", day.toString()).put("part", part).put("parts", parts);
                var entries = payload.putArray("entries");
                for (int index = (part - 1) * 20; index < Math.min(part * 20, ids.size()); index++) entries.add(snapshot(records.get("leave", ids.get(index))));
                insert(id, null, "leave.daily", "daily:" + day + ":" + part, payload, day, part, end);
            }
            return null;
        });
    }

    private record Pending(String id, int attempts, String lease, ObjectNode payload) {}

    @Scheduled(initialDelay = 5000, fixedDelay = 5000)
    public void processOne() {
        Instant now = clock.instant(); LocalDate today = now.atZone(LeaveRules.ZONE).toLocalDate();
        Pending pending = transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            records.jdbc().update("UPDATE leave_notification_outbox SET status='expired',lease_id=NULL,lease_until=NULL,last_error='摘要日期已過，不再補送。' WHERE daily_date<? AND status NOT IN ('accepted','expired','superseded')", today);
            records.jdbc().update("UPDATE leave_notification_outbox SET status=CASE WHEN attempts>=8 THEN 'pending_attention' ELSE 'pending' END,lease_id=NULL,lease_until=NULL,last_error='傳送租約逾時，接收未確認。' WHERE status='running' AND (lease_until IS NULL OR lease_until<=?)", Timestamp.from(now));
            records.jdbc().update("UPDATE leave_notification_outbox old SET status='superseded',last_error=NULL WHERE old.leave_id IS NOT NULL AND old.status IN ('pending','waiting_config','pending_attention') AND EXISTS (SELECT 1 FROM leave_notification_outbox newer WHERE newer.leave_id=old.leave_id AND (newer.payload->'leave'->>'revision')::bigint>(old.payload->'leave'->>'revision')::bigint)");
            if (config == null) {
                records.jdbc().update("UPDATE leave_notification_outbox SET status='waiting_config' WHERE status='pending'");
                return null;
            }
            records.jdbc().update("UPDATE leave_notification_outbox SET status='pending' WHERE status='waiting_config'");
            var candidates = records.jdbc().queryForList("SELECT o.* FROM leave_notification_outbox o WHERE o.status='pending' AND o.next_attempt_at<=? AND (o.expires_at IS NULL OR o.expires_at>?) AND NOT EXISTS (SELECT 1 FROM leave_notification_outbox earlier WHERE ((o.leave_id IS NOT NULL AND earlier.leave_id=o.leave_id AND (earlier.payload->'leave'->>'revision')::bigint<(o.payload->'leave'->>'revision')::bigint) OR (o.daily_date IS NOT NULL AND earlier.daily_date=o.daily_date AND earlier.part<o.part)) AND earlier.status NOT IN ('accepted','expired','superseded')) ORDER BY o.created_at,o.part NULLS FIRST,o.id FOR UPDATE OF o SKIP LOCKED LIMIT 20", Timestamp.from(now), Timestamp.from(now));
            for (var row : candidates) {
                String id = row.get("id").toString(), source = Objects.toString(row.get("source_instance_id"), null);
                if (source != null && !source.equals(config.sourceInstanceId())) {
                    records.jdbc().update("UPDATE leave_notification_outbox SET status='pending_attention',last_error='通知來源設定已變更，禁止換來源重送。' WHERE id=?", id); continue;
                }
                int attempts = ((Number) row.get("attempts")).intValue();
                if (attempts >= 8) { records.jdbc().update("UPDATE leave_notification_outbox SET status='pending_attention',last_error='已達重試預算。' WHERE id=?", id); continue; }
                ObjectNode payload;
                try { payload = (ObjectNode) mapper.readTree(row.get("payload").toString()); }
                catch (Exception failure) { records.jdbc().update("UPDATE leave_notification_outbox SET status='pending_attention',last_error='通知資料無效。' WHERE id=?", id); continue; }
                if (payload.hasNonNull("sourceInstanceId") && !payload.path("sourceInstanceId").asText().equals(config.sourceInstanceId())) {
                    records.jdbc().update("UPDATE leave_notification_outbox SET status='pending_attention',last_error='通知來源與已保存資料不一致。' WHERE id=?", id); continue;
                }
                payload.put("sourceInstanceId", config.sourceInstanceId());
                String lease = Json.id();
                records.jdbc().update("UPDATE leave_notification_outbox SET payload=?::jsonb,source_instance_id=?,status='running',attempts=attempts+1,lease_id=?,lease_until=?,last_error=NULL WHERE id=?", payload.toString(), config.sourceInstanceId(), lease, Timestamp.from(now.plusSeconds(60)), id);
                return new Pending(id, attempts + 1, lease, payload);
            }
            return null;
        });
        if (pending == null) return;
        int responseStatus = 0; String retryAfter = ""; boolean accepted = false;
        try {
            HttpRequest request = HttpRequest.newBuilder(config.endpoint()).timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + config.token())
                    .header("Idempotency-Key", pending.id()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(pending.payload().toString())).build();
            var response = http.send(request, 65536, Duration.ofSeconds(30));
            responseStatus = response.status(); retryAfter = response.retryAfter();
            if (responseStatus >= 200 && responseStatus < 300) {
                JsonNode receipt = mapper.readTree(response.body());
                accepted = receipt.path("accepted").isBoolean() && receipt.path("accepted").asBoolean() && pending.id().equals(receipt.path("eventId").asText());
            }
        } catch (Exception ignored) { }
        String outcome = accepted ? "accepted" : terminal(responseStatus, pending.attempts()) ? "pending_attention" : "pending";
        Instant next = clock.instant().plus(delay(pending.attempts(), retryAfter, clock.instant()));
        String deliveryError = accepted ? null : "機器人接收未確認。";
        transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            records.jdbc().update("UPDATE leave_notification_outbox SET status=?,next_attempt_at=?,accepted_at=CASE WHEN ?='accepted' THEN CAST(? AS TIMESTAMPTZ) ELSE NULL END,last_error=?,lease_id=NULL,lease_until=NULL WHERE id=? AND status='running' AND lease_id=?", outcome, Timestamp.from(next), outcome, Timestamp.from(clock.instant()), deliveryError, pending.id(), pending.lease());
            return null;
        });
    }

    public static boolean terminal(int status, int attempts) { return attempts >= 8 || status == 401 || status == 403 || status >= 400 && status < 500 && status != 408 && status != 429; }

    public static Duration delay(int attempts, String retryAfter, Instant now) {
        long seconds = Math.min(1800, 5L << Math.min(8, Math.max(0, attempts - 1)));
        try { seconds = Math.max(seconds, Math.min(3600, Long.parseLong(retryAfter))); }
        catch (Exception ignored) { try { seconds = Math.max(seconds, Math.min(3600, Duration.between(now, ZonedDateTime.parse(retryAfter, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()).getSeconds())); } catch (Exception unused) { } }
        return Duration.ofSeconds(Math.max(1, seconds));
    }
}
