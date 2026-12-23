package com.docharbor;

import com.docharbor.config.HarborProperties;
import com.docharbor.config.RequestSecurity;
import com.docharbor.content.ContentService;
import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.TxService;
import com.docharbor.documents.DocumentService;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.docharbor.teamwork.TeamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CoreBehaviorTest {
    private final HarborProperties config=new HarborProperties("http://localhost:5180",Set.of("localhost:5180"),Set.of(),"work/test",1024,1024,1);
    private final ObjectMapper mapper=new ObjectMapper();
    @Test void B04_forwardedHostCannotBypassHostValidation()throws Exception{
        RequestSecurity security=new RequestSecurity(config,mapper);MockHttpServletRequest request=new MockHttpServletRequest("GET","/api/me");request.addHeader("Host","evil.test");request.addHeader("X-Forwarded-Host","localhost:5180");MockHttpServletResponse response=new MockHttpServletResponse();AtomicBoolean called=new AtomicBoolean();security.doFilter(request,response,(a,b)->called.set(true));assertEquals(403,response.getStatus());assertFalse(called.get());
    }
    @Test void B04_mutationNeedsOriginAndCsrf()throws Exception{
        RequestSecurity security=new RequestSecurity(config,mapper);for(boolean valid:List.of(false,true)){MockHttpServletRequest request=new MockHttpServletRequest("POST","/api/projects");request.addHeader("Host","localhost:5180");request.addHeader("Origin","http://localhost:5180");if(valid)request.addHeader("X-CSRF-Token",security.csrfToken());MockHttpServletResponse response=new MockHttpServletResponse();AtomicBoolean called=new AtomicBoolean();security.doFilter(request,response,(a,b)->called.set(true));assertEquals(valid,called.get());if(!valid)assertEquals(403,response.getStatus());}
    }
    @Test void L08_archivedDocumentIsNotReadable(){RecordRepository records=mock(RecordRepository.class);when(records.require("document","d")).thenReturn(Json.object().put("state","archived"));DocumentService service=new DocumentService(records,mock(TxService.class),mock(PrivateObjectStore.class),mock(ContentService.class),mapper,config);assertEquals(404,assertThrows(ApiException.class,()->service.active("document","d")).status());}
    @Test void V09_publishCannotReplaceSavedDraftBaseWithCurrentPointer(){
        RecordRepository records=mock(RecordRepository.class);ObjectNode project=Json.object().put("id","p").put("state","active");ObjectNode document=Json.object().put("id","d").put("state","active").put("ownerProjectId","p").put("latestVersionId","B");ObjectNode version=Json.object().put("id","v").put("parentId","d").put("ownerProjectId","p").put("state","active").put("status","draft").put("baseLatestVersionId","A");when(records.require("project","p")).thenReturn(project);when(records.require("document","d")).thenReturn(document);when(records.require("version","v")).thenReturn(version);when(records.lock("document","d")).thenReturn(document);when(records.lock("version","v")).thenReturn(version);DocumentService service=new DocumentService(records,mock(TxService.class),mock(PrivateObjectStore.class),mock(ContentService.class),mapper,config);assertEquals(409,assertThrows(ApiException.class,()->service.publish("v",Json.object().put("expectedLatestVersionId","B"))).status());verify(records,never()).update(anyString(),anyString(),anyLong(),any());
    }
    @Test void V10_restoreBatchDoesNotRestoreEarlierIndependentTrash(){
        RecordRepository records=mock(RecordRepository.class);JdbcTemplate jdbc=mock(JdbcTemplate.class);when(records.jdbc()).thenReturn(jdbc);ObjectNode root=Json.object().put("id","r").put("kind","requirement").put("parentId","p").put("state","trashed").put("previousState","active").put("trashBatch","0e786935-0ab2-4683-bcfb-c381836f1b9c").put("revision",3);ObjectNode child=Json.object().put("id","d").put("kind","document").put("state","trashed").put("previousState","archived").put("revision",4);when(records.projectOf("r")).thenReturn("p");when(records.lock("requirement","r")).thenReturn(root);when(records.trashBatch("0e786935-0ab2-4683-bcfb-c381836f1b9c")).thenReturn(List.of(root,child));when(jdbc.queryForList("SELECT state,trash_batch FROM harbor_records WHERE id=?","p")).thenReturn(List.of(Map.of("state","active")));new LifecycleService(records,mock(TeamService.class)).restore("requirement","r",3);verify(records).update(eq("document"),eq("d"),eq(4L),argThat(v->v.path("state").asText().equals("archived")));verify(records,never()).update(anyString(),eq("previous-trash"),anyLong(),any());verify(records,never()).subtree(anyString());
    }
    @Test void V11_purgeRequiresExplicitConfirmation(){RecordRepository records=mock(RecordRepository.class);LifecycleService service=new LifecycleService(records,mock(TeamService.class));assertEquals(422,assertThrows(ApiException.class,()->service.purge("document","d",1,false)).status());verifyNoInteractions(records);}
    @Test void B06_fractionalRevisionsAreRejected(){assertThrows(ApiException.class,()->Json.revision(Json.object().put("revision",1.5)));assertEquals(1,Json.revision(Json.object().put("revision",1)));}
}
