package com.storage.service.api;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.junit.jupiter.api.io.TempDir;

import com.storage.service.model.StoredFile;
import com.storage.service.model.StoredFilePage;
import com.storage.service.model.Visibility;
import com.storage.service.service.ApiException;
import com.storage.service.service.StoredFileService;

@WebMvcTest(FilesController.class)
class FilesControllerTest {
    @TempDir
    Path tempDirectory;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StoredFileService service;

    @Test
    void listsPublicFilesWithPaging() throws Exception {
        when(service.listPublic(isNull(), eq(0), eq(20), eq("uploadDate"), eq("DESC")))
                .thenReturn(new StoredFilePage(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/files/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void requiresUserIdForUserFileList() throws Exception {
        mockMvc.perform(get("/api/files"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Required header is missing: X-User-Id"));
    }

    @Test
    void requiresFilePartOnUpload() throws Exception {
        mockMvc.perform(multipart("/api/files")
                        .header("X-User-Id", "user-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Required multipart part is missing: file"));
    }

    @Test
    void rejectsUnreadableRenameBody() throws Exception {
        mockMvc.perform(patch("/api/files/file-1/filename")
                        .header("X-User-Id", "user-1")
                        .contentType("application/json")
                        .content("{invalid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Request body is missing or invalid"));
    }

    @Test
    void hidesUnexpectedExceptionDetails() throws Exception {
        doThrow(new IllegalStateException("sensitive internal detail"))
                .when(service).rename("user-1", "file-1", "renamed.txt");

        mockMvc.perform(patch("/api/files/file-1/filename")
                        .header("X-User-Id", "user-1")
                        .contentType("application/json")
                        .content("{\"filename\":\"renamed.txt\"}"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("Internal server error"));
    }

    @Test
    void uploadsFileAndReturnsDownloadLink() throws Exception {
        when(service.upload(eq("user-1"), eq("note.txt"), eq(Visibility.PUBLIC), isNull(), isNull(),
                any(InputStream.class)))
                .thenReturn(new StoredFile("id-1", "user-1", "note.txt", "text/plain", Visibility.PUBLIC,
                        List.of(), java.time.Instant.parse("2026-01-01T00:00:00Z"), 4, "hash", "secret-token"));

        mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", "test".getBytes()))
                        .header("X-User-Id", "user-1")
                        .param("visibility", "PUBLIC"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/download/secret-token"))
                .andExpect(jsonPath("$.downloadUrl").value("/api/download/secret-token"));
    }

    @Test
    void rejectsInvalidContentType() throws Exception {
        mockMvc.perform(multipart("/api/files")
                        .file(new MockMultipartFile("file", "note.txt", "text/plain", "test".getBytes()))
                        .header("X-User-Id", "user-1")
                        .param("contentType", "garbage"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Invalid contentType"));

        verify(service, never()).upload(anyString(), any(), any(), any(), any(), any(InputStream.class));
    }

    @Test
    void renamesOwnedFile() throws Exception {
        when(service.rename("user-1", "file-1", "renamed.txt"))
                .thenReturn(new StoredFile("file-1", "user-1", "renamed.txt", "text/plain", Visibility.PRIVATE,
                        List.of(), java.time.Instant.parse("2026-01-01T00:00:00Z"), 4, "hash", "secret-token"));

        mockMvc.perform(patch("/api/files/file-1/filename")
                        .header("X-User-Id", "user-1")
                        .contentType("application/json")
                        .content("{\"filename\":\"renamed.txt\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filename").value("renamed.txt"));
    }

    @Test
    void rejectsRenameByForeignOwner() throws Exception {
        doThrow(new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                        "You can only manage your own files"))
                .when(service).rename("intruder", "file-1", "renamed.txt");

        mockMvc.perform(patch("/api/files/file-1/filename")
                        .header("X-User-Id", "intruder")
                        .contentType("application/json")
                        .content("{\"filename\":\"renamed.txt\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void rejectsDuplicateRename() throws Exception {
        doThrow(new ApiException(org.springframework.http.HttpStatus.CONFLICT,
                        "A file with this name or content already exists for this user"))
                .when(service).rename("user-1", "file-1", "existing.txt");

        mockMvc.perform(patch("/api/files/file-1/filename")
                        .header("X-User-Id", "user-1")
                        .contentType("application/json")
                        .content("{\"filename\":\"existing.txt\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.status").value(409));
    }

    @Test
    void deletesOwnedFileAndRejectsForeignFile() throws Exception {
        mockMvc.perform(delete("/api/files/file-1")
                        .header("X-User-Id", "user-1"))
                .andExpect(status().isNoContent());
        verify(service).delete("user-1", "file-1");

        doThrow(new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                        "You can only manage your own files"))
                .when(service).delete("intruder", "file-1");
        mockMvc.perform(delete("/api/files/file-1")
                        .header("X-User-Id", "intruder"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @Test
    void downloadsFileWithItsOriginalFilename() throws Exception {
        StoredFile file = new StoredFile("file-1", "user-1", "document.txt", "text/plain",
                Visibility.PUBLIC, List.of(), java.time.Instant.now(), 4, "hash", "secret-token");
        Path storedFile = tempDirectory.resolve("file-1.blob");
        Files.writeString(storedFile, "test");
        when(service.getForDownload("secret-token")).thenReturn(file);
        when(service.blobResource(file)).thenReturn(new org.springframework.core.io.FileSystemResource(storedFile));

        mockMvc.perform(get("/api/download/secret-token"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/plain"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("document.txt")))
                .andExpect(content().string("test"));
    }

    @Test
    void returnsNotFoundWhenStoredBlobDoesNotExist() throws Exception {
        StoredFile file = new StoredFile("missing-file", "user-1", "missing.txt", "text/plain",
                Visibility.PUBLIC, List.of(), java.time.Instant.now(), 4, "hash", "missing-token");
        Path missingBlob = tempDirectory.resolve("missing-file.blob");
        when(service.getForDownload("missing-token")).thenReturn(file);
        when(service.blobResource(file)).thenReturn(new org.springframework.core.io.FileSystemResource(missingBlob));

        mockMvc.perform(get("/api/download/missing-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("File not found"));
    }
}
