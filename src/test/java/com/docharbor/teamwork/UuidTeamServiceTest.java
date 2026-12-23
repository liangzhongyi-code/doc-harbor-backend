package com.docharbor.teamwork;

import com.docharbor.core.Json;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class UuidTeamServiceTest {
    @Test void updatingOwnDutyOrDelegationDoesNotOverlapItsUuidDatabaseRow(){
        var jdbc=mock(JdbcTemplate.class);var records=mock(RecordRepository.class);
        when(records.jdbc()).thenReturn(jdbc);
        var service=new TeamService(records,mock(TxService.class),new ObjectMapper());
        UUID id=UUID.randomUUID();String person=UUID.randomUUID().toString();
        for(String kind:List.of("duty","delegation")){
            var row=Json.object().put("id",id.toString()).put("kind",kind).put("personId",person).put("scope","服務")
                    .put("startAt","2026-12-02T00:00:00Z").put("endAt","2026-12-02T08:00:00Z").put("status","accepted")
                    .put("delegatePersonId",UUID.randomUUID().toString());
            when(jdbc.queryForList(startsWith("SELECT id,data::text"),anyString(),anyString(),anyString(),any(Timestamp.class),any(Timestamp.class)))
                    .thenReturn(List.of(Map.of("id",id,"data",row.toString())));
            assertDoesNotThrow(()->service.validateRestore(row),kind);
        }
    }

    @Test void historyExposesUuidMapValuesAsStringsAndHidesRetiredFields(){
        var jdbc=mock(JdbcTemplate.class);var records=mock(RecordRepository.class);
        when(records.jdbc()).thenReturn(jdbc);
        var service=new TeamService(records,mock(TxService.class),new ObjectMapper());
        UUID event=UUID.randomUUID(),task=UUID.randomUUID(),actor=UUID.randomUUID();
        String snapshot=Json.object().put("kind","issue").put("taskId",task.toString()).put("title","進度").put("status","in_progress").toString();
        when(jdbc.queryForList(startsWith("SELECT id,actor_person_id"),anyString()))
                .thenReturn(List.of(Map.of("id",event,"actor_person_id",actor,"action","edit","snapshot",snapshot,"created_at",Timestamp.from(Instant.now()))));
        var history=service.history("issue",task.toString()).path("items").get(0);
        assertEquals(event.toString(),history.path("id").asText());assertEquals(actor.toString(),history.path("actorPersonId").asText());assertFalse(history.path("snapshot").has("taskId"));
    }
}
