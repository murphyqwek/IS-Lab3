package com.example.is.service;

import com.example.is.dto.UploadedFileReadyEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class UploadedFileImportListener {
    private final TaskExecutor executor;
    private final UploadFileCoordinateService coordinator;
    private final Set<Integer> queued = ConcurrentHashMap.newKeySet();

    public UploadedFileImportListener(@Qualifier("fileImportExecutor") TaskExecutor executor,
                                      UploadFileCoordinateService coordinator) {
        this.executor = executor;
        this.coordinator = coordinator;
    }

    @TransactionalEventListener
    public void onFileReady(UploadedFileReadyEvent event) {
        submit(event.uploadId());
    }

    public void submit(int uploadId) {
        if (!queued.add(uploadId)) return;
        try {
            executor.execute(() -> {
                try {
                    coordinator.importFile(uploadId);
                } catch (RuntimeException failure) {
                } finally {
                    queued.remove(uploadId);
                }
            });
        } catch (TaskRejectedException rejected) {
            queued.remove(uploadId);
        }
    }
}
