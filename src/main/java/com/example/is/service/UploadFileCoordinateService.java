package com.example.is.service;

import com.example.is.exception.*;
import java.io.InputStream;
import org.springframework.stereotype.Service;

@Service
public class UploadFileCoordinateService {
    private final FileStorageService storage;
    private final UploadedFileStateService states;
    private final ParsingUploadedService parser;
    private final ImportHistoryService histories;

    public UploadFileCoordinateService(FileStorageService storage, UploadedFileStateService states,
                                       ParsingUploadedService parser, ImportHistoryService histories) {
        this.storage = storage;
        this.states = states;
        this.parser = parser;
        this.histories = histories;
    }

    public void importFile(int uploadId) {
        var claim = states.claimProcessing(uploadId);
        if (claim == null) return;
        try {
            parseWithRetries(uploadId, claim);
        } catch (RuntimeException failure) {
            try {
                histories.failProcessing(uploadId, claim.token(), failure.getMessage(), failureStatus(failure));
            } catch (RuntimeException unavailable) {
                failure.addSuppressed(unavailable);
            }
            throw failure;
        }
    }

    private void parseWithRetries(int uploadId, UploadedFileStateService.ImportFile claim) {
        for (int attempt = 0; ; attempt++) {
            InputStream input = null;
            try {
                input = storage.openStream(claim.objectKey());
                parser.parseAndImport(uploadId, claim.token(), input);
                return;
            } catch (RuntimeException failure) {
                if (!serializationFailure(failure) || attempt >= 4) throw failure;
                try { Thread.sleep(50L * (attempt + 1)); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Повтор импорта прерван", interrupted);
                }
            } finally {
                if (input != null) {
                    try { input.close(); } catch (java.io.IOException ignored) { }
                }
            }
        }
    }

    private boolean serializationFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql) {
                for (; sql != null; sql = sql.getNextException()) {
                    if ("40001".equals(sql.getSQLState()) || "40P01".equals(sql.getSQLState())) return true;
                }
            }
        }
        return false;
    }

    public void compensateUpload(int uploadId, Throwable failure) {
        try {
            states.markForDeletion(uploadId);
        } catch (RuntimeException unavailable) {
            failure.addSuppressed(unavailable);
        }
    }

    private int failureStatus(RuntimeException failure) {
        if (serializationFailure(failure)) return 409;
        if (failure instanceof BusinessConstraintsException) return 409;
        if (failure instanceof FileImportException
                || failure instanceof InvalidReferenceException || failure instanceof jakarta.validation.ValidationException) return 400;
        if (failure instanceof org.springframework.dao.ConcurrencyFailureException || failure instanceof UploadingExcpetion) return 409;
        if (failure instanceof software.amazon.awssdk.core.exception.SdkException || failure instanceof UploadStorageException) return 503;
        return 500;
    }
}
