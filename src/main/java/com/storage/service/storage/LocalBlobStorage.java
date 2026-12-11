package com.storage.service.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
public class LocalBlobStorage implements BlobStorage {
    private final Path storageDirectory;

    public LocalBlobStorage(@Value("${storage.directory:./storage-data}") String storageDirectory) {
        this.storageDirectory = Path.of(storageDirectory).toAbsolutePath().normalize();
    }

    @Override
    public void initialize() throws IOException {
        Files.createDirectories(storageDirectory);
    }

    @Override
    public Path createTemporaryFile() throws IOException {
        return Files.createTempFile(storageDirectory, "upload-", ".part");
    }

    @Override
    public InputStream openInput(Path path) throws IOException {
        return Files.newInputStream(path);
    }

    @Override
    public OutputStream openOutput(Path path) throws IOException {
        return Files.newOutputStream(path);
    }

    @Override
    public void moveIntoPlace(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, destination);
        }
    }

    @Override
    public void deleteIfExists(Path path) throws IOException {
        Files.deleteIfExists(path);
    }

    @Override
    public Path resolve(String blobId) {
        return storageDirectory.resolve(blobId + ".blob");
    }

    @Override
    public Resource asResource(Path path) {
        return new FileSystemResource(path);
    }
}
