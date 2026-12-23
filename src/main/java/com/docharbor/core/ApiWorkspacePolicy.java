package com.docharbor.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 同一專案的多個工作台入口共用一筆修訂資料；相容舊單入口請求且不遺失其他入口。
 */
public final class ApiWorkspacePolicy {
    private static final int MAX_ENTRIES=32;

    private ApiWorkspacePolicy() {}

    /**
     * 舊資料只在回應中補齊穩定入口識別碼，不透過讀取修改資料庫。
     */
    public static ObjectNode view(ObjectNode record) {
        ObjectNode result=record.deepCopy();
        if(!result.has("entries")) {
            String entryId=uuid(result,"id");
            ObjectNode entry=Json.object().put("id",entryId).put("label",result.path("label").asText("ApiFlow")).put("url",result.path("url").asText()).put("enabled",true);
            result.putArray("entries").add(entry);
            result.put("defaultEntryId",entryId);
        }
        projectDefault(result);
        return result;
    }

    /**
     * 驗證完整入口集合與預設入口；舊格式只更新既有預設入口，保留其他入口及停用狀態。
     */
    public static ObjectNode input(ObjectNode body,ObjectNode current,String recordId,Set<String> origins) {
        ObjectNode previous=current==null?null:view(current);
        ObjectNode data=Json.object().put("configured",true);
        ArrayNode entries=data.putArray("entries");
        if(body.has("entries")) {
            JsonNode source=body.get("entries");
            if(!source.isArray()||source.isEmpty()||source.size()>MAX_ENTRIES)throw ApiException.invalid("API 工作區入口須為 1 至 32 筆。");
            Set<String> identifiers=new HashSet<>(),labels=new HashSet<>();
            for(JsonNode node:source) {
                if(!node.isObject())throw ApiException.invalid("API 工作區入口格式不合法。");
                String entryId=uuid(node,"id"),label=Json.text(node,"label",120);
                if(!identifiers.add(entryId)||!labels.add(label.toLowerCase(Locale.ROOT)))throw ApiException.invalid("API 工作區入口的識別碼與名稱不可重複。");
                if(node.has("enabled")&&!node.get("enabled").isBoolean())throw ApiException.invalid("入口 enabled 必須為布林值。");
                String url=DomainRules.apiUrl(Json.text(node,"url",2048),origins);
                entries.add(Json.object().put("id",entryId).put("label",label).put("url",url).put("enabled",node.path("enabled").asBoolean(true)));
            }
            if(previous!=null)for(JsonNode entry:previous.path("entries"))if(!identifiers.contains(entry.path("id").asText()))throw ApiException.invalid("既有 API 入口不可直接移除，請改為停用；整個工作區可移至回收桶。");
            String defaultId=body.has("defaultEntryId")?uuid(body,"defaultEntryId"):previous!=null?previous.path("defaultEntryId").asText():entries.get(0).path("id").asText();
            data.put("defaultEntryId",defaultId);
            projectDefault(data);
            if(body.has("url")&&!Json.text(body,"url",2048).equals(data.path("url").asText()))throw ApiException.invalid("頂層 url 必須與預設入口一致。");
            if(body.has("label")&&!Json.text(body,"label",120).equals(data.path("label").asText()))throw ApiException.invalid("頂層 label 必須與預設入口一致。");
            return data;
        }
        String url=DomainRules.apiUrl(Json.text(body,"url",2048),origins);
        if(previous==null) {
            String entryId=canonical(recordId);
            if(body.has("defaultEntryId")&&!uuid(body,"defaultEntryId").equals(entryId))throw ApiException.invalid("預設 API 工作區必須指向啟用中的入口。");
            entries.add(Json.object().put("id",entryId).put("label",body.has("label")?Json.text(body,"label",120):"ApiFlow").put("url",url).put("enabled",true));
            data.put("defaultEntryId",entryId);
        } else {
            entries.addAll((ArrayNode)previous.path("entries").deepCopy());
            String defaultId=previous.path("defaultEntryId").asText();
            if(body.has("defaultEntryId")&&!uuid(body,"defaultEntryId").equals(defaultId))throw ApiException.invalid("變更預設入口時請一併提供完整入口集合。");
            data.put("defaultEntryId",defaultId);
            for(JsonNode entry:entries)if(entry.path("id").asText().equals(defaultId)) {
                ((ObjectNode)entry).put("url",url);
                if(body.has("label"))((ObjectNode)entry).put("label",Json.text(body,"label",120));
            }
            Set<String> labels=new HashSet<>();
            for(JsonNode entry:entries) {
                DomainRules.apiUrl(Json.text(entry,"url",2048),origins);
                if(!labels.add(entry.path("label").asText().strip().toLowerCase(Locale.ROOT)))throw ApiException.invalid("API 工作區入口名稱不可重複。");
            }
        }
        projectDefault(data);
        return data;
    }

    private static String uuid(JsonNode node,String key) {
        if(!node.path(key).isTextual())throw ApiException.invalid("請提供有效 UUID："+key);
        return canonical(node.path(key).asText());
    }

    private static String canonical(String value) {
        if(!UuidIdentifiers.isUuid(value))throw ApiException.invalid("API 工作區入口識別碼必須為完整 UUID。");
        return UuidIdentifiers.canonical(value);
    }

    private static void projectDefault(ObjectNode data) {
        String defaultId=data.path("defaultEntryId").asText();
        for(JsonNode entry:data.path("entries"))if(entry.path("id").asText().equals(defaultId)&&entry.path("enabled").asBoolean(false)) {
            data.put("url",entry.path("url").asText()).put("label",entry.path("label").asText());
            return;
        }
        throw ApiException.invalid("預設 API 工作區必須指向啟用中的入口，且至少保留一個啟用入口。");
    }
}
