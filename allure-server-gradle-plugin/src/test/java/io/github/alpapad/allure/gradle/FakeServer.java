package io.github.alpapad.allure.gradle;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Fake run API for the TestKit tests. It records the requests in order. */
final class FakeServer implements AutoCloseable {

    private final HttpServer server;
    private final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> openBodies = Collections.synchronizedList(new ArrayList<>());
    private final List<String> zipEntries = Collections.synchronizedList(new ArrayList<>());

    FakeServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/run", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Requests as {@code METHOD path}, in the order of arrival. */
    List<String> requests() {
        synchronized (requests) {
            return new ArrayList<>(requests);
        }
    }

    /** The bodies of the open-run requests ({@code POST /api/run}). */
    List<String> openBodies() {
        synchronized (openBodies) {
            return new ArrayList<>(openBodies);
        }
    }

    /** Names of the zip entries of all archive requests. */
    List<String> zipEntries() {
        synchronized (zipEntries) {
            return new ArrayList<>(zipEntries);
        }
    }

    private void handle(final HttpExchange exchange) throws IOException {
        final String path = exchange.getRequestURI().getPath();
        final byte[] body = exchange.getRequestBody().readAllBytes();
        requests.add(exchange.getRequestMethod() + " " + path);
        String answer = "{}";
        if (path.equals("/api/run")) {
            openBodies.add(new String(body, StandardCharsets.UTF_8));
            answer = "{\"runId\":\"r1\",\"liveUrl\":\"http://x/r1\",\"status\":\"OPEN\"}";
        } else if (path.endsWith("/files")) {
            final int before = zipEntries.size();
            readZip(body);
            answer = "{\"accepted\":" + (zipEntries.size() - before) + ",\"rejected\":[]}";
        }
        final byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private void readZip(final byte[] body) throws IOException {
        final String text = new String(body, StandardCharsets.ISO_8859_1);
        final int start = text.indexOf("\r\n\r\n") + 4;
        final int end = text.lastIndexOf("\r\n--");
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(body, start, end - start))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                zipEntries.add(entry.getName());
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
