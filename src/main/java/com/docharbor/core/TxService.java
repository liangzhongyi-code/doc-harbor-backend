package com.docharbor.core;

import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.function.Supplier;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class TxService {
    private final JdbcTemplate jdbc;private final RecordRepository records;private final ObjectMapper mapper;private final TransactionTemplate transaction;
    public TxService(JdbcTemplate jdbc,RecordRepository records,ObjectMapper mapper,PlatformTransactionManager manager) {this.jdbc=jdbc;this.records=records;this.mapper=mapper;transaction=new TransactionTemplate(manager);transaction.setTimeout(20);}
    public JsonNode replay(RequestContext context,String action,JsonNode body){
        String canonical=DomainRules.canonical(Json.object().put("action",action).put("actor",context.actorPersonId()).set("body",body));
        return replay(context,sha256(canonical.getBytes(StandardCharsets.UTF_8)));
    }
    private JsonNode replay(RequestContext context,String hash){
        var previous=jdbc.queryForList("SELECT payload_hash,response::text FROM harbor_requests WHERE client_id=? AND request_key=?",context.clientId(),context.idempotencyKey());
        if(previous.isEmpty())return null;
        var saved=previous.getFirst();if(!Objects.equals(hash,saved.get("payload_hash")))throw new ApiException(409,"IDEMPOTENCY_CONFLICT","此請求識別碼已用於不同內容。");
        try{JsonNode response=mapper.readTree((String)saved.get("response"));TaskRetirement.requireAvailable(response);return TaskRetirement.publicData(response);}catch(ApiException failure){throw failure;}catch(Exception failure){throw new IllegalStateException(failure);}
    }
    public JsonNode write(RequestContext context,String action,JsonNode body,Supplier<? extends JsonNode> operation) {
        String canonical=DomainRules.canonical(Json.object().put("action",action).put("actor",context.actorPersonId()).set("body",body));String hash=sha256(canonical.getBytes(StandardCharsets.UTF_8));
        for(int attempt=0;;attempt++){
        try{return transaction.execute(status->{
            jdbc.execute("SET LOCAL lock_timeout='5s'");
            jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",context.clientId()+":"+context.idempotencyKey());
            JsonNode replayed=replay(context,hash);if(replayed!=null)return replayed;
            String actorName=null;if(context.actorPersonId()!=null){var person=records.get("person",context.actorPersonId());if(person==null||!RecordRepository.isLive(person)||!person.path("active").asBoolean(true))throw ApiException.invalid("自選人員已停用。");actorName=person.path("name").asText();}
            JsonNode response=TaskRetirement.publicData(operation.get());
            jdbc.update("INSERT INTO harbor_audit(id,client_id,actor_person_id,actor_name,action,resource_id,client_ip,peer_ip) VALUES(?,?,?,?,?,?,?,?)",Json.id(),context.clientId(),context.actorPersonId(),actorName,action,response.path("id").asText(null),context.clientIp(),context.peerIp());
            jdbc.update("INSERT INTO harbor_requests(client_id,request_key,action,payload_hash,response) VALUES(?,?,?,?,?::jsonb)",context.clientId(),context.idempotencyKey(),action,hash,response.toString());return response;
        });}catch(DataAccessException failure){boolean retryable=false;Throwable cause=failure;while(cause!=null){if(cause instanceof SQLException sql && ("40001".equals(sql.getSQLState())||"40P01".equals(sql.getSQLState())))retryable=true;cause=cause.getCause();}if(!retryable||attempt>=2)throw failure;try{Thread.sleep(25L*(attempt+1));}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw failure;}}
        }
    }
    public static String sha256(byte[] bytes) {try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException(e);}}
}
