package com.docharbor.core;

public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    public ApiException(int status, String code, String message) { super(message); this.status = status; this.code = code; }
    public int status() { return status; }
    public String code() { return code; }
    public static ApiException invalid(String message) { return new ApiException(422, "INVALID_INPUT", message); }
    public static ApiException missing() { return new ApiException(404, "NOT_FOUND", "資料不存在或目前無法使用。"); }
    public static ApiException conflict() { return new ApiException(409, "REVISION_CONFLICT", "資料已被修改，請重新載入後再試。"); }
}
