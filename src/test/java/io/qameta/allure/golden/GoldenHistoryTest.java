package io.qameta.allure.golden;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.entity.ExecutorInfo;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import ru.iopump.qa.allure.Application;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.service.GeneratedHistory;
import ru.iopump.qa.allure.service.HistoryService;
import ru.iopump.qa.allure.service.HistoryTestConfiguration;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Golden test for the history in the database (W03). The history files that the database gives must be the
 * same as the files of the upstream 2.39.0 folder chain ({@code history/} of report k-1 copied into the results
 * of report k) for the same sequence of result sets.
 *
 * <p>Chain U: upstream command line, as in {@link GoldenReportTest}. Chain D: the fork in the test JVM, with the
 * snapshot of {@link HistoryService#writeSnapshot} as the extra results folder, then
 * {@link HistoryService#saveFinalBuild}. Both chains get the same {@code executor.json}.
 *
 * <p>The generator gives each test result a random uid, and the history files hold it (field {@code uid} and the
 * anchor of {@code reportUrl}). Before the compare, each uid is replaced by the key {@code <set>:<history id>},
 * which is found in the folder {@code data/test-cases} of the report of the same chain. All other values are
 * compared as they are.
 *
 * <p>This is a Spring slice test (database), in the package of the golden tests.
 */
@DataJpaTest
@ContextConfiguration(classes = Application.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({HistoryService.class, HistoryTestConfiguration.class})
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:golden-history;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate"
})
class GoldenHistoryTest {

    private static final String PATH = "golden/path";
    private static final int SETS = 6;
    private static final List<String> HISTORY_FILES = List.of("history.json", "history-trend.json",
        "duration-trend.json", "retry-trend.json", "categories-trend.json");
    private static final long BASE = 1_700_000_000_000L;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private HistoryService history;

    @Test
    @DisplayName("should give the same history files as the upstream folder chain, for six result sets")
    void sameAsUpstreamChain(@TempDir Path work) throws Exception {
        final Path plugins = work.resolve("plugins");
        GoldenSupport.copyPlugins(plugins);
        final ReportGenerator fork = new ReportGenerator(
            ConfigurationBuilder.bundled().withPlugins(GoldenSupport.loadPlugins(plugins)).build());

        final Map<UUID, String> alive = new ConcurrentHashMap<>();
        final Map<String, String> uidToKeyU = new HashMap<>();
        final Map<String, String> uidToKeyD = new HashMap<>();
        Path previousUpstream = null;
        Path upstreamLast = null;
        Path databaseLast = null;
        for (int k = 1; k <= SETS; k++) {
            final String reportUrl = reportUrl(k);

            // Chain U: the results, the history of the report k-1, and upstream.
            final Path resultsU = work.resolve("u-results-" + k);
            writeSet(resultsU, k);
            GoldenSupport.writeExecutor(resultsU, k, reportUrl);
            if (previousUpstream != null) {
                GoldenSupport.copyDirectory(previousUpstream.resolve("history"), resultsU.resolve("history"));
            }
            final Path reportU = work.resolve("u-report-" + k);
            GoldenSupport.runUpstream(resultsU, reportU);

            // Chain D: the results and the snapshot of the database, and the fork.
            final Path resultsD = work.resolve("d-results-" + k);
            writeSet(resultsD, k);
            GoldenSupport.writeExecutor(resultsD, k, reportUrl);
            final UUID uuid = UUID.randomUUID();
            alive.put(uuid, reportUrl);
            // The report uuids of the earlier sets give their URLs. The new report is not in the map yet.
            alive.remove(uuid);
            final Optional<Path> snapshot = history.writeSnapshot(PATH, alive::get, work.resolve("d-snapshot-" + k));
            assertThat(snapshot.isPresent()).as("snapshot of set " + k).isEqualTo(k > 1);
            final List<Path> dirs = new ArrayList<>(List.of(resultsD));
            snapshot.ifPresent(dirs::add);
            final Path reportD = work.resolve("d-report-" + k);
            final Path zipD = GoldenSupport.generateZipAndUnpack(fork, dirs, reportD);
            final GeneratedHistory generated = history.readGenerated(zipD);
            history.saveFinalBuild(reportEntity(uuid), generated, executor(k, reportUrl));
            alive.put(uuid, reportUrl);

            // Compare the five files of the report k.
            collectUids(reportU, k, uidToKeyU);
            collectUids(reportD, k, uidToKeyD);
            for (String file : HISTORY_FILES) {
                final JsonNode expected = normalize(read(reportU.resolve("history").resolve(file)), uidToKeyU);
                final JsonNode actual = normalize(read(reportD.resolve("history").resolve(file)), uidToKeyD);
                assertThat(actual).as("set " + k + ", file history/" + file).isEqualTo(expected);
            }
            previousUpstream = reportU;
            upstreamLast = reportU;
            databaseLast = reportD;
        }

        // The report of the last set: flags and history of each test case, and the widgets of the trends.
        assertThat(testCases(databaseLast, uidToKeyD)).isEqualTo(testCases(upstreamLast, uidToKeyU));
        for (String widget : List.of("history-trend.json", "duration-trend.json", "retry-trend.json",
            "categories-trend.json")) {
            assertThat(read(databaseLast.resolve("widgets").resolve(widget)))
                .as("widgets/" + widget)
                .isEqualTo(read(upstreamLast.resolve("widgets").resolve(widget)));
        }
        // The chain must have something to compare: the flags of the last report are set.
        final Map<String, JsonNode> cases = testCases(upstreamLast, uidToKeyU);
        assertThat(cases.get("h-flip").get("flaky").asBoolean()).isTrue();
        assertThat(cases.get("h-stable").get("newPassed").asBoolean()).isTrue();
        assertThat(cases.get("h-late").get("newFailed").asBoolean()).isTrue();
        assertThat(cases.get("h-flip").get("history").get("items").size()).isEqualTo(SETS - 1);
    }

    @Test
    @DisplayName("should show at most 20 items and 20 trend points after 25 builds")
    void depthIsTwenty(@TempDir Path work) throws Exception {
        final Path plugins = work.resolve("plugins");
        GoldenSupport.copyPlugins(plugins);
        final ReportGenerator fork = new ReportGenerator(
            ConfigurationBuilder.bundled().withPlugins(GoldenSupport.loadPlugins(plugins)).build());
        final Map<UUID, String> alive = new ConcurrentHashMap<>();

        Path last = null;
        for (int k = 1; k <= 25; k++) {
            final UUID uuid = UUID.randomUUID();
            final String reportUrl = "http://golden/depth/" + uuid + "/index.html";
            final Path results = work.resolve("results-" + k);
            for (int i = 0; i < 3; i++) {
                GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes(("d" + k + "-" + i).getBytes()).toString(),
                    "d-" + i, i == 1 && k % 2 == 0 ? "failed" : "passed", null, BASE + k * 10_000L + i, BASE + k * 10_000L + i + 5);
            }
            GoldenSupport.writeExecutor(results, k, reportUrl);
            final List<Path> dirs = new ArrayList<>(List.of(results));
            history.writeSnapshot("golden/depth", alive::get, work.resolve("snapshot-" + k)).ifPresent(dirs::add);
            final Path report = work.resolve("report-" + k);
            final Path zip = GoldenSupport.generateZipAndUnpack(fork, dirs, report);
            history.saveFinalBuild(
                ReportEntity.builder().uuid(uuid).path("golden/depth").url(reportUrl).active(true)
                    .createdDateTime(LocalDateTime.now(ZoneOffset.UTC)).build(),
                history.readGenerated(zip), executor(k, reportUrl));
            alive.put(uuid, reportUrl);
            last = report;
        }

        final JsonNode historyJson = read(last.resolve("history/history.json"));
        assertThat(historyJson.size()).isEqualTo(3);
        historyJson.forEach(entry -> assertThat(entry.get("items").size()).isEqualTo(20));
        assertThat(read(last.resolve("history/history-trend.json")).size()).isEqualTo(20);

        final Path snapshot = history.writeSnapshot("golden/depth", alive::get, work.resolve("snapshot-last")).orElseThrow();
        read(snapshot.resolve("history/history.json")).forEach(entry -> assertThat(entry.get("items").size()).isEqualTo(20));
        assertThat(read(snapshot.resolve("history/history-trend.json")).size()).isEqualTo(20);
    }

    ///// the result sets /////

    private static String reportUrl(int k) {
        return "http://golden/reports/" + k + "/index.html";
    }

    private static ReportEntity reportEntity(UUID uuid) {
        return ReportEntity.builder().uuid(uuid).path(PATH).url("http://golden/" + uuid + "/").active(true)
            .createdDateTime(LocalDateTime.now(ZoneOffset.UTC)).build();
    }

    private static ExecutorInfo executor(int k, String reportUrl) {
        return new ExecutorInfo().setName("Golden CI").setType("CI").setBuildOrder((long) k)
            .setBuildName("Build " + k).setBuildUrl("http://golden/ci/" + k).setReportName("Build " + k)
            .setReportUrl(reportUrl);
    }

    /**
     * Writes the result set k. Tests: h-flip (passed, failed, passed, passed, failed, failed), h-retry (a failed
     * run and a passed retry in the sets 2 and 4), h-absent (not in set 3), h-details (a status message from set
     * 2), h-late (new in set 5), h-stable (broken in set 5).
     */
    private static void writeSet(Path dir, int k) throws IOException {
        final String[] flip = {"passed", "failed", "passed", "passed", "failed", "failed"};
        result(dir, k, "h-flip", 0, flip[k - 1], null, 0);
        if (k == 2 || k == 4) {
            result(dir, k, "h-retry", 0, k == 2 ? "failed" : "broken", "first run " + k, 1);
            result(dir, k, "h-retry", 1, "passed", null, 1);
        } else {
            result(dir, k, "h-retry", 0, "passed", null, 1);
        }
        if (k != 3) {
            result(dir, k, "h-absent", 0, "passed", null, 2);
        }
        result(dir, k, "h-details", 0, k == 1 ? "passed" : "failed", k == 1 ? null : "Boom in set " + k, 3);
        if (k >= 5) {
            result(dir, k, "h-late", 0, k == 5 ? "passed" : "failed", k == 5 ? null : "Late failure", 4);
        }
        result(dir, k, "h-stable", 0, k == 5 ? "broken" : "passed", k == 5 ? "Broken once" : null, 5);
    }

    private static void result(Path dir, int k, String historyId, int attempt, String status, String message, int index)
        throws IOException {
        final long start = BASE + k * 100_000L + index * 1_000L + attempt * 200L;
        GoldenSupport.writeResult(dir, UUID.nameUUIDFromBytes((historyId + "|" + k + "|" + attempt).getBytes()).toString(),
            historyId, status, message, start, start + 150);
    }

    ///// compare /////

    private static JsonNode read(Path file) throws IOException {
        return JSON.readTree(file.toFile());
    }

    /** Adds {@code uid -> <set>:<history id>} of each test case of the report. */
    private static void collectUids(Path report, int k, Map<String, String> uidToKey) throws IOException {
        try (Stream<Path> files = Files.list(report.resolve("data/test-cases"))) {
            for (Path file : (Iterable<Path>) files::iterator) {
                final JsonNode testCase = read(file);
                uidToKey.put(testCase.get("uid").asText(), k + ":" + testCase.get("historyId").asText());
            }
        }
    }

    /** Replaces each uid (field {@code uid} and the anchor of {@code reportUrl}) by its key. */
    private static JsonNode normalize(JsonNode node, Map<String, String> uidToKey) {
        final JsonNode copy = node.deepCopy();
        replace(copy, uidToKey);
        return copy;
    }

    private static void replace(JsonNode node, Map<String, String> uidToKey) {
        if (node.isObject()) {
            final ObjectNode object = (ObjectNode) node;
            if (object.has("uid") && object.get("uid").isTextual()) {
                object.put("uid", uidToKey.getOrDefault(object.get("uid").asText(), "UNKNOWN UID " + object.get("uid").asText()));
            }
            if (object.has("reportUrl") && object.get("reportUrl").isTextual()) {
                final String url = object.get("reportUrl").asText();
                final int anchor = url.indexOf("#testresult/");
                if (anchor >= 0) {
                    final String uid = url.substring(anchor + "#testresult/".length());
                    object.put("reportUrl", url.substring(0, anchor) + "#testresult/"
                        + uidToKey.getOrDefault(uid, "UNKNOWN UID " + uid));
                }
            }
            object.forEach(child -> replace(child, uidToKey));
        } else if (node.isArray()) {
            ((ArrayNode) node).forEach(child -> replace(child, uidToKey));
        }
    }

    /** The flags and the history of each test case of a report, by history id. */
    private static Map<String, JsonNode> testCases(Path report, Map<String, String> uidToKey) throws IOException {
        final Map<String, JsonNode> cases = new TreeMap<>();
        try (Stream<Path> files = Files.list(report.resolve("data/test-cases"))) {
            for (Path file : (Iterable<Path>) files::iterator) {
                final JsonNode testCase = read(file);
                final ObjectNode summary = JSON.createObjectNode();
                for (String flag : List.of("flaky", "newFailed", "newBroken", "newPassed", "retry", "status")) {
                    summary.set(flag, testCase.get(flag));
                }
                final JsonNode extraHistory = testCase.path("extra").path("history");
                summary.set("history", extraHistory.isMissingNode() ? null : extraHistory);
                cases.put(testCase.get("historyId").asText(), normalize(summary, uidToKey));
            }
        }
        return cases;
    }
}
