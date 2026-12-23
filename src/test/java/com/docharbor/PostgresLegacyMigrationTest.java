package com.docharbor;

import com.docharbor.core.ApiException;
import com.docharbor.core.TxService;
import com.docharbor.config.HarborProperties;
import com.docharbor.migration.LegacyImportService;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(LegacyImportService.class)
@EnabledIfSystemProperty(named="legacyIt",matches="true")
class PostgresLegacyMigrationTest {
    @Autowired LegacyImportService importer;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PrivateObjectStore objects;
    @Autowired HarborProperties config;
    @TempDir Path temporary;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();JsonNode config=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());registry.add("spring.datasource.username",()->config.path("username").asText());registry.add("spring.datasource.password",()->config.path("password").asText());registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());
    }
    @Test void B12_verifiedSourceImportsOnceWithIdsHashesAndUnverifiedHistory()throws Exception{
        Path manifestPath=Path.of("work/legacy-export/manifest.json").toAbsolutePath().normalize();ObjectNode manifest=(ObjectNode)mapper.readTree(Files.readAllBytes(manifestPath));ObjectNode result=importer.importManifest(manifestPath);assertEquals(7,result.path("originalHashesVerified").asInt());
        for(String table:List.of("projects","requirements","documents","versions","comments","links")){for(JsonNode source:manifest.path(table)){assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE id=?",Integer.class,source.path("id").asText()));}}
        for(JsonNode source:manifest.path("versions")){String data=jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,source.path("id").asText());JsonNode version=mapper.readTree(data);assertEquals(source.path("hash"),version.path("hash"));try(InputStream stream=objects.read(version.path("storageKey").asText())){assertEquals(source.path("hash").asText(),TxService.sha256(stream.readAllBytes()));}assertTrue(objects.resolve(version.path("analysisKey").asText()).toFile().exists());}
        for(JsonNode source:manifest.path("comments")){JsonNode comment=mapper.readTree(jdbc.queryForObject("SELECT data::text FROM harbor_records WHERE id=?",String.class,source.path("id").asText()));assertFalse(comment.path("actorVerified").asBoolean(true));assertEquals(source.path("authorId"),comment.path("sourceAuthor").path("id"));}
        assertEquals(result,importer.importManifest(manifestPath));assertEquals(1,jdbc.queryForObject("SELECT count(*) FROM legacy_imports WHERE source_fingerprint=?",Integer.class,manifest.path("sourceFingerprint").asText()));
        ObjectNode changed=manifest.deepCopy();((ObjectNode)changed.path("projects").get(0)).put("name","不得覆寫");byte[] bytes=mapper.writeValueAsBytes(changed);Files.write(temporary.resolve("manifest.json"),bytes);Files.writeString(temporary.resolve("manifest.sha256"),TxService.sha256(bytes));assertThrows(ApiException.class,()->importer.importManifest(temporary.resolve("manifest.json")));
    }

    @Test void B12_invalidUuidRejectsTheWholeSourceWithoutDatabaseOrObjectResidue()throws Exception{
        Path original=Path.of("work/legacy-export/manifest.json").toAbsolutePath().normalize();
        ObjectNode manifest=(ObjectNode)mapper.readTree(Files.readAllBytes(original));
        ((ObjectNode)manifest.path("links").get(0)).put("id","legacy-non-uuid");
        manifest.put("sourceFingerprint",TxService.sha256(UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8)));
        Map<String,Long> before=databaseCounts();Set<String> filesBefore=objectNames();
        byte[] bytes=mapper.writeValueAsBytes(manifest);Path path=temporary.resolve("manifest.json");
        Files.write(path,bytes);Files.writeString(temporary.resolve("manifest.sha256"),TxService.sha256(bytes));
        ApiException failure=assertThrows(ApiException.class,()->importer.importManifest(path));
        assertEquals(422,failure.status());assertEquals("來源識別碼格式無效。",failure.getMessage());
        assertEquals(before,databaseCounts());assertEquals(filesBefore,objectNames());
    }

    private Map<String,Long> databaseCounts(){
        Map<String,Long> result=new LinkedHashMap<>();
        for(String table:List.of("harbor_records","cleanup_jobs","legacy_imports","legacy_import_records","legacy_source_audit","harbor_audit"))result.put(table,jdbc.queryForObject("SELECT count(*) FROM "+table,Long.class));
        return result;
    }

    private Set<String> objectNames()throws Exception{
        try(var paths=Files.list(Path.of(config.objectsPath()))){return paths.map(path->path.getFileName().toString()).collect(Collectors.toSet());}
    }
}
