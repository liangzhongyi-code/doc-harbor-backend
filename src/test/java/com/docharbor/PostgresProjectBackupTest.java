package com.docharbor;

import com.docharbor.core.DomainRules;
import com.docharbor.core.TxService;
import com.docharbor.core.RequestContext;
import com.docharbor.backup.ProjectBackupService;
import com.docharbor.config.UploadAdmissionFilter;
import com.docharbor.storage.PrivateObjectStore;
import com.docharbor.storage.StorageException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.HashMap;
import java.math.BigDecimal;
import java.net.URI;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfSystemProperty(named="postgresIt",matches="true")
class PostgresProjectBackupTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired ProjectBackupService backups;
    @Autowired UploadAdmissionFilter admission;
    @MockitoSpyBean PrivateObjectStore objects;
    private String csrf;
    private final String client=UUID.randomUUID().toString();
    @DynamicPropertySource static void settings(DynamicPropertyRegistry registry)throws Exception{
        Path root=Path.of(".").toAbsolutePath().normalize();JsonNode db=new ObjectMapper().readTree(Files.readString(root.resolve("work/postgres-test.json")));
        registry.add("spring.datasource.url",()->db.path("url").asText());registry.add("spring.datasource.username",()->db.path("username").asText());registry.add("spring.datasource.password",()->db.path("password").asText());
        registry.add("harbor.objects-path",()->root.resolve("work/test-objects").toString());registry.add("CREDENTIAL_KEY_FILE",()->root.resolve("deploy/secrets/credential-key.json").toString());
    }
    @BeforeEach void start()throws Exception{csrf=json(mvc.perform(get("/api/me").header("Host","localhost:5180")).andReturn()).path("csrfToken").asText();}
    private ObjectNode body(){return mapper.createObjectNode();}
    private JsonNode json(MvcResult result)throws Exception{return mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));}
    private MvcResult postTo(String path,JsonNode value,String key)throws Exception{return mvc.perform(post("/api"+path).header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).header("X-Client-Id",client).header("Idempotency-Key",key).contentType("application/json").content(value.toString())).andReturn();}
    private JsonNode ok(String path,JsonNode value)throws Exception{MvcResult result=postTo(path,value,UUID.randomUUID().toString());assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private JsonNode read(String path)throws Exception{MvcResult result=mvc.perform(get("/api"+path).header("Host","localhost:5180")).andReturn();assertEquals(200,result.getResponse().getStatus(),result.getResponse().getContentAsString());return json(result);}
    private ObjectNode signed(ObjectNode manifest){manifest.remove("manifestHash");return manifest.put("manifestHash",TxService.sha256(DomainRules.canonical(manifest).getBytes(StandardCharsets.UTF_8)));}
    private ObjectNode legacy(){
        ObjectNode manifest=body().put("schemaVersion",1).put("exportedAt","2026-11-30T00:00:00.000Z"),project=body().put("id","old-p").put("name","舊備份專案").put("description","v1 JSON");manifest.set("project",project);
        manifest.putArray("requirements").add(body().put("id","old-r").put("projectId","old-p").put("title","既有需求"));
        manifest.putArray("documents").add(body().put("id","old-d").put("requirementId","old-r").put("title","舊HTML").put("type","prototype").put("scope","backend").put("latestVersionId","old-v"));
        byte[] bytes="<!doctype html><html><body><h1>保留原件</h1></body></html>".getBytes(StandardCharsets.UTF_8);String hash=TxService.sha256(bytes);
        manifest.putArray("versions").add(body().put("id","old-v").put("documentId","old-d").put("status","published").put("number",1).put("originalFilename","原件.html").put("summary","既有原件").put("hash",hash).put("originalSize",bytes.length).put("createdAt","2026-11-30T00:00:00.000Z").put("publishedAt","2026-11-30T00:00:00.000Z"));
        manifest.putArray("comments").add(body().put("id","old-c").put("versionId","old-v").put("body","舊留言").put("authorId","old-author").put("authorName","來源作者").put("quote","").put("resolved",false).put("decision",false).putNull("replyTo"));
        manifest.putArray("links").add(body().put("id","old-l").put("projectId","old-p").putNull("requirementId").put("name","參考").put("url","https://example.invalid/spec").put("sort",0));
        manifest.putArray("originals").add(body().put("versionId","old-v").put("hash",hash).put("base64",Base64.getEncoder().encodeToString(bytes)));return signed(manifest);
    }
    private long projects(){return jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='project'",Long.class);}

    @Test void backupCapacityCoversMvcMatrixAndEncodedRoutesAndReleasesAfterResponse()throws Exception{
        String id=ok("/projects",body().put("name","備份路徑測試")).path("id").asText();
        admission.doFilter(new MockHttpServletRequest("GET","/api/projects/held/export"),new MockHttpServletResponse(),(request,response)->{
            try{
                for(String suffix:new String[]{"export;x=y","%65xport"})assertEquals(429,mvc.perform(get(URI.create("/api/projects/"+id+"/"+suffix)).header("Host","localhost:5180")).andReturn().getResponse().getStatus(),suffix);
                for(String path:new String[]{"/api/import-backup;x=y","/api/%69mport-backup"})assertEquals(429,mvc.perform(post(URI.create(path)).header("Host","localhost:5180").header("Origin","http://localhost:5180").header("X-CSRF-Token",csrf).contentType("application/json").content("{}")).andReturn().getResponse().getStatus(),path);
            }catch(Exception failure){throw new AssertionError(failure);}
        });
        for(String suffix:new String[]{"export;x=y","%65xport"})assertEquals(200,mvc.perform(get(URI.create("/api/projects/"+id+"/"+suffix)).header("Host","localhost:5180")).andReturn().getResponse().getStatus(),suffix);
    }

    @Test void V07_importKeepsTheCallersManifestAndNestedRowsUnchanged(){
        ObjectNode manifest=legacy(),unchanged=manifest.deepCopy();
        JsonNode result=backups.importBackup(manifest,new RequestContext(client,UUID.randomUUID().toString(),null));
        assertTrue(result.hasNonNull("projectId"));assertEquals(unchanged,manifest);
        assertNotEquals("old-p",result.path("projectId").asText());
        assertEquals("old-r",manifest.path("documents").get(0).path("requirementId").asText());
        assertEquals("old-v",manifest.path("originals").get(0).path("versionId").asText());
    }

    @Test void V06_legacyJsonImportsWithoutConversionAndReplaysWithoutDuplicating()throws Exception{
        ObjectNode manifest=legacy();String key=UUID.randomUUID().toString();long before=projects();JsonNode result=json(postTo("/import-backup",body().set("manifest",manifest),key));
        assertTrue(result.hasNonNull("projectId"),result.toString());assertEquals(before+1,projects());String newProject=result.path("projectId").asText();assertNotEquals("old-p",newProject);
        JsonNode replay=json(postTo("/import-backup",body().set("manifest",manifest),key));assertEquals(newProject,replay.path("projectId").asText());assertEquals(before+1,projects());
        JsonNode map=result.path("idMap");assertNotEquals("old-v",map.path("old-v").asText());JsonNode comment=read("/versions/"+map.path("old-v").asText()+"/comments").path("items").get(0);assertEquals("來源作者",comment.path("authorName").asText());assertFalse(comment.path("actorVerified").asBoolean());
        byte[] downloaded=mvc.perform(get("/api/versions/"+map.path("old-v").asText()+"/download").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray();assertEquals(manifest.path("versions").get(0).path("hash").asText(),TxService.sha256(downloaded));
    }
    @Test void V05_projectJsonRoundTripKeepsGeneralAndRequirementVersionsAndExcludesSecrets()throws Exception{
        JsonNode imported=ok("/import-backup",body().set("manifest",legacy()));String original=imported.path("projectId").asText();
        ObjectNode page=body().put("title","一般規則").put("type","development").putNull("baseLatestVersionId");page.set("content",mapper.readTree("{\"type\":\"doc\",\"content\":[{\"type\":\"paragraph\",\"content\":[{\"type\":\"text\",\"text\":\"不可遺失的新文件\"}]}]}"));JsonNode draft=ok("/projects/"+original+"/pages",page);ok("/versions/"+draft.path("version").path("id").asText()+"/publish",body().putNull("expectedLatestVersionId").put("confirmWarnings",true));
        ok("/credentials",body().put("projectId",original).put("name","不應匯出帳密").put("account","TEST_ACCOUNT_SENTINEL").put("password","SECRET_MUST_NOT_EXPORT"));
        JsonNode backup=read("/projects/"+original+"/export");assertEquals(2,backup.path("schemaVersion").asInt());assertEquals(2,backup.path("documents").size());assertFalse(backup.toString().contains("SECRET_MUST_NOT_EXPORT"));assertFalse(backup.toString().contains("TEST_ACCOUNT_SENTINEL"));assertFalse(backup.toString().contains("storageKey"));assertFalse(backup.toString().contains("analysisKey"));
        assertTrue(backup.path("excludedKinds").toString().contains("credential"));JsonNode restored=ok("/import-backup",body().set("manifest",backup));assertNotEquals(original,restored.path("projectId").asText());assertEquals(2,jdbc.queryForObject("SELECT count(*) FROM harbor_records WHERE kind='document' AND project_id=?",Integer.class,restored.path("projectId").asText()));
        for(JsonNode version:backup.path("versions")){String mapped=restored.path("idMap").path(version.path("id").asText()).asText();byte[] bytes=mvc.perform(get("/api/versions/"+mapped+"/download").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray();assertEquals(version.path("hash").asText(),TxService.sha256(bytes));}
    }
    @Test void V07_badChecksumAndInvalidGraphNeverExposePartialProjects()throws Exception{
        long before=projects();ObjectNode bad=legacy();bad.withObject("project").put("name","未重新簽章");assertEquals(422,postTo("/import-backup",body().set("manifest",bad),UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(before,projects());
        bad=legacy();((ObjectNode)bad.withArray("versions").get(0)).put("documentId","missing");signed(bad);assertEquals(422,postTo("/import-backup",body().set("manifest",bad),UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(before,projects());
        bad=legacy();((ObjectNode)bad.withArray("originals").get(0)).put("base64",Base64.getEncoder().encodeToString("被修改".getBytes(StandardCharsets.UTF_8)));signed(bad);assertEquals(422,postTo("/import-backup",body().set("manifest",bad),UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(before,projects());
    }
    @Test void V07_replyCyclesAndCredentialsInLinksAreRejected()throws Exception{
        long before=projects();ObjectNode bad=legacy();((ObjectNode)bad.withArray("comments").get(0)).put("replyTo","old-c");signed(bad);assertEquals(422,postTo("/import-backup",body().set("manifest",bad),UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(before,projects());
        bad=legacy();((ObjectNode)bad.withArray("links").get(0)).put("url","https://user:password@example.invalid/spec");signed(bad);assertEquals(422,postTo("/import-backup",body().set("manifest",bad),UUID.randomUUID().toString()).getResponse().getStatus());assertEquals(before,projects());
    }
    @Test void V05_attachmentTokensRemainImmutableWhileEditingUsesRemappedLocalImages()throws Exception{
        ObjectNode manifest=legacy().put("schemaVersion",2).put("backupKind","docharbor-project-documents");
        ObjectNode content=mapper.readValue("{\"schemaVersion\":1,\"document\":{\"type\":\"doc\",\"content\":[{\"type\":\"image\",\"attrs\":{\"src\":\"attachment:old-image\",\"attachmentId\":\"old-image\",\"alt\":\"測試圖片\"}}]}}",ObjectNode.class);
        byte[] original=mapper.writeValueAsBytes(content);String hash=TxService.sha256(original);ObjectNode version=(ObjectNode)manifest.withArray("versions").get(0);version.put("hash",hash).put("sourceFormat","richtext").put("sourceSchemaVersion",1);version.putObject("sourceAttachmentMap").put("old-image","old-a");
        ObjectNode document=(ObjectNode)manifest.withArray("documents").get(0);document.put("scope","requirement").putNull("projectId");
        manifest.putArray("originals").add(body().put("versionId","old-v").put("hash",hash).put("base64",Base64.getEncoder().encodeToString(original)));
        var output=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",output);byte[] image=output.toByteArray();String imageHash=TxService.sha256(image);
        manifest.putArray("attachments").add(body().put("id","old-a").put("mime","image/png").put("filename","test.png").put("hash",imageHash).put("bytes",image.length).put("width",2).put("height",2));
        manifest.putArray("attachmentFiles").add(body().put("attachmentId","old-a").put("hash",imageHash).put("base64",Base64.getEncoder().encodeToString(image)));signed(manifest);
        JsonNode restored=ok("/import-backup",body().set("manifest",manifest));String versionId=restored.path("idMap").path("old-v").asText(),attachmentId=restored.path("idMap").path("old-a").asText();JsonNode editable=read("/versions/"+versionId+"/editable");JsonNode attrs=editable.path("content").path("content").get(0).path("attrs");assertEquals(attachmentId,attrs.path("attachmentId").asText());assertEquals("attachment:"+attachmentId,attrs.path("src").asText());
        byte[] downloaded=mvc.perform(get("/api/versions/"+versionId+"/download").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray();assertEquals(hash,TxService.sha256(downloaded));
        JsonNode exported=read("/projects/"+restored.path("projectId").asText()+"/export");assertEquals(1,exported.path("attachments").size());JsonNode second=ok("/import-backup",body().set("manifest",exported));String secondVersion=second.path("idMap").path(versionId).asText(),secondAttachment=second.path("idMap").path(attachmentId).asText();assertEquals(secondAttachment,read("/versions/"+secondVersion+"/editable").path("content").path("content").get(0).path("attrs").path("attachmentId").asText());
    }
    @Test void V07_missingOriginalPreventsExportInsteadOfCreatingUnrestorableBackup()throws Exception{
        JsonNode restored=ok("/import-backup",body().set("manifest",legacy()));String version=restored.path("idMap").path("old-v").asText();jdbc.update("UPDATE harbor_records SET data=jsonb_set(data,'{storageKey}','\"00000000000000000000000000000000.bin\"'::jsonb) WHERE id=?",version);
        MvcResult response=mvc.perform(get("/api/projects/"+restored.path("projectId").asText()+"/export").header("Host","localhost:5180")).andReturn();assertEquals(503,response.getResponse().getStatus());assertEquals("INCOMPLETE_BACKUP",json(response).path("error").path("code").asText());
    }
    @Test void V02_successfulImportReplayDoesNotWriteFilesAgainWhenStorageIsUnavailable()throws Exception{
        ObjectNode request=body().set("manifest",legacy());String key=UUID.randomUUID().toString();MvcResult first=postTo("/import-backup",request,key);assertEquals(200,first.getResponse().getStatus());String project=json(first).path("projectId").asText();
        doThrow(new StorageException(507,"INSUFFICIENT_STORAGE","模擬重送時空間不足。")).when(objects).put(any(InputStream.class),anyLong());
        try{MvcResult second=postTo("/import-backup",request,key);assertEquals(200,second.getResponse().getStatus(),second.getResponse().getContentAsString());assertEquals(project,json(second).path("projectId").asText());}
        finally{doCallRealMethod().when(objects).put(any(InputStream.class),anyLong());}
    }
    @Test void V05_textAndMarkdownOriginalsRoundTripWithoutChangingBytes()throws Exception{
        for(String[] sample:new String[][]{{"text","文字規則\n第二行"},{"markdown","# 標題\n\n- 項目"}}){
            ObjectNode manifest=legacy().put("schemaVersion",2).put("backupKind","docharbor-project-documents");manifest.putArray("attachments");manifest.putArray("attachmentFiles");
            ((ObjectNode)manifest.withArray("documents").get(0)).put("scope","requirement").putNull("projectId");byte[] bytes=sample[1].getBytes(StandardCharsets.UTF_8);String hash=TxService.sha256(bytes);
            ((ObjectNode)manifest.withArray("versions").get(0)).put("sourceFormat",sample[0]).put("sourceSchemaVersion",0).put("hash",hash);
            manifest.putArray("originals").add(body().put("versionId","old-v").put("hash",hash).put("base64",Base64.getEncoder().encodeToString(bytes)));signed(manifest);
            JsonNode first=ok("/import-backup",body().set("manifest",manifest)),backup=read("/projects/"+first.path("projectId").asText()+"/export"),second=ok("/import-backup",body().set("manifest",backup));String version=second.path("idMap").path(first.path("idMap").path("old-v").asText()).asText();
            assertEquals(sample[0],read("/versions/"+version).path("sourceFormat").asText());byte[] downloaded=mvc.perform(get("/api/versions/"+version+"/download").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray();assertArrayEquals(bytes,downloaded);
        }
    }
    @Test void V07_declaredScopeAndSourceSchemaCannotContradictTheGraph()throws Exception{
        ObjectNode manifest=legacy().put("schemaVersion",2).put("backupKind","docharbor-project-documents");manifest.putArray("attachments");manifest.putArray("attachmentFiles");((ObjectNode)manifest.withArray("documents").get(0)).put("scope","project");((ObjectNode)manifest.withArray("versions").get(0)).put("sourceFormat","html").put("sourceSchemaVersion",0);signed(manifest);
        assertEquals(422,postTo("/import-backup",body().set("manifest",manifest),UUID.randomUUID().toString()).getResponse().getStatus());
        ((ObjectNode)manifest.withArray("documents").get(0)).put("scope","requirement");((ObjectNode)manifest.withArray("versions").get(0)).put("sourceSchemaVersion",999);signed(manifest);
        assertEquals(422,postTo("/import-backup",body().set("manifest",manifest),UUID.randomUUID().toString()).getResponse().getStatus());
    }
    @Test void V05_jpegBackupPreservesCompressedAttachmentBytesAcrossRestores()throws Exception{
        ObjectNode manifest=legacy().put("schemaVersion",2).put("backupKind","docharbor-project-documents");
        ((ObjectNode)manifest.withArray("documents").get(0)).put("scope","requirement").putNull("projectId");ObjectNode version=(ObjectNode)manifest.withArray("versions").get(0);version.put("sourceFormat","html").put("sourceSchemaVersion",0);version.putObject("sourceAttachmentMap").put("jpeg","old-a");
        var bitmap=new BufferedImage(24,24,BufferedImage.TYPE_INT_RGB);for(int y=0;y<24;y++)for(int x=0;x<24;x++)bitmap.setRGB(x,y,((x*17+y*31)&255)<<16|((x*47+y*7)&255)<<8|((x*13+y*59)&255));var output=new ByteArrayOutputStream();ImageIO.write(bitmap,"jpeg",output);byte[] image=output.toByteArray();String imageHash=TxService.sha256(image);
        manifest.putArray("attachments").add(body().put("id","old-a").put("mime","image/jpeg").put("filename","test.jpg").put("hash",imageHash).put("bytes",image.length).put("width",24).put("height",24));manifest.putArray("attachmentFiles").add(body().put("attachmentId","old-a").put("hash",imageHash).put("base64",Base64.getEncoder().encodeToString(image)));signed(manifest);
        JsonNode restored=ok("/import-backup",body().set("manifest",manifest));String attachment=restored.path("idMap").path("old-a").asText();MvcResult first=mvc.perform(get("/api/attachments/"+attachment+"/content").header("Host","localhost:5180")).andReturn();assertEquals(200,first.getResponse().getStatus());assertArrayEquals(image,first.getResponse().getContentAsByteArray());
        JsonNode backup=read("/projects/"+restored.path("projectId").asText()+"/export");assertEquals(imageHash,backup.path("attachments").get(0).path("hash").asText());JsonNode second=ok("/import-backup",body().set("manifest",backup));String next=second.path("idMap").path(attachment).asText();assertArrayEquals(image,mvc.perform(get("/api/attachments/"+next+"/content").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray());
    }
    @Test void V06_acceptsJavascriptV1ChecksumWithControlCharactersAndLiteralEscape()throws Exception{
        ObjectNode manifest;
        try(InputStream fixture=getClass().getResourceAsStream("/backup/v1-control-characters.json")){
            assertNotNull(fixture);manifest=(ObjectNode)mapper.readTree(fixture);
        }
        assertEquals("db5a556c79b8936284a10f2b8df7b65ef8d09c32a7d82e04a52f6763f6b048b2",manifest.path("manifestHash").asText());
        String expected="console:"+Character.toString((char)27)+"[31m error"+Character.toString((char)28)+" separator; literal \\u001B";
        assertEquals(expected,manifest.path("comments").get(0).path("body").asText());
        JsonNode imported=ok("/import-backup",body().set("manifest",manifest));
        String version=imported.path("idMap").path("old-v").asText();JsonNode comments=read("/versions/"+version+"/comments").path("items");
        assertEquals(1,comments.size());assertEquals(expected,comments.get(0).path("body").asText());
        byte[] downloaded=mvc.perform(get("/api/versions/"+version+"/download").header("Host","localhost:5180")).andReturn().getResponse().getContentAsByteArray();assertEquals(manifest.path("versions").get(0).path("hash").asText(),TxService.sha256(downloaded));
    }
    @Test void V06_javascriptNumberFixtureRoundTripsThroughV2WithoutChangingContent()throws Exception{
        ObjectNode manifest;
        try(InputStream fixture=getClass().getResourceAsStream("/backup/v1-javascript-numbers.json")){
            assertNotNull(fixture);manifest=(ObjectNode)mapper.copy().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(fixture);
        }
        assertEquals("1e7c5c1d7d85a16a2144f3d75da7e75bf96441875280960b3acb6336a3c7c753",manifest.path("manifestHash").asText());
        var expected=new HashMap<String,BigDecimal>();for(JsonNode link:manifest.path("links"))expected.put(link.path("name").asText(),link.path("sort").decimalValue());
        JsonNode first=ok("/import-backup",body().set("manifest",manifest));JsonNode exported=read("/projects/"+first.path("projectId").asText()+"/export");
        assertEquals(2,exported.path("schemaVersion").asInt());JsonNode second=ok("/import-backup",body().set("manifest",exported));JsonNode roundTrip=read("/projects/"+second.path("projectId").asText()+"/export");
        for(JsonNode backup:new JsonNode[]{exported,roundTrip}){
            assertEquals(expected.size(),backup.path("links").size());for(JsonNode link:backup.path("links")){BigDecimal value=expected.get(link.path("name").asText());assertNotNull(value);assertEquals(0,value.compareTo(link.path("sort").decimalValue()));}
            assertEquals(manifest.path("comments").get(0).path("body"),backup.path("comments").get(0).path("body"));
            assertEquals(manifest.path("versions").get(0).path("hash"),backup.path("versions").get(0).path("hash"));
        }
    }
}
