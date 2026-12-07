package com.storage.service.api;

import java.time.Instant;
import java.util.List;

import com.storage.service.model.StoredFile;
import com.storage.service.model.Visibility;

public record FileResponse(
        String id,
        String filename,
        String contentType,
        Visibility visibility,
        List<String> tags,
        Instant uploadedAt,
        long size,
        String downloadUrl) {

    public static FileResponse from(StoredFile file) {
        return new FileResponse(file.getId(), file.getFilename(), file.getContentType(), file.getVisibility(),
                file.getTags(), file.getUploadedAt(), file.getSize(), "/api/download/" + file.getDownloadToken());
    }
}
