package com.docharbor.backup;

import com.docharbor.config.HarborProperties;
import com.docharbor.content.ContentService;
import com.docharbor.content.ImageService;
import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 匯入一律建立新 ID；先完整校驗與準備原件，再以單一交易公開文件圖。
 */
@Service
public class ProjectBackupService {
    private static final Map<String,String> KINDS=Map.of("requirements","requirement","documents","document","versions","version","comments","comment","links","link","attachments","attachment");
    private static final List<String> TABLES=List.of("requirements","documents","versions","comments","links","attachments");
    private static final List<String> EXCLUDED=List.of("credential","person","task","report","environment","release","duty","delegation","issue","ai-review","api-workspace","manual-library","manual-node","audit","trash");
    private static final Map<String,List<String>> FIELDS=Map.of(
        "project",List.of("name","description"),"requirement",List.of("projectId","title","description"),
        "document",List.of("projectId","requirementId","title","type","scope","sourceScope","latestVersionId"),
        "version",List.of("documentId","title","type","status","sourceFormat","sourceSchemaVersion","baseLatestVersionId","number","originalFilename","summary","hash","bytes","sourceAttachmentMap","publishedAt","defaultMode"),
        "comment",List.of("versionId","body","quote","replyTo","resolved","decision","authorName"),
        "link",List.of("projectId","requirementId","name","url","description","sort"),
        "attachment",List.of("mime","filename","hash","bytes","width","height"));
    private final RecordRepository records;private final PrivateObjectStore objects;private final ContentService content;private final ImageService images;private final ObjectMapper mapper;private final HarborProperties config;private final BackupLimits limits;private final TxService tx;private final TransactionTemplate snapshot;
    public ProjectBackupService(RecordRepository records,PrivateObjectStore objects,ContentService content,ImageService images,ObjectMapper mapper,HarborProperties config,BackupLimits limits,TxService tx,PlatformTransactionManager manager){
        this.records=records;this.objects=objects;this.content=content;this.images=images;this.mapper=mapper;this.config=config;this.limits=limits;this.tx=tx;
        snapshot=new TransactionTemplate(manager);snapshot.setReadOnly(true);snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);snapshot.setTimeout(20);
    }
    public ObjectNode configuration(){ObjectNode out=Json.object().put("maxBytes",limits.maxBytes()).put("maxOriginalBytes",limits.maxOriginalBytes()).put("maxEntries",limits.maxEntries());out.set("excludedKinds",mapper.valueToTree(EXCLUDED));return out;}
    public ObjectNode exportProject(String id){
        ObjectNode manifest=snapshot.execute(status->snapshot(id));long[] total={0};
        var originals=manifest.putArray("originals");var files=manifest.putArray("attachmentFiles");
        for(String table:List.of("versions","attachments"))for(JsonNode row:manifest.path(table)){
            ObjectNode current=records.get(KINDS.get(table),row.path("id").asText());
            if(current==null||!RecordRepository.isLive(current)||!id.equals(Json.nullable(current,"ownerProjectId")))throw incomplete();
            byte[] bytes;
            try(InputStream source=objects.read(current.path("storageKey").asText())){bytes=source.readNBytes((int)Math.min(limits.maxOriginalBytes(),Integer.MAX_VALUE-1)+1);}catch(IOException|RuntimeException failure){throw incomplete();}
            total[0]+=bytes.length;if(total[0]>limits.maxOriginalBytes())throw tooLarge();
            if(!TxService.sha256(bytes).equals(row.path("hash").asText()))throw incomplete();
            ObjectNode file=Json.object().put(table.equals("versions")?"versionId":"attachmentId",row.path("id").asText()).put("hash",row.path("hash").asText()).put("base64",Base64.getEncoder().encodeToString(bytes));
            if(table.equals("versions"))originals.add(file);else files.add(file);
        }
        manifest.put("manifestHash",hash(manifest));BackupJsonSize.requireWithin(mapper,manifest,limits.maxBytes());return manifest;
    }
    private ObjectNode snapshot(String id){
        ObjectNode project=records.require("project",id);ObjectNode out=Json.object().put("schemaVersion",2).put("backupKind","docharbor-project-documents").put("exportedAt",Json.now());out.set("project",portable(project));out.set("excludedKinds",mapper.valueToTree(EXCLUDED));
        Map<String,List<ObjectNode>> rows=new HashMap<>();TABLES.forEach(table->rows.put(table,new ArrayList<>()));
        var all=records.jdbc().query("SELECT * FROM harbor_records r WHERE project_id=? AND state IN ('active','archived') AND kind IN ('requirement','document','version','comment','link','attachment') AND (kind<>'comment' OR coalesce(data->>'scope','version')='version') AND (kind<>'attachment' OR EXISTS (SELECT 1 FROM attachment_refs ar JOIN harbor_records v ON v.id=ar.owner_id WHERE ar.attachment_id=r.id AND v.kind='version' AND v.state IN ('active','archived'))) ORDER BY created_at,id LIMIT ?",(rs,index)->{
            ObjectNode row;try{row=(ObjectNode)mapper.readTree(rs.getString("data"));}catch(IOException failure){throw new IllegalStateException(failure);}
            return row.put("id",rs.getString("id")).put("kind",rs.getString("kind")).put("state",rs.getString("state")).put("createdAt",rs.getTimestamp("created_at").toInstant().toString()).put("updatedAt",rs.getTimestamp("updated_at").toInstant().toString());
        },id,limits.maxEntries()+1);
        if(all.size()+1>limits.maxEntries())throw tooLarge();
        Set<String> documentIds=new HashSet<>(),versionIds=new HashSet<>(),attachmentIds=new HashSet<>();
        for(ObjectNode row:all)if(row.path("kind").asText().equals("document"))documentIds.add(row.path("id").asText());
        for(ObjectNode row:all)if(row.path("kind").asText().equals("version")&&documentIds.contains(row.path("documentId").asText())){versionIds.add(row.path("id").asText());row.path("sourceAttachmentMap").forEach(value->attachmentIds.add(value.asText()));}
        for(ObjectNode row:all){String kind=row.path("kind").asText();if(kind.equals("comment")&&(!versionIds.contains(row.path("versionId").asText())||row.path("scope").asText().equals("task")))continue;if(kind.equals("attachment")&&(!attachmentIds.contains(row.path("id").asText())||row.hasNonNull("ownerId")))continue;
            for(String table:TABLES)if(KINDS.get(table).equals(kind))rows.get(table).add(portable(row));
        }
        TABLES.forEach(table->out.set(table,mapper.valueToTree(rows.get(table))));return out;
    }
    private ObjectNode portable(ObjectNode row){String kind=row.path("kind").asText();ObjectNode out=Json.object().put("id",row.path("id").asText()).put("state",row.path("state").asText("active"));for(String key:FIELDS.get(kind))if(row.has(key))out.set(key,row.get(key));for(String key:List.of("createdAt","updatedAt"))if(row.hasNonNull(key))out.set(key,row.get(key));return out;}

    public JsonNode importBackup(ObjectNode input,RequestContext context){
        JsonNode value=input.has("manifest")?input.get("manifest"):input;if(!(value instanceof ObjectNode raw))throw invalid("備份結構不完整。");ObjectNode manifest=Json.object().setAll(raw);checkComplexity(manifest,0,new int[]{0});
        String expected=Json.text(manifest,"manifestHash",64);manifest.remove("manifestHash");if(!expected.matches("[a-f0-9]{64}")||(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),hash(manifest).getBytes(StandardCharsets.UTF_8))&&!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),BackupCanonicalJson.legacyJavaSha256(manifest).getBytes(StandardCharsets.UTF_8))))throw invalid("備份清單校驗失敗。");
        ObjectNode identity=Json.object().put("manifestHash",expected);JsonNode replayed=tx.replay(context,"project-backup:import",identity);if(replayed!=null)return replayed;
        int schema=manifest.path("schemaVersion").asInt(-1);if(!manifest.path("schemaVersion").isIntegralNumber()||!Set.of(1,2).contains(schema))throw invalid("不支援此備份版本。");if(schema==2&&!manifest.path("backupKind").asText().equals("docharbor-project-documents"))throw invalid("不支援此備份種類。");
        if(!(manifest.get("project") instanceof ObjectNode project))throw invalid("缺少專案。");Map<String,Map<String,ObjectNode>> graph=new LinkedHashMap<>();Set<String> ids=new HashSet<>();String oldProject=identity(project,ids);Json.text(project,"name",150);optional(project,"description",5000);state(project);
        int count=1;for(String table:TABLES){Map<String,ObjectNode> entries=new LinkedHashMap<>();JsonNode array=manifest.path(table);if(table.equals("attachments")&&schema==1&&array.isMissingNode()){graph.put(table,entries);continue;}if(!array.isArray())throw invalid("缺少備份集合："+table);for(JsonNode item:array){if(++count>limits.maxEntries())throw tooLarge();if(!(item instanceof ObjectNode row))throw invalid("備份資料列無效。");String id=identity(row,ids);state(row);entries.put(id,row);}graph.put(table,entries);}
        validateGraph(graph,oldProject,schema);Map<String,String> idMap=new LinkedHashMap<>();ids.forEach(id->idMap.put(id,Json.id()));
        Map<String,byte[]> originals=decodeFiles(manifest.path("originals"),"versionId",graph.get("versions"),new long[]{0},config.maxDocumentBytes());
        long originalTotal=originals.values().stream().mapToLong(bytes->bytes.length).sum();Map<String,byte[]> attachmentFiles=decodeFiles(schema==1?mapper.createArrayNode():manifest.path("attachmentFiles"),"attachmentId",graph.get("attachments"),new long[]{originalTotal},config.maxAttachmentBytes());
        Map<String,ObjectNode> prepared=new HashMap<>();
        for(var entry:graph.get("attachments").entrySet()){
            ObjectNode row=entry.getValue();byte[] bytes=attachmentFiles.get(entry.getKey());String mime=Json.text(row,"mime",64);ImageService.ProcessedImage image=images.process(bytes,mime,row.path("filename").asText("image.png"),true);
            // 還原保留已校驗的壓縮位元組，避免 JPEG 每次還原均再次有損編碼。
            PrivateObjectStore.StoredObject stored=store(bytes,config.maxAttachmentBytes());String filename=mime.equals("image/webp")?image.filename().replaceAll("\\.png$",".webp"):image.filename();prepared.put(entry.getKey(),Json.object().put("storageKey",stored.key()).put("hash",stored.hash()).put("bytes",stored.bytes()).put("mime",mime).put("filename",filename).put("width",image.width()).put("height",image.height()));
        }
        for(var entry:graph.get("versions").entrySet()){
            ObjectNode row=entry.getValue();String format=schema==1?"html":row.path("sourceFormat").asText();Map<String,String> map=remapAttachments(row,idMap);
            PrivateObjectStore.StoredObject stored=store(originals.get(entry.getKey()),config.maxDocumentBytes());ObjectNode analysis=content.analyze(format,objects.resolve(stored.key()),map);PrivateObjectStore.StoredObject derived=store(analysis.toString().getBytes(StandardCharsets.UTF_8),config.maxDocumentBytes()*4);
            ObjectNode metadata=Json.object().put("storageKey",stored.key()).put("analysisKey",derived.key()).put("bytes",stored.bytes()).put("hash",stored.hash()).put("sourceFormat",format).put("sourceSchemaVersion",format.equals("richtext")?1:0).put("complete",analysis.path("complete").asBoolean());metadata.set("warnings",analysis.path("warnings"));metadata.set("sourceAttachmentMap",mapper.valueToTree(map));prepared.put(entry.getKey(),metadata);
        }
        return tx.write(context,"project-backup:import",identity,()->{
            String newProject=idMap.get(oldProject);ObjectNode root=clean("project",project).put("actorVerified",false);records.insert("project",newProject,newProject,null,root);dates(newProject,project);
            for(String table:List.of("requirements","attachments","documents","versions","comments","links")){
                var entries=new ArrayList<>(graph.get(table).values());if(table.equals("comments"))entries.sort(Comparator.comparingInt(row->replyDepth(row,graph.get("comments"))));
                for(ObjectNode source:entries){String oldId=source.path("id").asText(),id=idMap.get(oldId),kind=KINDS.get(table);ObjectNode data=clean(kind,source);String parent=newProject;data.put("actorVerified",false).putNull("actorPersonId");
                    switch(table){
                        case "requirements"->data.put("projectId",newProject);
                        case "attachments"->data.setAll(prepared.get(oldId));
                        case "documents"->{String requirement=Json.nullable(source,"requirementId");parent=requirement==null?newProject:idMap.get(requirement);if(schema==1)data.put("sourceScope",source.path("scope").asText());data.put("scope",requirement==null?"project":"requirement").put("projectId",requirement==null?newProject:null).put("requirementId",requirement==null?null:parent).put("latestVersionId",remap(idMap,Json.nullable(source,"latestVersionId")));}
                        case "versions"->{parent=idMap.get(source.path("documentId").asText());data.put("documentId",parent);ObjectNode document=graph.get("documents").get(source.path("documentId").asText());if(!data.hasNonNull("title"))data.put("title",document.path("title").asText());if(!data.hasNonNull("type"))data.put("type",document.path("type").asText());data.setAll(prepared.get(oldId));data.put("baseLatestVersionId",remap(idMap,baseVersion(source,graph.get("versions"))));if(!data.path("status").asText().equals("published"))data.remove("number");}
                        case "comments"->{parent=idMap.get(source.path("versionId").asText());data.put("versionId",parent).put("scope","version").put("replyTo",remap(idMap,Json.nullable(source,"replyTo")));}
                        case "links"->{String requirement=Json.nullable(source,"requirementId");parent=requirement==null?newProject:idMap.get(requirement);data.put("projectId",requirement==null?newProject:null).put("requirementId",requirement==null?null:parent);}
                        default->throw invalid("未知備份集合。");
                    }
                    records.insert(kind,id,newProject,parent,data);dates(id,source);
                    if(table.equals("versions"))for(String attachment:remapAttachments(source,idMap).values())records.jdbc().update("INSERT INTO attachment_refs(id,attachment_id,owner_id) VALUES(?,?,?) ON CONFLICT(attachment_id,owner_id) DO NOTHING",Json.id(),attachment,id);
                }
            }
            ObjectNode result=Json.object().put("id",newProject).put("projectId",newProject).put("actorVerified",false);result.set("idMap",mapper.valueToTree(idMap));ObjectNode counts=result.putObject("counts");graph.forEach((table,entries)->counts.put(table,entries.size()));result.set("excludedKinds",mapper.valueToTree(EXCLUDED));return result;
        });
    }
    private void validateGraph(Map<String,Map<String,ObjectNode>> graph,String project,int schema){
        Set<String> numbers=new HashSet<>();
        for(ObjectNode row:graph.get("requirements").values()){if(!project.equals(Json.text(row,"projectId",128)))throw invalid("需求跨專案。");Json.text(row,"title",200);optional(row,"description",5000);}
        for(ObjectNode row:graph.get("documents").values()){
            Json.text(row,"title",200);Json.text(row,"type",100);String requirement=Json.nullable(row,"requirementId"),direct=Json.nullable(row,"projectId");if(requirement!=null){if(direct!=null||!graph.get("requirements").containsKey(requirement))throw invalid("文件父層無效。");}else if(schema==1||!project.equals(direct))throw invalid("文件父層無效。");
            if(schema==2&&!row.path("scope").asText().equals(requirement==null?"project":"requirement"))throw invalid("文件範圍與父層不符。");
            String latest=Json.nullable(row,"latestVersionId");if(latest!=null){ObjectNode version=graph.get("versions").get(latest);if(version==null||!row.path("id").asText().equals(Json.nullable(version,"documentId"))||!version.path("status").asText().equals("published"))throw invalid("文件最新版指標無效。");}
        }
        for(ObjectNode row:graph.get("versions").values()){
            String document=Json.text(row,"documentId",128);if(!graph.get("documents").containsKey(document))throw invalid("版本缺少文件。");String status=Json.text(row,"status",32);if(!Set.of("published","draft","failed").contains(status))throw invalid("版本狀態無效。");
            if(status.equals("published")&&(!row.path("number").isIntegralNumber()||row.path("number").asLong()<1||!row.path("number").canConvertToInt()||!numbers.add(document+":"+row.path("number").asText())))throw invalid("發布版本號重複或無效。");
            Json.text(row,"originalFilename",512);optional(row,"summary",32000);optional(row,"title",300);optional(row,"type",100);String format=schema==1?"html":Json.text(row,"sourceFormat",32);if(!Set.of("html","text","markdown","richtext").contains(format))throw invalid("原件格式無效。");
            if(schema==2&&(!row.path("sourceSchemaVersion").isIntegralNumber()||row.path("sourceSchemaVersion").asInt(-1)!=(format.equals("richtext")?1:0)))throw invalid("原件 schema 版本無效。");
            String base=Json.nullable(row,"baseLatestVersionId");if(base!=null){ObjectNode target=graph.get("versions").get(base);if(target==null||!document.equals(Json.nullable(target,"documentId"))||!target.path("status").asText().equals("published"))throw invalid("版本基準無效。");}
            JsonNode map=row.path("sourceAttachmentMap");if(!map.isMissingNode()&&!map.isObject())throw invalid("附件對應格式無效。");map.fields().forEachRemaining(entry->{if(!entry.getValue().isTextual()||!entry.getKey().matches("[A-Za-z0-9_-]{1,128}")||!graph.get("attachments").containsKey(entry.getValue().asText()))throw invalid("附件對應缺漏。");});
        }
        for(ObjectNode row:graph.get("comments").values()){if(!graph.get("versions").containsKey(Json.text(row,"versionId",128)))throw invalid("留言缺少版本。");Json.text(row,"body",10000);optional(row,"quote",10000);optional(row,"authorName",512);replyDepth(row,graph.get("comments"));for(String flag:List.of("resolved","decision"))if(row.has(flag)&&!row.path(flag).isBoolean())throw invalid("留言狀態無效。");}
        for(ObjectNode row:graph.get("links").values()){String requirement=Json.nullable(row,"requirementId"),direct=Json.nullable(row,"projectId");if(requirement!=null){if(direct!=null||!graph.get("requirements").containsKey(requirement))throw invalid("連結父層無效。");}else if(!project.equals(direct))throw invalid("連結父層無效。");Json.text(row,"name",150);optional(row,"description",2000);String raw=Json.text(row,"url",2048);try{URI uri=URI.create(raw);if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null||raw.chars().anyMatch(c->c<33||c==127))throw new IllegalArgumentException();}catch(RuntimeException failure){throw invalid("連結必須為不含帳密的 HTTPS。");}}
    }
    private Map<String,byte[]> decodeFiles(JsonNode files,String field,Map<String,ObjectNode> expected,long[] total,long perFile){
        if(!files.isArray()||files.size()!=expected.size())throw invalid("原件數量不符。");Map<String,byte[]> result=new HashMap<>();
        for(JsonNode file:files){String id=Json.text(file,field,128);ObjectNode row=expected.get(id);if(row==null||result.containsKey(id))throw invalid("原件重複或缺漏。");if(!file.path("base64").isTextual())throw invalid("原件 Base64 無效。");String encoded=file.path("base64").asText();if(encoded.length()>((perFile+2)/3)*4+4)throw tooLarge();byte[] bytes;try{bytes=Base64.getDecoder().decode(encoded);}catch(IllegalArgumentException failure){throw invalid("原件 Base64 無效。");}total[0]+=bytes.length;if(bytes.length>perFile||total[0]>limits.maxOriginalBytes())throw tooLarge();String hash=TxService.sha256(bytes);if(!hash.equals(Json.text(file,"hash",64))||!hash.equals(Json.text(row,"hash",64)))throw invalid("原件校驗失敗。");result.put(id,bytes);
        }return result;
    }
    private ObjectNode clean(String kind,ObjectNode source){ObjectNode out=Json.object().put("state",source.path("state").asText(source.hasNonNull("archivedAt")?"archived":"active"));for(String field:FIELDS.get(kind))if(source.has(field))out.set(field,source.get(field));return out;}
    private String identity(ObjectNode row,Set<String> ids){String id=Json.text(row,"id",128);if(!ids.add(id))throw invalid("識別碼重複。");return id;}
    private void state(ObjectNode row){if(row.has("state")&&(!row.path("state").isTextual()||!Set.of("active","archived").contains(row.path("state").asText())))throw invalid("備份不可包含回收或清除狀態。");for(String field:List.of("createdAt","updatedAt","publishedAt","archivedAt"))if(row.hasNonNull(field))try{Instant.parse(Json.text(row,field,64));}catch(RuntimeException failure){throw invalid("日期格式無效。");}}
    private void optional(ObjectNode row,String key,int limit){if(row.hasNonNull(key)&&(!row.path(key).isTextual()||row.path(key).asText().length()>limit))throw invalid("欄位過長或無效："+key);}
    private void dates(String id,ObjectNode row){records.jdbc().update("UPDATE harbor_records SET created_at=coalesce(?::timestamptz,created_at),updated_at=coalesce(?::timestamptz,?::timestamptz,updated_at) WHERE id=?",Json.nullable(row,"createdAt"),Json.nullable(row,"updatedAt"),Json.nullable(row,"createdAt"),id);}
    private Map<String,String> remapAttachments(ObjectNode row,Map<String,String> ids){Map<String,String> out=new LinkedHashMap<>();row.path("sourceAttachmentMap").fields().forEachRemaining(entry->out.put(entry.getKey(),ids.get(entry.getValue().asText())));return out;}
    private String remap(Map<String,String> ids,String id){return id==null?null:ids.get(id);}
    private int replyDepth(ObjectNode row,Map<String,ObjectNode> comments){String reply=Json.nullable(row,"replyTo");Set<String> seen=new HashSet<>();seen.add(row.path("id").asText());int depth=0;while(reply!=null){ObjectNode parent=comments.get(reply);if(parent==null||!row.path("versionId").equals(parent.path("versionId"))||!seen.add(reply)||++depth>100)throw invalid("留言回覆關聯無效。");reply=Json.nullable(parent,"replyTo");}return depth;}
    private String baseVersion(ObjectNode version,Map<String,ObjectNode> versions){if(version.has("baseLatestVersionId"))return Json.nullable(version,"baseLatestVersionId");if(!version.path("status").asText().equals("published"))return versions.values().stream().filter(candidate->candidate.path("documentId").equals(version.path("documentId"))&&candidate.path("status").asText().equals("published")&&candidate.path("number").asInt()<version.path("number").asInt(Integer.MAX_VALUE)).max(Comparator.comparingInt(row->row.path("number").asInt())).map(row->row.path("id").asText()).orElse(null);return null;}
    private PrivateObjectStore.StoredObject store(byte[] bytes,long limit){PrivateObjectStore.StoredObject stored=objects.put(new ByteArrayInputStream(bytes),limit);records.jdbc().update("INSERT INTO cleanup_jobs(id,object_keys) VALUES(?,?::jsonb)",Json.id(),mapper.createArrayNode().add(stored.key()).toString());return stored;}
    private String hash(ObjectNode value){return BackupCanonicalJson.sha256(value);}
    private void checkComplexity(JsonNode node,int depth,int[] count){if(depth>24||++count[0]>(long)limits.maxEntries()*128)throw tooLarge();if(node.isContainerNode())node.forEach(child->checkComplexity(child,depth+1,count));}
    private ApiException invalid(String message){return new ApiException(422,"BACKUP_INVALID",message);}
    private ApiException tooLarge(){return new ApiException(413,"BACKUP_TOO_LARGE","專案文件備份超出配置，請調整容量或縮小專案。");}
    private ApiException incomplete(){return new ApiException(503,"INCOMPLETE_BACKUP","原件缺漏、已變更或暫時不可讀，請重試並核對儲存狀態。");}
}
