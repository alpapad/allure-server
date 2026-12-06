package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.entity.TestHistoryEntity;
import ru.iopump.qa.allure.repo.ReportBuildCategoryRepository;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.TestHistoryRepository;
import ru.iopump.qa.allure.repo.TestHistoryStatRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link HistoryService} on the real Flyway schema (H2 in PostgreSQL mode). The generated history files are
 * made by hand here: the service stores item 0 and the statistic of each test.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({HistoryService.class, HistoryTestConfiguration.class})
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:history-service-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate"
})
class HistoryServiceTest {

    private static final String PATH = "project/a";

    @Autowired
    private HistoryService history;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private ReportBuildRepository builds;
    @Autowired
    private ReportBuildCategoryRepository categories;
    @Autowired
    private TestHistoryRepository tests;
    @Autowired
    private TestHistoryStatRepository stats;

    /** Report uuid to the URL of its index.html. A report that is not in the map is gone. */
    private final Map<UUID, String> alive = new ConcurrentHashMap<>();
    private final Function<UUID, String> resolver = alive::get;

    @Test
    @DisplayName("should write nothing when the path has no build")
    void noBuild(@TempDir Path target) throws IOException {
        assertThat(history.writeSnapshot(PATH, resolver, target.resolve("snap"))).isEmpty();

        assertThat(target.resolve("snap")).doesNotExist();
    }

    @Test
    @DisplayName("should write at most 20 items for each test and 20 trend points, newest first")
    void depthIsTwenty(@TempDir Path target) throws IOException {
        UUID last = null;
        for (int k = 1; k <= 25; k++) {
            last = saveBuild(PATH, k, Map.of("t1", "passed", "t2", "failed", "t3", "broken"), null);
        }

        final Path root = history.writeSnapshot(PATH, resolver, target).orElseThrow();

        final JsonNode historyJson = read(root, "history.json");
        assertThat(historyJson.size()).isEqualTo(3);
        for (String id : List.of("t1", "t2", "t3")) {
            final JsonNode items = historyJson.get(id).get("items");
            assertThat(items.size()).as("items of " + id).isEqualTo(20);
            assertThat(items.get(0).get("reportUrl").asString()).startsWith(alive.get(last) + "#testresult/");
            assertThat(historyJson.get(id).get("statistic").get("total").asInt()).isEqualTo(25);
        }
        assertThat(historyJson.get("t2").get("items").get(0).get("status").asString()).isEqualTo("failed");
        for (String file : List.of("history-trend.json", "duration-trend.json", "retry-trend.json", "categories-trend.json")) {
            final JsonNode trend = read(root, file);
            assertThat(trend.size()).as(file).isEqualTo(20);
            assertThat(trend.get(0).get("reportUrl").asString()).as(file).isEqualTo(alive.get(last));
            assertThat(trend.get(0).get("buildOrder").asLong()).as(file).isEqualTo(25);
            assertThat(trend.get(1).get("buildOrder").asLong()).as(file).isEqualTo(24);
        }
        final JsonNode first = read(root, "history-trend.json").get(0).get("data");
        assertThat(first.get("passed").asInt()).isEqualTo(1);
        assertThat(first.get("total").asInt()).isEqualTo(3);
        assertThat(read(root, "duration-trend.json").get(0).get("data").get("duration").asLong()).isEqualTo(1000L);
        assertThat(read(root, "retry-trend.json").get(0).get("data").get("retry").asInt()).isEqualTo(1);
        assertThat(read(root, "categories-trend.json").get(0).get("data").get("Product defects").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("should give a null link for a report that is gone")
    void deletedReportHasNoLink(@TempDir Path target) throws IOException {
        final UUID first = saveBuild(PATH, 1, Map.of("t1", "passed"), null);
        saveBuild(PATH, 2, Map.of("t1", "failed"), null);
        alive.remove(first);

        final Path root = history.writeSnapshot(PATH, resolver, target).orElseThrow();

        final JsonNode items = read(root, "history.json").get("t1").get("items");
        assertThat(items.get(0).get("reportUrl").isNull()).isFalse();
        assertThat(items.get(1).get("reportUrl").isNull()).isTrue();
        assertThat(items.get(1).get("uid").asString()).isNotBlank();
        final JsonNode trend = read(root, "history-trend.json");
        assertThat(trend.get(0).get("reportUrl").isNull()).isFalse();
        assertThat(trend.get(1).get("reportUrl").isNull()).isTrue();
    }

    @Test
    @DisplayName("should store a build only once for the same report uuid")
    void saveIsIdempotent() {
        final UUID uuid = UUID.randomUUID();
        final Saved first = prepare(uuid, PATH, 1, Map.of("t1", "passed"), null);
        history.saveFinalBuild(first.entity(), first.generated(), first.executor());
        final Saved again = prepare(uuid, PATH, 2, Map.of("t1", "failed", "t2", "passed"), null);

        history.saveFinalBuild(again.entity(), again.generated(), again.executor());

        assertThat(builds.count()).isEqualTo(1);
        assertThat(tests.count()).isEqualTo(1);
        assertThat(stats.count()).isEqualTo(1);
        assertThat(builds.findAll().get(0).getBuildOrder()).isEqualTo(1L);
    }

    @Test
    @DisplayName("should keep the newest builds, and should not trim the statistic of a test")
    void retention() {
        for (int k = 1; k <= 60; k++) {
            saveBuild(PATH, k, Map.of("t1", "passed", "t2", "failed"), null);
        }

        assertThat(builds.count()).isEqualTo(50);
        assertThat(builds.findAll()).allSatisfy(build -> assertThat(build.getBuildOrder()).isGreaterThan(10L));
        assertThat(tests.findAll()).hasSize(100)
            .allSatisfy(row -> assertThat(row.getBuildOrder()).isGreaterThan(10L));
        assertThat(categories.count()).isEqualTo(50);
        assertThat(stats.count()).isEqualTo(2);
        assertThat(stats.findAll()).allSatisfy(stat -> assertThat(stat.getTotal()).isEqualTo(60));
    }

    @Test
    @DisplayName("should cut a long status text to 4000 characters")
    void longStatusDetails(@TempDir Path target) throws IOException {
        saveBuild(PATH, 1, Map.of("t1", "failed"), "x".repeat(5000));

        final List<TestHistoryEntity> rows = tests.findAll();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getStatusDetails()).hasSize(4000);
        final Path root = history.writeSnapshot(PATH, resolver, target).orElseThrow();
        assertThat(read(root, "history.json").get("t1").get("items").get(0).get("statusDetails").asString()).hasSize(4000);
    }

    @Test
    @DisplayName("should cut a long build name and a long category name to the column length")
    void longNames() {
        final String longText = "n".repeat(300);
        final UUID uuid = UUID.randomUUID();
        final Saved saved = prepare(uuid, PATH, 1, Map.of("t1", "passed"), null);
        saved.executor().setBuildName(longText).setName(longText).setType(longText).setReportName(longText)
            .setBuildUrl("u".repeat(1500));
        final ObjectNode category = mapper.createObjectNode().put(longText, 3);
        final GeneratedHistory generated = new GeneratedHistory(saved.generated().historyJson(),
            saved.generated().historyTrend(), saved.generated().durationTrend(), saved.generated().retryTrend(),
            mapper.createArrayNode().add(mapper.createObjectNode().set("data", category)), 1L);

        history.saveFinalBuild(saved.entity(), generated, saved.executor());
        builds.flush();

        assertThat(builds.findById(uuid).orElseThrow()).satisfies(build -> {
            assertThat(build.getBuildName()).hasSize(255);
            assertThat(build.getExecutorName()).hasSize(255);
            assertThat(build.getExecutorType()).hasSize(255);
            assertThat(build.getBuildUrl()).hasSize(1024);
        });
        assertThat(categories.findAll()).singleElement()
            .satisfies(row -> assertThat(row.getId().getName()).hasSize(255));
    }

    @Test
    @DisplayName("should not mix the same test id of two paths")
    void pathsDoNotMix(@TempDir Path target) throws IOException {
        saveBuild("path/one", 1, Map.of("t1", "failed"), null);
        saveBuild("path/two", 1, Map.of("t1", "passed"), null);
        saveBuild("path/two", 2, Map.of("t1", "passed"), null);

        final JsonNode one = read(history.writeSnapshot("path/one", resolver, target.resolve("one")).orElseThrow(), "history.json");
        final JsonNode two = read(history.writeSnapshot("path/two", resolver, target.resolve("two")).orElseThrow(), "history.json");

        assertThat(one.get("t1").get("items").size()).isEqualTo(1);
        assertThat(one.get("t1").get("items").get(0).get("status").asString()).isEqualTo("failed");
        assertThat(two.get("t1").get("items").size()).isEqualTo(2);
        assertThat(two.get("t1").get("items").get(0).get("status").asString()).isEqualTo("passed");
        assertThat(read(target.resolve("one"), "history-trend.json").size()).isEqualTo(1);
        assertThat(builds.maxBuildOrder("path/one")).contains(1L);
        assertThat(builds.maxBuildOrder("path/two")).contains(2L);
    }

    @Test
    @DisplayName("should empty all history tables")
    void deleteAll() {
        saveBuild(PATH, 1, Map.of("t1", "passed"), null);
        saveBuild("path/two", 1, Map.of("t1", "passed"), null);
        assertThat(builds.count()).isEqualTo(2);

        history.deleteAll();

        assertThat(builds.count()).isZero();
        assertThat(categories.count()).isZero();
        assertThat(tests.count()).isZero();
        assertThat(stats.count()).isZero();
    }

    @Test
    @DisplayName("should reject a keep-builds value below 1")
    void keepBuildsMustBePositive() {
        assertThatThrownBy(() -> new HistoryService(builds, categories, tests, stats, mapper, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("allure.history.keep-builds");
    }

    @Test
    @DisplayName("should fail with the file name when a generated history file is missing")
    void missingGeneratedFile(@TempDir Path dir) throws IOException {
        final Path zip = zipOf(dir.resolve("report.zip"), Map.of("history/history-trend.json", "[{}]"));

        assertThatThrownBy(() -> history.readGenerated(zip))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("history.json");
    }

    @Test
    @DisplayName("should fail when the generated report is not a zip file")
    void notAZip(@TempDir Path dir) throws IOException {
        final Path file = Files.writeString(dir.resolve("report.zip"), "this is not a zip");

        assertThatThrownBy(() -> history.readGenerated(file))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("report.zip");
    }

    @Test
    @DisplayName("should read the five history files from the zip")
    void readsGeneratedFromZip(@TempDir Path dir) throws IOException {
        final Path zip = zipOf(dir.resolve("report.zip"), Map.of(
            "history/history.json", "{\"h\":{}}",
            "history/history-trend.json", "[{\"buildOrder\":7}]",
            "history/duration-trend.json", "[{}]",
            "history/retry-trend.json", "[{}]",
            "history/categories-trend.json", "[{}]"));

        final GeneratedHistory generated = history.readGenerated(zip);

        assertThat(generated.executorBuildOrder()).isEqualTo(7L);
        assertThat(generated.historyJson().has("h")).isTrue();
    }

    ///// helpers /////

    /** Writes a small zip file with the given entries. */
    private static Path zipOf(Path zip, Map<String, String> entries) throws IOException {
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip))) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                out.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));
                out.write(entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zip;
    }

    private record Saved(ReportEntity entity, GeneratedHistory generated, ExecutorInfo executor) {
    }

    /** Stores build number {@code k} of a path, as a generation would do. Returns the report uuid. */
    private UUID saveBuild(String path, int k, Map<String, String> statusByTest, String details) {
        final Saved saved = prepare(UUID.randomUUID(), path, k, statusByTest, details);
        history.saveFinalBuild(saved.entity(), saved.generated(), saved.executor());
        return saved.entity().getUuid();
    }

    private Saved prepare(UUID uuid, String path, int k, Map<String, String> statusByTest, String details) {
        final String url = "http://test/reports/" + uuid + "/index.html";
        alive.put(uuid, url);
        final ExecutorInfo executor = new ExecutorInfo().setName("exec").setType("CI").setBuildName("Build " + k)
            .setBuildUrl("http://ci/" + k).setBuildOrder((long) k).setReportName("Build " + k).setReportUrl(url);
        final ReportEntity entity = ReportEntity.builder().uuid(uuid).path(path).url(url).active(true)
            .createdDateTime(LocalDateTime.now(ZoneOffset.UTC)).build();

        final ObjectNode historyJson = mapper.createObjectNode();
        int passed = 0;
        for (Map.Entry<String, String> test : statusByTest.entrySet()) {
            final ObjectNode entry = historyJson.putObject(test.getKey());
            final ObjectNode statistic = entry.putObject("statistic");
            statistic.put("failed", 0);
            statistic.put("broken", 0);
            statistic.put("skipped", 0);
            statistic.put("passed", 0);
            statistic.put("unknown", 0);
            statistic.put(test.getValue(), k);
            statistic.put("total", k);
            final ObjectNode item = entry.putArray("items").addObject();
            item.put("uid", UUID.randomUUID().toString().replace("-", ""));
            item.put("reportUrl", url + "#testresult/" + item.get("uid").asString());
            item.put("status", test.getValue());
            item.put("statusDetails", details);
            item.putObject("time").put("start", 1000L * k).put("stop", 1000L * k + 10).put("duration", 10L);
            passed += "passed".equals(test.getValue()) ? 1 : 0;
        }
        final ObjectNode statistic = mapper.createObjectNode();
        statistic.put("failed", statusByTest.values().stream().filter("failed"::equals).count());
        statistic.put("broken", statusByTest.values().stream().filter("broken"::equals).count());
        statistic.put("skipped", 0);
        statistic.put("passed", passed);
        statistic.put("unknown", 0);
        statistic.put("total", statusByTest.size());
        final ObjectNode duration = mapper.createObjectNode().put("duration", 1000L);
        final ObjectNode retry = mapper.createObjectNode().put("run", statusByTest.size()).put("retry", 1);
        final ObjectNode category = mapper.createObjectNode().put("Product defects", 2);

        final GeneratedHistory generated = new GeneratedHistory(historyJson,
            mapper.createArrayNode().add(trendItem(statistic, executor)),
            mapper.createArrayNode().add(trendItem(duration, executor)),
            mapper.createArrayNode().add(trendItem(retry, executor)),
            mapper.createArrayNode().add(trendItem(category, executor)),
            (long) k);
        return new Saved(entity, generated, executor);
    }

    private ObjectNode trendItem(ObjectNode data, ExecutorInfo executor) {
        final ObjectNode item = mapper.createObjectNode();
        item.set("data", data);
        item.put("buildOrder", executor.getBuildOrder());
        item.put("reportUrl", executor.getReportUrl());
        item.put("reportName", executor.getReportName());
        return item;
    }

    private JsonNode read(Path root, String file) throws IOException {
        return mapper.readTree(root.resolve("history").resolve(file).toFile());
    }
}
