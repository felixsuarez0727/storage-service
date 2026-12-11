# Storage Service API

REST API for uploading, sharing, and managing files, built with Spring Boot and MongoDB. The application supports streaming file uploads, persistent storage, duplicate detection, and concurrent upload handling.

## Overview

The service separates file metadata from file contents:

-   **MongoDB:** Stores file metadata, ownership, visibility, tags, checksums, and download tokens.
-   **Docker volume:** Stores uploaded file contents independently of the application container.
-   **BlobStorage:** Isolates physical file operations behind an interface, with a local filesystem implementation.
-   **Streaming:** Processes file content without loading the entire file into application memory. Multipart handling and temporary staging may still use disk space.
-   **Spring Boot:** Configured without an application-level file-size limit.

The application assumes a trusted external component authenticates the user and validates the `X-User-Id` value before forwarding requests. The header is an identity context, not an authentication mechanism by itself.

## Features

-   Multipart file uploads with streaming processing.
-   Persistent metadata and file storage using Docker volumes.
-   Public and private file visibility.
-   Unique download links using random tokens.
-   File listing with filtering, sorting, and pagination.
-   File renaming and deletion.
-   Case-insensitive tag matching and normalization.
-   SHA-256 checksums for duplicate-content detection.
-   MongoDB unique indexes to prevent concurrent duplicate uploads.
-   Integration tests using Testcontainers.
-   Docker image with a read-only root filesystem.

## Getting Started

### Prerequisites

-   Docker and Docker Compose.
-   Java 21 and Maven (for running tests locally).

### Run with Docker

From the project root folder, start the API and MongoDB:

``` shell
docker compose up --build
```

The API is available at `http://localhost:8080`.

MongoDB data and uploaded files persist in Docker volumes.

#### Container storage configuration

The API image is approximately 352 MB in the local Docker build, and its container root filesystem is read-only. Its temporary `/tmp` filesystem is capped at 200 MiB in memory. The 352 MB value is the local image size reported by `docker images`; registry-compressed size may differ.

Docker Desktop's `overlayfs` driver does not enforce a portable per-container disk quota. Therefore, this configuration prevents writes to the application container's root filesystem rather than claiming a 200 MB disk quota.

Uploaded files are stored in a separate `file_data` volume, which is intentionally not capped so files larger than 2 GB can be accepted. Docker Compose does not configure a capacity quota for this volume; its maximum size depends on the storage available to Docker.

To stop the services:

``` shell
docker compose down
```

### Run Tests

Run the test suite locally using Java 21 and Maven:

``` shell
mvn test
```

The concurrent upload integration tests use Testcontainers to start a real MongoDB instance. Docker must be running for `mvn test` or `mvn verify`. The suite does not skip integration tests when Docker is unavailable.

Before running the suite, start Docker and confirm it is reachable:

``` shell
docker info
```

On Windows, start Docker Desktop and wait until it reports that Docker Engine is running. On Linux, start the Docker daemon, for example with `sudo systemctl start docker`, and add the required permissions to your user if Docker reports a socket permission error.

When Docker is unavailable, `mvn test` and `mvn verify` fail instead of reporting the MongoDB integration tests as skipped.

The normal Maven suite excludes the explicit 2 GiB test. Run that test only when Docker is running and enough disk space is available:

``` shell
mvn verify -Plarge-file-tests
```

This command has the same behavior on Windows and Linux. It requires Docker, at least approximately 4 GiB of temporary and uploaded-file storage, and Java 21.

### Continuous Integration

GitHub Actions runs `mvn verify` and builds the Docker image on pushes and pull requests targeting `main`. This standard CI run includes the controller, service, concurrency, public-listing, and MongoDB integration tests, but excludes the 2 GiB test.

The CI workflow validates the image build but does not publish it to a container registry.

The 2 GiB test is intentionally not executed on every push or pull request because it temporarily consumes several GiB and can make routine CI runs slow or capacity-dependent. Run it manually or on a dedicated scheduled/manual workflow with Docker and sufficient disk space:

``` shell
mvn verify -Plarge-file-tests
```

## API Reference

### General Rules

Operations on a user's files require the `X-User-Id` header.

The service does not authenticate this header itself. It assumes a trusted upstream component validates the user's identity and supplies the corresponding user ID. There are no user or session management endpoints; sending an arbitrary `X-User-Id` directly to the API must not be treated as secure authentication.

### Endpoints

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/files` | Uploads a multipart `file`. |
| `GET` | `/api/files` | Lists the user's files. |
| `GET` | `/api/files/public` | Lists public files. |
| `PATCH` | `/api/files/{id}/filename` | Renames a file using JSON. |
| `DELETE` | `/api/files/{id}` | Deletes a file owned by the user. |
| `GET` | `/api/download/{token}` | Downloads a file using its unique download token. |

### Upload Parameters

The `POST /api/files` endpoint accepts the following multipart fields:

| Field | Required | Description |
|---|---|---|
| `file` | Yes | File to upload. |
| `filename` | No | Optional filename override. |
| `visibility` | No | `PUBLIC` or `PRIVATE`. |
| `tags` | No | Repeatable tags, up to 5. |
| `contentType` | No | Optional valid media type. If omitted, the API detects it from the uploaded file. An invalid value returns `400 Bad Request`. |

### Filtering, Sorting, and Pagination

The file listing endpoints accept the following query parameters:

| Parameter | Description |
|---|---|
| `tag` | Filters files by tag. Matching is case-insensitive. |
| `page` | Zero-based page number. |
| `size` | Number of results per page (1–100). |
| `sort` | Sort field: `filename`, `uploadDate`, `tag`, `contentType`, or `fileSize`. |
| `direction` | Sort direction: `ASC` or `DESC`. |

### Duplicate File Handling

The API returns `409 Conflict` when the same user attempts to upload a file with an existing filename or identical content.

The service calculates a SHA-256 checksum while processing each upload. Consequently, identical file contents are rejected even when the filenames differ.

MongoDB unique indexes also protect against duplicate uploads caused by concurrent requests.

## Examples

Before running these examples, make sure the `storage-service` API is running with Docker Compose as described above.

### Upload a File

Uploads `examples/example-document.txt` as a public file with the `work` and `notes` tags. The response includes the file ID and a unique, relative `downloadUrl`.

```cmd
curl.exe -X POST http://localhost:8080/api/files -H "X-User-Id: user-123" -F "file=@./examples/example-document.txt" -F "visibility=PUBLIC" -F "tags=work" -F "tags=notes"
```

### List Your Files

Returns the current user's files tagged `work`, with 20 results per page, sorted by upload date from newest to oldest.

```cmd
curl.exe "http://localhost:8080/api/files?tag=work&page=0&size=20&sort=uploadDate&direction=DESC" -H "X-User-Id: user-123"
```

### List Public Files

Returns public files tagged `work`, sorted by filename in ascending order. This endpoint does not require a user ID.

```cmd
curl.exe "http://localhost:8080/api/files/public?tag=work&page=0&size=20&sort=filename&direction=ASC"
```

### Rename a File

Changes the filename without uploading the file again. Replace <FILE_ID> with the id returned in the JSON response after a successful upload.

```cmd
curl.exe -X PATCH "http://localhost:8080/api/files/<FILE_ID>/filename" -H "X-User-Id: user-123" -H "Content-Type: application/json" --data-raw "{\"filename\":\"renamed-document.txt\"}"
```

### Delete a File

Deletes a file owned by the requesting user. Replace `<FILE_ID>` with the `id` from the upload response. Other users cannot delete it.

```cmd
curl.exe -X DELETE "http://localhost:8080/api/files/<FILE_ID>" -H "X-User-Id: user-123"
```

### Download a File

After uploading, copy the token from the response's `downloadUrl` field.

For example, if the response contains `/api/download/abc123`, the token is `abc123`. Replace `<DOWNLOAD_TOKEN>` with that value.

```cmd
curl.exe -L "http://localhost:8080/api/download/<DOWNLOAD_TOKEN>" -o .\downloaded-document.txt
```

## Testing

The test suite covers controller behavior, service logic, duplicate detection, concurrency, and MongoDB integration.

### Controller Tests

- `listsPublicFilesWithPaging`: Confirms the public-files endpoint returns a paginated response.
- `requiresUserIdForUserFileList`: Confirms listing a user's files without `X-User-Id` returns `400 Bad Request`.
- `requiresFilePartOnUpload`: Confirms multipart uploads without `file` return a unified `400 Bad Request`.
- `rejectsUnreadableRenameBody`: Confirms malformed JSON returns `400 Bad Request`.
- `hidesUnexpectedExceptionDetails`: Confirms unexpected exceptions return `500 Internal Server Error` without exposing internal details.
- `uploadsFileAndReturnsDownloadLink`: Confirms a multipart upload returns `201 Created` and includes the relative download link.
- `rejectsInvalidContentType`: Confirms an invalid upload `contentType` returns `400 Bad Request` and is not passed to the service.
- `renamesOwnedFile`: Confirms a file can be renamed through the controller.
- `rejectsRenameByForeignOwner`: Confirms a rename by a non-owner returns `403 Forbidden`.
- `rejectsDuplicateRename`: Confirms a duplicate filename rename returns `409 Conflict`.
- `renameCanSucceedConflictOrBeForbidden`: Covers service-level rename success, duplicate conflict, and ownership denial.
- `deletesOwnedFileAndRejectsForeignFile`: Confirms owned-file deletion returns `204 No Content` and foreign deletion returns `403 Forbidden`.
- `downloadsFileWithItsOriginalFilename`: Confirms the download response contains the file bytes, media type, and original filename.
- `returnsNotFoundWhenStoredBlobDoesNotExist`: Confirms a missing physical blob is reported as `404 Not Found`.

### Service Tests

- `uploadStoresStreamAndNormalizesTags`: Confirms uploaded bytes are stored, file size is recorded, and tags are normalized and deduplicated.
- `rejectsDuplicateNameBeforeReadingAndContentAfterReading`: Confirms duplicate filenames and duplicate content for the same user are rejected with `409 Conflict`.
- `preventsDeletingAnotherUsersFile`: Confirms a user cannot delete a file owned by someone else.
- `deletesMetadataBeforeRemovingStoredBlob`: Confirms metadata is removed before `deleteIfExists` removes the physical blob.
- `mapsConcurrentUniqueIndexConflictToConflictResponse`: Confirms a MongoDB duplicate-key error is reported as `409 Conflict`.
- `rejectsInvalidProvidedContentType`: Confirms an invalid supplied media type is rejected before a file is stored.
- `detectsJsonContentTypeUsingFilename`: Confirms automatic detection uses the original filename to identify JSON content.
- `listingSortUsesIdAsStableTieBreaker`: Confirms every listing sort includes `_id` with the same direction for stable pagination.

### Large File Integration Test

- `LargeFileIntegrationTest.uploadsExactlyTwoGibibytes`: Tagged as `large-file`, starts MongoDB with Testcontainers, streams exactly `2147483648` bytes through the multipart API, verifies the stored size, and deletes the uploaded file.

The test is excluded from the normal Maven suite because it requires Docker and temporarily uses several GiB of disk. Use `mvn verify -Plarge-file-tests` on Windows or Linux to run it.

### Concurrent Service Tests

- `parallelUploadsWithSameFilenameOnlySaveOneFile`: Simulates simultaneous uploads with the same owner and filename, then checks only one file remains.
- `parallelUploadsWithSameContentOnlySaveOneFile`: Simulates simultaneous uploads with identical bytes but different filenames, then checks only one file remains.

### MongoDB Integration Tests

These tests use Testcontainers, a real MongoDB instance, and concurrent HTTP requests. Docker must be running.

- `concurrentUploadsWithSameFilenameOnlyPersistOneFile`: Confirms same-name concurrent requests produce one `201 Created`, one `409 Conflict`, and one stored file.
- `concurrentUploadsWithSameContentOnlyPersistOneFile`: Confirms same-content concurrent requests produce one `201 Created`, one `409 Conflict`, and one stored file.
- `publicListingDoesNotIncludePrivateFiles`: Confirms MongoDB-backed public listing returns the public file and excludes the private file for the same owner.
- `sameFilenameAndContentCanBeUploadedByDifferentUsers`: Confirms duplicate rules are isolated per owner.
- `publicListingFiltersTagsCaseInsensitivelyAndSupportsAllSortFields`: Confirms tag filtering and the five supported sort fields.
- `publicAndPrivateFilesCanBeDownloadedByUniqueToken`: Confirms public and private files are downloadable through their unique tokens.

---

## Decisions and Limitations

-   **Local Docker volume:** Uploaded bytes are stored outside MongoDB in a Docker volume. This keeps the application container independent from file data, but it also means that the API instance is tied to one host unless storage is shared or moved to object storage.
-   **MongoDB for metadata:** MongoDB stores ownership, visibility, tags, checksums, filenames, and download tokens. SHA-256 checksums and unique indexes enforce duplicate rules at the service and database levels.
-   **Streaming writes:** File content is processed without loading the complete file into application memory. The implementation writes to a temporary `.part` file and calculates the hash during processing; multipart handling and staging may still require additional disk space and can involve more than one write pass.
-   **Content type validation:** Explicit `contentType` values are parsed and rejected when invalid. When the value is omitted, Tika combines filename and content detection, with a preference for specific types when the content detector returns a generic value.
-   **BlobStorage abstraction:** Physical file operations are isolated behind `BlobStorage`, with a local filesystem implementation for this project. The abstraction makes an object-storage implementation possible without changing the API or metadata rules.
-   **Stable pagination:** Listing queries include `_id` as a tie-breaker after the requested sort field. This prevents records with equal sort values from changing pages unpredictably.
-   **Delete and download behavior:** Metadata is deleted before the physical blob is removed with `deleteIfExists`. Downloads use a filesystem resource and return `404 Not Found` when the blob is missing or unreadable. Download tokens act as bearer links, so anyone with a token can access its file; private files are not listed publicly, but token possession grants download access.
-   **Storage limits:** The application container's root filesystem is read-only and `/tmp` is memory-capped. Docker Compose does not enforce a portable disk quota on the uploaded-file volume, so available capacity depends on the Docker host.
-   **Testcontainers:** Integration tests require Docker to be running. The normal CI suite runs them, while the 2 GiB test uses a separate Maven profile and is intended for manual or dedicated runs.
-   **Next storage step:** The next production-oriented step would be object storage such as S3 or MinIO. MongoDB would remain responsible for metadata, while `BlobStorage` would provide the object-store implementation and lifecycle operations.

### Storage Alternatives

-   **Local Docker volume:** It is the simplest option for this exercise and keeps the binary content outside MongoDB. It is also the least portable option because application instances are tied to a host and its shared storage.
-   **MinIO or S3:** It would be the preferred next step for production because it separates application instances from physical file storage and scales independently. It also introduces object lifecycle, replication, and multipart-upload concerns that should be handled explicitly.
-   **GridFS:** It is another possible MongoDB-native option, but it makes the database responsible for both metadata and large binary chunks. That may simplify infrastructure while making backups and database growth more expensive to manage.

## Project Reflections

### 1. What did you find most interesting?

The most satisfying part was seeing several concerns work together without loading an entire file into memory: a stream can be written to disk and hashed at the same time, while MongoDB indexes protect the final metadata write. It was also interesting to turn the two duplicate rules into one clear behavior for both normal and concurrent uploads.

### 2. What did you find most cumbersome?

The 200 MB application disk limit and the 2 GB upload requirement initially felt contradictory. I had to separate the application container's writable surface from uploaded-file storage: the root filesystem is read-only, `/tmp` is memory-capped, and file data lives in a dedicated Docker volume. Docker Compose cannot enforce a portable 200 MB quota on that volume, so I documented the resulting behavior rather than presenting it as a strict guarantee.

### 3. What would you do better if you had more time?

I would spend less time expanding the API and more time strengthening its boundaries: enforce authentication and ownership through a trusted upstream component instead of relying on an unvalidated `X-User-Id`, verify conflicting file metadata, and confirm that each download token exists and points to a readable file before starting the stream. I would also make the bearer-link behavior explicit in the API contract, add Range downloads, orphan cleanup for temporary and unregistered blobs, and recovery tests for failures between the filesystem and MongoDB. Finally, I would reduce the upload path to one write and hash pass rather than staging multipart data more than once.

### 4. How would you prepare the app for bigger loads and more data?

I would keep the API stateless and let each instance read file metadata from MongoDB while serving content from shared object storage. The current `BlobStorage` abstraction would allow this to be implemented without coupling object operations to the controller or service. A load balancer could distribute requests, and expensive operations such as virus scanning or checksum reconciliation could move to a queue. MongoDB indexes and pagination would need to be reviewed under realistic data, with load tests deciding which limits or caching rules are actually necessary.

### 5. How would you monitor application health and usage stats?

I would monitor what directly affects users: upload success and failure rates, download latency, HTTP 5xx responses, active uploads, and storage growth. Structured logs would include request and file identifiers without exposing file contents, while dashboards and alerts would cover MongoDB health, object-storage availability, API latency, and remaining free capacity.

### 6. How could "copy file" work with limited storage and independent copies?

My first instinct would be to avoid copying the bytes at all. A copy could create a new metadata record and a new random download token while both records reference the same immutable content, which is the simplest safe approach for limited storage. I would track references and delete the physical object only when the source and every copy are gone, so removing one name or one record would never break the others.

### 7. How could persistence for file storage be improved?

The local Docker volume is convenient for this exercise, but I would not want it to be the final source of truth. The `BlobStorage` abstraction already gives the project a practical migration path, so the next step would be to implement MinIO or S3 with replication and lifecycle policies. GridFS would be a simpler infrastructure alternative, but I would prefer object storage because MongoDB should remain focused on metadata rather than large binary chunks. I would also verify checksums after replication and run restore drills, because backups that are never tested do not provide much confidence.

### 8. How could file versioning be implemented?

I would treat each version as immutable rather than overwriting the original bytes. Every upload could create a version record containing its content reference, checksum, timestamp, and version number, while the file record points to the latest version. This would make downloads and restores predictable; reference counting could also prevent cleanup of a version that is still reachable.

### 9. How could resumable uploads be implemented?

I would start an upload session with a unique ID and persist which chunks have arrived. The client could retry only missing or failed chunks, and the server could confirm each chunk's checksum before reporting it as received. Once all chunks pass the final checksum, the upload would be finalized into the normal file record; incomplete sessions would expire so temporary chunks did not remain forever.
