package com.storage.service.api;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.storage.service.model.Visibility;
import com.storage.service.service.StoredFileService;

@WebMvcTest(FilesController.class)
class FilesControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private StoredFileService service;

    @Test
    void listsPublicFilesWithPaging() throws Exception {
        when(service.listPublic(isNull(), eq(0), eq(20), eq("uploadDate"), eq("DESC")))
                .thenReturn(new FilePageResponse(List.of(), 0, 20, 0, 0));

        mockMvc.perform(get("/api/files/public"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    void requiresUserIdForUserFileList() throws Exception {
        mockMvc.perform(get("/api/files"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void uploadsFileAndReturnsDownloadLink() throws Exception {
        when(service.upload(eq("user-1"), eq("note.txt"), eq(Visibility.PUBLIC), isNull(), isNull(),
                any(InputStream.class)))
                .thenReturn(new FileResponse("id-1", "note.txt", "text/plain", Visibility.PUBLIC, List.of(),
                        java.time.Instant.parse("2026-01-01T00:00:00Z"), 4, "/api/download/secret-token"));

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
}
