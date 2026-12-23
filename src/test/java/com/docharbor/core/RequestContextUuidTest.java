package com.docharbor.core;

import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;

class RequestContextUuidTest {
    private static final String CLIENT="a8b42b72-4ae0-4ab1-bfcf-996a13525abe";
    private static final String KEY="e2bb228c-0724-43f0-a6da-dd34265cc931";
    private static final String ACTOR="431272e8-9e94-43eb-ac31-fef3e7c8ba9d";
    private MockHttpServletRequest request(String client,String key){
        var request=new MockHttpServletRequest("POST","/api/issues");
        request.addHeader("X-Client-Id",client);request.addHeader("Idempotency-Key",key);return request;
    }
    @Test void onlyFullUuidHeadersAreAccepted(){
        for(String invalid:List.of("1-1-1-1-1",CLIENT.replace("-","")," "+CLIENT,CLIENT+" ","not-a-uuid")){
            for(boolean client:List.of(false,true)){
                var failure=assertThrows(ApiException.class,()->RequestContext.from(request(client?invalid:CLIENT,client?KEY:invalid),Json.object()));
                assertEquals(422,failure.status());assertEquals("請提供有效 X-Client-Id 與 Idempotency-Key。",failure.getMessage());
            }
        }
    }
    @Test void equivalentHeaderCasesHaveOneCanonicalRequestIdentity(){
        var request=request(CLIENT.toUpperCase(Locale.ROOT),KEY.toUpperCase(Locale.ROOT));
        request.addHeader("X-Actor-Person-Id",ACTOR.toUpperCase(Locale.ROOT));
        var context=RequestContext.from(request,Json.object().put("actorPersonId",ACTOR));
        assertEquals(CLIENT,context.clientId());assertEquals(KEY,context.idempotencyKey());assertEquals(ACTOR,context.actorPersonId());
    }
    @Test void malformedActorIsRejectedAndBlankActorsRemainAbsent(){
        for(String invalid:List.of("1-1-1-1-1","person-name",ACTOR.replace("-","")," "+ACTOR)){
            var header=request(CLIENT,KEY);header.addHeader("X-Actor-Person-Id",invalid);
            for(var input:List.of(header,request(CLIENT,KEY))){
                var body=input==header?Json.object():Json.object().put("actorPersonId",invalid);
                var failure=assertThrows(ApiException.class,()->RequestContext.from(input,body));
                assertEquals(422,failure.status());assertEquals("自選人員識別碼格式無效。",failure.getMessage());
            }
        }
        var empty=request(CLIENT,KEY);empty.addHeader("X-Actor-Person-Id"," ");
        assertNull(RequestContext.from(empty,Json.object().put("actorPersonId","")).actorPersonId());
        var object=Json.object();object.putObject("actorPersonId");
        var array=Json.object();array.putArray("actorPersonId");
        for(var body:List.of(Json.object().put("actorPersonId",123),object,array)){
            var failure=assertThrows(ApiException.class,()->RequestContext.from(request(CLIENT,KEY),body));
            assertEquals(422,failure.status());assertEquals("自選人員識別碼格式無效。",failure.getMessage());
        }
    }
    @Test void differentValidActorsRemainAnInputConflict(){
        var request=request(CLIENT,KEY);request.addHeader("X-Actor-Person-Id",ACTOR);
        var failure=assertThrows(ApiException.class,()->RequestContext.from(request,Json.object().put("actorPersonId",CLIENT)));
        assertEquals(422,failure.status());assertEquals("自選人員欄位不一致。",failure.getMessage());
    }
}
