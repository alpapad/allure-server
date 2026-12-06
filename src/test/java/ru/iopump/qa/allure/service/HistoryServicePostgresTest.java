package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.TestHistoryRepository;
import ru.iopump.qa.allure.repo.TestHistoryStatRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The save, the snapshot and the retention of {@link HistoryService} on a real PostgreSQL (the native queries
 * use {@code row_number()}). Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({HistoryService.class, HistoryTestConfiguration.class})
@TestPropertySource(properties = {
    "spring.jpa.database=postgresql",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.history.keep-builds=5"
})
class HistoryServicePostgresTest {

    private static final String PATH = "pg/path";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @Autowired
    private HistoryService history;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private ReportBuildRepository builds;
    @Autowired
    private TestHistoryRepository tests;
    @Autowired
    private TestHistoryStatRepository stats;

    @Test
    @DisplayName("should save, write the snapshot and apply the retention on PostgreSQL")
    void saveSnapshotRetention(@TempDir Path target) throws IOException {
        for (int k = 1; k <= 8; k++) {
            save(k);
        }

        assertThat(builds.count()).isEqualTo(5);
        assertThat(tests.count()).isEqualTo(5 * 2);
        assertThat(stats.count()).isEqualTo(2);
        final Path root = history.writeSnapshot(PATH, id -> "http://test/" + id + "/index.html", target).orElseThrow();
        final JsonNode trend = mapper.readTree(root.resolve("history").resolve("history-trend.json").toFile());
        assertThat(trend.size()).isEqualTo(5);
        assertThat(trend.get(0).get("buildOrder").asLong()).isEqualTo(8L);
        final JsonNode items = mapper.readTree(root.resolve("history").resolve("history.json").toFile())
            .get("t1").get("items");
        assertThat(items.size()).isEqualTo(5);
        assertThat(items.get(0).get("reportUrl").asString()).contains("#testresult/");
    }

    private void save(int k) {
        final UUID uuid = UUID.randomUUID();
        final String url = "http://test/" + uuid + "/index.html";
        final ExecutorInfo executor = new ExecutorInfo().setName("exec").setType("CI").setBuildName("Build " + k)
            .setBuildUrl("http://ci/" + k).setBuildOrder((long) k).setReportName("Build " + k).setReportUrl(url);
        final ReportEntity entity = ReportEntity.builder().uuid(uuid).path(PATH).url(url).active(true)
            .createdDateTime(LocalDateTime.now(ZoneOffset.UTC)).build();
        final ObjectNode historyJson = mapper.createObjectNode();
        for (String id : new String[] {"t1", "t2"}) {
            final ObjectNode entry = historyJson.putObject(id);
            entry.putObject("statistic").put("failed", 0).put("broken", 0).put("skipped", 0)
                .put("passed", k).put("unknown", 0).put("total", k);
            final String uid = UUID.randomUUID().toString().replace("-", "");
            entry.putArray("items").addObject().put("uid", uid).put("reportUrl", url + "#testresult/" + uid)
                .put("status", "passed").put("statusDetails", (String) null)
                .putObject("time").put("start", 1000L * k).put("stop", 1000L * k + 10).put("duration", 10L);
        }
        final ObjectNode statistic = mapper.createObjectNode().put("failed", 0).put("broken", 0).put("skipped", 0)
            .put("passed", 2).put("unknown", 0).put("total", 2);
        final GeneratedHistory generated = new GeneratedHistory(historyJson,
            point(statistic, executor),
            point(mapper.createObjectNode().put("duration", 1000L), executor),
            point(mapper.createObjectNode().put("run", 2).put("retry", 0), executor),
            point(mapper.createObjectNode().put("Product defects", 1), executor),
            (long) k);
        history.saveFinalBuild(entity, generated, executor);
    }

    private tools.jackson.databind.node.ArrayNode point(ObjectNode data, ExecutorInfo executor) {
        final ObjectNode item = mapper.createObjectNode();
        item.set("data", data);
        item.put("buildOrder", executor.getBuildOrder());
        item.put("reportUrl", executor.getReportUrl());
        item.put("reportName", executor.getReportName());
        return mapper.createArrayNode().add(item);
    }
}
