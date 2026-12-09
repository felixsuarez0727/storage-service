# Storage Service API

REST API for uploading, sharing, and managing files. Run it with Docker Compose, which starts the API and MongoDB. Metadata is stored in MongoDB, and file contents are stored in a persistent Docker volume. Files are processed as streams, and Spring is configured without a file-size limit.

## Run with Docker

```shell
docker compose up --build
```

The API is available at `http://localhost:8080`; MongoDB data and uploaded files persist in Docker volumes. The API image is approximately 104 MB and its container root filesystem is read-only. Its temporary `/tmp` filesystem is capped at 200 MiB in memory. Docker Desktop's `overlayfs` driver does not enforce a portable per-container disk quota, so this setup prevents writes to the app's root filesystem rather than claiming a 200 MB disk quota. Uploaded files are stored in the separate `file_data` volume, which is intentionally not capped so files larger than 2 GB can be accepted. Docker Compose does not set a capacity quota for that data volume; its maximum size depends on the storage available to Docker. To stop the services, run `docker compose down`.

To run tests locally, use Java 21 and Maven:

```shell
mvn test
```

The concurrent upload integration tests use Testcontainers to start a real MongoDB instance, so Docker must be running. They are skipped automatically when Docker is unavailable.

GitHub Actions runs `mvn verify` and builds the Docker image on pushes and pull requests targeting `main`. The CI workflow validates the image build but does not publish it to a registry.

## API

Operations on a user's files require the `X-User-Id` header. The service assumes that an external component validates the user's identity. There are no user or session management endpoints.

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/files` | Uploads a multipart `file`. Optional fields: `filename`, `visibility` (`PUBLIC`/`PRIVATE`), repeatable `tags` (up to 5), and `contentType`. |
| `GET` | `/api/files` | Lists the user's files. Accepts `tag`, `page`, `size`, `sort`, and `direction`. |
| `GET` | `/api/files/public` | Lists public files with the same filters. |
| `PATCH` | `/api/files/{id}/filename` | Renames a file using JSON: `{"filename":"new.txt"}`. |
| `DELETE` | `/api/files/{id}` | Deletes a file owned by the user. |
| `GET` | `/api/download/{token}` | Downloads a file using the random link returned after upload. |

`sort` accepts `filename`, `uploadDate`, `tag`, `contentType`, or `fileSize`; `direction` accepts `ASC` or `DESC`; `size` must be between 1 and 100. Tags are matched case-insensitively. The API returns `409 Conflict` if the same user already has a file with the same name or content. MongoDB unique indexes also handle concurrent uploads.

**Duplicate-content note:** The API computes a SHA-256 hash while streaming each upload, so identical file contents are rejected with `409 Conflict` even when the filename differs.

## Examples

### Upload a file

Uploads `examples/example-document.txt` as a public file with the `work` and `notes` tags. The response includes the file ID and a unique, relative `downloadUrl`.

```cmd
curl.exe -X POST http://localhost:8080/api/files -H "X-User-Id: user-123" -F "file=@./examples/example-document.txt" -F "visibility=PUBLIC" -F "tags=work" -F "tags=notes"
```

### List your files

Returns the current user's files tagged `work`, with 20 results per page, sorted by upload date from newest to oldest.

```cmd
curl.exe "http://localhost:8080/api/files?tag=work&page=0&size=20&sort=uploadDate&direction=DESC" -H "X-User-Id: user-123"
```

### List public files

Returns public files tagged `work`, sorted by filename in ascending order. This endpoint does not require a user ID.

```cmd
curl.exe "http://localhost:8080/api/files/public?tag=work&page=0&size=20&sort=filename&direction=ASC"
```

### Rename a file

Changes the filename without uploading the file again. Replace `<FILE_ID>` with the `id` returned by the upload endpoint.

```cmd
curl.exe -X PATCH "http://localhost:8080/api/files/<FILE_ID>/filename" -H "X-User-Id: user-123" -H "Content-Type: application/json" --data-raw "{\"filename\":\"renamed-document.txt\"}"
```

### Delete a file

Deletes a file owned by the requesting user. Replace `<FILE_ID>` with the `id` from the upload response; other users cannot delete it.

```cmd
curl.exe -X DELETE "http://localhost:8080/api/files/<FILE_ID>" -H "X-User-Id: user-123"
```

### Download a file

After uploading, copy the token from the response's `downloadUrl` field. For example, if it returns `/api/download/abc123`, the token is `abc123`. Replace `<DOWNLOAD_TOKEN>` below with that value; each file has its own token.

```cmd
curl.exe -L "http://localhost:8080/api/download/<DOWNLOAD_TOKEN>" -o .\downloaded-document.txt
```

### Verify an upload of at least 2 GB

With Docker Compose running, run this from Windows CMD:

```cmd
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\test-2gb-upload.ps1
```

The script creates a sparse 2 GiB test file locally, uploads it, prints the HTTP status and JSON response, checks that the API reports exactly `2147483648` bytes, and then removes the generated local file and uploaded test file from the server. It requires Windows with NTFS and `fsutil.exe`. During upload, the multipart request and the service's staging file coexist in the data volume, temporarily requiring about 4 GiB of Docker storage; after the request completes, only the uploaded file remains until the script deletes it.