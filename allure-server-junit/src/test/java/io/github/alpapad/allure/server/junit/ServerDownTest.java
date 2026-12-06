package io.github.alpapad.allure.server.junit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerDownTest {

    @TempDir
    Path results;

    @AfterEach
    void restore() {
        Uploader.replaceShared(null);
    }

    @Test
    void shouldNotFailOrBlockWhenTheServerIsDown() throws IOException {
        final int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        final Uploader uploader = new Uploader(UploaderConfig.builder()
            .url("http://127.0.0.1:" + closedPort).token("token").path("proj/main").externalId("build-1")
            .resultsDir(results).batchMillis(50).flushTimeoutSeconds(2).build());
        Uploader.replaceShared(uploader);

        final long start = System.nanoTime();
        assertDoesNotThrow(() -> LifecycleResults.write(results, 100));
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toSeconds() < 2, "the test thread must not wait");

        final long closeStart = System.nanoTime();
        assertDoesNotThrow(uploader::close);
        assertTrue(Duration.ofNanos(System.nanoTime() - closeStart).toSeconds() < 6, "close is bounded");

        try (Stream<Path> files = Files.list(results)) {
            assertEquals(4, files.filter(f -> !f.getFileName().toString().startsWith(".")).count(),
                "result, container and two attachments stay on the disk");
        }
    }
}
