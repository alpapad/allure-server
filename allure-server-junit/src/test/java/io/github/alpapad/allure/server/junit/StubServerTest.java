package io.github.alpapad.allure.server.junit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StubServerTest {

    private static final String RUN_ID = "11111111-2222-3333-4444-555555555555";

    @TempDir
    Path results;

    private HttpServer server;
    private final Set<String> received = ConcurrentHashMap.newKeySet();
    private final java.util.List<String> openBodies = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
    private final Set<String> viaPut = ConcurrentHashMap.newKeySet();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/run", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
        Uploader.replaceShared(null);
    }

    private void handle(final HttpExchange exchange) throws IOException {
        final String path = exchange.getRequestURI().getPath();
        final byte[] body = exchange.getRequestBody().readAllBytes();
        int status = 404;
        String answer = "";
        if (!"token".equals(exchange.getRequestHeaders().getFirst("X-API-Token"))) {
            status = 401;
        } else if (path.equals("/api/run")) {
            openBodies.add(new String(body, StandardCharsets.UTF_8));
            status = 201;
            answer = "{\"runId\":\"" + RUN_ID + "\"}";
        } else if (path.startsWith("/api/run/" + RUN_ID + "/files/") && "PUT".equals(exchange.getRequestMethod())) {
            final String name = path.substring(path.lastIndexOf('/') + 1);
            received.add(name);
            viaPut.add(name);
            status = 201;
        } else if (path.equals("/api/run/" + RUN_ID + "/files")) {
            readArchive(body);
            status = 200;
        }
        final byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            exchange.getResponseBody().write(bytes);
        }
        exchange.close();
    }

    /** The zip starts after the headers of the part. The zip reader ignores the closing boundary. */
    private void readArchive(final byte[] body) throws IOException {
        final String text = new String(body, StandardCharsets.ISO_8859_1);
        final int start = text.indexOf("\r\n\r\n") + 4;
        try (ZipInputStream zip = new ZipInputStream(
            new ByteArrayInputStream(body, start, body.length - start))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                received.add(entry.getName());
            }
        }
    }

    @Test
    void shouldSendEveryResultFileToTheServer() throws IOException {
        final Uploader uploader = new Uploader(UploaderConfig.builder()
            .url("http://127.0.0.1:" + server.getAddress().getPort()).token("token")
            .path("proj/main").externalId("build-1").resultsDir(results)
            .batchMillis(100).bigFileBytes(1000).flushTimeoutSeconds(10).build());
        Uploader.replaceShared(uploader);

        LifecycleResults.write(results, 5000);

        assertTrue(uploader.flush(Duration.ofSeconds(10)), "everything is sent");
        uploader.close();

        final Set<String> expected;
        try (Stream<Path> files = Files.list(results)) {
            expected = files.map(f -> f.getFileName().toString())
                .filter(n -> !n.startsWith(".")).collect(Collectors.toCollection(TreeSet::new));
        }
        assertEquals(4, expected.size());
        assertEquals(expected, new TreeSet<>(received));
        assertEquals(1, viaPut.size(), "only the big attachment goes by PUT");
        assertTrue(openBodies.get(0).contains("\"live\":true"), "live is on by default: " + openBodies);

        // live(false) sends no live field
        openBodies.clear();
        new ServerApi(UploaderConfig.builder()
            .url("http://127.0.0.1:" + server.getAddress().getPort()).token("token")
            .path("proj/main").externalId("build-2").live(false).build()).openRun();
        assertEquals(1, openBodies.size());
        assertTrue(!openBodies.get(0).contains("live"), openBodies.toString());

        final Path state;
        try (Stream<Path> files = Files.list(results)) {
            state = files.filter(f -> f.getFileName().toString().startsWith(StateFile.PREFIX))
                .findFirst().orElseThrow();
        }
        final Set<String> listed = Files.readAllLines(state).stream()
            .map(line -> line.split("\t")[0]).collect(Collectors.toCollection(TreeSet::new));
        assertEquals(expected, listed);
    }
}
