package com.example.is.controller;

import com.example.is.exception.ResourceNotFoundException;
import com.example.is.exception.UploadStorageException;
import com.example.is.service.FileStorageService;
import com.example.is.service.ImportDownloadService;
import java.nio.charset.StandardCharsets;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.model.S3Exception;

@RestController
@RequestMapping("/api/history")
public class ImportDownloadController {
    private final ImportDownloadService downloads;
    private final FileStorageService storage;

    public ImportDownloadController(ImportDownloadService downloads, FileStorageService storage) {
        this.downloads = downloads;
        this.storage = storage;
    }

    @GetMapping("/{id}/file")
    public ResponseEntity<InputStreamResource> download(@PathVariable long id, Authentication authentication) {
        var file = downloads.authorize(id, authentication.getName());

        try {
            var stream = storage.openStream(file.objectKey());
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(file.size())
                    .cacheControl(CacheControl.noStore())
                    .header("X-Content-Type-Options", "nosniff")
                    .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                            .filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                    .body(new InputStreamResource(stream));
        } catch (S3Exception failure) {
            if (failure.statusCode() == 404) throw new ResourceNotFoundException("Файл не найден в хранилище");
            throw new UploadStorageException("Хранилище временно недоступно", failure);
        } catch (SdkException failure) {
            throw new UploadStorageException("Хранилище временно недоступно", failure);
        }
    }
}
