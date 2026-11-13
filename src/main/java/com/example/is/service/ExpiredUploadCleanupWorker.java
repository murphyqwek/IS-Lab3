package com.example.is.service;

import com.example.is.entity.UploadFileStatus;
import com.example.is.repository.UploadFileRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ExpiredUploadCleanupWorker {
    private static final Logger log = LoggerFactory.getLogger(ExpiredUploadCleanupWorker.class);
    private final UploadFileRepository files;
    private final UploadPartTransactionService transactions;
    private final FileStorageService storage;
    private final ImportHistoryService histories;
    private final UploadingService uploading;

    public ExpiredUploadCleanupWorker(UploadFileRepository files, UploadPartTransactionService transactions,
                                      FileStorageService storage, ImportHistoryService histories, UploadingService uploading) {
        this.files = files;
        this.transactions = transactions;
        this.storage = storage;
        this.histories = histories;
        this.uploading = uploading;
    }

    @Scheduled(fixedDelayString = "${import.recovery.cleanup-delay-ms:5000}", initialDelay = 5000)
    public void cleanupExpired() {
        var ids = files.findExpiredIds(Instant.now(), List.of(
                UploadFileStatus.CREATING, UploadFileStatus.STORING, UploadFileStatus.UPLOADING,
                UploadFileStatus.COMPLETING, UploadFileStatus.IMPORTING, UploadFileStatus.TO_DELETE));
        for (int id : ids) {
            try {
                if (uploading.recoverExpiredCompletion(id, Instant.now())) {
                    continue;
                }
                histories.failExpiredProcessing(id, Instant.now());
                var plan = transactions.claimExpired(id, Instant.now());
                if (plan == null) {
                    continue;
                }
                storage.cleanupUpload(plan.objectKey(), plan.s3UploadId());
                transactions.deleteCleanedUpload(id);
            } catch (Exception e) {
                log.warn("Could not clean up expired upload {}; will retry", id, e);
            }
        }
    }
}
