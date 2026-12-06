package ru.iopump.qa.allure.client;

import io.github.alpapad.allure.server.junit.Uploader;
import io.github.alpapad.allure.server.junit.UploaderConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import ru.iopump.qa.allure.controller.RunApiTestSupport;
import ru.iopump.qa.allure.entity.UserRole;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The client jar against the real server: result files, a container and a big attachment arrive in one run.
 * The root test class path has no allure-java-commons, so only the core of the client jar is used.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-client-it;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunClientIntegrationTest extends RunApiTestSupport {

    private static final Pattern FILES = Pattern.compile("\"files\"\\s*:\\s*(\\d+)");

    @Value("${local.server.port}")
    private int port;

    @TempDir
    Path results;

    @Test
    @DisplayName("should push every result file of a folder into one run of the server")
    void shouldPushAllFiles() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final String externalId = UUID.randomUUID().toString();
        final String url = "http://127.0.0.1:" + port;
        final String uuid = UUID.randomUUID().toString();
        write(uuid + "-result.json", ("{\"uuid\":\"" + uuid + "\",\"name\":\"t\"}").getBytes(StandardCharsets.UTF_8));
        write(uuid + "-container.json", "{\"uuid\":\"c\",\"children\":[]}".getBytes(StandardCharsets.UTF_8));
        write(uuid + "-attachment.txt", "small".getBytes(StandardCharsets.UTF_8));
        write(uuid + "-attachment.bin", new byte[20_000]);

        final Uploader uploader = new Uploader(UploaderConfig.builder()
            .url(url).token(token).path("client/main").externalId(externalId).resultsDir(results)
            .batchMillis(100).bigFileBytes(10_000).flushTimeoutSeconds(30).build());
        uploader.offer(List.of(uuid + "-attachment.txt", uuid + "-attachment.bin",
            uuid + "-result.json", uuid + "-container.json"));
        assertThat(uploader.flush(Duration.ofSeconds(30))).isTrue();
        uploader.close();

        final HttpResponse<String> response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create(url + "/api/run?externalId=" + externalId))
                .header("X-API-Token", token).GET().build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        final Matcher files = FILES.matcher(response.body());
        assertThat(files.find()).isTrue();
        assertThat(files.group(1)).isEqualTo("4");
    }

    private void write(String name, byte[] content) throws IOException {
        Files.write(results.resolve(name), content);
    }
}
