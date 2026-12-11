package com.storage.service.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.validation.Valid;

import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.bind.annotation.RequestBody;

import com.storage.service.model.StoredFile;
import com.storage.service.model.StoredFilePage;
import com.storage.service.model.Visibility;
import com.storage.service.service.StoredFileService;

@RestController
@RequestMapping("/api")
public class FilesController {
    private final StoredFileService service;

    public FilesController(StoredFileService service) {
        this.service = service;
    }

    @PostMapping(path = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<FileResponse> upload(
            @RequestHeader("X-User-Id") String ownerId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) String filename,
            @RequestParam(defaultValue = "PRIVATE") Visibility visibility,
            @RequestParam(required = false) java.util.List<String> tags,
            @RequestParam(required = false) String contentType) throws IOException {
        String finalFilename = filename == null ? file.getOriginalFilename() : filename;
        String normalizedContentType = StoredFileService.normalizeProvidedContentType(contentType);
        StoredFile storedFile = service.upload(ownerId, finalFilename, visibility, tags, normalizedContentType,
                file.getInputStream());
        FileResponse response = FileResponse.from(storedFile);
        return ResponseEntity.created(java.net.URI.create(response.downloadUrl())).body(response);
    }

    @GetMapping("/files")
    public FilePageResponse listOwned(
            @RequestHeader("X-User-Id") String ownerId,
            @RequestParam(required = false) String tag,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "uploadDate") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        StoredFilePage result = service.listOwned(ownerId, tag, page, size, sort, direction);
        return toPageResponse(result);
    }

    @GetMapping("/files/public")
    public FilePageResponse listPublic(
            @RequestParam(required = false) String tag,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "uploadDate") String sort,
            @RequestParam(defaultValue = "DESC") String direction) {
        StoredFilePage result = service.listPublic(tag, page, size, sort, direction);
        return toPageResponse(result);
    }

    @PatchMapping("/files/{fileId}/filename")
    public FileResponse rename(@RequestHeader("X-User-Id") String ownerId, @PathVariable String fileId,
                               @Valid @RequestBody FilenameRequest request) {
        return FileResponse.from(service.rename(ownerId, fileId, request.filename()));
    }

    @DeleteMapping("/files/{fileId}")
    public ResponseEntity<Void> delete(@RequestHeader("X-User-Id") String ownerId, @PathVariable String fileId)
            throws IOException {
        service.delete(ownerId, fileId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/download/{token}")
    public ResponseEntity<Resource> download(@PathVariable String token) throws IOException {
        StoredFile file = service.getForDownload(token);
        Resource resource = service.blobResource(file);
        if (!resource.exists() || !resource.isReadable()) {
            throw new com.storage.service.service.ApiException(
                    org.springframework.http.HttpStatus.NOT_FOUND, "File not found");
        }
        MediaType responseContentType;
        try {
            responseContentType = MediaType.parseMediaType(file.getContentType());
        } catch (IllegalArgumentException exception) {
            responseContentType = MediaType.APPLICATION_OCTET_STREAM;
        }
        return ResponseEntity.ok()
                .contentType(responseContentType)
                .contentLength(file.getSize())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(file.getFilename(), StandardCharsets.UTF_8).build().toString())
                .body(resource);
    }

    private static FilePageResponse toPageResponse(StoredFilePage page) {
        java.util.List<FileResponse> content = page.content().stream()
                .map(FileResponse::from)
                .toList();
        return new FilePageResponse(content, page.page(), page.size(),
                page.totalElements(), page.totalPages());
    }
}
