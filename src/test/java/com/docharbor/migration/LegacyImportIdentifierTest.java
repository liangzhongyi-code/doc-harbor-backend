package com.docharbor.migration;

import com.docharbor.config.HarborProperties;
import com.docharbor.content.ContentService;
import com.docharbor.core.ApiException;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyImportIdentifierTest {
    private static final String PROJECT="10000000-0000-4000-8000-000000000001";
    private final ObjectMapper mapper=new ObjectMapper();
    private final RecordRepository records=mock(RecordRepository.class);
    private final PrivateObjectStore objects=mock(PrivateObjectStore.class);
    @TempDir Path directory;

    private ObjectNode manifest(){
        ObjectNode manifest=mapper.createObjectNode().put("migrationFormatVersion",1).put("sourceKind","miniflare-d1-r2").put("sourceFingerprint","a".repeat(64));
        ObjectNode counts=manifest.putObject("counts");
        for(String table:List.of("projects","requirements","documents","versions","comments","links")){manifest.putArray(table);counts.put(table,0);}
        manifest.withArray("projects").addObject().put("id",PROJECT).put("name","來源專案");counts.put("projects",1);
        manifest.putArray("originals");manifest.putArray("sourceAudit");return manifest;
    }

    private Path write(ObjectNode manifest)throws Exception{
        byte[] bytes=mapper.writeValueAsBytes(manifest);Path path=directory.resolve("manifest.json");
        Files.write(path,bytes);Files.writeString(directory.resolve("manifest.sha256"),TxService.sha256(bytes));return path;
    }

    private LegacyImportService importer(){
        var config=new HarborProperties("http://localhost:5180",Set.of("localhost:5180"),Set.of(),directory.resolve("objects").toString(),1024,1024,1);
        return new LegacyImportService(records,objects,mock(ContentService.class),mapper,config,mock(PlatformTransactionManager.class));
    }

    @Test void malformedSourceIdsAreRejectedBeforeAnyDatabaseOrObjectAccess()throws Exception{
        for(String invalid:List.of("old-p","1-1-1-1-1","00000000000000000000000000000001","","10000000-0000-4000-8000-00000000000g","ABCDEFAB-0000-4000-8000-000000000001"," "+PROJECT)){
            ObjectNode manifest=manifest();((ObjectNode)manifest.path("projects").get(0)).put("id",invalid);
            ApiException failure=assertThrows(ApiException.class,()->importer().importManifest(write(manifest)),invalid);
            assertEquals(422,failure.status());assertEquals("LEGACY_SOURCE_INVALID",failure.code());
            verifyNoInteractions(records,objects);
        }
    }

    @Test void invalidIdInALaterCollectionRejectsTheWholeGraphBeforeWriting()throws Exception{
        ObjectNode manifest=manifest();manifest.withArray("links").addObject().put("id","old-link").put("projectId",PROJECT).put("name","連結").put("url","https://example.invalid");
        ((ObjectNode)manifest.path("counts")).put("links",1);
        ApiException failure=assertThrows(ApiException.class,()->importer().importManifest(write(manifest)));
        assertEquals(422,failure.status());assertEquals("LEGACY_SOURCE_INVALID",failure.code());
        verifyNoInteractions(records,objects);
    }
}
