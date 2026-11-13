package com.example.is.exception;

import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.core.exception.SdkException;

@RestControllerAdvice
public class UploadExceptionHandler {
    @ExceptionHandler(UnathorizedExcpetion.class)
    public ResponseEntity<?> forbidden(UnathorizedExcpetion failure) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", failure.getMessage()));
    }
    @ExceptionHandler(UploadingExcpetion.class)
    public ResponseEntity<?> conflict(UploadingExcpetion failure) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", failure.getMessage()));
    }
    @ExceptionHandler({UploadStorageException.class, SdkException.class})
    public ResponseEntity<?> unavailable(RuntimeException failure) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("message",
                failure instanceof UploadStorageException ? failure.getMessage() : "Хранилище временно недоступно"));
    }
    @ExceptionHandler(LegacyImportException.class)
    public ResponseEntity<?> legacy(LegacyImportException failure) {
        return ResponseEntity.status(failure.getStatus()).body(Map.of("message", failure.getMessage()));
    }
}
