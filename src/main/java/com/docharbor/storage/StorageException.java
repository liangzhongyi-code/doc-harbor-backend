package com.docharbor.storage;

public class StorageException extends RuntimeException {
    private final int status;
    private final String code;

    public StorageException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
    public StorageException(int status, String code, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
        this.code = code;
    }
    public int status() { return status; }
    public String code() { return code; }
}
