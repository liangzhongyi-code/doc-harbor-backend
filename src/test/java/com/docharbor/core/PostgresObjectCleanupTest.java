package com.docharbor.core;

import com.docharbor.config.HarborProperties;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.docharbor.storage.StorageException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.sql.Connection;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.Properties;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresObjectCleanupTest {
    @TempDir Path directory;
    private final ObjectMapper mapper=new ObjectMapper();
    private Connection connection;
    private JdbcTemplate jdbc;
    private String schema;
    private PrivateObjectStore objects;
    private ObjectCleanup cleanup;

    @BeforeEach void setup()throws Exception {
        Path root=Path.of(".").toAbsolutePath().normalize();
        JsonNode config=mapper.readTree(Files.readString(root.resolve("work/postgres-test.json")));
        var properties=new Properties();properties.setProperty("user",config.path("username").asText());properties.setProperty("password",config.path("password").asText());properties.setProperty("stringtype","unspecified");
        var source=new DriverManagerDataSource(config.path("url").asText(),properties);
        connection=source.getConnection();
        var isolated=new SingleConnectionDataSource(connection,true);
        jdbc=new JdbcTemplate(isolated);
        schema="cleanup_boundary_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS "+schema);
        jdbc.execute("SET search_path TO "+schema);
        Flyway.configure().dataSource(isolated).schemas(schema).defaultSchema(schema).load().migrate();
        objects=spy(new PrivateObjectStore(directory,1024,0));
        cleanup=new ObjectCleanup(new RecordRepository(jdbc,mapper),objects,mapper,properties());
    }

    @AfterEach void teardown()throws Exception {
        if(((Object)cleanup) instanceof AutoCloseable closeable)closeable.close();
        if(connection!=null){try{jdbc.execute("SET search_path TO public");jdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");}finally{connection.close();}}
    }

    private HarborProperties properties(){return new HarborProperties("http://localhost:5180",Set.of("localhost:5180"),Set.of(),directory.toString(),1024,1024,1);}
    private String object(){return objects.put(new ByteArrayInputStream(new byte[]{1}),1024).key();}
    private String job(String payload){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO cleanup_jobs(id,object_keys,created_at) VALUES(?,?::jsonb,CURRENT_TIMESTAMP-INTERVAL '2 hours')",id,payload);return id;}
    private String jobFor(String key){return job(mapper.createArrayNode().add(key).toString());}
    private void reference(String key,String state){jdbc.update("INSERT INTO harbor_records(id,kind,state,data) VALUES(?,'project',?,?::jsonb)",UUID.randomUUID().toString(),state,mapper.createObjectNode().put("storageKey",key).toString());}
    private void old(Path path)throws Exception{Files.setLastModifiedTime(path,FileTime.from(Instant.now().minus(25,ChronoUnit.HOURS)));}

    @Test void deletesUnreferencedObjectsButKeepsActiveArchivedAndRecycledReferences() {
        String unused=object();String removed=jobFor(unused);
        for(String state:Set.of("active","archived","trashed")){String key=object();reference(key,state);jobFor(key);}
        cleanup.sweep();
        assertFalse(Files.exists(directory.resolve(unused)));
        assertNotNull(jdbc.queryForObject("SELECT completed_at FROM cleanup_jobs WHERE id=?",Object.class,removed));
        assertEquals(3,jdbc.queryForObject("SELECT count(*) FROM harbor_records",Integer.class));
        for(String key:jdbc.queryForList("SELECT data->>'storageKey' FROM harbor_records",String.class))assertTrue(Files.exists(directory.resolve(key)));
    }

    @Test void fiftyInvalidJobsCannotStarveAValidJob() {
        for(int index=0;index<50;index++)job("{\"keys\":[\"invalid\"]}");
        String key=object(),valid=jobFor(key);
        jdbc.update("UPDATE cleanup_jobs SET created_at=CURRENT_TIMESTAMP-INTERVAL '90 minutes' WHERE id=?",valid);
        cleanup.sweep();cleanup.sweep();
        assertFalse(Files.exists(directory.resolve(key)));
        assertEquals(50,jdbc.queryForObject("SELECT count(*) FROM cleanup_jobs WHERE failed_at IS NOT NULL AND last_error_code='INVALID_PAYLOAD'",Integer.class));
        assertNotNull(jdbc.queryForObject("SELECT completed_at FROM cleanup_jobs WHERE id=?",Object.class,valid));
    }

    @Test void failedDeletesBackOffAndStopAtRetryLimitWhileLaterJobsProgress() {
        String key=object(),failing=jobFor(key);
        doThrow(new StorageException(507,"STORAGE_DELETE_FAILED","test failure")).when(objects).delete(key);
        cleanup.sweep();cleanup.sweep();
        assertEquals(1,jdbc.queryForObject("SELECT attempts FROM cleanup_jobs WHERE id=?",Integer.class,failing));
        assertTrue(jdbc.queryForObject("SELECT next_attempt_at>CURRENT_TIMESTAMP FROM cleanup_jobs WHERE id=?",Boolean.class,failing));
        for(int attempt=1;attempt<8;attempt++){jdbc.update("UPDATE cleanup_jobs SET next_attempt_at=CURRENT_TIMESTAMP-INTERVAL '1 second' WHERE id=?",failing);cleanup.sweep();}
        String laterKey=object();jobFor(laterKey);cleanup.sweep();
        assertEquals(8,jdbc.queryForObject("SELECT attempts FROM cleanup_jobs WHERE id=?",Integer.class,failing));
        assertNotNull(jdbc.queryForObject("SELECT failed_at FROM cleanup_jobs WHERE id=?",Object.class,failing));
        assertTrue(Files.exists(directory.resolve(key)));assertFalse(Files.exists(directory.resolve(laterKey)));
        verify(objects,times(8)).delete(key);
    }

    @Test void orphanScanContinuesBeyondTenThousandAndProtectsRecentOrReferencedFiles()throws Exception {
        for(int index=0;index<20020;index++)Files.createFile(directory.resolve(UUID.randomUUID().toString().replace("-","")+".bin"));
        List<Path> ordered;
        try(var entries=Files.list(directory)){ordered=entries.toList();}
        var recent=ordered.subList(0,10000);var oldObjects=ordered.subList(10000,ordered.size());
        for(Path path:oldObjects)old(path);
        Path protectedObject=oldObjects.getLast();reference(protectedObject.getFileName().toString(),"trashed");
        Path staleUpload=directory.resolve(".upload-"+UUID.randomUUID().toString().replace("-","")+".bin");Files.writeString(staleUpload,"old");old(staleUpload);
        cleanup.sweep();cleanup.sweep();cleanup.sweep();
        for(Path path:oldObjects)assertEquals(path.equals(protectedObject),Files.exists(path),"only the referenced old object may remain");
        assertFalse(Files.exists(staleUpload));
        for(Path path:recent)assertTrue(Files.exists(path),"recent objects must remain");
        String added=object();old(directory.resolve(added));cleanup.sweep();cleanup.sweep();cleanup.sweep();
        assertFalse(Files.exists(directory.resolve(added)),"a completed scan must reopen to discover later objects");
    }
}
