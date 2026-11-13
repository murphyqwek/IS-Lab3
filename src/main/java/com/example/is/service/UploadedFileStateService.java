package com.example.is.service;

import com.example.is.entity.UploadFileEntity;
import com.example.is.entity.UploadFileStatus;
import com.example.is.exception.UploadingExcpetion;
import com.example.is.repository.UploadFileRepository;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UploadedFileStateService {
    private final UploadFileRepository files;
    private final ImportHistoryService histories;

    public record ImportFile(int id, String objectKey, String token) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ImportFile claimProcessing(int uploadId) {
        var file = files.findAvailableForUpdate(uploadId).orElse(null);
        var now = Instant.now();
        if (file == null || file.getStatus() != UploadFileStatus.IMPORTING || file.getExpired() == null
                || !file.getExpired().isAfter(now)
                || (file.getProcessingToken() != null && file.getLeaseUntil() != null && file.getLeaseUntil().isAfter(now))) {
            return null;
        }

        String token = UUID.randomUUID().toString();
        file.setProcessingToken(token);
        file.setLeaseUntil(now.plusSeconds(120));

        return new ImportFile(file.getId(), file.getObjectKey(), token);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void lockProcessingFile(int uploadId, String token) {
        requireProcessing(lockFile(uploadId), token);
    }

    public UploadedFileStateService(UploadFileRepository files, ImportHistoryService histories) {
        this.files = files;
        this.histories = histories;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    public ImportFile getProcessingFile(int uploadId) {
        UploadFileEntity file = files.findById(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));

        if (file.getStatus() != UploadFileStatus.IMPORTING || file.getExpired() == null || !file.getExpired().isAfter(Instant.now())) {
            throw new UploadingExcpetion("Обработка не активна или срок истёк");
        }
        return new ImportFile(file.getId(), file.getObjectKey(), file.getProcessingToken());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markImported(int uploadId, String token) {
        var file = lockFile(uploadId);
        requireProcessing(file, token);
        file.setStatus(UploadFileStatus.IMPORTED);
        file.setExpired(null);
        file.setProcessingToken(null);
        file.setLeaseUntil(null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void markImportFailed(int uploadId) {
        finishImport(uploadId, UploadFileStatus.IMPORT_FAILED);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markForDeletion(int uploadId) {
        var file = files.findForUpdate(uploadId).orElse(null);
        if (file == null) {
            return;
        }
        if (file.getStatus() != UploadFileStatus.CREATING && file.getStatus() != UploadFileStatus.STORING
                && file.getStatus() != UploadFileStatus.UPLOADING && file.getStatus() != UploadFileStatus.TO_DELETE) {
            throw new UploadingExcpetion("Файл нельзя пометить для компенсационного удаления");
        }
        file.setStatus(UploadFileStatus.TO_DELETE);
        file.setExpired(Instant.now());
        histories.failPreparing(file);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteAfterStorageCleanup(int uploadId) {
        var file = files.findForUpdate(uploadId).orElse(null);
        if (file == null) {
            return;
        }
        if (file.getStatus() != UploadFileStatus.TO_DELETE) {
            throw new UploadingExcpetion("Состояние файла изменилось, запись не удалена");
        }
        file.setStatus(UploadFileStatus.DELETED);
        file.setExpired(null);
    }

    private void finishImport(int uploadId, UploadFileStatus result) {
        UploadFileEntity file = lockFile(uploadId);
        if (file.getStatus() != UploadFileStatus.IMPORTING) {
            throw new UploadingExcpetion("Файл больше не находится в состоянии импорта");
        }
        if (result == UploadFileStatus.IMPORTED && (file.getExpired() == null || !file.getExpired().isAfter(Instant.now()))) {
            throw new UploadingExcpetion("Срок обработки истёк");
        }
        file.setStatus(result);
        file.setExpired(null);
    }

    private UploadFileEntity lockFile(int uploadId) {
        return files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
    }

    private void requireProcessing(UploadFileEntity file, String token) {
        if (file.getStatus() != UploadFileStatus.IMPORTING || token == null || !token.equals(file.getProcessingToken())
                || file.getExpired() == null || !file.getExpired().isAfter(Instant.now())) {
            throw new UploadingExcpetion("Операция импорта больше не активна");
        }
    }
}
