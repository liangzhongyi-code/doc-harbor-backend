package com.docharbor.integration;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.UuidIdentifiers;
import java.time.Instant;
import java.util.Set;

public final class IncidentPolicy {
    private IncidentPolicy() {}
    private static final Set<String> FIELDS=Set.of("sourceInstanceId","incidentId","sourceRevision","target","projectKey","monitorState","summary","occurredAt","recoveredAt");
    public static ObjectNode sanitize(ObjectNode input) {
        input.fieldNames().forEachRemaining(key->{if(!FIELDS.contains(key))throw ApiException.invalid("監控入口不接受任意事件、網址、命令或原始日誌。");});
        ObjectNode data=Json.object();
        for(String field:new String[]{"sourceInstanceId","incidentId"}){
            if(!input.path(field).isTextual()||!UuidIdentifiers.isUuid(input.path(field).textValue()))throw ApiException.invalid("監控識別碼必須是完整 UUID。");
            data.put(field,UuidIdentifiers.canonical(input.path(field).textValue()));
        }
        String target=Json.text(input,"target",200);
        if(target.chars().anyMatch(Character::isISOControl))throw ApiException.invalid("來源識別不可含控制字元。");
        data.put("target",target);
        if(!input.path("sourceRevision").isIntegralNumber()||!input.path("sourceRevision").canConvertToLong()||input.path("sourceRevision").asLong()<1)throw ApiException.invalid("來源版本必須是正整數。");
        data.put("sourceRevision",input.path("sourceRevision").asLong());String state=Json.text(input,"monitorState",30);if(!Set.of("open","recovered").contains(state))throw ApiException.invalid("監控狀態無效。");data.put("monitorState",state);
        if(input.has("projectKey")&&!input.path("projectKey").isTextual())throw ApiException.invalid("專案識別必須是文字。");
        data.put("projectKey",input.path("projectKey").asText(""));if(data.path("projectKey").asText().length()>200||data.path("projectKey").asText().chars().anyMatch(Character::isISOControl))throw ApiException.invalid("專案識別無效或過長。");
        String summary=Json.text(input,"summary",4000)
                .replaceAll("(?is)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----","[私鑰已遮罩]")
                .replaceAll("(?i)(authorization[\\\"']?\\s*[:=]\\s*[\\\"']?(?:bearer|basic)\\s+)[^\\s\\\"',;]+","$1[已遮罩]")
                .replaceAll("(?i)((?:password|passwd|token|secret|api[_-]?key)[\\\"']?\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;}]+)","$1[已遮罩]")
                .replaceAll("(?i)(https?://)[^\\s/@]+:[^\\s/@]+@","$1[已遮罩]@")
                .replaceAll("[\\p{Cntrl}&&[^\\n\\t]]","");data.put("summary",summary);
        for(String field:new String[]{"occurredAt","recoveredAt"})if(input.hasNonNull(field))try{data.put(field,Instant.parse(input.path(field).asText()).toString());}catch(Exception e){throw ApiException.invalid("事件時間必須是含時區的時間。");}
        return data;
    }
}
