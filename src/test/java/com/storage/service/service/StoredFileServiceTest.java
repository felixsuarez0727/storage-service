package com.storage.service.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import com.storage.service.model.StoredFile;
import com.storage.service.model.Visibility;
import com.storage.service.repository.StoredFileRepository;

class StoredFileServiceTest {
    @TempDir
    Path storage;

    private StoredFileRepository repository;
    private StoredFileService service;
    private MongoTemplate mongoTemplate;

    @BeforeEach
    void setUp() {
        repository = org.mockito.Mockito.mock(StoredFileRepository.class);
        mongoTemplate = org.mockito.Mockito.mock(MongoTemplate.class);
        service = new StoredFileService(repository, mongoTemplate, storage.toString());
    }

    @Test
    void uploadStoresStreamAndNormalizesTags() throws Exception {
        when(repository.save(any(StoredFile.class))).thenAnswer(invocation -> invocation.getArgument(0));

        var result = service.upload("user-1", "photo.txt", Visibility.PUBLIC, List.of("TAG", "tag", "Notes"),
                "text/plain", new ByteArrayInputStream("contents".getBytes()));

        org.mockito.ArgumentCaptor<StoredFile> captor = org.mockito.ArgumentCaptor.forClass(StoredFile.class);
        verify(repository).save(captor.capture());
        StoredFile saved = captor.getValue();
        assertEquals(List.of("tag", "notes"), saved.getTags());
        assertEquals(8, saved.getSize());
        assertEquals(saved.getId(), result.getId());
        assertEquals("/api/download/" + saved.getDownloadToken(),
                "/api/download/" + result.getDownloadToken());
        org.junit.jupiter.api.Assertions.assertTrue(java.nio.file.Files.exists(storage.resolve(saved.getId() + ".blob")));
    }

    @Test
    void rejectsDuplicateNameBeforeReadingAndContentAfterReading() {
        when(repository.existsByOwnerIdAndFilename("user-1", "same.txt")).thenReturn(true);
        ApiException duplicateName = assertThrows(ApiException.class,
                () -> service.upload("user-1", "same.txt", Visibility.PRIVATE, List.of(), null,
                        new ByteArrayInputStream(new byte[0])));
        assertEquals(HttpStatus.CONFLICT, duplicateName.getStatus());

        when(repository.existsByOwnerIdAndFilename("user-1", "other.txt")).thenReturn(false);
        when(repository.existsByOwnerIdAndSha256(org.mockito.Mockito.eq("user-1"), any())).thenReturn(true);
        ApiException duplicateContent = assertThrows(ApiException.class,
                () -> service.upload("user-1", "other.txt", Visibility.PRIVATE, List.of(), null,
                        new ByteArrayInputStream("duplicate".getBytes())));
        assertEquals(HttpStatus.CONFLICT, duplicateContent.getStatus());
        verify(repository, never()).save(any(StoredFile.class));
    }

    @Test
    void renameCanSucceedConflictOrBeForbidden() {
        StoredFile owned = new StoredFile("file-id", "owner", "old.txt", "text/plain", Visibility.PRIVATE,
                List.of(), java.time.Instant.now(), 4, "hash", "token");
        when(repository.findById("file-id")).thenReturn(Optional.of(owned));
        when(repository.save(any(StoredFile.class))).thenAnswer(invocation -> invocation.getArgument(0));

        StoredFile renamed = service.rename("owner", "file-id", "new.txt");
        assertEquals("new.txt", renamed.getFilename());

        when(repository.existsByOwnerIdAndFilename("owner", "existing.txt")).thenReturn(true);
        ApiException conflict = assertThrows(ApiException.class,
                () -> service.rename("owner", "file-id", "existing.txt"));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatus());

        ApiException forbidden = assertThrows(ApiException.class,
                () -> service.rename("intruder", "file-id", "new.txt"));
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatus());
    }

    @Test
    void preventsDeletingAnotherUsersFile() {
        StoredFile file = new StoredFile("file-id", "owner", "file.txt", "text/plain", Visibility.PRIVATE,
                List.of(), java.time.Instant.now(), 1, "hash", "token");
        when(repository.findById("file-id")).thenReturn(Optional.of(file));

        ApiException forbidden = assertThrows(ApiException.class, () -> service.delete("intruder", "file-id"));

        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatus());
        verify(repository, never()).delete(any(StoredFile.class));
    }

    @Test
    void deletesMetadataBeforeRemovingStoredBlob() throws Exception {
        StoredFile file = new StoredFile("file-id", "user-1", "file.txt", "text/plain", Visibility.PRIVATE,
                List.of(), java.time.Instant.now(), 4, "hash", "token");
        when(repository.findById("file-id")).thenReturn(Optional.of(file));
        Path blob = storage.resolve("file-id.blob");
        java.nio.file.Files.writeString(blob, "test");

        service.delete("user-1", "file-id");

        verify(repository).delete(file);
        org.junit.jupiter.api.Assertions.assertFalse(java.nio.file.Files.exists(blob));
    }

    @Test
    void mapsConcurrentUniqueIndexConflictToConflictResponse() {
        when(repository.save(any(StoredFile.class))).thenThrow(new DuplicateKeyException("duplicate index"));

        ApiException duplicate = assertThrows(ApiException.class,
                () -> service.upload("user-1", "file.txt", Visibility.PRIVATE, List.of(), "text/plain",
                        new ByteArrayInputStream("contents".getBytes())));

        assertEquals(HttpStatus.CONFLICT, duplicate.getStatus());
    }

    @Test
    void rejectsInvalidProvidedContentType() {
        ApiException badRequest = assertThrows(ApiException.class,
                () -> service.upload("user-1", "file.txt", Visibility.PRIVATE, List.of(), "garbage",
                        new ByteArrayInputStream("contents".getBytes())));

        assertEquals(HttpStatus.BAD_REQUEST, badRequest.getStatus());
        assertEquals("Invalid contentType", badRequest.getMessage());
        verify(repository, never()).save(any(StoredFile.class));
    }

    @Test
    void detectsJsonContentTypeUsingFilename() throws Exception {
        when(repository.save(any(StoredFile.class))).thenAnswer(invocation -> invocation.getArgument(0));
        byte[] json = "{\"name\":\"Ada\"}".getBytes();

        service.upload("user-1", "data.json", Visibility.PRIVATE, List.of(), null,
                new ByteArrayInputStream(json));

        org.mockito.ArgumentCaptor<StoredFile> captor = org.mockito.ArgumentCaptor.forClass(StoredFile.class);
        verify(repository).save(captor.capture());
        assertEquals("application/json", captor.getValue().getContentType());
    }

    @Test
    void listingSortUsesIdAsStableTieBreaker() {
        org.mockito.Mockito.when(mongoTemplate.count(any(Query.class), org.mockito.ArgumentMatchers.eq(StoredFile.class)))
                .thenReturn(0L);
        org.mockito.Mockito.when(mongoTemplate.find(any(Query.class), org.mockito.ArgumentMatchers.eq(StoredFile.class)))
                .thenReturn(List.of());

        service.listPublic(null, 0, 20, "filename", "ASC");

        org.mockito.ArgumentCaptor<Query> queryCaptor = org.mockito.ArgumentCaptor.forClass(Query.class);
        verify(mongoTemplate).find(queryCaptor.capture(),
                org.mockito.ArgumentMatchers.eq(StoredFile.class));
        org.bson.Document sort = queryCaptor.getValue().getSortObject();
        assertEquals(1, sort.getInteger("filename"));
        assertEquals(1, sort.getInteger("_id"));
    }
}
