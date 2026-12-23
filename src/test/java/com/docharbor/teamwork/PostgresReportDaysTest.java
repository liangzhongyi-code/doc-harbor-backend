package com.docharbor.teamwork;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * 在既有隔離 PostgreSQL 驗證庫內，每項測試使用獨立交易及專案，結束時回滾測試資料。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
@EnabledIfSystemProperty(named="postgresIt", matches="true")
class PostgresReportDaysTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordRepository records;
    private String project;

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        JsonNode config = new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url", () -> config.path("url").asText());
        registry.add("spring.datasource.username", () -> config.path("username").asText());
        registry.add("spring.datasource.password", () -> config.path("password").asText());
        registry.add("harbor.objects-path", () -> root.resolve("work/test-objects").toString());
        registry.add("CREDENTIAL_KEY_FILE", () -> root.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("AI_CONFIG_FILE", () -> ""); registry.add("SIGNAL_CONFIG_FILE", () -> "");
        registry.add("LEAVE_NOTIFICATION_CONFIG_FILE", () -> "");
    }

    @BeforeEach void setup() {
        project = Json.id();
        records.insert("project", project, null, null, Json.object().put("name", "日期分組隔離測試"));
    }

    private String person() {
        String id = Json.id(); records.insert("person", id, null, null, Json.object().put("name", "日期分組測試人員").put("active", true));
        return id;
    }

    private ObjectNode report(String person, String date, String completed, String nextPlan) {
        return records.insert("report", Json.id(), project, project,
                Json.object().put("personId", person).put("date", date).put("completed", completed).put("nextPlan", nextPlan).put("status", "draft"));
    }

    private JsonNode read(String path, String... params) throws Exception {
        MockHttpServletRequestBuilder request = get(path).header("Host", "localhost:5180").param("projectId", project);
        for (int i = 0; i < params.length; i += 2) request.param(params[i], params[i + 1]);
        var response = mvc.perform(request).andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());
        return mapper.readTree(response.getContentAsString());
    }

    @Test void outerPageCountsDaysAndLargeDayHasCompleteIndependentlyPagedDetails() throws Exception {
        Set<String> sameDay = new HashSet<>();
        for (int i = 0; i < 31; i++) sameDay.add(report(person(), "2090-12-03", "今日 " + i, "明日 " + i).path("id").asText());
        String anotherPerson = person();
        for (int i = 0; i < 26; i++) report(anotherPerson, LocalDate.of(2090, 11, 1).plusDays(i).toString(), "完成", "預計");
        JsonNode first = read("/api/reports/days");
        assertEquals(27, first.path("total").asInt()); assertEquals(25, first.path("pageSize").asInt());
        assertEquals(25, first.path("items").size());
        assertEquals("2090-12-03", first.path("items").get(0).path("date").asText());
        assertEquals(31, first.path("items").get(0).path("reportCount").asInt());
        assertEquals(2, read("/api/reports/days", "page", "2").path("items").size());
        Set<String> dates = new HashSet<>();
        first.path("items").forEach(row -> dates.add(row.path("date").asText()));
        read("/api/reports/days", "page", "2").path("items").forEach(row -> assertTrue(dates.add(row.path("date").asText())));
        assertEquals(27, dates.size());

        List<String> actual = new ArrayList<>();
        for (int page = 1; page <= 2; page++) {
            JsonNode details = read("/api/reports", "date", "2090-12-03", "page", Integer.toString(page), "pageSize", "25");
            assertEquals(31, details.path("total").asInt());
            details.path("items").forEach(row -> actual.add(row.path("id").asText()));
        }
        assertEquals(31, actual.size()); assertEquals(sameDay, new HashSet<>(actual));
        assertEquals(100, read("/api/reports/days", "pageSize", "1000").path("pageSize").asInt());
        JsonNode clamped = read("/api/reports/days", "page", "0", "pageSize", "0");
        assertEquals(1, clamped.path("page").asInt()); assertEquals(1, clamped.path("pageSize").asInt());
    }

    @Test void contentFiltersHaveTheSameMeaningForDateRowsAndDetailsAndEscapeWildcards() throws Exception {
        String person = person();
        report(person, "2090-12-03", "literal 100%_~", "next");
        report(person(), "2090-12-03", "other", "plan 100%_~");
        ObjectNode hidden = report(person, "2090-12-04", "visible", "other");
        hidden.put("blockers", "hidden-needle").put("title", "hidden-needle");
        records.update("report", hidden.path("id").asText(), hidden.path("revision").asLong(), hidden);
        report(person(), "2090-12-05", "literal 100abcX~", "does not contain literal wildcard");
        JsonNode days = read("/api/reports/days", "search", "100%_~");
        assertEquals(1, days.path("total").asInt()); assertEquals(2, days.path("items").get(0).path("reportCount").asInt());
        assertEquals(2, read("/api/reports", "search", "100%_~", "date", "2090-12-03").path("total").asInt());
        assertEquals(1, read("/api/reports/days", "search", "100%_~", "personId", person).path("items").get(0).path("reportCount").asInt());
        assertEquals(1, read("/api/reports", "search", "100%_~", "personId", person).path("total").asInt());
        assertEquals(0, read("/api/reports/days", "search", "hidden-needle").path("total").asInt());
        assertEquals(0, read("/api/reports", "search", "hidden-needle").path("total").asInt());
        assertEquals(0, read("/api/reports/days", "date", "not-a-date").path("total").asInt());
        assertEquals(0, read("/api/reports/days", "personId", "not-a-person").path("total").asInt());
        assertEquals(3, read("/api/reports/days", "date", " ", "personId", " ", "search", " ").path("total").asInt());
    }

    @Test void editingDateReclassifiesAndTrashedOrPurgedReportsDoNotKeepDateRows() throws Exception {
        ObjectNode first = report(person(), "2090-12-03", "first", "next");
        ObjectNode second = report(person(), "2090-12-03", "second", "next");
        assertEquals(2, read("/api/reports/days").path("items").get(0).path("reportCount").asInt());
        first.put("date", "2090-12-04");
        records.update("report", first.path("id").asText(), first.path("revision").asLong(), first);
        JsonNode moved = read("/api/reports/days");
        assertEquals(2, moved.path("total").asInt()); assertEquals("2090-12-04", moved.path("items").get(0).path("date").asText());
        jdbc.update("UPDATE harbor_records SET state='trashed' WHERE id=?", second.path("id").asText());
        assertEquals(1, read("/api/reports/days").path("total").asInt());
        jdbc.update("UPDATE harbor_records SET state='archived' WHERE id=?", first.path("id").asText());
        assertEquals(1, read("/api/reports/days").path("total").asInt());
        jdbc.update("UPDATE harbor_records SET state='purged' WHERE id=?", first.path("id").asText());
        assertEquals(0, read("/api/reports/days").path("total").asInt());
        assertEquals(0, read("/api/reports").path("total").asInt());
    }

    @Test void readsPreserveStoredReportsAndRetiredMetadataStaysPrivate() throws Exception {
        ObjectNode report = report(person(), "2090-12-03", "original", "unchanged");
        report.putArray("taskIds").add("retired-source"); report.putArray("mergedEventIds").add("retired-event");
        records.update("report", report.path("id").asText(), report.path("revision").asLong(), report);
        String stored = jdbc.queryForObject("SELECT jsonb_build_object('state',state,'revision',revision,'data',data,'updated',updated_at)::text FROM harbor_records WHERE id=?",
                String.class, report.path("id").asText());
        long auditCount = jdbc.queryForObject("SELECT count(*) FROM harbor_audit", Long.class);
        long requestCount = jdbc.queryForObject("SELECT count(*) FROM harbor_requests", Long.class);
        assertEquals(1, read("/api/reports/days").path("total").asInt());
        JsonNode details = read("/api/reports", "date", "2090-12-03").path("items").get(0);
        assertFalse(details.has("taskIds")); assertFalse(details.has("mergedEventIds"));
        assertEquals(stored, jdbc.queryForObject("SELECT jsonb_build_object('state',state,'revision',revision,'data',data,'updated',updated_at)::text FROM harbor_records WHERE id=?",
                String.class, report.path("id").asText()));
        assertEquals(auditCount, jdbc.queryForObject("SELECT count(*) FROM harbor_audit", Long.class));
        assertEquals(requestCount, jdbc.queryForObject("SELECT count(*) FROM harbor_requests", Long.class));
    }
}
