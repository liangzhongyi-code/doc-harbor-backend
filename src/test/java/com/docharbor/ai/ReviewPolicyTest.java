package com.docharbor.ai;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ReviewPolicyTest {
    @Test void T10_queuedJobRequiresConfirmationAfterDestinationChanges() {
        var job=Json.object().put("redactedText","原型內容").put("sourceHash",ReviewPolicy.snapshotHash("原型內容","https://original.example/check","model-a"));
        assertTrue(ReviewPolicy.confirmedForConfiguration(job,"https://original.example/check","model-a"));
        assertFalse(ReviewPolicy.confirmedForConfiguration(job,"https://new.example/check","model-a"));
        assertFalse(ReviewPolicy.confirmedForConfiguration(job,"https://original.example/check","model-b"));
        assertFalse(ReviewPolicy.confirmedForConfiguration(job.deepCopy().put("redactedText","變更內容"),"https://original.example/check","model-a"));
    }
    @Test void T10_hashBindsContentModelAndDestination() {
        String hash=ReviewPolicy.snapshotHash("hello","https://provider/a","model");
        assertEquals(hash,ReviewPolicy.snapshotHash("hello","https://provider/a","model"));
        assertNotEquals(hash,ReviewPolicy.snapshotHash("hello","https://provider/b","model"));
        assertNotEquals(hash,ReviewPolicy.snapshotHash("hello","https://provider/a","new-model"));
        assertNotEquals(hash,ReviewPolicy.snapshotHash("changed","https://provider/a","model"));
    }
    @Test void T10_rejectsLikelySecretsAndOversizeRatherThanSilentlySending() {
        assertThrows(ApiException.class,()->ReviewPolicy.validateText("Authorization: Bearer secret"));
        assertThrows(ApiException.class,()->ReviewPolicy.validateText("password=hunter2"));
        assertThrows(ApiException.class,()->ReviewPolicy.validateText("x".repeat(50001)));
        assertDoesNotThrow(()->ReviewPolicy.validateText("登入失敗時，使用者看到重試按鈕。"));
    }
}
