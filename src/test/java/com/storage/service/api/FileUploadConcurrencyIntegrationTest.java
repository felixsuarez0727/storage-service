package com.storage.service.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.data.mongodb.core.query.Criteria.where;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import com.storage.service.model.StoredFile;
import com.storage.service.service.StoredFileService;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class FileUploadConcurrencyIntegrationTest {
    @Container
    static final MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
    private static final Path STORAGE_DIRECTORY = Path.of(
            System.getProperty("java.io.tmpdir"), "storage-api-integration-" + UUID.randomUUID());
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    @LocalServerPort
    private int port;

    @Autowired
    private MongoTemplate mongoTemplate;

    @Autowired
    private StoredFileService storedFileService;

    private String testOwnerId;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", mongo::getReplicaSetUrl);
        registry.add("storage.directory", STORAGE_DIRECTORY::toString);
        registry.add("spring.servlet.multipart.location", STORAGE_DIRECTORY::toString);
    }

    @Test
    void concurrentUploadsWithSameFilenameOnlyPersistOneFile() throws Exception {
        testOwnerId = "same-name-" + UUID.randomUUID();
        List<HttpResponse<String>> responses = postConcurrently(
                uploadRequest(testOwnerId, "shared.txt", "first file body"),
                uploadRequest(testOwnerId, "shared.txt", "different file body"));

        assertSingleSuccessAndConflict(responses);
        assertOneStoredFile(testOwnerId);
    }

    @Test
    void concurrentUploadsWithSameContentOnlyPersistOneFile() throws Exception {
        testOwnerId = "same-content-" + UUID.randomUUID();
        List<HttpResponse<String>> responses = postConcurrently(
                uploadRequest(testOwnerId, "first-name.txt", "identical file body"),
                uploadRequest(testOwnerId, "second-name.txt", "identical file body"));

        assertSingleSuccessAndConflict(responses);
        assertOneStoredFile(testOwnerId);
    }

    @Test
    void publicListingDoesNotIncludePrivateFiles() throws Exception {
        testOwnerId = "public-list-" + UUID.randomUUID();
        HttpResponse<String> publicUpload = HTTP_CLIENT.send(
                uploadRequest(testOwnerId, "public.txt", "public body", "PUBLIC"),
                HttpResponse.BodyHandlers.ofString());
        HttpResponse<String> privateUpload = HTTP_CLIENT.send(
                uploadRequest(testOwnerId, "private.txt", "private body", "PRIVATE"),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(201, publicUpload.statusCode());
        assertEquals(201, privateUpload.statusCode());

        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/files/public"))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<String> response = HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());

        assertEquals(200, response.statusCode());
        assertTrue(response.body().contains("public.txt"));
        assertTrue(!response.body().contains("private.txt"));
    }

    @AfterEach
    void cleanUpTestFiles() throws IOException {
        if (testOwnerId == null) {
            return;
        }
        Query byOwner = Query.query(where("ownerId").is(testOwnerId));
        List<StoredFile> files = mongoTemplate.find(byOwner, StoredFile.class);
        for (StoredFile file : files) {
            Files.deleteIfExists(storedFileService.storagePath(file));
            mongoTemplate.remove(Query.query(where("_id").is(file.getId())), StoredFile.class);
        }
        testOwnerId = null;
    }

    @AfterAll
    static void cleanUpStorageDirectory() throws IOException {
        if (!Files.exists(STORAGE_DIRECTORY)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(STORAGE_DIRECTORY)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private List<HttpResponse<String>> postConcurrently(HttpRequest... requests) throws Exception {
        var executor = Executors.newFixedThreadPool(requests.length);
        var ready = new CountDownLatch(requests.length);
        var start = new CountDownLatch(1);
        try {
            List<Future<HttpResponse<String>>> futures = Stream.of(requests)
                    .<Callable<HttpResponse<String>>>map(request -> () -> {
                        ready.countDown();
                        if (!start.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Timed out waiting to start concurrent requests");
                        }
                        return HTTP_CLIENT.send(request, HttpResponse.BodyHandlers.ofString());
                    })
                    .map(executor::submit)
                    .toList();
            assertTrue(ready.await(10, TimeUnit.SECONDS), "Both upload requests should be ready");
            start.countDown();
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (Future<HttpResponse<String>> future : futures) {
                responses.add(future.get(30, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    private HttpRequest uploadRequest(String ownerId, String filename, String contents) throws IOException {
        return uploadRequest(ownerId, filename, contents, "PRIVATE");
    }

    private HttpRequest uploadRequest(String ownerId, String filename, String contents, String visibility)
            throws IOException {
        String boundary = "StorageBoundary" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writePart(body, boundary,
                "Content-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\n"
                        + "Content-Type: text/plain\r\n\r\n",
                contents);
        writePart(body, boundary,
                "Content-Disposition: form-data; name=\"visibility\"\r\n\r\n",
                visibility);
        body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/files"))
                .timeout(Duration.ofSeconds(30))
                .header("X-User-Id", ownerId)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
    }

    private static void writePart(ByteArrayOutputStream body, String boundary, String headers, String contents)
            throws IOException {
        body.write(("--" + boundary + "\r\n" + headers).getBytes(StandardCharsets.UTF_8));
        body.write(contents.getBytes(StandardCharsets.UTF_8));
        body.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static void assertSingleSuccessAndConflict(List<HttpResponse<String>> responses) {
        List<Integer> statuses = responses.stream()
                .map(HttpResponse::statusCode)
                .sorted()
                .toList();
        assertEquals(List.of(201, 409), statuses);
    }

    private void assertOneStoredFile(String ownerId) throws IOException {
        Query byOwner = Query.query(where("ownerId").is(ownerId));
        assertEquals(1, mongoTemplate.count(byOwner, StoredFile.class));
        try (Stream<Path> files = Files.list(STORAGE_DIRECTORY)) {
            assertEquals(1, files.filter(path -> path.toString().endsWith(".blob")).count());
            try (Stream<Path> remainingFiles = Files.list(STORAGE_DIRECTORY)) {
                assertEquals(0, remainingFiles.filter(path -> path.toString().endsWith(".part")).count());
            }
        }
    }
}
