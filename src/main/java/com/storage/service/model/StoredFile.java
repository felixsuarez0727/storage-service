package com.storage.service.model;

import java.time.Instant;
import java.util.List;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Document("files")
@CompoundIndexes({
        @CompoundIndex(name = "owner_filename_unique", def = "{'ownerId': 1, 'filename': 1}", unique = true),
        @CompoundIndex(name = "owner_sha256_unique", def = "{'ownerId': 1, 'sha256': 1}", unique = true)
})
public class StoredFile {
    @Id
    private String id;
    private String ownerId;
    private String filename;
    private String contentType;
    private Visibility visibility;
    private List<String> tags;
    private Instant uploadedAt;
    private long size;
    private String sha256;
    @Indexed(unique = true)
    private String downloadToken;

    public StoredFile() {
    }

    public StoredFile(String id, String ownerId, String filename, String contentType, Visibility visibility,
                      List<String> tags, Instant uploadedAt, long size, String sha256, String downloadToken) {
        this.id = id;
        this.ownerId = ownerId;
        this.filename = filename;
        this.contentType = contentType;
        this.visibility = visibility;
        this.tags = tags;
        this.uploadedAt = uploadedAt;
        this.size = size;
        this.sha256 = sha256;
        this.downloadToken = downloadToken;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getOwnerId() { return ownerId; }
    public void setOwnerId(String ownerId) { this.ownerId = ownerId; }
    public String getFilename() { return filename; }
    public void setFilename(String filename) { this.filename = filename; }
    public String getContentType() { return contentType; }
    public void setContentType(String contentType) { this.contentType = contentType; }
    public Visibility getVisibility() { return visibility; }
    public void setVisibility(Visibility visibility) { this.visibility = visibility; }
    public List<String> getTags() { return tags; }
    public void setTags(List<String> tags) { this.tags = tags; }
    public Instant getUploadedAt() { return uploadedAt; }
    public void setUploadedAt(Instant uploadedAt) { this.uploadedAt = uploadedAt; }
    public long getSize() { return size; }
    public void setSize(long size) { this.size = size; }
    public String getSha256() { return sha256; }
    public void setSha256(String sha256) { this.sha256 = sha256; }
    public String getDownloadToken() { return downloadToken; }
    public void setDownloadToken(String downloadToken) { this.downloadToken = downloadToken; }
}
