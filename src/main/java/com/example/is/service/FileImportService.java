package com.example.is.service;

import com.example.is.entity.ImportHistoryStatus;
import com.example.is.exception.FileImportException;
import com.example.is.exception.LegacyImportException;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class FileImportService {
    private final UploadingService uploading;
    private final UploadFileCoordinateService coordinator;
    private final ImportHistoryService histories;

    public FileImportService(UploadingService uploading, UploadFileCoordinateService coordinator, ImportHistoryService histories) {
        this.uploading = uploading;
        this.coordinator = coordinator;
        this.histories = histories;
    }

    public void importFile(MultipartFile file, String username) {
        if (file == null || file.isEmpty()) throw new FileImportException("Файл пуст");
        var plan = uploading.openFile(file.getOriginalFilename() == null ? "import.json" : file.getOriginalFilename(), username, file.getSize());
        uploading.uploadObjectOrChunk(file, username, plan.uploadId(), false, 0);
        uploading.finishUpload(username, plan.uploadId());
        try {
            coordinator.importFile(plan.uploadId());
        } catch (RuntimeException failure) {
            var outcome = histories.getOutcome(plan.uploadId());
            if (outcome.status() == ImportHistoryStatus.SUCCESS) return;
            if (outcome.status() == ImportHistoryStatus.FAILED) {
                throw new LegacyImportException(outcome.httpStatus() == null ? 500 : outcome.httpStatus(), outcome.errorMessage());
            }
        }
        long deadline = System.nanoTime() + java.time.Duration.ofMinutes(2).toNanos();
        while (System.nanoTime() < deadline) {
            var outcome = histories.getOutcome(plan.uploadId());
            if (outcome.status() == ImportHistoryStatus.SUCCESS) return;
            if (outcome.status() == ImportHistoryStatus.FAILED) {
                throw new LegacyImportException(outcome.httpStatus() == null ? 500 : outcome.httpStatus(), outcome.errorMessage());
            }
            try { Thread.sleep(200); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new LegacyImportException(503, "Ожидание импорта прервано. Результат доступен в истории");
            }
        }
        throw new LegacyImportException(503, "Импорт продолжается. Результат доступен в истории");
    }
}
