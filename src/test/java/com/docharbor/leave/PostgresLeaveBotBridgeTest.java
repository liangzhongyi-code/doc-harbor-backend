package com.docharbor.leave;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 僅對根代理事先啟動的本機 Rust 乾跑接收器驗證，絕不啟動程序或發送 Matrix。
 */
@SpringBootTest
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@EnabledIfSystemProperty(named = "postgresIt", matches = "true")
@EnabledIfSystemProperty(named = "leaveBotBridge", matches = "true")
class PostgresLeaveBotBridgeTest {
    private static final Path ROOT = Path.of(".").toAbsolutePath().normalize();
    private static final Path FIXTURE = ROOT.resolve("work/leave-bot-test.json");
    private static final String SCHEMA = "leave_bridge_" + UUID.randomUUID().toString().replace("-", "");
    private static JsonNode database;
    private static boolean schemaCreated;
    private static ConfigurableApplicationContext context;

    @Autowired RecordRepository records;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @Autowired ConfigurableApplicationContext applicationContext;

    private static JsonNode readJson(Path path) {
        try { return new ObjectMapper().readTree(Files.readAllBytes(path)); }
        catch (Exception ignored) { throw new IllegalStateException("本機互通驗證設定或狀態檔無法讀取。"); }
    }

    private static void checkSchema() {
        if (!SCHEMA.matches("leave_bridge_[0-9a-f]{32}")) throw new IllegalStateException("隔離 schema 名稱無效。");
    }

    @DynamicPropertySource static synchronized void properties(DynamicPropertyRegistry registry) throws Exception {
        checkSchema();
        database = readJson(ROOT.resolve("work/postgres-test.json"));
        if (!schemaCreated) {
            try (Connection connection = DriverManager.getConnection(database.path("url").asText(), database.path("username").asText(), database.path("password").asText());
                 var statement = connection.createStatement()) {
                statement.execute("CREATE SCHEMA IF NOT EXISTS " + SCHEMA);
                schemaCreated = true;
            }
        }
        String base = database.path("url").asText();
        registry.add("spring.datasource.url", () -> base + (base.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA);
        registry.add("spring.datasource.username", () -> database.path("username").asText());
        registry.add("spring.datasource.password", () -> database.path("password").asText());
        registry.add("spring.flyway.default-schema", () -> SCHEMA);
        registry.add("spring.flyway.schemas", () -> SCHEMA);
        registry.add("harbor.objects-path", () -> ROOT.resolve("work/test-objects").toString());
        registry.add("CREDENTIAL_KEY_FILE", () -> ROOT.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("AI_CONFIG_FILE", () -> "");
        registry.add("SIGNAL_CONFIG_FILE", () -> "");
        // The global sender stays disabled. Only this test's explicit service can call the loopback fixture.
        registry.add("LEAVE_NOTIFICATION_CONFIG_FILE", () -> "");
    }

    @AfterAll static void cleanup() throws Exception {
        if (context != null) context.getBean(ThreadPoolTaskScheduler.class).shutdown();
        if (!schemaCreated || database == null) return;
        checkSchema();
        try (Connection connection = DriverManager.getConnection(database.path("url").asText(), database.path("username").asText(), database.path("password").asText());
             var statement = connection.createStatement()) {
            statement.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        }
    }

    private JsonNode rustState(Path statePath, String eventKey) throws Exception {
        for (int attempt = 0; attempt < 40; attempt++) {
            JsonNode state = readJson(statePath);
            if (state.path("received").has(eventKey)) return state;
            Thread.sleep(25);
        }
        throw new AssertionError("Rust 未持久保存已確認的測試事件。");
    }

    private JsonNode rustMessage(JsonNode state, String eventId) {
        for (JsonNode message : state.path("outbox")) if (message.path("event_id").asText().equals(eventId)) return message;
        throw new AssertionError("Rust 佇列缺少已確認事件。");
    }

    private int sourceMessages(JsonNode state, String source) {
        int count = 0;
        for (JsonNode message : state.path("outbox")) if (message.path("source_id").asText().equals(source)) count++;
        return count;
    }

    private JsonNode replay(URI endpoint, String token, JsonNode payload) throws Exception {
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();
        HttpRequest request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                .header("Idempotency-Key", payload.path("eventId").asText()).POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300, "本機重送未被接收。");
        return mapper.readTree(response.body());
    }

    @Test void javaSubmissionAndNineAmDailyAreDurablyAcceptedByRealRustWithoutDuplicateMessages() throws Exception {
        context = applicationContext;
        JsonNode fixture = readJson(FIXTURE);
        String source = fixture.path("sourceInstanceId").asText();
        assertEquals(UUID.fromString(source).toString(), source, "測試來源必須使用標準 UUID。");
        URI endpoint = URI.create(fixture.path("outboundEndpoint").asText());
        assertEquals("http", endpoint.getScheme(), "互通驗證僅允許本機 HTTP。");
        assertEquals("127.0.0.1", endpoint.getHost(), "禁止呼叫非 loopback 目的地。");
        assertNull(endpoint.getRawUserInfo()); assertNull(endpoint.getRawQuery()); assertNull(endpoint.getFragment());
        assertEquals("/api/leave-events", endpoint.getPath()); assertTrue(endpoint.getPort() > 0);
        String token = fixture.path("outboundToken").asText(); assertFalse(token.isBlank(), "缺少本機測試服務憑證。");
        Path statePath = Path.of(fixture.path("statePath").asText()).toAbsolutePath().normalize();
        assertFalse(statePath.equals(FIXTURE), "狀態檔不得指向憑證設定檔。");

        LocalDate today = LocalDate.now(Clock.systemUTC().withZone(LeaveRules.ZONE));
        Clock nineAm = Clock.fixed(today.atTime(9, 0).atZone(LeaveRules.ZONE).toInstant(), ZoneOffset.UTC);
        String person = Json.id(), delegate = Json.id(), leaveId = Json.id(), delegationId = Json.id();
        records.insert("person", person, null, null, Json.object().put("name", "A").put("active", true));
        records.insert("person", delegate, null, null, Json.object().put("name", "B").put("active", true));
        ObjectNode leave = records.insert("leave", leaveId, null, null, Json.object().put("personId", person).put("delegatePersonId", delegate)
                .put("personName", "A").put("delegateName", "B").put("delegationId", delegationId).put("allDay", false).put("status", "submitted")
                .put("startAt", today.atTime(17, 0).atZone(LeaveRules.ZONE).toInstant().toString())
                .put("endAt", today.atTime(18, 0).atZone(LeaveRules.ZONE).toInstant().toString()));
        records.insert("delegation", delegationId, null, leaveId, Json.object().put("leaveId", leaveId).put("source", "leave")
                .put("personId", person).put("delegatePersonId", delegate).put("startAt", leave.path("startAt").asText()).put("endAt", leave.path("endAt").asText())
                .put("scope", "請假代理").put("status", "accepted"));
        LeaveNotificationService sender = new LeaveNotificationService(records, mapper, manager, FIXTURE.toString(), Clock.systemUTC());
        LeaveNotificationService dailyScheduler = new LeaveNotificationService(records, mapper, manager, FIXTURE.toString(), nineAm);
        sender.enqueue(leave, "leave.created"); sender.processOne();
        assertEquals("accepted", sender.view(leave).path("notifyStatus").asText());
        JsonNode submitted = mapper.readTree(jdbc.queryForObject("SELECT payload::text FROM leave_notification_outbox WHERE leave_id=?", String.class, leaveId));
        String submittedId = submitted.path("eventId").asText();
        JsonNode firstState = rustState(statePath, source + ":" + submittedId);
        assertEquals("signal-harbor-leave-v1", firstState.path("format").asText());
        JsonNode received = firstState.path("received").path(source + ":" + submittedId);
        assertEquals("leave.created", received.path("eventType").asText()); assertEquals(leaveId, received.path("leave").path("leaveId").asText());
        JsonNode submission = rustMessage(firstState, submittedId);
        assertEquals("submission", submission.path("route").asText()); assertEquals("pending", submission.path("delivery").asText());
        String weekday = List.of("一", "二", "三", "四", "五", "六", "日").get(today.getDayOfWeek().getValue() - 1);
        String formatted = "請假人員：A\n請假時間：" + today.getMonthValue() + "/" + today.getDayOfMonth() + "(" + weekday + ") 17:00~18:00\n代理人：B";
        assertEquals(formatted, submission.path("body").asText()); assertFalse(submission.path("txn_id").asText().isBlank());

        dailyScheduler.queueToday(); sender.processOne();
        assertEquals(1, jdbc.queryForObject("SELECT entry_count FROM leave_daily_runs WHERE day=?", Integer.class, today));
        assertEquals("accepted", jdbc.queryForObject("SELECT status FROM leave_notification_outbox WHERE daily_date=?", String.class, today));
        JsonNode daily = mapper.readTree(jdbc.queryForObject("SELECT payload::text FROM leave_notification_outbox WHERE daily_date=?", String.class, today));
        String dailyId = daily.path("eventId").asText(); JsonNode bothState = rustState(statePath, source + ":" + dailyId);
        assertEquals("leave.daily", bothState.path("received").path(source + ":" + dailyId).path("eventType").asText());
        JsonNode dailyMessage = rustMessage(bothState, dailyId);
        assertEquals("daily", dailyMessage.path("route").asText()); assertEquals("pending", dailyMessage.path("delivery").asText());
        assertEquals("今日請假（" + today + "，第 1/1 則）\n\n" + formatted, dailyMessage.path("body").asText());
        int count = sourceMessages(bothState, source);
        JsonNode receipt = replay(endpoint, token, submitted);
        assertTrue(receipt.path("accepted").asBoolean()); assertEquals(submittedId, receipt.path("eventId").asText()); assertTrue(receipt.path("duplicate").asBoolean());
        JsonNode replayedState = rustState(statePath, source + ":" + dailyId);
        assertEquals(count, sourceMessages(replayedState, source));
        assertEquals(submission.path("txn_id").asText(), rustMessage(replayedState, submittedId).path("txn_id").asText());
        dailyScheduler.queueToday(); assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM leave_daily_runs WHERE day=?", Integer.class, today));
        assertEquals(2, jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox", Integer.class));
    }
}
