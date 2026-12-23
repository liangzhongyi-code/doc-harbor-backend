package com.docharbor.core;

import com.docharbor.config.ClientAddressResolver;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;

public record RequestContext(String clientId, String idempotencyKey, String actorPersonId, String clientIp, String peerIp) {
    public RequestContext(String clientId, String idempotencyKey, String actorPersonId) {
        this(clientId, idempotencyKey, actorPersonId, null, null);
    }
    public static RequestContext from(HttpServletRequest request, JsonNode body) {
        String client = request.getHeader("X-Client-Id"); String key = request.getHeader("Idempotency-Key");
        if(!UuidIdentifiers.isUuid(client)||!UuidIdentifiers.isUuid(key))throw ApiException.invalid("請提供有效 X-Client-Id 與 Idempotency-Key。");
        client=UuidIdentifiers.canonical(client);key=UuidIdentifiers.canonical(key);
        String actor = actor(request.getHeader("X-Actor-Person-Id"));
        JsonNode bodyActorNode=body==null?null:body.get("actorPersonId");
        if(bodyActorNode!=null&&!bodyActorNode.isNull()&&!bodyActorNode.isTextual())throw ApiException.invalid("自選人員識別碼格式無效。");
        String bodyActor = actor(bodyActorNode==null||bodyActorNode.isNull()?null:bodyActorNode.textValue());
        if (actor != null && bodyActor != null && !Objects.equals(actor, bodyActor)) throw ApiException.invalid("自選人員欄位不一致。");
        Object resolved = request.getAttribute(ClientAddressResolver.ATTRIBUTE);
        ClientAddressResolver.Address address = resolved instanceof ClientAddressResolver.Address known
                ? known : new ClientAddressResolver("").resolve(request);
        return new RequestContext(client, key, actor == null ? bodyActor : actor, address.clientIp(), address.peerIp());
    }
    private static String actor(String value){
        if(value==null||value.isBlank())return null;
        if(!UuidIdentifiers.isUuid(value))throw ApiException.invalid("自選人員識別碼格式無效。");
        return UuidIdentifiers.canonical(value);
    }
}
