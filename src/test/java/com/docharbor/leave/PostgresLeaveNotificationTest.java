package com.docharbor.leave;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@EnabledIfSystemProperty(named="postgresIt", matches="true")
class PostgresLeaveNotificationTest {
    @Autowired RecordRepository records;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @TempDir Path temporary;
    private final List<String> leaves = new ArrayList<>();
    private final List<LocalDate> days = new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize(); JsonNode config = new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url", () -> config.path("url").asText()); registry.add("spring.datasource.username", () -> config.path("username").asText()); registry.add("spring.datasource.password", () -> config.path("password").asText());
        registry.add("harbor.objects-path", () -> root.resolve("work/test-objects").toString()); registry.add("CREDENTIAL_KEY_FILE", () -> root.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("AI_CONFIG_FILE", () -> ""); registry.add("SIGNAL_CONFIG_FILE", () -> ""); registry.add("LEAVE_NOTIFICATION_CONFIG_FILE", () -> "");
    }
    @AfterEach void cleanup() {
        for (String id : leaves) { jdbc.update("UPDATE leave_notification_outbox SET status='superseded' WHERE leave_id=?", id); jdbc.update("UPDATE harbor_records SET state='trashed' WHERE id=?", id); }
        for (LocalDate day : days) { jdbc.update("DELETE FROM leave_notification_outbox WHERE daily_date=?", day); jdbc.update("DELETE FROM leave_daily_runs WHERE day=?", day); }
    }
    private LeaveNotificationService service(String filename, String time) { return new LeaveNotificationService(records, mapper, manager, filename, Clock.fixed(Instant.parse(time), ZoneOffset.UTC)); }
    private ObjectNode leave(String start, String end) {
        ObjectNode row = records.insert("leave", Json.id(), null, null, Json.object().put("personId", Json.id()).put("delegatePersonId", Json.id())
                .put("personName", "桐谷").put("delegateName", "和人").put("allDay", false).put("startAt", start).put("endAt", end).put("status", "submitted"));
        leaves.add(row.path("id").asText()); return row;
    }
    private String config(HttpServer server, String source) throws Exception {
        Path file = temporary.resolve(UUID.randomUUID() + ".json");
        Files.writeString(file, Json.object().put("sourceInstanceId", source).put("outboundEndpoint", "http://127.0.0.1:" + server.getAddress().getPort() + "/leaves").put("outboundToken", "test-leave-token").toString()); return file.toString();
    }
    private ObjectNode stored(String id) throws Exception { return (ObjectNode) mapper.readTree(jdbc.queryForObject("SELECT payload::text FROM leave_notification_outbox WHERE leave_id=? ORDER BY created_at DESC,id DESC LIMIT 1", String.class, id)); }

    @Test void nineAmIncludesLaterTimedCrossDayAndAllDayButNotExclusiveEndOrCancelled() {
        LocalDate day = LocalDate.of(2094, 1, 18); days.add(day);
        leave("2094-01-18T09:00:00Z", "2094-01-18T10:00:00Z");
        leave("2094-01-17T12:00:00Z", "2094-01-18T02:00:00Z");
        ObjectNode allDay = leave("2094-01-17T16:00:00Z", "2094-01-19T16:00:00Z"); allDay.put("allDay", true); records.update("leave", allDay.path("id").asText(), 1, allDay);
        leave("2094-01-17T13:00:00Z", "2094-01-17T16:00:00Z");
        ObjectNode cancelled = leave("2094-01-18T03:00:00Z", "2094-01-18T04:00:00Z"); cancelled.put("status", "cancelled"); records.update("leave", cancelled.path("id").asText(), 1, cancelled);
        service("", "2094-01-18T00:59:59Z").queueToday(); assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM leave_daily_runs WHERE day=?", Integer.class, day));
        service("", "2094-01-18T01:00:00Z").queueToday();
        assertEquals(3, jdbc.queryForObject("SELECT entry_count FROM leave_daily_runs WHERE day=?", Integer.class, day));
        String json = jdbc.queryForObject("SELECT payload::text FROM leave_notification_outbox WHERE daily_date=?", String.class, day);
        assertTrue(json.contains("leave.daily")); assertTrue(json.contains("桐谷")); assertFalse(json.contains(cancelled.path("id").asText()));
        service("", "2094-01-18T04:00:00Z").queueToday(); assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=?", Integer.class, day));
    }

    @Test void emptyDayHasMarkerNoMessageAndDoesNotSendEarlierDaysOnRestart() {
        LocalDate day = LocalDate.of(2094, 2, 18); days.add(day); days.add(day.plusDays(1));
        service("", "2094-02-18T01:00:00Z").queueToday();
        assertEquals(0, jdbc.queryForObject("SELECT entry_count FROM leave_daily_runs WHERE day=?", Integer.class, day));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=?", Integer.class, day));
        leave("2094-02-18T09:00:00Z", "2094-02-18T10:00:00Z"); service("", "2094-02-18T04:00:00Z").queueToday();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=?", Integer.class, day));
        service("", "2094-02-19T01:00:00Z").queueToday();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=?", Integer.class, day));
    }

    @Test void multipleSchedulersCreateExactlyOneRunAndTwentyEntryParts() throws Exception {
        LocalDate day = LocalDate.of(2094, 3, 18); days.add(day);
        for (int index = 0; index < 41; index++) leave("2094-03-18T09:00:00Z", "2094-03-18T10:00:00Z");
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Void> action = () -> { service("", "2094-03-18T01:00:00Z").queueToday(); return null; };
            for (var result : pool.invokeAll(List.of(action, action))) result.get();
        } finally { pool.shutdownNow(); }
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM leave_daily_runs WHERE day=?", Integer.class, day));
        assertEquals(List.of(20, 20, 1), jdbc.queryForList("SELECT jsonb_array_length(payload->'entries') FROM leave_notification_outbox WHERE daily_date=? ORDER BY part", Integer.class, day));
        service("", "2094-03-18T05:00:00Z").queueToday(); assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=?", Integer.class, day));
        service("", "2094-03-19T00:00:00Z").processOne(); assertEquals(3, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE daily_date=? AND status='expired'", Integer.class, day));
    }

    @Test void unconfiguredDoesNotBindSourceAndNewRevisionSupersedesUnsentOldMessage() throws Exception {
        ObjectNode row = leave("2094-04-18T09:00:00Z", "2094-04-18T10:00:00Z");
        var sender = service("", "2094-04-18T01:00:00Z"); sender.enqueue(row, "leave.created"); sender.processOne();
        assertFalse(stored(row.path("id").asText()).has("sourceInstanceId"));
        row.put("status", "cancelled"); row = records.update("leave", row.path("id").asText(), 1, row); sender.enqueue(row, "leave.cancelled");
        assertEquals("superseded", jdbc.queryForObject("SELECT status FROM leave_notification_outbox WHERE leave_id=? AND event_type='leave.created'", String.class, row.path("id").asText()));
        assertEquals("waiting_config", sender.view(row).path("notifyStatus").asText());
    }

    @Test void retryKeepsEventIdRequiresExactAckAndSourceChangeStopsSending() throws Exception {
        AtomicInteger calls = new AtomicInteger(); AtomicReference<JsonNode> received = new AtomicReference<>(); AtomicReference<String> wireKey = new AtomicReference<>(), wireAuth = new AtomicReference<>(); AtomicReference<String> mode = new AtomicReference<>("wrong");
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/leaves", exchange -> {
            try {
                JsonNode payload = mapper.readTree(exchange.getRequestBody()); received.set(payload); wireKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key")); wireAuth.set(exchange.getRequestHeaders().getFirst("Authorization")); calls.incrementAndGet();
                String response = Json.object().put("accepted", true).put("eventId", mode.get().equals("wrong") ? Json.id() : payload.path("eventId").asText()).toString();
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8); exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes);
            } finally { exchange.close(); }
        }); server.start();
        try {
            ObjectNode row = leave("2094-05-18T09:00:00Z", "2094-05-18T10:00:00Z"); String source = Json.id(), filename = config(server, source);
            var sender = service(filename, "2094-05-18T01:00:00Z"); sender.enqueue(row, "leave.created"); sender.processOne();
            String event = received.get().path("eventId").asText(); assertEquals(event,wireKey.get());assertEquals("Bearer test-leave-token",wireAuth.get()); assertEquals(source, received.get().path("sourceInstanceId").asText());
            assertEquals(1, jdbc.queryForObject("SELECT attempts FROM leave_notification_outbox WHERE leave_id=?", Integer.class, row.path("id").asText()));
            mode.set("accepted"); jdbc.update("UPDATE leave_notification_outbox SET next_attempt_at=? WHERE leave_id=?", Timestamp.from(Instant.parse("2094-05-18T01:00:00Z")), row.path("id").asText());
            sender.processOne(); assertEquals(2, calls.get()); assertEquals(event, received.get().path("eventId").asText()); assertEquals("accepted", sender.view(row).path("notifyStatus").asText());
            ObjectNode second = leave("2094-05-19T09:00:00Z", "2094-05-19T10:00:00Z"); mode.set("wrong"); sender.enqueue(second, "leave.created"); sender.processOne(); int before = calls.get();
            jdbc.update("UPDATE leave_notification_outbox SET next_attempt_at=? WHERE leave_id=?", Timestamp.from(Instant.parse("2094-05-18T01:00:00Z")), second.path("id").asText());
            service(config(server, Json.id()), "2094-05-18T01:00:00Z").processOne(); assertEquals(before, calls.get());
            assertEquals("pending_attention", sender.view(second).path("notifyStatus").asText()); assertEquals(source, stored(second.path("id").asText()).path("sourceInstanceId").asText());
        } finally { server.stop(0); }
    }

    @Test void expiredLeaseRecoversButEightUnacknowledgedAttemptsStop() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        server.createContext("/leaves", exchange -> {
            exchange.getRequestBody().readAllBytes(); calls.incrementAndGet(); byte[] bytes = "{\"accepted\":false}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
        }); server.start();
        try {
            ObjectNode row = leave("2094-06-18T09:00:00Z", "2094-06-18T10:00:00Z"); var sender = service(config(server, Json.id()), "2094-06-18T01:00:00Z"); sender.enqueue(row, "leave.created");
            jdbc.update("UPDATE leave_notification_outbox SET status='running',attempts=1,lease_id=?,lease_until=? WHERE leave_id=?", Json.id(), Timestamp.from(Instant.parse("2094-06-18T00:59:00Z")), row.path("id").asText());
            for (int attempt = 2; attempt <= 8; attempt++) { jdbc.update("UPDATE leave_notification_outbox SET next_attempt_at=? WHERE leave_id=?", Timestamp.from(Instant.parse("2094-06-18T01:00:00Z")), row.path("id").asText()); sender.processOne(); }
            assertEquals(7, calls.get()); assertEquals("pending_attention", sender.view(row).path("notifyStatus").asText()); sender.processOne(); assertEquals(7, calls.get());
        } finally { server.stop(0); }
    }
}
