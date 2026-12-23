package com.docharbor.integration;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.http.HttpRequest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 交易外傳送網站處理意向。只使用部署設定目的地，絕不宣稱網站人員是 Matrix sender。
 */
@Service
public class SignalOutbox {
    private final RecordRepository records;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;
    private final JsonNode config;
    private final BoundedHttp http = new BoundedHttp();

    public SignalOutbox(RecordRepository records, ObjectMapper mapper, PlatformTransactionManager manager,
                        @Value("${SIGNAL_CONFIG_FILE:}") String configFile) {
        this.records = records; this.mapper = mapper; transaction = new TransactionTemplate(manager);
        transaction.setTimeout(15); config = SignalConfiguration.load(mapper, configFile);
    }

    private record Pending(String id, int attempts, String leaseId, ObjectNode payload, SignalConfiguration.Destination destination) {}

    @Scheduled(fixedDelay = 5000)
    public void processOne() {
        Pending pending = transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            records.jdbc().update("UPDATE signal_outbox SET status=CASE WHEN attempts>=8 THEN 'pending_attention' ELSE 'pending' END,lease_id=NULL,lease_until=NULL,last_error='先前傳送租約逾時，送達未確認。' WHERE status='running' AND (lease_until IS NULL OR lease_until<CURRENT_TIMESTAMP)");
            var configured = mapper.createArrayNode();
            config.path("instances").fieldNames().forEachRemaining(instance -> {
                if (SignalConfiguration.destination(config, instance) != null) configured.add(instance);
            });
            var candidates = records.jdbc().queryForList("SELECT o.* FROM signal_outbox o WHERE o.status='pending' AND o.next_attempt_at<=CURRENT_TIMESTAMP AND lower(o.payload->>'sourceInstanceId') IN (SELECT jsonb_array_elements_text(?::jsonb)) AND NOT EXISTS (SELECT 1 FROM signal_outbox earlier WHERE earlier.issue_id=o.issue_id AND earlier.status<>'delivered' AND (earlier.created_at,earlier.id)<(o.created_at,o.id)) ORDER BY o.created_at,o.id FOR UPDATE OF o SKIP LOCKED LIMIT 20", configured.toString());
            for (var row : candidates) {
                String id = row.get("id").toString();
                ObjectNode payload;
                try { payload = DeliveryPolicy.outbound(mapper.readTree(row.get("payload").toString())); }
                catch (Exception exception) {
                    records.jdbc().update("UPDATE signal_outbox SET status='pending_attention',last_error='處理意向格式無效，未發送。' WHERE id=?", id);
                    continue;
                }
                var destination = SignalConfiguration.destination(config, payload.path("sourceInstanceId").asText());
                if (destination == null) continue;
                int attempts = ((Number) row.get("attempts")).intValue();
                if (attempts >= 8) {
                    records.jdbc().update("UPDATE signal_outbox SET status='pending_attention',last_error='已達重試預算，需確認後處理。' WHERE id=?", id); continue;
                }
                String lease = Json.id();
                records.jdbc().update("UPDATE signal_outbox SET status='running',attempts=attempts+1,lease_id=?,lease_until=?,last_error=NULL WHERE id=?", lease, Timestamp.from(Instant.now().plusSeconds(60)), id);
                return new Pending(id, attempts + 1, lease, payload, destination);
            }
            return null;
        });
        if (pending == null) return;
        int httpStatus = 0;
        String retryAfter = "";
        boolean acknowledged = false;
        try {
            HttpRequest request = HttpRequest.newBuilder(pending.destination().uri()).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + pending.destination().token()).header("Content-Type", "application/json")
                    .header("Idempotency-Key", pending.id()).POST(HttpRequest.BodyPublishers.ofString(pending.payload().toString())).build();
            var response = http.send(request, 65536, Duration.ofSeconds(30));
            httpStatus = response.status(); retryAfter = response.retryAfter();
            if (httpStatus >= 200 && httpStatus < 300) {
                JsonNode receipt = mapper.readTree(response.body());
                acknowledged = receipt != null && receipt.path("accepted").isBoolean() && receipt.path("accepted").asBoolean()
                        && pending.id().equals(receipt.path("eventId").asText());
            }
        } catch (Exception ignored) { }
        String deliveryStatus = DeliveryPolicy.status(pending.attempts(), httpStatus, acknowledged);
        Instant next = Instant.now().plus(DeliveryPolicy.delay(pending.attempts(), retryAfter));
        transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            records.jdbc().update("UPDATE signal_outbox SET status=?,next_attempt_at=?,delivered_at=CASE WHEN ?='delivered' THEN CURRENT_TIMESTAMP ELSE NULL END,last_error=?,lease_id=NULL,lease_until=NULL WHERE id=? AND status='running' AND lease_id=?", deliveryStatus, Timestamp.from(next), deliveryStatus,
                    deliveryStatus.equals("delivered") ? null : deliveryStatus.equals("pending_attention") ? "處理意向未確認送達，需檢查配置或重試預算。" : "處理意向送達未確認，將使用相同事件 ID 重試。", pending.id(), pending.leaseId());
            return null;
        });
    }
}
