package io.github.alpapad.allure.gradle;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Calls of the run API with the JDK HTTP client. No method throws: a failure is a {@link Result} with status -1.
 * The token goes only into the header {@code X-API-Token}. This class never logs it.
 */
final class RunClient {

    private static final Pattern RUN_ID = Pattern.compile("\"runId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern LIVE_URL = Pattern.compile("\"liveUrl\"\\s*:\\s*\"([^\"]*)\"");
    private static final Pattern REJECTED = Pattern.compile("\"rejected\"\\s*:\\s*\\[([^\\]]*)\\]");
    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration FILE_TIMEOUT = Duration.ofMinutes(10);

    /** Answer of the server. Status -1 means that no answer came. */
    static final class Result {
        final int status;
        final String text;
        final List<String> rejected;

        Result(final int status, final String text, final List<String> rejected) {
            this.status = status;
            this.text = text;
            this.rejected = rejected;
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }

        /** True for the answers that a retry does not change. */
        boolean isFinal() {
            return status == 400 || status == 401 || status == 403 || status == 404 || status == 409 || status == 413;
        }

        String runId() {
            return first(RUN_ID, text);
        }

        String liveUrl() {
            return first(LIVE_URL, text);
        }

        @Override
        public String toString() {
            return status + (text == null || text.isEmpty() ? "" : " " + text);
        }
    }

    private final String url;
    private final String token;
    private final HttpClient client;

    RunClient(final String url, final String token) {
        this.url = url.replaceAll("/+$", "");
        this.token = token;
        this.client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    }

    /** Opens or joins a run. */
    Result openRun(final List<String> path, final String externalId, final String batch,
                   final Integer expectedBatches, final boolean live) {
        try {
            return doOpenRun(path, externalId, batch, expectedBatches, live);
        } catch (RuntimeException e) {
            return failure(e);
        }
    }

    private Result doOpenRun(final List<String> path, final String externalId, final String batch,
                             final Integer expectedBatches, final boolean live) {
        final List<String> parts = new ArrayList<>();
        final List<String> segments = new ArrayList<>();
        for (String segment : path) {
            if (segment != null && !segment.isBlank()) {
                segments.add("\"" + escape(segment.trim()) + "\"");
            }
        }
        if (!segments.isEmpty()) {
            parts.add("\"path\":[" + String.join(",", segments) + "]");
        }
        if (externalId != null) {
            parts.add("\"externalId\":\"" + escape(externalId) + "\"");
        }
        if (batch != null) {
            parts.add("\"batch\":\"" + escape(batch) + "\"");
        }
        if (expectedBatches != null) {
            parts.add("\"expectedBatches\":" + expectedBatches);
        }
        if (live) {
            parts.add("\"live\":true");
        }
        final HttpRequest request = builder("/api/run", CALL_TIMEOUT, batch)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{" + String.join(",", parts) + "}", StandardCharsets.UTF_8))
            .build();
        final Result result = send(request);
        if (result.ok() && result.runId() == null) {
            return new Result(-1, "no runId in the answer", List.of());
        }
        return result;
    }

    /** Sends a zip as the part {@code archive} of a multipart request. */
    Result postArchive(final String runId, final Path zip, final String batch) {
        Path body = null;
        try {
            final String boundary = "allure-server-" + UUID.randomUUID();
            body = Files.createTempFile("allure-server-body-", ".bin");
            try (OutputStream out = Files.newOutputStream(body)) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"archive\"; "
                    + "filename=\"batch.zip\"\r\nContent-Type: application/zip\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
                Files.copy(zip, out);
                out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            }
            final HttpRequest request = builder("/api/run/" + runId + "/files", CALL_TIMEOUT, batch)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofFile(body))
                .build();
            return send(request);
        } catch (IOException | RuntimeException e) {
            return failure(e);
        } finally {
            deleteQuietly(body);
        }
    }

    /** Sends one file as the raw body. */
    Result putFile(final String runId, final String name, final Path file, final String batch) {
        try {
            final HttpRequest request = builder("/api/run/" + runId + "/files/" + name, FILE_TIMEOUT, batch)
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofFile(file))
                .build();
            return send(request);
        } catch (IOException | RuntimeException e) {
            return failure(e);
        }
    }

    /** Tells the server that the batch has sent all its files. */
    Result batchDone(final String runId, final String batch) {
        try {
            final String name = java.net.URLEncoder.encode(batch, StandardCharsets.UTF_8).replace("+", "%20");
            return send(builder("/api/run/" + runId + "/batches/" + name + "/done", CALL_TIMEOUT, batch)
                .POST(HttpRequest.BodyPublishers.noBody()).build());
        } catch (RuntimeException e) {
            return failure(e);
        }
    }

    /** Asks the server to complete the run. It waits at most {@code waitSeconds} for the report. */
    Result complete(final String runId, final int waitSeconds) {
        try {
            return send(builder("/api/run/" + runId + "/complete?waitSeconds=" + waitSeconds,
                Duration.ofSeconds(waitSeconds + 30L), null).POST(HttpRequest.BodyPublishers.noBody()).build());
        } catch (RuntimeException e) {
            return failure(e);
        }
    }

    private HttpRequest.Builder builder(final String path, final Duration timeout, final String batch) {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url + path))
            .timeout(timeout)
            .header("X-API-Token", token);
        if (batch != null) {
            builder.header("X-Allure-Batch", batch);
        }
        return builder;
    }

    private Result send(final HttpRequest request) {
        try {
            final HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            final String body = response.body() == null ? "" : response.body();
            return new Result(response.statusCode(), body.length() > 300 ? body.substring(0, 300) : body,
                rejected(body));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted", List.of());
        } catch (IOException | RuntimeException e) {
            return failure(e);
        }
    }

    private static Result failure(final Exception e) {
        return new Result(-1, String.valueOf(e), List.of());
    }

    private static List<String> rejected(final String body) {
        final List<String> names = new ArrayList<>();
        final Matcher list = REJECTED.matcher(body);
        if (list.find()) {
            final Matcher item = QUOTED.matcher(list.group(1));
            while (item.find()) {
                names.add(item.group(1));
            }
        }
        return names;
    }

    private static String first(final Pattern pattern, final String text) {
        if (text == null) {
            return null;
        }
        final Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static String escape(final String value) {
        final StringBuilder sb = new StringBuilder();
        for (char c : value.toCharArray()) {
            if (c == '"' || c == '\\') {
                sb.append('\\').append(c);
            } else if (c < 0x20) {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static void deleteQuietly(final Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException e) {
                // A temp file that stays is not an error.
            }
        }
    }
}
