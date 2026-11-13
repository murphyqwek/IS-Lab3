package com.example.is.exception;

import com.example.is.controller.UploadingController;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import software.amazon.awssdk.core.exception.SdkException;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = UploadingController.class)
public class UploadingExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(UploadingExceptionHandler.class);

    @ExceptionHandler(FileTooBigException.class)
    public ResponseEntity<Map<String, String>> fileTooBig(FileTooBigException exception) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE)
                .body(Map.of("code", "TOO_BIG", "message", "Размер файла не должен превышать 200 ГиБ"));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> invalidArgument(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(Map.of("message", exception.getMessage()));
    }

    @ExceptionHandler(UnathorizedExcpetion.class)
    public ResponseEntity<Map<String, String>> forbidden(UnathorizedExcpetion exception) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("message", exception.getMessage()));
    }

    @ExceptionHandler(UploadingExcpetion.class)
    public ResponseEntity<Map<String, String>> uploadConflict(UploadingExcpetion exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", exception.getMessage()));
    }

    @ExceptionHandler({UploadStorageException.class, SdkException.class})
    public ResponseEntity<Map<String, String>> storageUnavailable(RuntimeException exception) {
        log.warn("Upload storage operation failed", exception);
        String message = exception instanceof UploadStorageException ? exception.getMessage()
                : "Хранилище временно недоступно. Повторите попытку позже";
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("message", message));
    }
}
