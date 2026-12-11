package com.storage.service.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.SequenceInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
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
@Tag("large-file")
class LargeFileIntegrationTest {
    private static final long TWO_GIB = 2L * 1024 * 1024 * 1024;

    @Container
    static final MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
    private static final Path STORAGE_DIRECTORY = Path.of(
            System.getProperty("java.io.tmpdir"), "storage-large-integration-" + UUID.randomUUID());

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
    void uploadsExactlyTwoGibibytes() throws Exception {
        testOwnerId = "large-file-" + UUID.randomUUID();
        String boundary = "LargeFileBoundary" + UUID.randomUUID().toString().replace("-", "");
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .build();

        String prefix = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"payload-2g.bin\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n";
        String visibility = "\r\n--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"visibility\"\r\n\r\n"
                + "PRIVATE\r\n"
                + "--" + boundary + "--\r\n";

        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/files"))
                .timeout(Duration.ofMinutes(15))
                .header("X-User-Id", testOwnerId)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofInputStream(() ->
                        new SequenceInputStream(
                                new ByteArrayInputStream(prefix.getBytes(StandardCharsets.UTF_8)),
                                new SequenceInputStream(
                                        new ZeroStream(TWO_GIB),
                                        new ByteArrayInputStream(visibility.getBytes(StandardCharsets.UTF_8))))))
                .build();

        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(201, response.statusCode(), response.body());

        JsonNode body = new ObjectMapper().readTree(response.body());
        assertTrue(body.has("id"));
        assertEquals(TWO_GIB, body.get("size").asLong());

        HttpRequest delete = HttpRequest.newBuilder(
                        URI.create("http://localhost:" + port + "/api/files/" + body.get("id").asText()))
                .timeout(Duration.ofSeconds(30))
                .header("X-User-Id", testOwnerId)
                .DELETE()
                .build();
        assertEquals(204, client.send(delete, HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    @AfterEach
    void cleanUpTestFiles() throws IOException {
        if (testOwnerId == null) {
            return;
        }
        Query byOwner = Query.query(org.springframework.data.mongodb.core.query.Criteria.where("ownerId").is(testOwnerId));
        for (StoredFile file : mongoTemplate.find(byOwner, StoredFile.class)) {
            Files.deleteIfExists(storedFileService.storagePath(file));
            mongoTemplate.remove(Query.query(
                    org.springframework.data.mongodb.core.query.Criteria.where("_id").is(file.getId())),
                    StoredFile.class);
        }
        testOwnerId = null;
    }

    @AfterAll
    static void cleanUpStorageDirectory() throws IOException {
        if (!Files.exists(STORAGE_DIRECTORY)) {
            return;
        }
        try (java.util.stream.Stream<Path> paths = Files.walk(STORAGE_DIRECTORY)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static final class ZeroStream extends java.io.InputStream {
        private long remaining;

        private ZeroStream(long size) {
            remaining = size;
        }

        @Override
        public int read() {
            if (remaining == 0) {
                return -1;
            }
            remaining--;
            return 0;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (remaining == 0) {
                return -1;
            }
            int count = (int) Math.min(length, remaining);
            java.util.Arrays.fill(buffer, offset, offset + count, (byte) 0);
            remaining -= count;
            return count;
        }
    }
}
