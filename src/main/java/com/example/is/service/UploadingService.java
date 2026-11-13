package com.example.is.service;

import com.example.is.entity.UploadFileEntity;
import com.example.is.entity.UploadFileStatus;
import com.example.is.dto.upload.OpenFileMetadataDTO;
import com.example.is.exception.FileTooBigException;
import com.example.is.exception.UnathorizedExcpetion;
import com.example.is.exception.UploadingExcpetion;
import com.example.is.exception.UploadStorageException;
import com.example.is.repository.UploadFileRepository;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class UploadingService {
    private static final Duration UPLOAD_TIMEOUT = Duration.ofMinutes(5);
    private static final long CHUNK_SIZE = 32L * 1024 * 1024;
    private static final long MAX_FILE_SIZE = 200L * 1024 * 1024 * 1024;
    private final FileStorageService fileStorageService;
    private final UploadFileRepository uploadFileRepository;

    private final UploadPartTransactionService partTransactions;
    private final UploadFileCoordinateService coordinator;

    public UploadingService(FileStorageService fileStorageService, UploadFileRepository uploadFileRepository,
                            UploadPartTransactionService partTransactions, UploadFileCoordinateService coordinator) {
        this.fileStorageService = fileStorageService;
        this.uploadFileRepository = uploadFileRepository;
        this.partTransactions = partTransactions;
        this.coordinator = coordinator;
    }

    private String getObjectKey(String user) {
        return "/user/" + user + "/" + UUID.randomUUID().toString();
    }

    private UploadFileEntity getUploadFile(String user, int uploadId) {
        var uploadFile = uploadFileRepository.findById(uploadId).orElseThrow(() -> new UploadingExcpetion("Нет файла с id" +  uploadId));

        if(!uploadFile.getOwner().equals(user)) {
            throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        }

        return uploadFile;
    }


    public OpenFileMetadataDTO openFile(String filename, String user, long fileSize) {
        if (filename == null || filename.isBlank() || fileSize <= 0) {
            throw new IllegalArgumentException("Имя и положительный размер файла обязательны");
        }
        if (fileSize > MAX_FILE_SIZE) {
            throw new FileTooBigException();
        }

        boolean chunked = fileSize > CHUNK_SIZE;
        int chunkCount = chunked ? (int) ((fileSize - 1) / CHUNK_SIZE + 1) : 0;
        var objectKey = getObjectKey(user);

        var saved = partTransactions.createIntent(filename, user, objectKey, fileSize, chunked ? CHUNK_SIZE : null);
        try {
            String s3UploadId = chunked ? fileStorageService.startMultipartUpload(objectKey) : null;
            partTransactions.activateUpload(saved.getId(), s3UploadId);
        } catch (RuntimeException e) {
            coordinator.compensateUpload(saved.getId(), e);
            throw e;
        }
        return new OpenFileMetadataDTO(saved.getId(), chunked, saved.getChunkSize(), chunkCount);
    }

    private void checkChunkId(UploadFileEntity uploadFile, long chunkId) {
        Long expectedSize = uploadFile.getExpectedSize();
        Long chunkSize = uploadFile.getChunkSize();

        if (expectedSize == null || expectedSize <= 0 || chunkSize == null || chunkSize <= 0) {
            throw new UploadingExcpetion("Не задан план загрузки частей");
        }

        long chunkCount = (expectedSize - 1) / chunkSize + 1;

        if (chunkId < 1 || chunkId > chunkCount) {
            throw new UploadingExcpetion("Недопустимый номер части");
        }
    }

    public void uploadObjectOrChunk(MultipartFile file, String user, int uploadId, boolean isChunk, int chunkId) {
        var uploadFile = getUploadFile(user, uploadId);

        if(uploadFile.getStatus() != UploadFileStatus.UPLOADING) {
            throw new UploadingExcpetion("Файл уже загружен");
        }

        if (file.isEmpty()) {
            throw new UploadingExcpetion("Файл или часть не должны быть пустыми");
        }

        if (isChunk) {
            checkChunkId(uploadFile, chunkId);

            if (uploadFile.getS3UploadId() == null) {
                throw new UploadingExcpetion("Multipart-загрузка не начата");
            }
            long count = (uploadFile.getExpectedSize() - 1) / uploadFile.getChunkSize() + 1;
            long expectedPartSize = chunkId < count ? uploadFile.getChunkSize() : uploadFile.getExpectedSize() - (count - 1) * uploadFile.getChunkSize();
            if (file.getSize() != expectedPartSize) {
                throw new UploadingExcpetion("Неверный размер части");
            }
            uploadChunk(uploadFile, file, chunkId, user);
            return;
        }

        else {
            if (uploadFile.getChunkSize() != null || uploadFile.getS3UploadId() != null) {
                throw new UploadingExcpetion("Для этой загрузки нужны части");
            }
            if (uploadFile.getSize() > 0) {
                throw new UploadingExcpetion("Файл уже загружен");
            }

            if (uploadFile.getExpectedSize() != null && uploadFile.getExpectedSize() != file.getSize()) {
                throw new UploadingExcpetion("Размер файла не совпадает с ожидаемым");
            }
        }

        partTransactions.prepareObjectUpload(uploadId, user, file.getSize());
        try {
            try (InputStream inputStream = file.getInputStream()) {
                fileStorageService.uploadObject(uploadFile.getObjectKey(), inputStream, file.getSize());
            }

            partTransactions.confirmObjectUpload(uploadId);
        } catch (Exception e) {
            coordinator.compensateUpload(uploadId, e);
            throw new UploadStorageException("Не удалось сохранить файл", e);
        }
    }

    private void uploadChunk(UploadFileEntity uploadFile, MultipartFile file, int chunkId, String user) {
        Long partId = partTransactions.reserve(uploadFile.getId(), user, chunkId, file.getSize());
        String etag;
        try (InputStream stream = file.getInputStream()) {
            etag = fileStorageService.uploadPart(uploadFile.getObjectKey(), uploadFile.getS3UploadId(), chunkId, stream, file.getSize());
            if (etag == null || etag.isBlank()) {
                throw new UploadingExcpetion("Хранилище не вернуло ETag");
            }
        } catch (Exception e) {
            coordinator.compensateUpload(uploadFile.getId(), e);
            throw new UploadStorageException("Не удалось загрузить часть", e);
        }

        partTransactions.confirm(uploadFile.getId(), partId, etag, Instant.now().plus(UPLOAD_TIMEOUT));
    }

    public void finishUpload(String user, int uploadId) {
        var plan = partTransactions.prepareCompletion(uploadId, user);
        if (plan == null) {
            return;
        }
        completeUpload(uploadId, plan);
    }

    public boolean recoverExpiredCompletion(int uploadId, Instant now) {
        var plan = partTransactions.prepareExpiredCompletion(uploadId, now);
        if (plan == null) {
            return false;
        }
        completeUpload(uploadId, plan);
        return true;
    }

    private void completeUpload(int uploadId, UploadPartTransactionService.CompletionPlan plan) {
        try {
            fileStorageService.completeMultipartUpload(plan.objectKey(), plan.s3UploadId(), plan.parts(), plan.expectedSize());
        } catch (RuntimeException failure) {
            throw new UploadStorageException("Не удалось завершить загрузку. Сервер повторит попытку автоматически", failure);
        }
        partTransactions.finishCompletion(uploadId);
    }
}
