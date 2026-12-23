package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresRemainingUuidMigrationTest {
    private static final Map<String,List<String>> COLUMNS=Map.of(
            "harbor_requests",List.of("client_id","request_key"),"harbor_records",List.of("trash_batch"),
            "attachment_refs",List.of("trash_batch"),"collaboration_events",List.of("project_id","person_id","actor_person_id"),
            "harbor_audit",List.of("actor_person_id"),"signal_incidents",List.of("source_instance_id","incident_id","project_id"),
            "signal_outbox",List.of("lease_id"));
    private final ObjectMapper mapper=new ObjectMapper();
    private Connection connection;
    private SingleConnectionDataSource isolated;
    private JdbcTemplate jdbc;
    private String schema;

    @BeforeEach void setup()throws Exception {
        Path root=Path.of(".").toAbsolutePath().normalize();
        JsonNode config=mapper.readTree(Files.readString(root.resolve("work/postgres-test.json")));
        Properties properties=new Properties();properties.setProperty("user",config.path("username").asText());properties.setProperty("password",config.path("password").asText());properties.setProperty("stringtype","unspecified");
        connection=new DriverManagerDataSource(config.path("url").asText(),properties).getConnection();
        isolated=new SingleConnectionDataSource(connection,true);jdbc=new JdbcTemplate(isolated);
        schema="remaining_uuid_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS "+schema);jdbc.execute("SET search_path TO "+schema);
        flyway("1").migrate();
    }

    @AfterEach void teardown()throws Exception {
        if(connection!=null)try{jdbc.execute("SET search_path TO public");jdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");}finally{connection.close();}
    }

    private Flyway flyway(String target){return Flyway.configure().dataSource(isolated).schemas(schema).defaultSchema(schema).target(target).load();}
    private String id(){return UUID.randomUUID().toString();}
    private String record(String kind,String project){String id=id();jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,?,?,?, '{}'::jsonb)",id,kind,project,project);return id;}

    private void seed(){
        String project=record("project",null),person=id(),actor=id(),batch=id(),attachment=record("attachment",project),task=record("task",project),issue=record("issue",project);
        jdbc.update("UPDATE harbor_records SET trash_batch=? WHERE id=?",batch,task);
        jdbc.update("INSERT INTO harbor_requests(client_id,request_key,action,payload_hash,response) VALUES(?,?,'fixture',?,?::jsonb)",id(),id(),"0".repeat(64),"{\"preserved\":true}");
        jdbc.update("INSERT INTO attachment_refs(id,attachment_id,owner_id,trash_batch) VALUES(?,?,?,?)",id(),attachment,task,batch);
        jdbc.update("INSERT INTO attachment_refs(id,attachment_id,owner_id) VALUES(?,?,?)",id(),attachment,issue);
        jdbc.update("INSERT INTO collaboration_events(id,record_id,project_id,person_id,actor_person_id,client_id,action,snapshot) VALUES(?,?,?,?,?,?,'fixture','{}')",id(),task,project,person,actor,"display-client-text");
        jdbc.update("INSERT INTO collaboration_events(id,record_id,client_id,action,snapshot) VALUES(?,?,?,'fixture','{}')",id(),task,"display-client-text");
        jdbc.update("INSERT INTO harbor_audit(id,client_id,actor_person_id,action,resource_id) VALUES(?,'deployment-cli',?,'fixture','credential.rotate-key:v1:v2')",id(),actor);
        jdbc.update("INSERT INTO harbor_audit(id,client_id,action) VALUES(?,'deployment-key-rotation','fixture')",id());
        String instance=id();
        jdbc.update("INSERT INTO signal_incidents(source_instance_id,incident_id,source_revision,project_id,issue_id,payload_hash) VALUES(?,?,1,?,?,?)",instance,id(),project,issue,"1".repeat(64));
        jdbc.update("INSERT INTO signal_incidents(source_instance_id,incident_id,source_revision,payload_hash) VALUES(?,?,1,?)",instance,id(),"2".repeat(64));
        jdbc.update("INSERT INTO signal_outbox(id,issue_id,payload,lease_id,status) VALUES(?,?,'{}',?,'running')",id(),issue,id());
        jdbc.update("INSERT INTO signal_outbox(id,payload) VALUES(?,'{}')",id());
    }

    private Map<String,String> snapshot(){
        Map<String,String> result=new LinkedHashMap<>();
        for(String table:COLUMNS.keySet())result.put(table,jdbc.queryForObject("SELECT coalesce(jsonb_agg(row_data ORDER BY row_data::text),'[]'::jsonb)::text FROM (SELECT to_jsonb(record) AS row_data FROM "+table+" record) rows",String.class));
        return result;
    }

    @Test void existingTextValuesAndNullsArePreservedAndMigrationCanRunAgain()throws Exception {
        seed();Map<String,String> before=snapshot();
        assertEquals(15,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND data_type='uuid'",Integer.class,schema));
        flyway("2").migrate();
        assertEquals(before,snapshot());
        COLUMNS.forEach((table,columns)->columns.forEach(column->assertEquals("uuid",jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?",String.class,schema,table,column),table+"."+column)));
        assertEquals(27,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND data_type='uuid'",Integer.class,schema));
        String sql;try(var input=getClass().getResourceAsStream("/db/migration/V2__remaining_uuid_columns.sql")){assertNotNull(input);sql=new String(input.readAllBytes(),StandardCharsets.UTF_8);}
        jdbc.execute(sql);jdbc.execute(sql);assertEquals(before,snapshot());
        assertEquals(List.of("1","2"),jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",String.class));
        Set<String> expectedIndexes=Set.of("harbor_requests_pkey","signal_incidents_pkey","records_trash_batch_idx","collaboration_event_person_time");
        assertEquals(expectedIndexes,Set.copyOf(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname=? AND indexname IN ('harbor_requests_pkey','signal_incidents_pkey','records_trash_batch_idx','collaboration_event_person_time')",String.class,schema)));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE connamespace=?::regnamespace AND contype='f' AND conrelid IN ('collaboration_events'::regclass,'signal_incidents'::regclass)",Integer.class,schema),"historical project/person columns do not gain foreign keys");
    }

    @Test void invalidTextFailsTheWholeMigrationWithoutDataLossOrPartialTypeChanges(){
        seed();jdbc.update("UPDATE signal_outbox SET lease_id='not-a-uuid' WHERE lease_id IS NOT NULL");
        Map<String,String> before=snapshot();
        assertThrows(FlywayException.class,()->flyway("2").migrate());
        assertEquals(before,snapshot());
        COLUMNS.forEach((table,columns)->columns.forEach(column->assertEquals("text",jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?",String.class,schema,table,column),table+"."+column)));
        assertEquals(List.of("1"),jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank",String.class));
    }
}
