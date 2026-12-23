package com.docharbor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.function.Executable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresUuidBaselineTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private Connection connection;
    private JdbcTemplate jdbc;
    private String schema;

    @BeforeEach void setup()throws Exception {
        Path root=Path.of(".").toAbsolutePath().normalize();
        JsonNode config=mapper.readTree(Files.readString(root.resolve("work/postgres-test.json")));
        Properties properties=new Properties();properties.setProperty("user",config.path("username").asText());properties.setProperty("password",config.path("password").asText());properties.setProperty("stringtype","unspecified");
        connection=new DriverManagerDataSource(config.path("url").asText(),properties).getConnection();
        var isolated=new SingleConnectionDataSource(connection,true);jdbc=new JdbcTemplate(isolated);
        schema="uuid_baseline_"+UUID.randomUUID().toString().replace("-","");
        jdbc.execute("CREATE SCHEMA IF NOT EXISTS "+schema);jdbc.execute("SET search_path TO "+schema);
        Flyway.configure().dataSource(isolated).schemas(schema).defaultSchema(schema).load().migrate();
    }

    @AfterEach void teardown()throws Exception {
        if(connection!=null)try{jdbc.execute("SET search_path TO public");jdbc.execute("DROP SCHEMA IF EXISTS "+schema+" CASCADE");}finally{connection.close();}
    }

    @Test void internalIdentifiersHaveUuidTypesAndExternalKeysRemainText(){
        Map<String,List<String>> uuidColumns=new LinkedHashMap<>(Map.of(
            "harbor_records",List.of("id","project_id","parent_id","trash_batch"),"attachment_refs",List.of("id","attachment_id","owner_id","trash_batch"),
            "credential_secrets",List.of("credential_id"),"collaboration_events",List.of("id","record_id","project_id","person_id","actor_person_id"),
            "signal_incidents",List.of("issue_id","source_instance_id","incident_id","project_id"),"signal_outbox",List.of("id","issue_id","lease_id"),
            "legacy_import_records",List.of("record_id"),"harbor_audit",List.of("id","actor_person_id"),"cleanup_jobs",List.of("id"),"harbor_requests",List.of("client_id","request_key")));
        uuidColumns.put("leave_notification_outbox",List.of("id","leave_id","source_instance_id","lease_id"));
        var checks=new ArrayList<Executable>();
        uuidColumns.forEach((table,columns)->columns.forEach(column->{
            checks.add(()->assertEquals("uuid",type(table,column),table+"."+column));
            checks.add(()->assertNull(jdbc.queryForObject("SELECT column_default FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?",String.class,schema,table,column),"UUID generation stays in Java"));
        }));
        Map.of("harbor_audit",List.of("resource_id","client_id"),"legacy_imports",List.of("source_fingerprint"),"legacy_import_records",List.of("source_fingerprint"),"legacy_source_audit",List.of("source_id","source_fingerprint")).forEach((table,columns)->columns.forEach(column->checks.add(()->assertEquals("text",type(table,column),table+"."+column))));
        checks.add(()->assertEquals(31,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND data_type='uuid'",Integer.class,schema)));
        checks.add(()->assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM information_schema.columns WHERE table_schema=? AND table_name='harbor_records' AND column_name='legacy_source_conflict'",Integer.class,schema)));
        checks.add(()->assertEquals(List.of("1","2","3","4"),jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank",String.class)));
        assertAll(checks);
    }

    private String type(String table,String column){return jdbc.queryForObject("SELECT data_type FROM information_schema.columns WHERE table_schema=? AND table_name=? AND column_name=?",String.class,schema,table,column);}

    @Test void baselineIsRepeatableAndRetainsFinalIndexesAndTriggers()throws Exception{
        String sql;try(var input=getClass().getResourceAsStream("/db/migration/V1__baseline.sql")){assertNotNull(input);sql=new String(input.readAllBytes(),StandardCharsets.UTF_8);}
        jdbc.execute(sql);jdbc.execute(sql);
        String leaveSql;try(var input=getClass().getResourceAsStream("/db/migration/V3__leave_notifications.sql")){assertNotNull(input);leaveSql=new String(input.readAllBytes(),StandardCharsets.UTF_8);}
        jdbc.execute(leaveSql);jdbc.execute(leaveSql);
        Set<String> indexes=Set.copyOf(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE schemaname=?",String.class,schema));
        assertTrue(indexes.containsAll(Set.of("records_kind_project_state_idx","records_parent_idx","records_trash_batch_idx","versions_published_number_idx","records_storage_key","records_analysis_key","attachment_refs_owner","collaboration_event_person_time","daily_report_person_date","external_task_source_normalized","api_workspace_project_unique","signal_outbox_delivery_due","signal_outbox_issue_order","cleanup_jobs_runnable")));
        assertFalse(indexes.contains("cleanup_jobs_pending"));
        assertEquals(Set.of("harbor_parent_constraint","harbor_external_source_constraint"),Set.copyOf(jdbc.queryForList("SELECT tgname FROM pg_trigger WHERE tgrelid='harbor_records'::regclass AND NOT tgisinternal",String.class)));
        assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM pg_constraint WHERE connamespace=?::regnamespace AND contype='f' AND confdeltype='n' AND conrelid IN ('signal_incidents'::regclass,'signal_outbox'::regclass)",Integer.class,schema));
    }

    private String project(){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO harbor_records(id,kind,project_id,data) VALUES(?,'project',?,'{}')",id,id);return id;}
    private String task(String project,String organization,String ticket,String state){String id=UUID.randomUUID().toString();String data=mapper.createObjectNode().put("sourceOrganization",organization).put("sourceNumber",ticket).toString();jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,state,data) VALUES(?,'task',?,?,?,?::jsonb)",id,project,project,state,data);return id;}

    @Test void sourceNormalizationPreventsDuplicatesAndConflictingRestore(){
        String project=project();String first=task(project,null,"EXT","active");
        assertThrows(DataIntegrityViolationException.class,()->task(project,"  "," EXT ","active"));
        jdbc.update("UPDATE harbor_records SET data=jsonb_set(data,'{title}','\"still editable\"') WHERE id=?",first);
        jdbc.update("UPDATE harbor_records SET state='trashed' WHERE id=?",first);
        String replacement=task(project,null,"EXT","active");
        assertThrows(DataIntegrityViolationException.class,()->jdbc.update("UPDATE harbor_records SET state='active' WHERE id=?",first));
        assertEquals("trashed",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,first));
        jdbc.update("UPDATE harbor_records SET state='trashed' WHERE id=?",replacement);
        jdbc.update("UPDATE harbor_records SET state='active' WHERE id=?",first);
        assertEquals("active",jdbc.queryForObject("SELECT state FROM harbor_records WHERE id=?",String.class,first));
        task(project(),null,"EXT","active");
    }

    @Test void everyJavaTrimControlIsNormalizedWithoutRemovingInteriorCharacters(){
        String project=project();task(project,"vendor","EXT","active");var checks=new ArrayList<Executable>();
        for(int code=1;code<=32;code++){
            String control=Character.toString((char)code),label="U+"+String.format("%04X",code),input=control+"EXT"+control,interior="EX"+control+"T";
            checks.add(()->assertEquals(input.trim(),jdbc.queryForObject("SELECT harbor_source_key(?)",String.class,input),label));
            checks.add(()->assertEquals(interior,jdbc.queryForObject("SELECT harbor_source_key(?)",String.class,interior),label));
            checks.add(()->assertThrows(DataIntegrityViolationException.class,()->task(project,control+"vendor"+control,input,"active"),label));
        }
        assertAll(checks);
    }

    @Test void parentTriggerComparesJsonStringsWithUuidColumns(){
        String project=project(),requirement=UUID.randomUUID().toString(),document=UUID.randomUUID().toString(),version=UUID.randomUUID().toString(),comment=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'requirement',?,?,'{}')",requirement,project,project);
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,document_scope,data) VALUES(?,'document',?,?,'requirement',?::jsonb)",document,project,requirement,mapper.createObjectNode().put("requirementId",requirement).toString());
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'version',?,?,?::jsonb)",version,project,document,mapper.createObjectNode().put("documentId",document).toString());
        jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'comment',?,?,?::jsonb)",comment,project,version,mapper.createObjectNode().put("versionId",version).toString());
        String reply=UUID.randomUUID().toString();jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'comment',?,?,?::jsonb)",reply,project,version,mapper.createObjectNode().put("versionId",version).put("replyTo",comment).toString());
        String invalid=UUID.randomUUID().toString();assertThrows(DataIntegrityViolationException.class,()->jdbc.update("INSERT INTO harbor_records(id,kind,project_id,parent_id,data) VALUES(?,'comment',?,?,?::jsonb)",invalid,project,version,mapper.createObjectNode().put("replyTo","not-a-uuid").toString()));
    }
}
