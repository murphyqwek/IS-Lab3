package com.example.is.service;

import com.example.is.entity.ImportHistoryStatus;
import com.example.is.entity.UploadFileStatus;
import com.example.is.exception.ResourceNotFoundException;
import com.example.is.exception.UnathorizedExcpetion;
import com.example.is.repository.ImportHistoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ImportDownloadService {
    private final ImportHistoryRepository histories;

    public ImportDownloadService(ImportHistoryRepository histories) { this.histories = histories; }

    public record Download(String objectKey, String filename, long size) {}

    @Transactional(readOnly = true)
    public Download authorize(long historyId, String username) {
        var history = histories.findById(historyId).orElseThrow(() -> new ResourceNotFoundException("Запись импорта не найдена"));

        if (!username.equals(history.getUsername())) {
            throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        }

        var file = history.getUploadedFile();

        if (file == null) {
            throw new ResourceNotFoundException("Для этого импорта файл не сохранён");
        }

        if (!username.equals(file.getOwner())) {
            throw new UnathorizedExcpetion("Файл не принадлежит пользователю");
        }

        if (history.getStatus() != ImportHistoryStatus.SUCCESS || file.getStatus() != UploadFileStatus.IMPORTED) {
            throw new ResourceNotFoundException("Файл этого импорта недоступен для скачивания");
        }

        String filename = file.getFileName().replace('\\', '/');
        filename = filename.substring(filename.lastIndexOf('/') + 1).replace("\r", "").replace("\n", "");

        return new Download(file.getObjectKey(), filename.isBlank() ? "import.json" : filename, file.getSize());
    }
}
