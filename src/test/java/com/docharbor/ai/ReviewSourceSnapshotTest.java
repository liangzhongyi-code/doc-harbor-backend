package com.docharbor.ai;

import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.documents.DocumentService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.function.Supplier;
import java.util.HashMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ReviewSourceSnapshotTest {

    @Test void previewPreservesNonSecretSourceSummary(){
        var records=mock(RecordRepository.class);var documents=mock(DocumentService.class);var tx=mock(TxService.class);
        var service=new ReviewService(records,documents,tx,new ObjectMapper(),mock(PlatformTransactionManager.class),"");
        when(documents.active("version","v")).thenReturn(Json.object().put("ownerProjectId","p").put("title","來源原型").put("summary","版本摘要").put("number",7));
        when(documents.analysis("v")).thenReturn(Json.object().put("text","待審文件"));
        ObjectNode preview=service.preview("v");assertEquals("來源原型",preview.path("sourceTitle").asText());assertEquals("版本摘要",preview.path("sourceSummary").asText());
    }
}
