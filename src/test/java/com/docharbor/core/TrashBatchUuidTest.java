package com.docharbor.core;

import com.docharbor.repository.RecordRepository;
import com.docharbor.teamwork.TeamService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TrashBatchUuidTest {
    private static final String ID="61043a7a-a32f-4ab2-b65e-8290d1e2b003";
    @Test void missingOrMalformedBatchIsRejectedBeforeRestoreQueries(){
        for(String batch:List.of("","bad-batch","1-1-1-1-1")){
            var records=mock(RecordRepository.class);var jdbc=mock(JdbcTemplate.class);when(records.jdbc()).thenReturn(jdbc);
            var root=Json.object().put("id",ID).put("state","trashed").put("revision",1);
            if(!batch.isEmpty())root.put("trashBatch",batch);
            when(records.lock("issue",ID)).thenReturn(root);
            var failure=assertThrows(ApiException.class,()->new LifecycleService(records,mock(TeamService.class)).restore("issue",ID,1));
            assertEquals(404,failure.status());verify(records,never()).trashBatch(any());verifyNoInteractions(jdbc);
        }
    }
    @Test void repositoryDoesNotPassMalformedBatchToTypedSql(){
        var jdbc=mock(JdbcTemplate.class);var records=new RecordRepository(jdbc,new ObjectMapper());
        for(String invalid:List.of("","bad-batch","1-1-1-1-1"))assertEquals(404,assertThrows(ApiException.class,()->records.trashBatch(invalid)).status());
        assertEquals(404,assertThrows(ApiException.class,()->records.setTrashBatch(ID,"bad-batch")).status());
        verifyNoInteractions(jdbc);
    }
}
