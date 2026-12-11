package com.storage.service.service;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import jakarta.annotation.PostConstruct;

import org.apache.tika.Tika;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import com.storage.service.api.FilePageResponse;
import com.storage.service.api.FileResponse;
import com.storage.service.model.StoredFile;
import com.storage.service.model.Visibility;
import com.storage.service.repository.StoredFileRepository;

@Service
public class StoredFileService {
    private static final int MAX_TAGS = 5;

    private final StoredFileRepository repository;
    private final MongoTemplate mongoTemplate;
    private final Path storageDirectory;
    private final Tika tika = new Tika();

    public StoredFileService(StoredFileRepository repository, MongoTemplate mongoTemplate,
                             @Value("${storage.directory:./storage-data}") String storageDirectory) {
        this.repository = repository;
        this.mongoTemplate = mongoTemplate;
        this.storageDirectory = Path.of(storageDirectory).toAbsolutePath().normalize();
    }

    @PostConstruct
    public void initializeStorageDirectory() throws IOException {
        Files.createDirectories(storageDirectory);
    }

    public FileResponse upload(String ownerId, String requestedFilename, Visibility visibility, List<String> tags,
                               String providedContentType, InputStream input) throws IOException {
        String owner = requireOwner(ownerId);
        String filename = normalizeFilename(requestedFilename);
        List<String> normalizedTags = normalizeTags(tags);
        String normalizedContentType = normalizeProvidedContentType(providedContentType);
        if (visibility == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Visibility is required");
        }
        if (repository.existsByOwnerIdAndFilename(owner, filename)) {
            throw duplicateFile();
        }

        Files.createDirectories(storageDirectory);
        Path temporaryFile = Files.createTempFile(storageDirectory, "upload-", ".part");
        String fileId = UUID.randomUUID().toString();
        Path destination = storageDirectory.resolve(fileId + ".blob");
        try {
            MessageDigest digest = sha256Digest();
            long size;
            try (DigestInputStream digestInput = new DigestInputStream(input, digest);
                 OutputStream output = Files.newOutputStream(temporaryFile)) {
                size = digestInput.transferTo(output);
            }
            String checksum = HexFormat.of().formatHex(digest.digest());
            if (repository.existsByOwnerIdAndSha256(owner, checksum)) {
                throw duplicateFile();
            }

            String contentType;
            if (normalizedContentType == null) {
                try (InputStream detectedInput = Files.newInputStream(temporaryFile)) {
                    contentType = detectContentType(detectedInput, filename);
                }
            } else {
                contentType = normalizedContentType;
            }
            StoredFile storedFile = new StoredFile(fileId, owner, filename, contentType,
                    visibility, normalizedTags, Instant.now(), size, checksum, UUID.randomUUID().toString());
            moveIntoPlace(temporaryFile, destination);
            try {
                repository.save(storedFile);
            } catch (DuplicateKeyException exception) {
                throw duplicateFile();
            }
            return FileResponse.from(storedFile);
        } catch (IOException | RuntimeException exception) {
            Files.deleteIfExists(temporaryFile);
            Files.deleteIfExists(destination);
            throw exception;
        }
    }

    public FilePageResponse listOwned(String ownerId, String tag, int page, int size, String sort, String direction) {
        return list(Criteria.where("ownerId").is(requireOwner(ownerId)), tag, page, size, sort, direction);
    }

    public FilePageResponse listPublic(String tag, int page, int size, String sort, String direction) {
        return list(Criteria.where("visibility").is(Visibility.PUBLIC), tag, page, size, sort, direction);
    }

    public FileResponse rename(String ownerId, String fileId, String requestedFilename) {
        StoredFile file = getOwnedFile(ownerId, fileId);
        String filename = normalizeFilename(requestedFilename);
        if (!filename.equals(file.getFilename()) && repository.existsByOwnerIdAndFilename(file.getOwnerId(), filename)) {
            throw duplicateFile();
        }
        file.setFilename(filename);
        try {
            repository.save(file);
        } catch (DuplicateKeyException exception) {
            throw duplicateFile();
        }
        return FileResponse.from(file);
    }

    public void delete(String ownerId, String fileId) throws IOException {
        StoredFile file = getOwnedFile(ownerId, fileId);
        repository.delete(file);
        Files.deleteIfExists(storagePath(file));
    }

    public StoredFile getForDownload(String token) {
        return repository.findByDownloadToken(token)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "File not found"));
    }

    public Path storagePath(StoredFile file) {
        return storageDirectory.resolve(file.getId() + ".blob");
    }

    private FilePageResponse list(Criteria criteria, String tag, int page, int size, String sort, String direction) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "page must be >= 0 and size must be between 1 and 100");
        }
        String sortField = switch (sort.toLowerCase(Locale.ROOT)) {
            case "filename" -> "filename";
            case "uploaddate", "uploadedat" -> "uploadedAt";
            case "tag" -> "tags";
            case "contenttype" -> "contentType";
            case "filesize", "size" -> "size";
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "Unsupported sort field");
        };
        Sort.Direction sortDirection;
        try {
            sortDirection = Sort.Direction.fromString(direction);
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "direction must be ASC or DESC");
        }
        if (tag != null && !tag.isBlank()) {
            criteria.and("tags").is(normalizeTag(tag));
        }
        Query query = new Query(criteria);
        long total = mongoTemplate.count(query, StoredFile.class);
        PageRequest pageRequest = PageRequest.of(page, size,
                Sort.by(Sort.Order.by(sortField).with(sortDirection), Sort.Order.by("_id").with(sortDirection)));
        List<FileResponse> files = mongoTemplate.find(query.with(pageRequest), StoredFile.class).stream()
                .map(FileResponse::from)
                .toList();
        int totalPages = (int) Math.ceil((double) total / size);
        return new FilePageResponse(files, page, size, total, totalPages);
    }

    private StoredFile getOwnedFile(String ownerId, String fileId) {
        String owner = requireOwner(ownerId);
        StoredFile file = repository.findById(fileId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "File not found"));
        if (!file.getOwnerId().equals(owner)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only manage your own files");
        }
        return file;
    }

    private static String requireOwner(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "X-User-Id header is required");
        }
        return ownerId.trim();
    }

    private static String normalizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Filename is required");
        }
        String safeName = filename.trim().replace('\\', '/');
        safeName = safeName.substring(safeName.lastIndexOf('/') + 1);
        if (safeName.isBlank() || safeName.equals(".") || safeName.equals("..")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Filename is invalid");
        }
        return safeName;
    }

    private static List<String> normalizeTags(List<String> tags) {
        if (tags == null) {
            return List.of();
        }
        List<String> normalized = tags.stream()
                .map(StoredFileService::normalizeTag)
                .distinct()
                .toList();
        if (normalized.size() > MAX_TAGS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A file can have at most 5 tags");
        }
        return normalized;
    }

    private static String normalizeTag(String tag) {
        if (tag == null || tag.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Tags cannot be blank");
        }
        return tag.trim().toLowerCase(Locale.ROOT);
    }

    private String detectContentType(InputStream input, String filename) throws IOException {
        String detectedByContent = tika.detect(input, filename);
        String detectedByName = tika.detect(filename);
        if ((detectedByContent.equals("text/plain") || detectedByContent.equals("application/octet-stream"))
                && !detectedByName.equals("text/plain")
                && !detectedByName.equals("application/octet-stream")) {
            return detectedByName;
        }
        return detectedByContent;
    }

    public static String normalizeProvidedContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        try {
            return MediaType.parseMediaType(contentType.trim()).toString();
        } catch (IllegalArgumentException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Invalid contentType");
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available", exception);
        }
    }

    private static void moveIntoPlace(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException exception) {
            Files.move(source, destination);
        }
    }

    private static ApiException duplicateFile() {
        return new ApiException(HttpStatus.CONFLICT, "A file with this name or content already exists for this user");
    }
}
