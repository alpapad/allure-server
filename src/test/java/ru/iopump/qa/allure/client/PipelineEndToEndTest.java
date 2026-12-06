package ru.iopump.qa.allure.client;

import io.github.alpapad.allure.server.junit.AllureServerCli;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import ru.iopump.qa.allure.controller.RunApiTestSupport;
import ru.iopump.qa.allure.entity.UserRole;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The steps of the example pipeline (docs/examples/bitbucket-pipelines.yml) against the real server: two parallel
 * batches (a watcher, then a late file, then batch done) and a final complete step. The test calls the command
 * line tool in this JVM. The root test class path has no allure-java-commons, so an Allure import in the tool
 * would fail this test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-pipeline-it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class PipelineEndToEndTest extends RunApiTestSupport {

    private static final Pattern FILES = Pattern.compile("\"files\"\\s*:\\s*(\\d+)");
    private static final Pattern RESULTS = Pattern.compile("\"results\"\\s*:\\s*(\\d+)");
    private static final Pattern STATUS = Pattern.compile("\"status\"\\s*:\\s*\"([A-Z_]+)\"");
    private static final Pattern REPORT_URL = Pattern.compile("\"reportUrl\"\\s*:\\s*\"([^\"]+)\"");

    @Value("${local.server.port}")
    private int port;

    @TempDir
    Path batch0;

    @TempDir
    Path batch1;

    @TempDir
    Path stopFiles;

    @Test
    @DisplayName("should run two parallel batches with a watcher and batch done, then complete, and give one report")
    void shouldRunPipeline() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final String externalId = UUID.randomUUID().toString();
        final String url = "http://127.0.0.1:" + port;

        final ExecutorService executor = Executors.newFixedThreadPool(2);
        final CountDownLatch start = new CountDownLatch(1);
        final List<Future<Integer>> steps = new ArrayList<>();
        try {
            steps.add(executor.submit(() -> batchStep(start, url, token, externalId, "0", batch0)));
            steps.add(executor.submit(() -> batchStep(start, url, token, externalId, "1", batch1)));
            start.countDown();
            for (Future<Integer> step : steps) {
                assertThat(step.get(120, TimeUnit.SECONDS)).isZero();
            }
        } finally {
            executor.shutdownNow();
        }

        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final int code = AllureServerCli.run(new String[] {"complete", "--wait", "60", "--url", url, "--token", token,
            "--path", "e2e/main", "--external-id", externalId, "--expected-batches", "2"},
            key -> null, new PrintStream(out, true, StandardCharsets.UTF_8), System.err);
        assertThat(code).isZero();

        final HttpResponse<String> response = get(url + "/api/run?externalId=" + externalId, token);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(find(STATUS, response.body())).isEqualTo("COMPLETED");
        // Each batch: 3 results and 1 attachment from the watcher, 1 late result from batch done.
        assertThat(find(FILES, response.body())).isEqualTo("10");
        assertThat(find(RESULTS, response.body())).isEqualTo("8");
        final String reportUrl = find(REPORT_URL, response.body());
        assertThat(get(reportUrl, token).statusCode()).isEqualTo(200);
    }

    private int batchStep(CountDownLatch start, String url, String token, String externalId, String batch, Path dir)
        throws Exception {
        start.await();
        final Path stop = stopFiles.resolve("stop-" + batch);
        // Batch "1" takes external id, batch and expected batches from the CI environment, like Bitbucket.
        final boolean fromEnv = "1".equals(batch);
        final Function<String, String> env = fromEnv
            ? Map.of("BITBUCKET_BUILD_NUMBER", externalId, "BITBUCKET_PARALLEL_STEP", "1",
                "BITBUCKET_PARALLEL_STEP_COUNT", "2")::get
            : key -> null;
        final String[] common = fromEnv
            ? new String[] {"--url", url, "--token", token, "--path", "e2e/main", "--dir", dir.toString()}
            : new String[] {"--url", url, "--token", token, "--path", "e2e/main", "--external-id", externalId,
                "--batch", batch, "--expected-batches", "2", "--dir", dir.toString()};
        final ExecutorService watcher = Executors.newSingleThreadExecutor();
        try {
            final Future<Integer> watched = watcher.submit(() -> AllureServerCli.run(
                concat(new String[] {"watch", "--stop-file", stop.toString()}, common),
                env, silent(), System.err));
            for (int i = 0; i < 3; i++) {
                writeResult(dir);
                Thread.sleep(300);
            }
            Files.write(dir.resolve(UUID.randomUUID() + "-attachment.txt"), "log".getBytes(StandardCharsets.UTF_8));
            Thread.sleep(300);
            Files.createFile(stop);
            if (watched.get(120, TimeUnit.SECONDS) != 0) {
                return 1;
            }
        } finally {
            watcher.shutdownNow();
        }
        // The watcher has stopped. This file is sent by batch-done.
        writeResult(dir);
        return AllureServerCli.run(concat(new String[] {"batch-done"}, common), env, silent(), System.err);
    }

    private static void writeResult(Path dir) throws IOException {
        final String uuid = UUID.randomUUID().toString();
        final String json = "{\"uuid\":\"" + uuid + "\",\"historyId\":\"h-" + uuid + "\",\"fullName\":\"t\","
            + "\"name\":\"t\",\"status\":\"passed\",\"stage\":\"finished\",\"start\":1700000000000,"
            + "\"stop\":1700000000010}";
        Files.write(dir.resolve(uuid + "-result.json"), json.getBytes(StandardCharsets.UTF_8));
    }

    private static PrintStream silent() {
        return new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    }

    private static String[] concat(String[] first, String[] second) {
        final String[] all = new String[first.length + second.length];
        System.arraycopy(first, 0, all, 0, first.length);
        System.arraycopy(second, 0, all, first.length, second.length);
        return all;
    }

    private static HttpResponse<String> get(String url, String token) throws Exception {
        return HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create(url)).header("X-API-Token", token).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    }

    private static String find(Pattern pattern, String text) {
        final Matcher matcher = pattern.matcher(text);
        assertThat(matcher.find()).as(pattern.pattern()).isTrue();
        return matcher.group(1);
    }
}
