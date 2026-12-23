package com.docharbor.leave;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named="postgresIt", matches="true")
class PostgresLeaveWorkflowTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordRepository records;
    private String csrf, person, delegate;
    private final String client = UUID.randomUUID().toString();
    private final List<String> leaves = new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize(); JsonNode config = new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url", () -> config.path("url").asText()); registry.add("spring.datasource.username", () -> config.path("username").asText()); registry.add("spring.datasource.password", () -> config.path("password").asText());
        registry.add("harbor.objects-path", () -> root.resolve("work/test-objects").toString()); registry.add("CREDENTIAL_KEY_FILE", () -> root.resolve("deploy/secrets/credential-key.json").toString());
        registry.add("AI_CONFIG_FILE", () -> ""); registry.add("SIGNAL_CONFIG_FILE", () -> ""); registry.add("LEAVE_NOTIFICATION_CONFIG_FILE", () -> "");
    }
    @BeforeEach void setup() throws Exception {
        csrf = json(mvc.perform(get("/api/me").header("Host", "localhost:5180")).andReturn()).path("csrfToken").asText();
        person = ok("POST", "/api/people", Json.object().put("name", "假單甲 " + UUID.randomUUID())).path("id").asText();
        delegate = ok("POST", "/api/people", Json.object().put("name", "假單乙 " + UUID.randomUUID())).path("id").asText();
    }
    @AfterEach void cleanup() {
        for (String id : leaves) {
            jdbc.update("UPDATE leave_notification_outbox SET status='superseded' WHERE leave_id=?", id);
            jdbc.update("UPDATE harbor_records SET state='trashed' WHERE id=? OR parent_id=?", id, id);
        }
    }
    private JsonNode json(MvcResult result) throws Exception { return mapper.readTree(result.getResponse().getContentAsString()); }
    private MvcResult write(String method, String path, ObjectNode input) throws Exception { return write(method, path, input, UUID.randomUUID().toString()); }
    private MvcResult write(String method, String path, ObjectNode input, String key) throws Exception {
        MockHttpServletRequestBuilder request = switch (method) { case "PATCH" -> patch(path); case "DELETE" -> delete(path); default -> post(path); };
        return mvc.perform(request.header("Host", "localhost:5180").header("Origin", "http://localhost:5180").header("X-CSRF-Token", csrf)
                .header("X-Client-Id", client).header("Idempotency-Key", key).contentType("application/json").content(input.toString())).andReturn();
    }
    private JsonNode ok(String method, String path, ObjectNode input) throws Exception {
        MvcResult result = write(method, path, input); assertEquals(200, result.getResponse().getStatus(), result.getResponse().getContentAsString()); return json(result);
    }
    private ObjectNode form() { return Json.object().put("personId", person).put("delegatePersonId", delegate).put("allDay", false).put("startAt", "2090-11-20T09:00:00Z").put("endAt", "2090-11-20T10:00:00Z"); }
    private JsonNode create(ObjectNode form) throws Exception { JsonNode row = ok("POST", "/api/leaves", form); leaves.add(row.path("id").asText()); return row; }
    private long events(String id) { return jdbc.queryForObject("SELECT count(*) FROM leave_notification_outbox WHERE leave_id=?", Long.class, id); }
    private JsonNode read(String path) throws Exception { MvcResult result = mvc.perform(get(path).header("Host", "localhost:5180")).andReturn(); assertEquals(200, result.getResponse().getStatus()); return json(result); }

    @Test void createLinksDelegationAndDuplicateNoopAndCasDoNotDuplicateEvents() throws Exception {
        String key = UUID.randomUUID().toString(); ObjectNode input = form();
        MvcResult first = write("POST", "/api/leaves", input, key); assertEquals(200, first.getResponse().getStatus()); JsonNode leave = json(first); String id = leave.path("id").asText(); leaves.add(id);
        assertEquals(id, json(write("POST", "/api/leaves", input, key)).path("id").asText()); assertEquals(1, events(id));
        ObjectNode delegation = records.require("delegation", leave.path("delegationId").asText());
        assertEquals(id, delegation.path("parentId").asText()); assertEquals(id, delegation.path("leaveId").asText()); assertEquals("accepted", delegation.path("status").asText());
        assertEquals("leave", delegation.path("source").asText()); assertEquals("waiting_config", leave.path("notifyStatus").asText());
        JsonNode noop = ok("PATCH", "/api/leaves/" + id, form().put("revision", 1)); assertEquals(1, noop.path("revision").asLong()); assertEquals(1, events(id));
        JsonNode changed = ok("PATCH", "/api/leaves/" + id, form().put("revision", 1).put("endAt", "2090-11-20T11:00:00Z"));
        assertEquals(2, changed.path("revision").asLong()); assertEquals("2090-11-20T11:00:00Z", records.require("delegation", delegation.path("id").asText()).path("endAt").asText());
        assertEquals(409, write("PATCH", "/api/leaves/" + id, form().put("revision", 1)).getResponse().getStatus()); assertEquals(2, events(id));
        assertEquals("superseded", jdbc.queryForObject("SELECT status FROM leave_notification_outbox WHERE leave_id=? AND event_type='leave.created'", String.class, id));
    }

    @Test void overlapsInvalidPeopleAndManagedDelegationEditsAreRejected() throws Exception {
        JsonNode leave = create(form()); String id = leave.path("id").asText(), linked = leave.path("delegationId").asText();
        assertEquals(409, write("POST", "/api/leaves", form().put("startAt", "2090-11-20T09:30:00Z")).getResponse().getStatus());
        assertEquals(422, write("POST", "/api/leaves", form().put("delegatePersonId", person)).getResponse().getStatus());
        JsonNode personRow = read("/api/people").path("items");
        for (JsonNode row : personRow) if (row.path("id").asText().equals(delegate)) ok("PATCH", "/api/people/" + delegate, Json.object().put("revision", row.path("revision").asLong()).put("active", false));
        assertEquals(422, write("POST", "/api/leaves", form().put("startAt", "2090-11-21T09:00:00Z").put("endAt", "2090-11-21T10:00:00Z")).getResponse().getStatus());
        assertEquals(422, write("PATCH", "/api/delegations/" + linked, Json.object().put("revision", 1).put("scope", "竄改")).getResponse().getStatus());
        assertEquals(422, write("DELETE", "/api/delegations/" + linked, Json.object().put("revision", 1)).getResponse().getStatus());
        assertEquals("submitted", records.require("leave", id).path("status").asText());
    }

    @Test void cancelSynchronizesProxyAndCancelledLeaveCannotBeEdited() throws Exception {
        JsonNode leave = create(form()); String id = leave.path("id").asText();
        JsonNode cancelled = ok("POST", "/api/leaves/" + id + "/cancel", Json.object().put("revision", 1));
        assertEquals("cancelled", cancelled.path("status").asText()); assertEquals("rejected", records.require("delegation", leave.path("delegationId").asText()).path("status").asText());
        assertEquals(2, events(id)); assertEquals(2, ok("POST", "/api/leaves/" + id + "/cancel", Json.object().put("revision", 2)).path("revision").asLong()); assertEquals(2, events(id));
        assertEquals(422, write("PATCH", "/api/leaves/" + id, form().put("revision", 2)).getResponse().getStatus());
    }

    @Test void recycleAndRestoreWholeLeaveNotifyAndManagedChildCannotRestoreAlone() throws Exception {
        JsonNode leave = create(form()); String id = leave.path("id").asText(), linked = leave.path("delegationId").asText();
        JsonNode trashed = ok("DELETE", "/api/leaves/" + id, Json.object().put("revision", 1));
        assertEquals("trashed", records.get("delegation", linked).path("state").asText());
        assertEquals(422, write("POST", "/api/trash/" + linked + "/restore", Json.object().put("revision", records.get("delegation", linked).path("revision").asLong())).getResponse().getStatus());
        JsonNode restored = ok("POST", "/api/trash/" + id + "/restore", Json.object().put("revision", trashed.path("revision").asLong()));
        assertEquals("active", restored.path("state").asText()); assertEquals("active", records.get("delegation", linked).path("state").asText());
        assertEquals(3, events(id)); assertEquals(restored.path("revision").asLong(), jdbc.queryForObject("SELECT (payload->'leave'->>'revision')::bigint FROM leave_notification_outbox WHERE leave_id=? AND event_type='leave.restored'", Long.class, id));
        assertTrue(read("/api/leaves/" + id + "/history").path("items").size() >= 3);
    }

    @Test void restoreRejectsOverlapAndProxyCycleAndAllDayEndpointsAreValidated() throws Exception {
        JsonNode first = create(form()); JsonNode trashed = ok("DELETE", "/api/leaves/" + first.path("id").asText(), Json.object().put("revision", 1)); create(form());
        assertEquals(409, write("POST", "/api/trash/" + first.path("id").asText() + "/restore", Json.object().put("revision", trashed.path("revision").asLong())).getResponse().getStatus());
        assertEquals(422, write("POST", "/api/leaves", form().put("personId", delegate).put("delegatePersonId", person)).getResponse().getStatus());
        assertEquals(422, write("POST", "/api/leaves", form().put("allDay", true).put("startAt", "2090-11-22T01:00:00Z").put("endAt", "2090-11-23T16:00:00Z")).getResponse().getStatus());
        JsonNode allDay = create(form().put("allDay", true).put("startAt", "2090-11-22T16:00:00Z").put("endAt", "2090-11-24T16:00:00Z")); assertTrue(allDay.path("allDay").asBoolean());
        assertEquals(1, read("/api/leaves?personId=" + person + "&status=submitted&pageSize=1").path("items").size());
    }
}
