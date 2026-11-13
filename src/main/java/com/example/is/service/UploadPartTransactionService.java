package com.example.is.service;

import com.example.is.entity.UploadFileEntity;
import com.example.is.entity.UploadFileStatus;
import com.example.is.entity.UploadPartEntity;
import com.example.is.exception.UnathorizedExcpetion;
import com.example.is.exception.UploadingExcpetion;
import com.example.is.repository.UploadFileRepository;
import com.example.is.repository.UploadPartRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import software.amazon.awssdk.services.s3.model.CompletedPart;

@Service
public class UploadPartTransactionService {
    public record CompletionPlan(String objectKey, String s3UploadId, List<CompletedPart> parts, long expectedSize) {}
    public record CleanupPlan(String objectKey, String s3UploadId) {}
    private final UploadFileRepository files;
    private final UploadPartRepository parts;
    private final ImportHistoryService histories;

    public UploadPartTransactionService(UploadFileRepository files, UploadPartRepository parts, ImportHistoryService histories) {
        this.files = files;
        this.parts = parts;
        this.histories = histories;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public UploadFileEntity createIntent(String filename, String owner, String key, long size, Long chunkSize) {
        var file = new UploadFileEntity();
        file.setFileName(filename);
        file.setOwner(owner);
        file.setObjectKey(key);
        file.setExpectedSize(size);
        file.setChunkSize(chunkSize);
        file.setStatus(UploadFileStatus.CREATING);
        file.setExpired(Instant.now().plus(Duration.ofMinutes(5)));
        var saved = files.saveAndFlush(file);
        histories.recordPreparing(saved);
        return saved;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void activateUpload(int uploadId, String s3UploadId) {
        var file = files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (file.getStatus() != UploadFileStatus.CREATING) {
            throw new UploadingExcpetion("Создание загрузки уже завершено");
        }
        file.setS3UploadId(s3UploadId);
        file.setStatus(UploadFileStatus.UPLOADING);
        file.setExpired(Instant.now().plus(Duration.ofMinutes(5)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void prepareObjectUpload(int uploadId, String owner, long size) {
        var file = files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (!file.getOwner().equals(owner)) throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        if (file.getStatus() != UploadFileStatus.UPLOADING || file.getSize() != 0 || file.getChunkSize() != null
                || file.getS3UploadId() != null || file.getExpectedSize() == null || file.getExpectedSize() != size) {
            throw new UploadingExcpetion("Загрузка файла недоступна или его размер неверен");
        }
        file.setStatus(UploadFileStatus.STORING);
        file.setExpired(Instant.now().plus(Duration.ofMinutes(5)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirmObjectUpload(int uploadId) {
        var file = files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (file.getStatus() != UploadFileStatus.STORING) throw new UploadingExcpetion("Загрузка файла больше не активна");
        file.setSize(file.getExpectedSize());
        file.setStatus(UploadFileStatus.UPLOADING);
        file.setExpired(Instant.now().plus(Duration.ofMinutes(5)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Long reserve(int uploadId, String user, int number, long size) {
        UploadFileEntity file = files.findForUpdate(uploadId)
                .orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (!file.getOwner().equals(user)) {
            throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        }
        if (file.getStatus() != UploadFileStatus.UPLOADING || file.getS3UploadId() == null) {
            throw new UploadingExcpetion("Multipart-загрузка недоступна");
        }
        if (parts.existsByUpload_IdAndEtagIsNull(uploadId)) {
            throw new UploadingExcpetion("Предыдущая часть ещё не завершена");
        }
        UploadPartEntity part = new UploadPartEntity();
        part.setUpload(file);
        part.setPartNumber(number);
        part.setSize(size);
        return parts.saveAndFlush(part).getId();
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void confirm(int uploadId, Long partId, String etag, Instant expiresAt) {
        UploadFileEntity file = files.findForUpdate(uploadId)
                .orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (file.getStatus() != UploadFileStatus.UPLOADING) {
            throw new UploadingExcpetion("Загрузка больше не активна");
        }
        UploadPartEntity part = parts.findById(partId)
                .orElseThrow(() -> new UploadingExcpetion("Часть не найдена"));
        part.setEtag(etag);
        file.setExpired(expiresAt);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CompletionPlan prepareCompletion(int uploadId, String user) {
        UploadFileEntity file = files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));

        if (!file.getOwner().equals(user)) {
            throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        }

        if (file.getStatus() == UploadFileStatus.IMPORTING || file.getStatus() == UploadFileStatus.IMPORTED
                || file.getStatus() == UploadFileStatus.IMPORT_FAILED) {
            return null;
        }
        if (file.getStatus() == UploadFileStatus.UPLOADED) {
            histories.startProcessing(file);
            return null;
        }

        if (file.getStatus() != UploadFileStatus.UPLOADING && file.getStatus() != UploadFileStatus.COMPLETING) {
            throw new UploadingExcpetion("Загрузка недоступна для завершения: " + file.getStatus());
        }

        if (file.getS3UploadId() == null) {
            if (file.getChunkSize() != null || file.getExpectedSize() == null
                    || file.getSize() != file.getExpectedSize() || file.getSize() <= 0) {
                throw new UploadingExcpetion("Нет загруженного файла для завершения");
            }
            histories.startProcessing(file);
            return null;
        }

        var plan = completionPlan(uploadId, file);
        if (file.getStatus() != UploadFileStatus.COMPLETING) {
            file.setStatus(UploadFileStatus.COMPLETING);
            file.setExpired(Instant.now().plus(Duration.ofMinutes(5)));
        }
        return plan;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CompletionPlan prepareExpiredCompletion(int uploadId, Instant now) {
        var file = files.findAvailableForUpdate(uploadId).orElse(null);
        if (file == null || file.getStatus() != UploadFileStatus.COMPLETING
                || file.getExpired() == null || file.getExpired().isAfter(now)) {
            return null;
        }
        return completionPlan(uploadId, file);
    }

    private CompletionPlan completionPlan(int uploadId, UploadFileEntity file) {
        Long expected = file.getExpectedSize();
        Long chunkSize = file.getChunkSize();

        if (expected == null || expected <= 0 || chunkSize == null || chunkSize <= 0 || file.getS3UploadId() == null) {
            throw new UploadingExcpetion("Не задан план загрузки частей");
        }

        long count = (expected - 1) / chunkSize + 1;

        if (count > 10000) {
            throw new UploadingExcpetion("Слишком много частей");
        }

        List<UploadPartEntity> uploaded = parts.findByUpload_IdOrderByPartNumberAsc(uploadId);

        if (uploaded.size() != count) {
            throw new UploadingExcpetion("Загружены не все части");
        }

        for (int i = 0; i < uploaded.size(); i++) {
            UploadPartEntity part = uploaded.get(i);
            long expectedPartSize = i + 1 < count ? chunkSize : expected - (count - 1) * chunkSize;
            if (part.getPartNumber() != i + 1 || part.getEtag() == null || part.getEtag().isBlank()
                    || part.getSize() != expectedPartSize) {
                throw new UploadingExcpetion("Части отсутствуют, не подтверждены или имеют неверный размер");
            }
        }

        List<CompletedPart> completed = uploaded.stream()
                .map(part -> CompletedPart.builder().partNumber((int) part.getPartNumber()).eTag(part.getEtag()).build())
                .toList();
        return new CompletionPlan(file.getObjectKey(), file.getS3UploadId(), completed, expected);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finishCompletion(int uploadId) {
        UploadFileEntity file = files.findForUpdate(uploadId).orElseThrow(() -> new UploadingExcpetion("Загрузка не найдена"));
        if (file.getStatus() == UploadFileStatus.IMPORTING || file.getStatus() == UploadFileStatus.IMPORTED
                || file.getStatus() == UploadFileStatus.IMPORT_FAILED) {
            return;
        }
        if (file.getStatus() != UploadFileStatus.COMPLETING) {
            throw new UploadingExcpetion("Загрузка не находится в состоянии завершения");
        }
        file.setSize(file.getExpectedSize());
        parts.deleteByUpload_Id(uploadId);
        histories.startProcessing(file);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public CleanupPlan claimExpired(int uploadId, Instant now) {
        var file = files.findAvailableForUpdate(uploadId).orElse(null);
        if (file == null || file.getExpired() == null || file.getExpired().isAfter(now)
                || (file.getStatus() != UploadFileStatus.CREATING && file.getStatus() != UploadFileStatus.STORING
                    && file.getStatus() != UploadFileStatus.UPLOADING && file.getStatus() != UploadFileStatus.TO_DELETE)) {
            return null;
        }
        histories.failPreparing(file);
        file.setStatus(UploadFileStatus.TO_DELETE);
        return new CleanupPlan(file.getObjectKey(), file.getS3UploadId());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteCleanedUpload(int uploadId) {
        var file = files.findForUpdate(uploadId).orElse(null);
        if (file != null && file.getStatus() == UploadFileStatus.TO_DELETE) {
            parts.deleteByUpload_Id(uploadId);
            file.setStatus(UploadFileStatus.DELETED);
            file.setExpired(null);
            file.setProcessingToken(null);
            file.setLeaseUntil(null);
        }
    }
}
