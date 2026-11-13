package com.example.is.exception;

public class LegacyImportException extends RuntimeException {
    private final int status;
    public LegacyImportException(int status, String message) { super(message); this.status = status; }
    public int getStatus() { return status; }
}
