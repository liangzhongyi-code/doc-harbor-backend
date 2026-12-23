package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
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
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = "TRUSTED_PROXY_CIDRS=192.0.2.0/24")
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named = "postgresIt", matches = "true")
class PostgresClientAddressAuditTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    private String csrf;
    private final String client = UUID.randomUUID().toString();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) throws Exception {
        Path root = Path.of(".").toAbsolutePath().normalize();
        JsonNode config = new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url", () -> config.path("url").asText());
        registry.add("spring.datasource.username", () -> config.path("username").asText());
        registry.add("spring.datasource.password", () -> config.path("password").asText());
        registry.add("harbor.objects-path", () -> root.resolve("work/test-objects").toString());
        registry.add("CREDENTIAL_KEY_FILE", () -> root.resolve("deploy/secrets/credential-key.json").toString());
    }
    @BeforeEach void prepare() throws Exception {
        var response = mvc.perform(get("/api/me").header("Host", "localhost:5180")).andReturn().getResponse();
        csrf = mapper.readTree(response.getContentAsString()).path("csrfToken").asText();
    }
    private ObjectNode body() { return mapper.createObjectNode(); }
    private JsonNode postBody(String path, ObjectNode input, String peer, String source, String key) throws Exception {
        var response = mvc.perform(post(path).header("Host", "localhost:5180").header("Origin", "http://localhost:5180")
                .header("X-CSRF-Token", csrf).header("X-Client-Id", client).header("Idempotency-Key", key)
                .header("X-Real-IP", source).header("X-Forwarded-For", "198.51.100.250")
                .with(request -> { request.setRemoteAddr(peer); return request; })
                .contentType("application/json").content(input.toString())).andReturn().getResponse();
        assertEquals(200, response.getStatus(), response.getContentAsString());
        return mapper.readTree(response.getContentAsString());
    }
    private JsonNode postBody(String path, ObjectNode input) throws Exception {
        return postBody(path, input, "192.0.2.4", "198.51.100.8", UUID.randomUUID().toString());
    }
    private Map<String,Object> audit(String id, String action) {
        return jdbc.queryForMap("SELECT client_ip,peer_ip,client_id,actor_person_id,actor_name,actor_verified FROM harbor_audit WHERE resource_id=? AND action=?", id, action);
    }
    @Test void trustedProxyAddressIsStoredOnceForAnIdempotentMutation() throws Exception {
        String key = UUID.randomUUID().toString();
        ObjectNode input = body().put("name", "可信代理稽核");
        JsonNode first = postBody("/api/projects", input, "192.0.2.4", "198.51.100.8", key);
        JsonNode replay = postBody("/api/projects", input, "192.0.2.4", "198.51.100.9", key);
        assertEquals(first.path("id"), replay.path("id"));
        Map<String,Object> row = audit(first.path("id").asText(), "project:create");
        assertEquals("198.51.100.8", row.get("client_ip"));
        assertEquals("192.0.2.4", row.get("peer_ip"));
        assertEquals(client, row.get("client_id"));
        assertEquals(false, row.get("actor_verified"));
    }
    @Test void untrustedPeerCannotForgeAuditUsingProxyHeaders() throws Exception {
        JsonNode project = postBody("/api/projects", body().put("name", "直接來源稽核"), "203.0.113.9", "198.51.100.8", UUID.randomUUID().toString());
        Map<String,Object> row = audit(project.path("id").asText(), "project:create");
        assertEquals("203.0.113.9", row.get("client_ip"));
        assertEquals("203.0.113.9", row.get("peer_ip"));
    }
    @Test void revealRecordsAddressAndUnverifiedActorWithoutCachingSecret() throws Exception {
        JsonNode project = postBody("/api/projects", body().put("name", "揭露來源稽核"));
        JsonNode actor = postBody("/api/people", body().put("name", "自選測試人員"));
        String secret = "local-secret-" + UUID.randomUUID();
        JsonNode credential = postBody("/api/credentials", body().put("projectId", project.path("id").asText()).put("name", "測試帳密").put("password", secret));
        String id = credential.path("id").asText(), key = UUID.randomUUID().toString();
        JsonNode result = postBody("/api/credentials/" + id + "/reveal", body().put("actorPersonId", actor.path("id").asText()), "192.0.2.4", "198.51.100.8", key);
        assertEquals(secret, result.path("password").asText());
        Map<String,Object> row = audit(id, "credential.reveal");
        assertEquals("198.51.100.8", row.get("client_ip"));
        assertEquals("192.0.2.4", row.get("peer_ip"));
        assertEquals(actor.path("id").asText(), row.get("actor_person_id").toString());
        assertEquals("自選測試人員", row.get("actor_name"));
        assertEquals(false, row.get("actor_verified"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM harbor_requests WHERE client_id=? AND request_key=?", Integer.class, client, key));
        assertFalse(row.toString().contains(secret));
    }
}
