package com.example.is.worker;

import com.example.is.entity.UploadFileStatus;
import com.example.is.repository.UploadFileRepository;
import java.time.Instant;

import com.example.is.service.UploadedFileImportListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DurableImportWorker {
    private final UploadFileRepository files;
    private final UploadedFileImportListener dispatcher;

    public DurableImportWorker(UploadFileRepository files, UploadedFileImportListener dispatcher) {
        this.files = files;
        this.dispatcher = dispatcher;
    }

    @Scheduled(fixedDelayString = "${import.recovery.dispatch-delay-ms:2000}",
            initialDelayString = "${import.recovery.initial-delay-ms:2000}")
    public void resumeImports() {
        files.findReadyForImport(UploadFileStatus.IMPORTING, Instant.now(), PageRequest.of(0, 16))
                .forEach(dispatcher::submit);
    }
}
