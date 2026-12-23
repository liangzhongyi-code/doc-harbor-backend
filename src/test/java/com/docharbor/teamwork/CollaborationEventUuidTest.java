package com.docharbor.teamwork;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CollaborationEventUuidTest {
    @Test void invalidEventReferencesAreRejectedBeforeTheTypedEventInsert(){
        for(String field:List.of("ownerProjectId","assigneeId","actorPersonId")){
            var jdbc=mock(JdbcTemplate.class);var records=mock(RecordRepository.class);var tx=mock(TxService.class);
            when(records.jdbc()).thenReturn(jdbc);
            var saved=Json.object().put("id",UUID.randomUUID().toString()).put("kind","issue").put("state","active");
            if(!field.equals("actorPersonId"))saved.put(field,"bad-uuid");
            var context=new RequestContext(UUID.randomUUID().toString(),UUID.randomUUID().toString(),field.equals("actorPersonId")?"bad-uuid":null);
            when(tx.write(eq(context),anyString(),any(),any())).thenAnswer(call->{Supplier<?> operation=call.getArgument(3);return operation.get();});
            when(records.insert(eq("issue"),anyString(),isNull(),isNull(),any())).thenReturn(saved);
            var service=new TeamService(records,tx,new ObjectMapper());
            assertEquals(422,assertThrows(ApiException.class,()->service.save("issue",null,Json.object().put("title","事件邊界"),context)).status(),field);
            verifyNoInteractions(jdbc);
        }
    }
}
