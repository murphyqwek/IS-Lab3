package com.example.is.service;

import com.example.is.dto.UploadedFileReadyEvent;
import com.example.is.dto.history.ImportHistoryDTO;
import com.example.is.dto.response.CursorPage;
import com.example.is.dto.response.ImportHistoryResponse;
import com.example.is.entity.ImportHistory;
import com.example.is.entity.ImportHistoryStatus;
import com.example.is.entity.UserRole;
import com.example.is.entity.UploadFileEntity;
import com.example.is.entity.UploadFileStatus;
import com.example.is.exception.UploadingExcpetion;
import com.example.is.repository.UploadFileRepository;
import org.springframework.context.ApplicationEventPublisher;
import java.time.Duration;
import java.time.Instant;
import com.example.is.mapper.ImportHistoryMapper;
import com.example.is.repository.ImportHistoryRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;

import java.util.List;

@Service
public class ImportHistoryService {
    private final ImportHistoryRepository importHistoryRepository;
    private final ImportHistoryMapper mapper;
    private final UploadFileRepository files;
    private final ApplicationEventPublisher events;

    public ImportHistoryService(ImportHistoryRepository importHistoryRepository, ImportHistoryMapper mapper,
                                UploadFileRepository files, ApplicationEventPublisher events) {
        this.importHistoryRepository = importHistoryRepository;
        this.mapper = mapper;
        this.files = files;
        this.events = events;
    }

    private List<ImportHistory> getPageUser(ImportHistoryDTO dto, Pageable pageable) {
        List<ImportHistory> histories;

        if (dto.cursorCreatedAt() == null && dto.cursorId() == null) {
            histories = importHistoryRepository.findFirstPageUser(dto.username(), pageable);
        }
        else {
            histories = importHistoryRepository.findNextPageUser(
                    dto.cursorCreatedAt(),
                    dto.cursorId(),
                    dto.username(),
                    pageable
            );
        }

        return histories;
    }

    private List<ImportHistory> getPageAdmin(ImportHistoryDTO dto, Pageable pageable) {
        List<ImportHistory> histories;

        if (dto.cursorCreatedAt() == null && dto.cursorId() == null) {
            histories = importHistoryRepository.findFirstPage(pageable);
        }
        else {
            histories = importHistoryRepository.findNextPage(
                    dto.cursorCreatedAt(),
                    dto.cursorId(),
                    pageable
            );
        }

        return histories;
    }

    @Transactional(readOnly = true)
    public CursorPage<ImportHistoryResponse> getHistory(ImportHistoryDTO dto) {
        Pageable pageable = PageRequest.of(0, dto.size() + 1);

        List<ImportHistory> histories;

        if(dto.role() == UserRole.ADMIN) {
            histories = getPageAdmin(dto, pageable);
        }
        else {
            histories = getPageUser(dto, pageable);
        }

        boolean hasNext = histories.size() > dto.size();

        if (hasNext) {
            histories = histories.subList(0, dto.size());
        }

        List<ImportHistoryResponse> content = histories.stream().map(mapper::mapToResponse).toList();

        if (histories.isEmpty()) {
            return new CursorPage<>(content, null, null, false);
        }

        ImportHistory last = histories.get(histories.size() - 1);

        return new CursorPage<>(
                content,
                hasNext ? last.getId() : null,
                hasNext ? last.getCreatedAt() : null,
                hasNext
        );
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public void saveSuccess(String username, int countAdded) {
        ImportHistory importHistory = new ImportHistory();

        importHistory.setUsername(username);
        importHistory.setImportedObjectsCount(countAdded);
        importHistory.setStatus(ImportHistoryStatus.SUCCESS);

        importHistoryRepository.save(importHistory);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveFailed(String username) {
        ImportHistory importHistory = new ImportHistory();
        importHistory.setUsername(username);
        importHistory.setImportedObjectsCount(0);
        importHistory.setStatus(ImportHistoryStatus.FAILED);
        importHistoryRepository.save(importHistory);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPreparing(UploadFileEntity file) {
        ImportHistory history = new ImportHistory();
        history.setUsername(file.getOwner());
        history.setImportedObjectsCount(0);
        history.setStatus(ImportHistoryStatus.PROCESSING);
        history.setUploadedFile(file);
        importHistoryRepository.save(history);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void startProcessing(UploadFileEntity file) {
        if (importHistoryRepository.findByUploadedFile_Id(file.getId()).isEmpty()) recordPreparing(file);
        file.setStatus(UploadFileStatus.IMPORTING);
        file.setExpired(Instant.now().plus(Duration.ofHours(1)));
        file.setProcessingToken(null);
        file.setLeaseUntil(null);
        events.publishEvent(new UploadedFileReadyEvent(file.getId()));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void failPreparing(UploadFileEntity file) {
        importHistoryRepository.findByUploadedFile_Id(file.getId()).ifPresent(history -> {
            if (history.getStatus() == ImportHistoryStatus.PROCESSING) {
                history.setStatus(ImportHistoryStatus.FAILED);
                history.setImportedObjectsCount(0);
                history.setErrorMessage("Не удалось загрузить файл");
                history.setFailureHttpStatus(503);
            }
        });
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void completeProcessing(int uploadId, int count) {
        var history = processingHistory(uploadId);
        history.setImportedObjectsCount(count);
        history.setStatus(ImportHistoryStatus.SUCCESS);
        history.setErrorMessage(null);
        history.setFailureHttpStatus(null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failProcessing(int uploadId, String token, String message, int httpStatus) {
        var file = files.findForUpdate(uploadId).orElse(null);
        if (file == null || file.getStatus() != UploadFileStatus.IMPORTING
                || token == null || !token.equals(file.getProcessingToken())) {
            return false;
        }
        fail(file, message, httpStatus);
        return true;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean failExpiredProcessing(int uploadId, Instant now) {
        var file = files.findAvailableForUpdate(uploadId).orElse(null);
        if (file == null || file.getStatus() != UploadFileStatus.IMPORTING
                || file.getExpired() == null || file.getExpired().isAfter(now)) {
            return false;
        }
        fail(file, "Не удалось обработать файл за отведённое время", 503);
        return true;
    }

    private void fail(UploadFileEntity file, String message, int httpStatus) {
        var history = processingHistory(file.getId());
        history.setStatus(ImportHistoryStatus.FAILED);
        history.setImportedObjectsCount(0);
        String error = message == null ? "Не удалось обработать файл" : message;
        history.setErrorMessage(error.substring(0, Math.min(error.length(), 1000)));
        history.setFailureHttpStatus(httpStatus);
        file.setStatus(UploadFileStatus.TO_DELETE);
        file.setExpired(Instant.now());
        file.setProcessingToken(null);
        file.setLeaseUntil(null);
    }

    private ImportHistory processingHistory(int uploadId) {
        var history = importHistoryRepository.findByUploadedFile_Id(uploadId)
                .orElseThrow(() -> new UploadingExcpetion("История обработки файла не найдена"));
        if (history.getStatus() != ImportHistoryStatus.PROCESSING) {
            throw new UploadingExcpetion("Обработка уже завершена");
        }
        return history;
    }

    public record Outcome(ImportHistoryStatus status, String errorMessage, Integer httpStatus) {}

    @Transactional(readOnly = true)
    public Outcome getOutcome(int uploadId) {
        var history = importHistoryRepository.findByUploadedFile_Id(uploadId)
                .orElseThrow(() -> new UploadingExcpetion("История импорта не найдена"));
        return new Outcome(history.getStatus(), history.getErrorMessage(), history.getFailureHttpStatus());
    }
}
