package com.docharbor.credentials;

import com.docharbor.core.ApiException;
import com.docharbor.core.DomainRules;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.net.URI;
import java.util.Base64;
import java.util.HashMap;
import java.util.Set;
import java.util.ArrayList;
import java.sql.SQLException;
import org.springframework.dao.DataAccessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class CredentialService {
    private final RecordRepository records;
    private final TxService tx;
    private final ObjectMapper mapper;
    private final TransactionTemplate transaction;
    private final SecretCipher cipher;

    public CredentialService(RecordRepository records, TxService tx, ObjectMapper mapper,
            PlatformTransactionManager manager, @Value("${CREDENTIAL_KEY_FILE:}") String keyFile) {
        this.records = records; this.tx = tx; this.mapper = mapper;
        this.transaction = new TransactionTemplate(manager);this.transaction.setTimeout(20);
        SecretCipher loaded = null;
        if (!keyFile.isBlank()) {
            try {
                JsonNode config = mapper.readTree(Files.readString(Path.of(keyFile)));
                HashMap<String, byte[]> keys = new HashMap<>();
                config.path("keys").fields().forEachRemaining(entry -> keys.put(entry.getKey(), Base64.getDecoder().decode(entry.getValue().asText())));
                loaded = new SecretCipher(keys, config.path("activeKey").asText());
            } catch (Exception ignored) {
                loaded = null;
            }
        }
        this.cipher = loaded;
    }

    public boolean configured() { return cipher != null; }
    private void available() { if (!configured()) throw new ApiException(503, "CREDENTIAL_KEY_UNAVAILABLE", "帳密金鑰尚未設定或無效；文件功能仍可使用。"); }

    public JsonNode save(String id, ObjectNode body, RequestContext context) {
        available();
        ObjectNode intent = body.deepCopy();
        for (String field : new String[]{"account", "password", "notes"}) {
            if (intent.has(field)) intent.put(field, cipher.intentHash(intent.path(field).asText()));
        }
        return tx.write(context, "credential.save:" + (id == null ? "new" : id), intent, () -> {
            String projectId = id == null ? Json.text(body, "projectId", 80) : records.require("credential", id).path("ownerProjectId").asText();
            writableProject(projectId);
            ObjectNode current = id == null ? Json.object() : records.lock("credential", id);
            if (id != null && !RecordRepository.isLive(current)) throw ApiException.missing();
            if (id != null) DomainRules.validateRevision(Json.revision(body), current.path("revision").asLong());
            ObjectNode metadata = current.deepCopy();
            metadata.put("name", body.has("name") ? Json.text(body, "name", 200) : Json.text(current, "name", 200));
            metadata.put("projectId", projectId);
            for (String field : new String[]{"role", "purpose", "environmentId", "ownerPersonId", "loginUrl"}) {
                if (body.has(field)) {
                    int limit = field.equals("role") ? 200 : 2000;
                    if (body.path(field).asText().length() > limit) throw ApiException.invalid("欄位過長。");
                    metadata.set(field, body.get(field));
                }
            }
            String environment = Json.nullable(metadata, "environmentId");
            if (environment != null && !environment.isBlank() && !records.require("environment", environment).path("ownerProjectId").asText().equals(projectId)) throw ApiException.invalid("環境必須屬於同一專案。");
            String owner=Json.nullable(metadata,"ownerPersonId");if(owner!=null&&!owner.isBlank()&&!owner.equals(Json.nullable(current,"ownerPersonId"))){ObjectNode person=records.lock("person",owner);if(!RecordRepository.isLive(person)||!person.path("active").asBoolean(true))throw ApiException.invalid("人員已停用。");}
            String url = metadata.path("loginUrl").asText("");
            if (!url.isBlank()) validateUrl(url);
            if (id == null) metadata.put("active", true);
            if (body.has("active")) {
                if (body.path("active").asBoolean() && !current.path("active").asBoolean(id == null)) throw ApiException.invalid("重新啟用請使用明確確認操作。");
                metadata.put("active", body.path("active").asBoolean());
            }
            String credentialId = id == null ? Json.id() : id;
            ObjectNode secret = id == null ? Json.object() : decrypt(credentialId, projectId);
            for (String field : new String[]{"account", "password", "notes"}) {
                if (body.has(field)) {
                    if (!body.get(field).isTextual() || body.path(field).asText().length() > 16000) throw ApiException.invalid("秘密欄位格式無效或過長。");
                    secret.set(field, body.get(field));
                }
            }
            SecretCipher.Sealed sealed = cipher.encrypt(credentialId, projectId, secret.toString());
            ObjectNode result = id == null ? records.insert("credential", credentialId, projectId, projectId, metadata) : records.update("credential", id, Json.revision(body), metadata);
            records.jdbc().update("INSERT INTO credential_secrets(credential_id,key_version,nonce,ciphertext) VALUES(?,?,?,?) ON CONFLICT(credential_id) DO UPDATE SET key_version=EXCLUDED.key_version,nonce=EXCLUDED.nonce,ciphertext=EXCLUDED.ciphertext", credentialId, sealed.keyVersion(), sealed.nonce(), sealed.ciphertext());
            return result;
        });
    }

    public JsonNode enable(String id, ObjectNode body, RequestContext context) {
        available();
        return tx.write(context, "credential.enable:" + id, body, () -> {
            writableProject(records.require("credential", id).path("ownerProjectId").asText());
            ObjectNode current = records.lock("credential", id);
            if(!RecordRepository.isLive(current))throw ApiException.missing();
            if (!body.path("confirm").asBoolean()) throw ApiException.invalid("請確認帳密仍有效。");
            current.put("active", true);
            return records.update("credential", id, Json.revision(body), current);
        });
    }

    public ObjectNode reveal(String id, RequestContext context) {
        available();
        // 先提交不含秘密的揭露事件；失敗時不得取得明文，也不寫入 requests 回應快取。
        ObjectNode metadata = transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            ObjectNode visible=records.get("credential",id);if(visible==null)throw ApiException.missing();if(!RecordRepository.isLive(visible)||!visible.path("active").asBoolean())throw new ApiException(409,"CREDENTIAL_DISABLED","此帳密已停用或移至回收桶。");records.lockProject(visible.path("ownerProjectId").asText());
            ObjectNode current = records.lock("credential", id);
            if (!RecordRepository.isLive(current) || !current.path("active").asBoolean()) throw new ApiException(409, "CREDENTIAL_DISABLED", "此帳密已停用或移至回收桶。");
            records.require("project", current.path("ownerProjectId").asText());
            String actorName = null;
            if (context.actorPersonId() != null) actorName = records.require("person", context.actorPersonId()).path("name").asText();
            records.jdbc().update("INSERT INTO harbor_audit(id,client_id,actor_person_id,actor_name,action,resource_id,client_ip,peer_ip) VALUES(?,?,?,?,?,?,?,?)", Json.id(), context.clientId(), context.actorPersonId(), actorName, "credential.reveal", id, context.clientIp(), context.peerIp());
            return current;
        });
        // 再次鎖定檢查狀態，避免事件提交後的停用或清除仍允許揭露。
        return transaction.execute(status -> {
            records.jdbc().execute("SET LOCAL lock_timeout='5s'");
            ObjectNode visible=records.get("credential",id);if(visible==null)throw ApiException.missing();if(!RecordRepository.isLive(visible)||!visible.path("active").asBoolean())throw new ApiException(409,"CREDENTIAL_DISABLED","此帳密已停用或移至回收桶。");records.lockProject(visible.path("ownerProjectId").asText());
            ObjectNode current = records.lock("credential", id);
            if (!RecordRepository.isLive(current) || !current.path("active").asBoolean()) throw new ApiException(409, "CREDENTIAL_DISABLED", "帳密狀態已變更。");
            return decrypt(id, metadata.path("ownerProjectId").asText());
        });
    }

    /**
     * 僅部署 CLI 呼叫；每筆獨立交易，已提交項目可於下次執行時略過。
     */
    public ObjectNode rotateKeys(int batchSize) { return rotateKeys(batchSize, null); }

    ObjectNode rotateKeys(int batchSize, String projectScope) {
        available();
        if (batchSize < 1 || batchSize > 1000) throw ApiException.invalid("輪替批次大小必須介於 1 與 1000。");
        String activeKey = cipher.activeKeyVersion();
        String where = " FROM harbor_records r JOIN credential_secrets s ON s.credential_id=r.id WHERE r.kind='credential' AND r.state IN ('active','archived','trashed') AND s.key_version<>?";
        var arguments = new ArrayList<Object>(); arguments.add(activeKey);
        if (projectScope != null) { where += " AND r.project_id=?"; arguments.add(projectScope); }
        var candidateArguments = new ArrayList<>(arguments); candidateArguments.add(batchSize);
        var candidates = records.jdbc().queryForList("SELECT r.id" + where + " ORDER BY r.project_id,r.id LIMIT ?", String.class, candidateArguments.toArray());
        int rotated = 0, skipped = 0;
        for (String id : candidates) {
            Boolean changed = null;
            for (int attempt = 0; attempt < 3; attempt++) {
            try { changed = transaction.execute(status -> {
                records.jdbc().execute("SET LOCAL lock_timeout='5s'");
                records.jdbc().execute("SET LOCAL statement_timeout='15s'");
                ObjectNode initial = records.get("credential", id);
                if (initial == null || !Set.of("active", "archived", "trashed").contains(initial.path("state").asText())) return false;
                String projectId = initial.path("ownerProjectId").asText();
                records.lock("project", projectId);
                ObjectNode current = records.lock("credential", id);
                if (!Set.of("active", "archived", "trashed").contains(current.path("state").asText())) return false;
                var rows = records.jdbc().queryForList("SELECT key_version,nonce,ciphertext FROM credential_secrets WHERE credential_id=? FOR UPDATE", id);
                if (rows.isEmpty()) throw new ApiException(503, "CREDENTIAL_UNAVAILABLE", "輪替項目缺少密文，已停止；已完成項目可安全保留。");
                var row = rows.getFirst();
                SecretCipher.Sealed previous = new SecretCipher.Sealed((String) row.get("key_version"), (String) row.get("nonce"), (String) row.get("ciphertext"));
                if (activeKey.equals(previous.keyVersion())) return false;
                SecretCipher.Sealed next;
                try { next = cipher.rotate(id, projectId, previous); }
                catch (RuntimeException failure) { throw new ApiException(503, "CREDENTIAL_ROTATION_FAILED", "舊金鑰缺漏或密文完整性驗證失敗；已停止，可修正金鑰後重跑。"); }
                records.update("credential", id, current.path("revision").asLong(), current);
                int updated = records.jdbc().update("UPDATE credential_secrets SET key_version=?,nonce=?,ciphertext=? WHERE credential_id=? AND key_version=? AND nonce=? AND ciphertext=?", next.keyVersion(), next.nonce(), next.ciphertext(), id, previous.keyVersion(), previous.nonce(), previous.ciphertext());
                if (updated != 1) throw ApiException.conflict();
                records.jdbc().update("INSERT INTO harbor_audit(id,client_id,action,resource_id) VALUES(?,?,?,?)", Json.id(), "deployment-key-rotation", "credential.rotate-key:" + previous.keyVersion() + ":" + next.keyVersion(), id);
                return true;
            }); break;
            } catch (ApiException failure) {
                if (!failure.code().equals("REVISION_CONFLICT") || attempt == 2) throw failure;
                pauseRotationRetry(attempt);
            } catch (DataAccessException failure) {
                if (!rotationRetryable(failure) || attempt == 2) throw failure;
                pauseRotationRetry(attempt);
            }
            }
            if (Boolean.TRUE.equals(changed)) rotated++; else skipped++;
        }
        Long remaining = records.jdbc().queryForObject("SELECT count(*)" + where, Long.class, arguments.toArray());
        return Json.object().put("activeKey", activeKey).put("rotated", rotated).put("skipped", skipped).put("remaining", remaining == null ? 0 : remaining);
    }

    private boolean rotationRetryable(DataAccessException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && ("40001".equals(sql.getSQLState()) || "40P01".equals(sql.getSQLState()))) return true;
        }
        return false;
    }

    private void pauseRotationRetry(int attempt) {
        try { Thread.sleep(25L * (attempt + 1)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new ApiException(503, "ROTATION_INTERRUPTED", "輪替已中斷，可安全重跑。"); }
    }

    private ObjectNode decrypt(String id, String projectId) {
        var rows = records.jdbc().queryForList("SELECT key_version,nonce,ciphertext FROM credential_secrets WHERE credential_id=?", id);
        if (rows.isEmpty()) throw new ApiException(503, "CREDENTIAL_UNAVAILABLE", "找不到帳密資料。");
        var row = rows.getFirst();
        try {
            return (ObjectNode) mapper.readTree(cipher.decrypt(id, projectId, new SecretCipher.Sealed((String)row.get("key_version"), (String)row.get("nonce"), (String)row.get("ciphertext"))));
        } catch (Exception ignored) { throw new ApiException(503, "CREDENTIAL_UNAVAILABLE", "帳密金鑰或完整性驗證失敗。"); }
    }

    private void writableProject(String id) {
        ObjectNode project = records.lock("project", id);
        if (!project.path("state").asText().equals("active")) throw new ApiException(409, "PROJECT_READ_ONLY", "專案已封存或回收。");
    }

    public static void validateUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (!Set.of("http", "https").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) throw new IllegalArgumentException();
        } catch (Exception e) { throw ApiException.invalid("網址只接受不含帳密的 HTTP 或 HTTPS。"); }
    }
}
