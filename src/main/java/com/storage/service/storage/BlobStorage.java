package com.storage.service.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;

import org.springframework.core.io.Resource;

public interface BlobStorage {
    void initialize() throws IOException;

    Path createTemporaryFile() throws IOException;

    InputStream openInput(Path path) throws IOException;

    OutputStream openOutput(Path path) throws IOException;

    void moveIntoPlace(Path source, Path destination) throws IOException;

    void deleteIfExists(Path path) throws IOException;

    Path resolve(String blobId);

    Resource asResource(Path path);
}
