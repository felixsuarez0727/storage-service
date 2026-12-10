# Storage Service API

REST API for uploading, sharing, and managing files, built with Spring Boot and MongoDB. The application supports streaming file uploads, persistent storage, duplicate detection, and concurrent upload handling.

## Overview

The service separates file metadata from file contents:

- **MongoDB:** Stores file metadata, ownership, visibility, tags, checksums, and download tokens.
- **Docker volume:** Stores uploaded file contents independently of the application container.
- **Streaming:** Processes file uploads without loading entire files into memory.
- **Spring Boot:** Configured without an application-level file-size limit.

The application assumes an external component is responsible for user identity validation.

## Features

- Multipart file uploads with streaming processing.
- Persistent metadata and file storage using Docker volumes.
- Public and private file visibility.
- Unique download links using random tokens.
- File listing with filtering, sorting, and pagination.
- File renaming and deletion.
- Case-insensitive tag matching and normalization.
- SHA-256 checksums for duplicate-content detection.
- MongoDB unique indexes to prevent concurrent duplicate uploads.
- Integration tests using Testcontainers.
- Docker image with a read-only root filesystem.

## Getting Started

### Prerequisites

- Docker and Docker Compose.
- Java 21 and Maven (for running tests locally).

### Run with Docker

From the project root folder, start the API and MongoDB:

```shell
docker compose up --build
```

The API is available at `http://localhost:8080`.

MongoDB data and uploaded files persist in Docker volumes.

#### Container storage configuration

The API image is approximately 104 MB, and its container root filesystem is read-only. Its temporary `/tmp` filesystem is capped at 200 MiB in memory.

Docker Desktop's `overlayfs` driver does not enforce a portable per-container disk quota. Therefore, this configuration prevents writes to the application container's root filesystem rather than claiming a 200 MB disk quota.

Uploaded files are stored in a separate `file_data` volume, which is intentionally not capped so files larger than 2 GB can be accepted. Docker Compose does not configure a capacity quota for this volume; its maximum size depends on the storage available to Docker.

To stop the services:

```shell
docker compose down
```

### Run Tests

Run the test suite locally using Java 21 and Maven:

```shell
mvn test
```

The concurrent upload integration tests use Testcontainers to start a real MongoDB instance, so Docker must be running. These tests are skipped automatically when Docker is unavailable.

### Continuous Integration

GitHub Actions runs `mvn verify` and builds the Docker image on pushes and pull requests targeting `main`.

The CI workflow validates the image build but does not publish it to a container registry.

## API Reference

### General Rules

Operations on a user's files require the `X-User-Id` header.

The service assumes that an external component validates the user's identity. There are no user or session management endpoints.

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
| `contentType` | No | Optional content type. If omitted, the API detects it from the uploaded file. |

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

The service calculates a SHA-256 checksum while streaming each upload. Consequently, identical file contents are rejected even when the filenames differ.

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
- `uploadsFileAndReturnsDownloadLink`: Confirms a multipart upload returns `201 Created` and includes the relative download link.

### Service Tests

- `uploadStoresStreamAndNormalizesTags`: Confirms uploaded bytes are stored, file size is recorded, and tags are normalized and deduplicated.
- `rejectsDuplicateNameBeforeReadingAndContentAfterReading`: Confirms duplicate filenames and duplicate content for the same user are rejected with `409 Conflict`.
- `preventsDeletingAnotherUsersFile`: Confirms a user cannot delete a file owned by someone else.
- `mapsConcurrentUniqueIndexConflictToConflictResponse`: Confirms a MongoDB duplicate-key error is reported as `409 Conflict`.

### Concurrent Service Tests

- `parallelUploadsWithSameFilenameOnlySaveOneFile`: Simulates simultaneous uploads with the same owner and filename, then checks only one file remains.
- `parallelUploadsWithSameContentOnlySaveOneFile`: Simulates simultaneous uploads with identical bytes but different filenames, then checks only one file remains.

### MongoDB Integration Tests

These tests use Testcontainers, a real MongoDB instance, and concurrent HTTP requests. Docker must be running.

- `concurrentUploadsWithSameFilenameOnlyPersistOneFile`: Confirms same-name concurrent requests produce one `201 Created`, one `409 Conflict`, and one stored file.
- `concurrentUploadsWithSameContentOnlyPersistOneFile`: Confirms same-content concurrent requests produce one `201 Created`, one `409 Conflict`, and one stored file.

## Large File Upload Test

The project includes a script to verify uploads of at least 2 GiB.

With Docker Compose running, execute the command for your platform.

Windows Powershell:

```cmd
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\test-2gb-upload.ps1
```

Linux:

```bash
bash ./scripts/test-2gb-upload.sh
```

The script:
1. Creates a sparse 2 GiB test file locally.
2. Uploads the file to the API.
3. Prints the HTTP status and JSON response.
4. Checks that the API reports exactly `2147483648` bytes.
5. Removes the generated local file and uploaded test file from the server.

**Requirements:** The Windows script requires NTFS and `fsutil.exe`. The Linux script requires Bash, `curl`, GNU Coreutils (`truncate` and `stat`), and Python 3. On Linux, set `TMPDIR` to a suitable disk-backed filesystem if the default temporary directory cannot hold a 2 GiB sparse file.

During the upload, the multipart request and the service's staging file coexist in the data volume, temporarily requiring approximately 4 GiB of Docker storage. After the request completes, only the uploaded file remains until the script deletes it.

---

## Project Reflections

### 1. What did you find most interesting?

Handling large uploads as streams while calculating SHA-256 checksums, and using MongoDB unique indexes to prevent concurrent duplicate uploads.

### 2. What did you find most cumbersome?

The requirements were somewhat confusing, as the 200 MB application disk limit seemed to conflict with the requirement to support uploads larger than 2 GB. I separated uploaded files into a dedicated persistent volume and made the application container's root filesystem read-only, with `/tmp` capped at 200 MiB in memory. This allows large uploads, but Docker Compose does not enforce a strict 200 MB disk quota for the container or the file-data volume.

### 3. What would you do better if you had more time?

Add production-ready authentication and authorization, stronger upload validation (such as validating allowed content types), and pre-download checks to confirm the `downloadUrl` token resolves to an existing, readable file before streaming it. Unknown tokens already return `404 Not Found`. I would also add broader failure-recovery and load tests.

### 4. How would you prepare the app for bigger loads and more data?

Move file content to scalable object storage, run stateless API instances behind a load balancer, optimize MongoDB indexes, and use background processing for expensive tasks. Load testing and capacity planning would guide scaling.

### 5. How would you monitor application health and usage stats?

Use metrics, dashboards, structured logs, and alerts to track API latency, request and error rates, upload throughput and sizes, storage capacity, and MongoDB health.

### 6. How could "copy file" work with limited storage and independent copies?

Create a new metadata record and random download token that references the same immutable content. Track references and delete the physical content only when no file records use it, so deleting the source does not affect the copy.

### 7. How could persistence for file storage be improved?

Use durable object storage with replication, checksum verification, lifecycle policies, and regular backups. Define recovery objectives and test restore procedures.

### 8. How could file versioning be implemented?

Store each version as an immutable object with its checksum and timestamp. Keep version history and a pointer to the current version, enabling users to download or restore previous versions.

### 9. How could resumable uploads be implemented?

Use chunked uploads with a unique upload ID and persisted chunk state. Clients can retry missing chunks; after completion, assemble or finalize the file and verify its checksum. Expire and clean up abandoned uploads.