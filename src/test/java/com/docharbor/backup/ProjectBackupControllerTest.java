package com.docharbor.backup;

import com.docharbor.core.ApiException;
import com.docharbor.core.RequestContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ProjectBackupControllerTest {
    private final ObjectMapper mapper=new ObjectMapper();
    private final ProjectBackupService backups=mock(ProjectBackupService.class);

    private MockHttpServletRequest request(ObjectNode input)throws Exception{
        MockHttpServletRequest request=new MockHttpServletRequest("POST","/api/import-backup");
        request.addHeader("X-Client-Id",UUID.randomUUID().toString());
        request.addHeader("Idempotency-Key",UUID.randomUUID().toString());
        request.setContent(mapper.writeValueAsBytes(input));
        return request;
    }

    @Test void envelopeAllowanceDoesNotIncreaseTheManifestUtf8Limit()throws Exception{
        ObjectNode manifest=mapper.createObjectNode().put("schemaVersion",2).put("文字","繁體中文😀\n\\\"");
        long exact=mapper.writeValueAsBytes(manifest).length;
        ObjectNode envelope=mapper.createObjectNode().set("manifest",manifest);
        ObjectNode result=mapper.createObjectNode().put("projectId","restored");
        when(backups.importBackup(any(ObjectNode.class),any(RequestContext.class))).thenReturn(result);
        var accepted=new ProjectBackupController(backups,new BackupLimits(exact,1,10),mapper);
        assertEquals(result,accepted.importBackup(request(envelope)));
        verify(backups).importBackup(any(ObjectNode.class),any(RequestContext.class));
        clearInvocations(backups);
        var rejected=new ProjectBackupController(backups,new BackupLimits(exact-1,1,10),mapper);
        assertEquals(413,assertThrows(ApiException.class,()->rejected.importBackup(request(envelope))).status());
        verifyNoInteractions(backups);
    }

    @Test void requestEnvelopeStillHasAFiniteByteLimit()throws Exception{
        var controller=new ProjectBackupController(backups,new BackupLimits(64,1,10),mapper);
        MockHttpServletRequest request=new MockHttpServletRequest("POST","/api/import-backup");
        request.setContent("x".repeat(4161).getBytes(StandardCharsets.UTF_8));
        assertEquals(413,assertThrows(ApiException.class,()->controller.importBackup(request)).status());
        verifyNoInteractions(backups);
    }
}
