package com.docharbor.ai;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.TxService;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import com.fasterxml.jackson.databind.JsonNode;

public final class ReviewPolicy {
    private ReviewPolicy() {}
    private static final Pattern SECRETS=Pattern.compile("(?i)(?:authorization\\s*[:=]\\s*\\S+|(?:password|passwd|secret|api[_-]?key|access[_-]?token)\\s*[:=]\\s*\\S+|-----BEGIN [A-Z ]*PRIVATE KEY-----|sk-[a-zA-Z0-9_-]{16,})");
    public static boolean confirmedForConfiguration(JsonNode job,String endpoint,String model) {
        return job.path("sourceHash").asText().equals(snapshotHash(job.path("redactedText").asText(),endpoint,model));
    }
    public static String snapshotHash(String text,String endpoint,String model) {
        return TxService.sha256(Json.object().put("policyVersion",1).put("text",text).put("endpoint",endpoint).put("model",model).toString().getBytes(StandardCharsets.UTF_8));
    }
    public static void validateText(String text) {
        if(text==null||text.isBlank()||text.length()>50000)throw ApiException.invalid("送審文字不可為空，且上限為 50,000 字元。");
        if(SECRETS.matcher(text).find())throw new ApiException(422,"POSSIBLE_SECRET","內容可能包含秘密，請先移除後重新預覽。");
    }
}
