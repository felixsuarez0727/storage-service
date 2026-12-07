package com.storage.service.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;

import com.storage.service.model.StoredFile;
import com.storage.service.model.Visibility;
import com.storage.service.repository.StoredFileRepository;

class StoredFileServiceConcurrencyTest {
    @TempDir
    Path storage;

    @Test
    void parallelUploadsWithSameFilenameOnlySaveOneFile() throws Exception {
        StoredFileRepository repository = org.mockito.Mockito.mock(StoredFileRepository.class);
        CyclicBarrier bothCheckFilename = new CyclicBarrier(2);
        doAnswer(invocation -> {
            bothCheckFilename.await(10, TimeUnit.SECONDS);
            return false;
        }).when(repository).existsByOwnerIdAndFilename(anyString(), anyString());
        when(repository.existsByOwnerIdAndSha256(anyString(), anyString())).thenReturn(false);
        configureUniqueSave(repository);

        assertOneParallelUploadSucceeds(repository, "same.txt", "first", "same.txt", "second");
    }

    @Test
    void parallelUploadsWithSameContentOnlySaveOneFile() throws Exception {
        StoredFileRepository repository = org.mockito.Mockito.mock(StoredFileRepository.class);
        when(repository.existsByOwnerIdAndFilename(anyString(), anyString())).thenReturn(false);
        CyclicBarrier bothCheckContent = new CyclicBarrier(2);
        doAnswer(invocation -> {
            bothCheckContent.await(10, TimeUnit.SECONDS);
            return false;
        }).when(repository).existsByOwnerIdAndSha256(anyString(), anyString());
        configureUniqueSave(repository);

        assertOneParallelUploadSucceeds(repository, "one.txt", "same bytes", "two.txt", "same bytes");
    }

    private void assertOneParallelUploadSucceeds(StoredFileRepository repository, String firstName, String firstBody,
                                                  String secondName, String secondBody) throws Exception {
        StoredFileService service = new StoredFileService(repository, org.mockito.Mockito.mock(MongoTemplate.class),
                storage.toString());
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first = () -> succeeds(service, firstName, firstBody);
            Callable<Boolean> second = () -> succeeds(service, secondName, secondBody);
            var results = executor.invokeAll(List.of(first, second));
            int successes = (results.get(0).get() ? 1 : 0) + (results.get(1).get() ? 1 : 0);
            assertEquals(1, successes);
            try (var files = java.nio.file.Files.list(storage)) {
                List<String> storedFiles = files.map(Path::toString).toList();
                assertEquals(1, storedFiles.stream().filter(path -> path.endsWith(".blob")).count());
                assertEquals(0, storedFiles.stream().filter(path -> path.endsWith(".part")).count());
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private boolean succeeds(StoredFileService service, String filename, String contents) throws Exception {
        try {
            service.upload("user-1", filename, Visibility.PRIVATE, List.of(), "text/plain",
                    new ByteArrayInputStream(contents.getBytes()));
            return true;
        } catch (ApiException exception) {
            return false;
        }
    }

    private static void configureUniqueSave(StoredFileRepository repository) {
        Set<String> uniqueKeys = java.util.concurrent.ConcurrentHashMap.newKeySet();
        when(repository.save(any(StoredFile.class))).thenAnswer(invocation -> {
            StoredFile file = invocation.getArgument(0);
            String nameKey = file.getOwnerId() + ":name:" + file.getFilename();
            String contentKey = file.getOwnerId() + ":sha256:" + file.getSha256();
            synchronized (uniqueKeys) {
                if (uniqueKeys.contains(nameKey) || uniqueKeys.contains(contentKey)) {
                    throw new DuplicateKeyException("simulated unique MongoDB index");
                }
                uniqueKeys.add(nameKey);
                uniqueKeys.add(contentKey);
            }
            return file;
        });
    }
}
