package com.example.is.controller;

import com.example.is.dto.upload.OpenFileMetadataDTO;
import com.example.is.service.UploadingService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/uploading")
public class UploadingController {
   private final UploadingService uploadingService;

    public UploadingController(UploadingService uploadingService) {
        this.uploadingService = uploadingService;
    }

    @PostMapping("/open")
    public OpenFileMetadataDTO openFile(@RequestParam String filename, @RequestParam long fileSize,
                                        Authentication authentication) {
        String username = authentication.getName();

        return uploadingService.openFile(filename, username, fileSize);
    }

    @PostMapping
    public ResponseEntity<Void> uploadChunk(@RequestParam int id, @RequestParam MultipartFile file,
                                         @RequestParam boolean isChunk, @RequestParam(defaultValue = "0") int chunkId,
                                         Authentication authentication) {
        String username = authentication.getName();

        uploadingService.uploadObjectOrChunk(file, username, id, isChunk, chunkId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/complete")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void finishUpload(@PathVariable int id, Authentication authentication) {
        uploadingService.finishUpload(authentication.getName(), id);
    }

}
