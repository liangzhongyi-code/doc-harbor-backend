package com.docharbor.backup;

import com.docharbor.core.ApiException;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BackupJsonSizeTest {
    private final ObjectMapper mapper=new ObjectMapper();

    @Test void countsUtf8AndEscapesAtTheExactManifestBoundary()throws Exception{
        ObjectNode value=mapper.createObjectNode().put("文字","繁體中文😀\n\"\\\u0001");
        long expected=mapper.writeValueAsBytes(value).length;
        assertEquals(expected,BackupJsonSize.requireWithin(mapper,value,expected));
        ApiException failure=assertThrows(ApiException.class,()->BackupJsonSize.requireWithin(mapper,value,expected-1));
        assertEquals(413,failure.status());assertEquals("BACKUP_TOO_LARGE",failure.code());
    }

    @Test void stopsSerializingWhenTheBoundIsExceeded(){
        AtomicInteger visited=new AtomicInteger();
        ObjectNode value=new ObjectNode(JsonNodeFactory.instance){
            @Override public void serialize(JsonGenerator generator,SerializerProvider provider)throws IOException{
                generator.writeStartArray();
                for(int index=0;index<100000;index++){visited.incrementAndGet();generator.writeString("large-value-繁體中文");}
                generator.writeEndArray();
            }
        };
        assertEquals(413,assertThrows(ApiException.class,()->BackupJsonSize.requireWithin(mapper,value,32)).status());
        assertTrue(visited.get()<100000,"超限應停止序列化，而非先建立完整 JSON。");
    }
}
