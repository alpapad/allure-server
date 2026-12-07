package io.github.alpapad.allure.server.junit;

import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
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
 * Calls of the run API with the JDK HTTP client. No call throws: a failure is a {@link Result} with status -1.
 * The token goes only into the header {@code X-API-Token}. This class never logs it.
 */
final class ServerApi {

    private static final Pattern RUN_ID = Pattern.compile("\"runId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration ARCHIVE_TIMEOUT = Duration.ofSeconds(60);
    private static final Duration FILE_TIMEOUT = Duration.ofMinutes(10);
    private static final int SHORT_TEXT = 300;
    private static final int LONG_TEXT = 4000;

    /** Answer of the server. Status -1 means that no answer came. */
    static final class Result {
        final int status;
        final String text;

        Result(final int status, final String text) {
            this.status = status;
            this.text = text;
        }

        boolean ok() {
            return status >= 200 && status < 300;
        }

        @Override
        public String toString() {
            return status + (text == null || text.isEmpty() ? "" : " " + text);
        }
    }

    private final UploaderConfig config;
    private final HttpClient client;

    ServerApi(final UploaderConfig config) {
        this.config = config;
        this.client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
    }

    /** Opens or joins a run. The text of an accepted result is the run id. */
    Result openRun() {
        final StringBuilder json = new StringBuilder("{");
        final List<String> segments = new ArrayList<>();
        if (config.path != null) {
            for (String segment : config.path.split("[/,]")) {
                if (!segment.isBlank()) {
                    segments.add("\"" + escape(segment.trim()) + "\"");
                }
            }
        }
        if (!segments.isEmpty()) {
            json.append("\"path\":[").append(String.join(",", segments)).append("],");
        }
        if (config.externalId != null) {
            json.append("\"externalId\":\"").append(escape(config.externalId)).append("\",");
        }
        if (config.batch != null) {
            json.append("\"batch\":\"").append(escape(config.batch)).append("\",");
        }
        if (config.expectedBatches != null && config.expectedBatches.matches("\\d{1,9}")) {
            json.append("\"expectedBatches\":").append(config.expectedBatches).append(',');
        }
        if (config.live) {
            json.append("\"live\":true,");
        }
        if (json.charAt(json.length() - 1) == ',') {
            json.setLength(json.length() - 1);
        }
        json.append('}');
        final HttpRequest request = builder("/api/run", ARCHIVE_TIMEOUT)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json.toString(), StandardCharsets.UTF_8))
            .build();
        final Result result = send(request);
        if (!result.ok()) {
            return result;
        }
        final Matcher matcher = RUN_ID.matcher(result.text);
        return matcher.find() ? new Result(result.status, matcher.group(1)) : new Result(-1, "no runId in the answer");
    }

    /** Sends "batch done" for one batch. No body. A COMPLETED run answers 200 and does not change. */
    Result batchDone(final String runId, final String batch) {
        try {
            final HttpRequest request = builder("/api/run/" + encode(runId) + "/batches/" + encode(batch) + "/done",
                ARCHIVE_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
            return send(request, SHORT_TEXT);
        } catch (RuntimeException e) {
            return new Result(-1, String.valueOf(e));
        }
    }

    /**
     * Asks the server to complete the run and waits for the report at most {@code waitSeconds}. The text of the
     * result is the answer body. Status 200 (done) and 202 (still running) are both accepted.
     */
    Result complete(final String runId, final int waitSeconds) {
        try {
            final HttpRequest request = builder("/api/run/" + encode(runId) + "/complete?waitSeconds=" + waitSeconds,
                Duration.ofSeconds(waitSeconds + 30L))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
            return send(request, LONG_TEXT);
        } catch (RuntimeException e) {
            return new Result(-1, String.valueOf(e));
        }
    }

    /** Sends one file as the raw body. */
    Result putFile(final String runId, final String name, final Path file) {
        try {
            final HttpRequest.Builder builder = builder("/api/run/" + runId + "/files/" + name, FILE_TIMEOUT)
                .header("Content-Type", "application/octet-stream")
                .PUT(HttpRequest.BodyPublishers.ofFile(file));
            return send(builder.build());
        } catch (IOException | RuntimeException e) {
            return new Result(-1, String.valueOf(e));
        }
    }

    /** Sends a zip of result files as the part {@code archive} of a multipart request. */
    Result postArchive(final String runId, final Path zip) {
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
            final HttpRequest request = builder("/api/run/" + runId + "/files", ARCHIVE_TIMEOUT)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofFile(body))
                .build();
            return send(request);
        } catch (IOException | RuntimeException e) {
            return new Result(-1, String.valueOf(e));
        } finally {
            deleteQuietly(body);
        }
    }

    private HttpRequest.Builder builder(final String path, final Duration timeout) {
        final HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(config.url + path))
            .timeout(timeout)
            .header("X-API-Token", config.token);
        if (config.batch != null) {
            builder.header("X-Allure-Batch", config.batch);
        }
        return builder;
    }

    private Result send(final HttpRequest request) {
        return send(request, SHORT_TEXT);
    }

    private Result send(final HttpRequest request, final int maxText) {
        try {
            final HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Result(response.statusCode(), shorten(response.body(), maxText));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Result(-1, "interrupted");
        } catch (IOException | RuntimeException e) {
            return new Result(-1, String.valueOf(e));
        }
    }

    private static String shorten(final String text, final int max) {
        if (text == null) {
            return "";
        }
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static String encode(final String segment) {
        return URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20");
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

    static void deleteQuietly(final Path path) {
        if (path != null) {
            try {
                Files.deleteIfExists(path);
            } catch (IOException | RuntimeException e) {
                // A temp file that stays is not an error.
            }
        }
    }
}
