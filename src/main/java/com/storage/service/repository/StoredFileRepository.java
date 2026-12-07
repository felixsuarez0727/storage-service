package com.storage.service.repository;

import java.util.Optional;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.storage.service.model.StoredFile;

public interface StoredFileRepository extends MongoRepository<StoredFile, String> {
    boolean existsByOwnerIdAndFilename(String ownerId, String filename);
    boolean existsByOwnerIdAndSha256(String ownerId, String sha256);
    Optional<StoredFile> findByDownloadToken(String downloadToken);
}
