package com.docharbor;

import com.docharbor.core.ApiException;
import com.docharbor.core.ApiWorkspacePolicy;
import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApiWorkspacePolicyTest {
    private static final String FIRST="60112233-4455-4677-8899-aabbccddeeff";
    private static final String SECOND="70223344-5566-4788-99aa-bbccddeeff00";
    private static final String THIRD="80334455-6677-4899-aabb-ccddeeff0011";
    private static final Set<String> ORIGINS=Set.of("https://api.example.test");

    private ObjectNode entry(String id,String label,boolean enabled) {
        return Json.object().put("id",id).put("label",label).put("url","https://api.example.test/#/project/"+label).put("enabled",enabled);
    }

    private ObjectNode input() {
        ObjectNode input=Json.object().put("defaultEntryId",FIRST);
        input.putArray("entries").add(entry(FIRST,"Common",true)).add(entry(SECOND,"Admin",true));
        return input;
    }

    private ObjectNode legacy() {
        return Json.object().put("id",FIRST).put("configured",true).put("revision",7).put("url","https://api.example.test/#/project/old").put("label","原入口");
    }

    @Test void legacyReadUsesStableEntryWithoutMutatingStoredData() {
        ObjectNode stored=legacy(),before=stored.deepCopy();
        ObjectNode view=ApiWorkspacePolicy.view(stored);
        assertEquals(before,stored);
        assertEquals(FIRST,view.path("defaultEntryId").asText());
        assertEquals(FIRST,view.path("entries").get(0).path("id").asText());
        assertTrue(view.path("entries").get(0).path("enabled").asBoolean());
        assertEquals(7,view.path("revision").asInt());
    }

    @Test void multipleEntriesNormalizeIdsAndProjectTheDefault() {
        ObjectNode input=input().put("defaultEntryId",SECOND.toUpperCase());
        ((ObjectNode)input.path("entries").get(1)).put("id",SECOND.toUpperCase()).put("label","  後台  ");
        ObjectNode output=ApiWorkspacePolicy.input(input,null,FIRST,ORIGINS);
        assertEquals(SECOND,output.path("defaultEntryId").asText());
        assertEquals(SECOND,output.path("entries").get(1).path("id").asText());
        assertEquals("後台",output.path("label").asText());
        assertEquals(output.path("entries").get(1).path("url"),output.path("url"));
    }

    @Test void omittedEnabledMeansTrueAndLegacyCreateStillWorks() {
        ObjectNode input=input();((ObjectNode)input.path("entries").get(0)).remove("enabled");
        assertTrue(ApiWorkspacePolicy.input(input,null,FIRST,ORIGINS).path("entries").get(0).path("enabled").asBoolean());
        ObjectNode output=ApiWorkspacePolicy.input(Json.object().put("url","https://api.example.test/#/project/new"),null,FIRST,ORIGINS);
        assertEquals("ApiFlow",output.path("label").asText());assertEquals(FIRST,output.path("defaultEntryId").asText());
        assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(Json.object().put("url","https://api.example.test/new").put("defaultEntryId",SECOND),null,FIRST,ORIGINS));
    }

    @Test void legacyWriteChangesOnlyDefaultAndKeepsDisabledEntries() {
        ObjectNode stored=ApiWorkspacePolicy.input(input(),null,FIRST,ORIGINS).put("id",FIRST);
        ((ObjectNode)stored.path("entries").get(1)).put("enabled",false);
        ObjectNode output=ApiWorkspacePolicy.input(Json.object().put("url","https://api.example.test/#/project/updated").put("label","共用新版"),stored,FIRST,ORIGINS);
        assertEquals(2,output.path("entries").size());
        assertEquals("共用新版",output.path("entries").get(0).path("label").asText());
        assertEquals(stored.path("entries").get(1),output.path("entries").get(1));
        ((ObjectNode)stored.path("entries").get(1)).put("url","https://removed-origin.test/workspace");
        assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(Json.object().put("url","https://api.example.test/updated"),stored,FIRST,ORIGINS));
    }

    @Test void existingIdsCannotDisappearButMayBeDisabled() {
        ObjectNode stored=ApiWorkspacePolicy.input(input(),null,FIRST,ORIGINS).put("id",FIRST);
        ObjectNode removed=input();((ArrayNode)removed.path("entries")).remove(1);
        assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(removed,stored,FIRST,ORIGINS));
        ObjectNode disabled=input();((ObjectNode)disabled.path("entries").get(1)).put("enabled",false);
        assertFalse(ApiWorkspacePolicy.input(disabled,stored,FIRST,ORIGINS).path("entries").get(1).path("enabled").asBoolean());
        ObjectNode added=input();((ArrayNode)added.path("entries")).add(entry(THIRD,"Store",true));
        assertEquals(3,ApiWorkspacePolicy.input(added,stored,FIRST,ORIGINS).path("entries").size());
    }

    @Test void rejectsDuplicateIdsLabelsAndInvalidEntryTypes() {
        ObjectNode duplicateId=input();((ObjectNode)duplicateId.path("entries").get(1)).put("id",FIRST.toUpperCase());
        ObjectNode duplicateLabel=input();((ObjectNode)duplicateLabel.path("entries").get(1)).put("label"," common ");
        ObjectNode invalidId=input();((ObjectNode)invalidId.path("entries").get(1)).put("id","admin");
        ObjectNode invalidEnabled=input();((ObjectNode)invalidEnabled.path("entries").get(1)).put("enabled","false");
        ObjectNode nullEnabled=input();((ObjectNode)nullEnabled.path("entries").get(1)).putNull("enabled");
        ObjectNode badLabel=input();((ObjectNode)badLabel.path("entries").get(1)).put("label","x".repeat(121));
        ObjectNode badElement=input();((ArrayNode)badElement.path("entries")).add("bad");
        for(ObjectNode bad:new ObjectNode[]{duplicateId,duplicateLabel,invalidId,invalidEnabled,nullEnabled,badLabel,badElement})assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(bad,null,FIRST,ORIGINS));
    }

    @Test void rejectsMissingDisabledDefaultEmptyAndOversizedCollections() {
        ObjectNode unknown=input().put("defaultEntryId",THIRD);
        ObjectNode disabled=input();((ObjectNode)disabled.path("entries").get(0)).put("enabled",false);
        ObjectNode allDisabled=input();allDisabled.path("entries").forEach(e->((ObjectNode)e).put("enabled",false));
        ObjectNode empty=Json.object();empty.putArray("entries");
        ObjectNode wrongType=Json.object().put("entries","bad");
        ObjectNode oversized=input();for(int n=0;n<31;n++)((ArrayNode)oversized.path("entries")).add(entry(Json.id(),"入口"+n,true));
        for(ObjectNode bad:new ObjectNode[]{unknown,disabled,allDisabled,empty,wrongType,oversized})assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(bad,null,FIRST,ORIGINS));
    }

    @Test void validatesDisabledUrlsAndRejectsConflictingCompatibilityFields() {
        for(String url:new String[]{"https://evil.test/workspace","https://api.example.test/?token=secret","https://user:pass@api.example.test","http://api.example.test"}) {
            ObjectNode input=input();((ObjectNode)input.path("entries").get(1)).put("url",url).put("enabled",false);
            assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(input,null,FIRST,ORIGINS));
        }
        assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(input().put("url","https://api.example.test/wrong"),null,FIRST,ORIGINS));
        assertThrows(ApiException.class,()->ApiWorkspacePolicy.input(input().put("label","錯誤預設"),null,FIRST,ORIGINS));
        ObjectNode valid=input().put("url","https://api.example.test/#/project/Common").put("label","Common");
        assertEquals("Common",ApiWorkspacePolicy.input(valid,null,FIRST,ORIGINS).path("label").asText());
    }
}
