package com.docharbor.credentials;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresCredentialRotationTest {
    @Autowired RecordRepository records;
    @Autowired TxService tx;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper mapper;
    @Autowired PlatformTransactionManager manager;
    @TempDir Path temporary;
    private final byte[] oldKey=new byte[32];
    private byte[] newKey(){byte[] key=new byte[32];key[0]=42;return key;}
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();JsonNode config=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->config.path("url").asText());registry.add("spring.datasource.username",()->config.path("username").asText());registry.add("spring.datasource.password",()->config.path("password").asText());registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());
    }
    private CredentialService service(boolean next,boolean oldAvailable)throws Exception{
        ObjectNode config=Json.object().put("activeKey",next?"rotation-v2":"rotation-v1");ObjectNode keys=config.putObject("keys");if(oldAvailable)keys.put("rotation-v1",Base64.getEncoder().encodeToString(oldKey));if(next)keys.put("rotation-v2",Base64.getEncoder().encodeToString(newKey()));Path file=temporary.resolve(UUID.randomUUID()+".json");Files.writeString(file,config.toString());return new CredentialService(records,tx,mapper,manager,file.toString());
    }
    private RequestContext context(){return new RequestContext(UUID.randomUUID().toString(),UUID.randomUUID().toString(),null);}
    private String project(){String id=UUID.randomUUID().toString();new TransactionTemplate(manager).execute(status->records.insert("project",id,id,null,Json.object().put("name","輪替驗證")));return id;}
    private ObjectNode credential(CredentialService service,String project,String secret){return (ObjectNode)service.save(null,Json.object().put("projectId",project).put("name","輪替帳密").put("password",secret),context());}
    private SecretCipher.Sealed sealed(String id){var row=jdbc.queryForList("SELECT key_version,nonce,ciphertext FROM credential_secrets WHERE credential_id=?",id).getFirst();return new SecretCipher.Sealed((String)row.get("key_version"),(String)row.get("nonce"),(String)row.get("ciphertext"));}
    @Test void S03_rotationResumesPreservesTrashAndDisabledAndSkipsCompleted()throws Exception{
        String project=project();CredentialService old=service(false,true),next=service(true,true);String first=credential(old,project,"first-secret").path("id").asText(),second=credential(old,project,"second-secret").path("id").asText();String nonce1=sealed(first).nonce(),nonce2=sealed(second).nonce();
        new TransactionTemplate(manager).execute(status->{ObjectNode one=records.lock("credential",first);one.put("active",false);records.update("credential",first,1,one);ObjectNode two=records.lock("credential",second);two.put("state","trashed").put("active",false);records.update("credential",second,1,two);ObjectNode parent=records.lock("project",project);parent.put("state","archived");records.update("project",project,1,parent);return null;});
        ObjectNode batch=next.rotateKeys(1,project);assertEquals(1,batch.path("rotated").asInt());assertEquals(1,batch.path("remaining").asInt());assertEquals(1,next.rotateKeys(1,project).path("rotated").asInt());assertEquals(0,next.rotateKeys(1,project).path("rotated").asInt());
        assertEquals("trashed",records.get("credential",second).path("state").asText());assertFalse(records.get("credential",first).path("active").asBoolean());assertEquals(3,records.get("credential",first).path("revision").asLong());assertEquals(3,records.get("credential",second).path("revision").asLong());assertNotEquals(nonce1,sealed(first).nonce());assertNotEquals(nonce2,sealed(second).nonce());SecretCipher cipher=new SecretCipher(Map.of("rotation-v1",oldKey,"rotation-v2",newKey()),"rotation-v2");assertEquals("second-secret",mapper.readTree(cipher.decrypt(second,project,sealed(second))).path("password").asText());assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_audit WHERE resource_id IN (?,?) AND action LIKE 'credential.rotate-key:%'",Integer.class,first,second));
    }
    @Test void S03_missingOldKeyFailsWithoutUpdatingRevisionCiphertextOrAudit()throws Exception{
        String project=project();String id=credential(service(false,true),project,"retained-secret").path("id").asText();SecretCipher.Sealed before=sealed(id);CredentialService incomplete=service(true,false);assertThrows(ApiException.class,()->incomplete.rotateKeys(10,project));assertEquals(before,sealed(id));assertEquals(1,records.get("credential",id).path("revision").asLong());assertEquals(0,jdbc.queryForObject("SELECT count(*) FROM harbor_audit WHERE resource_id=? AND action LIKE 'credential.rotate-key:%'",Integer.class,id));
    }
    @Test void S03_rotationWaitsForConcurrentWriterThenReencryptsNewestValue()throws Exception{
        String project=project();CredentialService old=service(false,true),next=service(true,true);String id=credential(old,project,"old-secret").path("id").asText();CountDownLatch saved=new CountDownLatch(1),commit=new CountDownLatch(1),rotationStarted=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var writer=pool.submit(()->new TransactionTemplate(manager).execute(status->{records.lock("project",project);old.save(id,Json.object().put("revision",1).put("password","concurrent-new-secret"),context());saved.countDown();try{if(!commit.await(10,TimeUnit.SECONDS))throw new IllegalStateException("提交等待逾時。");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return true;}));
            assertTrue(saved.await(10,TimeUnit.SECONDS));var rotation=pool.submit(()->{rotationStarted.countDown();return next.rotateKeys(1,project);});assertTrue(rotationStarted.await(10,TimeUnit.SECONDS));commit.countDown();assertTrue(writer.get(10,TimeUnit.SECONDS));assertEquals(1,rotation.get(10,TimeUnit.SECONDS).path("rotated").asInt());
        }
        SecretCipher cipher=new SecretCipher(Map.of("rotation-v1",oldKey,"rotation-v2",newKey()),"rotation-v2");assertEquals("concurrent-new-secret",mapper.readTree(cipher.decrypt(id,project,sealed(id))).path("password").asText());assertEquals(3,records.get("credential",id).path("revision").asLong());
    }
}
