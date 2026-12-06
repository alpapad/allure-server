package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.iopump.qa.allure.entity.ReportBuildCategoryEntity;
import ru.iopump.qa.allure.entity.ReportBuildCategoryId;
import ru.iopump.qa.allure.entity.ReportBuildEntity;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.entity.TestHistoryEntity;
import ru.iopump.qa.allure.entity.TestHistoryStatEntity;
import ru.iopump.qa.allure.entity.TestHistoryStatId;
import ru.iopump.qa.allure.repo.ReportBuildCategoryRepository;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.TestHistoryRepository;
import ru.iopump.qa.allure.repo.TestHistoryStatRepository;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.stream.Collectors;

/**
 * The database is the only source of the trend and test history.
 *
 * <p>Before a generation, {@link #writeSnapshot} writes the input files {@code history/*.json} from the database.
 * After a successful generation, {@link #saveFinalBuild} stores what the generator computed. The server stores
 * the report uuid and the test uid, never a link. The links are made when the snapshot is written, from the
 * current base URL.
 *
 * <p>Only a FINAL generation of the server writes history. An uploaded report writes none (decision of the
 * user, W03).
 */
@Service
@Slf4j
public class HistoryService {

    /** The generator shows at most this number of items and trend points. It is fixed in the generator. */
    public static final int DISPLAY_DEPTH = 20;

    static final String HISTORY_DIR = "history";
    static final String HISTORY_FILE = "history.json";
    static final String HISTORY_TREND_FILE = "history-trend.json";
    static final String DURATION_TREND_FILE = "duration-trend.json";
    static final String RETRY_TREND_FILE = "retry-trend.json";
    static final String CATEGORIES_TREND_FILE = "categories-trend.json";

    private final ReportBuildRepository builds;
    private final ReportBuildCategoryRepository categories;
    private final TestHistoryRepository tests;
    private final TestHistoryStatRepository stats;
    private final ObjectMapper mapper;
    private final long keepBuilds;

    public HistoryService(ReportBuildRepository builds,
                          ReportBuildCategoryRepository categories,
                          TestHistoryRepository tests,
                          TestHistoryStatRepository stats,
                          ObjectMapper mapper,
                          @Value("${allure.history.keep-builds:50}") long keepBuilds) {
        if (keepBuilds < 1) {
            throw new IllegalArgumentException("allure.history.keep-builds must be 1 or more, but it is " + keepBuilds);
        }
        this.builds = builds;
        this.categories = categories;
        this.tests = tests;
        this.stats = stats;
        this.mapper = mapper;
        this.keepBuilds = keepBuilds;
    }

    /**
     * Writes the five history files of a path from the database.
     *
     * @param path           the report path
     * @param reportIndexUrl gives the URL of {@code index.html} of a report, or null when the report is gone
     * @param targetRoot     the folder that gets the folder {@code history}
     * @return {@code targetRoot}, or empty (nothing written) when the path has no build
     * @throws IOException when a file cannot be written
     */
    @Transactional(readOnly = true)
    public Optional<Path> writeSnapshot(@NonNull String path,
                                        @NonNull Function<UUID, String> reportIndexUrl,
                                        @NonNull Path targetRoot) throws IOException {
        final List<ReportBuildEntity> buildRows = builds.findTop20ByPathOrderByBuildOrderDesc(path);
        if (buildRows.isEmpty()) {
            log.debug("Path '{}' has no history in the database", path);
            return Optional.empty();
        }
        final List<UUID> uuids = buildRows.stream().map(ReportBuildEntity::getReportUuid).toList();
        final Map<UUID, Map<String, Integer>> categoryRows = new HashMap<>();
        for (ReportBuildCategoryEntity category : categories.findByIdReportUuidIn(uuids)) {
            categoryRows.computeIfAbsent(category.getId().getReportUuid(), key -> new LinkedHashMap<>())
                .put(category.getId().getName(), category.getCount());
        }

        final ArrayNode historyTrend = mapper.createArrayNode();
        final ArrayNode durationTrend = mapper.createArrayNode();
        final ArrayNode retryTrend = mapper.createArrayNode();
        final ArrayNode categoriesTrend = mapper.createArrayNode();
        for (ReportBuildEntity build : buildRows) {
            final String url = reportIndexUrl.apply(build.getReportUuid());

            final ObjectNode statistic = mapper.createObjectNode();
            statistic.put("failed", build.getStatFailed());
            statistic.put("broken", build.getStatBroken());
            statistic.put("skipped", build.getStatSkipped());
            statistic.put("passed", build.getStatPassed());
            statistic.put("unknown", build.getStatUnknown());
            statistic.put("total", build.getStatTotal());
            historyTrend.add(trendItem(build, url, statistic));

            final ObjectNode duration = mapper.createObjectNode();
            duration.put("duration", build.getDurationMs());
            durationTrend.add(trendItem(build, url, duration));

            final ObjectNode retry = mapper.createObjectNode();
            retry.put("run", build.getRetryRun());
            retry.put("retry", build.getRetryRetry());
            retryTrend.add(trendItem(build, url, retry));

            final ObjectNode category = mapper.createObjectNode();
            categoryRows.getOrDefault(build.getReportUuid(), Map.of()).forEach(category::put);
            categoriesTrend.add(trendItem(build, url, category));
        }

        final Map<UUID, ReportBuildEntity> buildByUuid = buildRows.stream()
            .collect(Collectors.toMap(ReportBuildEntity::getReportUuid, Function.identity()));
        final ObjectNode historyJson = mapper.createObjectNode();
        final Map<String, List<TestHistoryEntity>> itemsByTest = new LinkedHashMap<>();
        for (TestHistoryEntity row : tests.findNewestPerHistoryId(path, DISPLAY_DEPTH)) {
            itemsByTest.computeIfAbsent(row.getHistoryId(), key -> new ArrayList<>()).add(row);
        }
        final Map<String, TestHistoryStatEntity> statByTest = stats.findByIdPath(path).stream()
            .collect(Collectors.toMap(e -> e.getId().getHistoryId(), Function.identity()));
        final List<String> historyIds = new ArrayList<>(statByTest.keySet());
        itemsByTest.keySet().stream().filter(id -> !statByTest.containsKey(id)).forEach(historyIds::add);
        historyIds.sort(null);
        for (String historyId : historyIds) {
            final ObjectNode entry = historyJson.putObject(historyId);
            final TestHistoryStatEntity stat = statByTest.get(historyId);
            final ObjectNode statistic = entry.putObject("statistic");
            statistic.put("failed", stat == null ? 0 : stat.getFailed());
            statistic.put("broken", stat == null ? 0 : stat.getBroken());
            statistic.put("skipped", stat == null ? 0 : stat.getSkipped());
            statistic.put("passed", stat == null ? 0 : stat.getPassed());
            statistic.put("unknown", stat == null ? 0 : stat.getUnknown());
            statistic.put("total", stat == null ? 0 : stat.getTotal());
            final ArrayNode items = entry.putArray("items");
            for (TestHistoryEntity row : itemsByTest.getOrDefault(historyId, List.of())) {
                final String indexUrl = reportIndexUrl.apply(row.getReportUuid());
                final ObjectNode item = items.addObject();
                item.put("uid", row.getTestUid());
                item.put("reportUrl", indexUrl == null ? null : testUrl(indexUrl, row.getTestUid()));
                item.put("status", row.getStatus());
                item.put("statusDetails", row.getStatusDetails());
                final ObjectNode time = item.putObject("time");
                time.put("start", row.getStartMs());
                time.put("stop", row.getStopMs());
                time.put("duration", row.getDurationMs());
            }
        }

        final Path historyDir = Files.createDirectories(targetRoot.resolve(HISTORY_DIR));
        write(historyDir.resolve(HISTORY_FILE), historyJson);
        write(historyDir.resolve(HISTORY_TREND_FILE), historyTrend);
        write(historyDir.resolve(DURATION_TREND_FILE), durationTrend);
        write(historyDir.resolve(RETRY_TREND_FILE), retryTrend);
        write(historyDir.resolve(CATEGORIES_TREND_FILE), categoriesTrend);
        log.info("History snapshot of path '{}': {} builds, {} tests", path, buildByUuid.size(), historyIds.size());
        return Optional.of(targetRoot);
    }

    /**
     * Reads the five history files that the generator wrote. This is the only method that reads the zip of
     * the report.
     *
     * @param zipFile the zip file of the generated report
     * @return the content of the five files
     * @throws IllegalStateException when a file is missing or is not valid JSON of the expected kind
     */
    public GeneratedHistory readGenerated(@NonNull Path zipFile) {
        try (ZipFile zip = new ZipFile(zipFile.toFile())) {
            final JsonNode history = readFile(zip, HISTORY_FILE, false);
            final JsonNode historyTrend = readFile(zip, HISTORY_TREND_FILE, true);
            final JsonNode durationTrend = readFile(zip, DURATION_TREND_FILE, true);
            final JsonNode retryTrend = readFile(zip, RETRY_TREND_FILE, true);
            final JsonNode categoriesTrend = readFile(zip, CATEGORIES_TREND_FILE, true);
            return new GeneratedHistory(history, historyTrend, durationTrend, retryTrend, categoriesTrend,
                longOrNull(historyTrend.get(0).get("buildOrder")));
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read the generated report " + zipFile.getFileName(), e);
        }
    }

    /**
     * Stores the build and its test results. Does nothing when the report is already stored. The caller
     * saves the {@link ReportEntity} in the same transaction.
     *
     * @param entity    the new report
     * @param generated the history that the generator computed for this report
     * @param executor  the executor information of this generation (its {@code reportUrl} is the URL of the report)
     */
    @Transactional
    public void saveFinalBuild(@NonNull ReportEntity entity,
                               @NonNull GeneratedHistory generated,
                               @NonNull ExecutorInfo executor) {
        if (builds.existsById(entity.getUuid())) {
            log.debug("Build '{}' is already in the history", entity.getUuid());
            return;
        }
        final String prefix = executor.getReportUrl();
        if (prefix == null || prefix.isBlank()) {
            throw new IllegalArgumentException("The executor information has no report URL");
        }
        final String path = entity.getPath();
        final UUID uuid = entity.getUuid();
        final long buildOrder = builds.maxBuildOrder(path).orElse(0L) + 1L;

        final JsonNode trend = generated.historyTrend().get(0);
        final JsonNode statistic = trend.path("data");
        final JsonNode duration = generated.durationTrend().get(0).path("data");
        final JsonNode retry = generated.retryTrend().get(0).path("data");
        builds.save(ReportBuildEntity.builder()
            .reportUuid(uuid)
            .path(path)
            .buildOrder(buildOrder)
            .executorBuildOrder(generated.executorBuildOrder())
            .reportName(cut(text(trend.get("reportName")), 255))
            .executorName(cut(executor.getName(), 255))
            .executorType(cut(executor.getType(), 255))
            .buildName(cut(executor.getBuildName(), 255))
            .buildUrl(cut(executor.getBuildUrl(), 1024))
            .createdAt(entity.getCreatedDateTime().toInstant(ZoneOffset.UTC))
            .statFailed(statistic.path("failed").asInt(0))
            .statBroken(statistic.path("broken").asInt(0))
            .statSkipped(statistic.path("skipped").asInt(0))
            .statPassed(statistic.path("passed").asInt(0))
            .statUnknown(statistic.path("unknown").asInt(0))
            .statTotal(statistic.path("total").asInt(0))
            .durationMs(duration.path("duration").asLong(0L))
            .retryRun(retry.path("run").asInt(0))
            .retryRetry(retry.path("retry").asInt(0))
            .build());

        final List<ReportBuildCategoryEntity> categoryRows = new ArrayList<>();
        generated.categoriesTrend().get(0).path("data").properties().forEach(entry ->
            categoryRows.add(new ReportBuildCategoryEntity(new ReportBuildCategoryId(uuid, cut(entry.getKey(), 255)),
                entry.getValue().asInt(0))));
        categories.saveAll(categoryRows);

        final Map<String, TestHistoryStatEntity> statByTest = stats.findByIdPath(path).stream()
            .collect(Collectors.toMap(e -> e.getId().getHistoryId(), Function.identity()));
        final List<TestHistoryEntity> testRows = new ArrayList<>();
        final List<TestHistoryStatEntity> statRows = new ArrayList<>();
        generated.historyJson().properties().forEach(entry -> {
            final JsonNode items = entry.getValue().path("items");
            // The item 0 of a test that ran in this generation is a link to this report.
            if (!items.isArray() || items.isEmpty() || !isOwnItem(items.get(0), prefix)) {
                return;
            }
            final String historyId = entry.getKey();
            final JsonNode item = items.get(0);
            final JsonNode time = item.path("time");
            testRows.add(TestHistoryEntity.of(path, historyId, uuid, buildOrder, text(item.get("uid")),
                text(item.get("status")), text(item.get("statusDetails")), longOrNull(time.get("start")),
                longOrNull(time.get("stop")), longOrNull(time.get("duration"))));

            final JsonNode sum = entry.getValue().path("statistic");
            final TestHistoryStatEntity stat = statByTest.computeIfAbsent(historyId,
                id -> new TestHistoryStatEntity(new TestHistoryStatId(path, id), 0, 0, 0, 0, 0, 0));
            stat.setFailed(sum.path("failed").asInt(0));
            stat.setBroken(sum.path("broken").asInt(0));
            stat.setSkipped(sum.path("skipped").asInt(0));
            stat.setPassed(sum.path("passed").asInt(0));
            stat.setUnknown(sum.path("unknown").asInt(0));
            stat.setTotal(sum.path("total").asInt(0));
            statRows.add(stat);
        });
        tests.saveAll(testRows);
        stats.saveAll(statRows);

        // Retention. The statistic of a test is not trimmed.
        final long cutoff = buildOrder - keepBuilds;
        int deletedBuilds = 0;
        if (cutoff >= 1) {
            tests.deleteByPathAndBuildOrderLessThanEqual(path, cutoff);
            categories.deleteByBuildPathAndBuildOrderLessThanEqual(path, cutoff);
            deletedBuilds = builds.deleteByPathAndBuildOrderLessThanEqual(path, cutoff);
        }
        log.info("History of path '{}': build '{}' stored with order {}, {} tests, {} old builds deleted",
            path, uuid, buildOrder, testRows.size(), deletedBuilds);
    }

    /** Deletes all history rows of all paths. */
    @Transactional
    public void deleteAll() {
        categories.deleteAllInBatch();
        tests.deleteAllInBatch();
        builds.deleteAllInBatch();
        stats.deleteAllInBatch();
        log.info("All history rows deleted");
    }

    ///// PRIVATE /////

    private ObjectNode trendItem(ReportBuildEntity build, String reportUrl, ObjectNode data) {
        final ObjectNode item = mapper.createObjectNode();
        item.set("data", data);
        item.put("buildOrder", build.getExecutorBuildOrder());
        item.put("reportUrl", reportUrl);
        item.put("reportName", build.getReportName());
        return item;
    }

    /** The same rule as the generator: an URL of {@code index.html} gets the test as an anchor. */
    private static String testUrl(String reportIndexUrl, String uid) {
        return reportIndexUrl.endsWith("index.html")
            ? reportIndexUrl + "#testresult/" + uid
            : reportIndexUrl + "/#testresult/" + uid;
    }

    private static boolean isOwnItem(JsonNode item, String reportUrlPrefix) {
        final String url = text(item.get("reportUrl"));
        return url != null && url.startsWith(reportUrlPrefix);
    }

    private void write(Path file, JsonNode content) throws IOException {
        try {
            mapper.writeValue(file.toFile(), content);
        } catch (JacksonException e) {
            throw new IOException("Cannot write the history file '" + file + "'", e);
        }
    }

    private JsonNode readFile(ZipFile zip, String name, boolean array) throws IOException {
        final ZipEntry entry = zip.getEntry(HISTORY_DIR + "/" + name);
        if (entry == null) {
            throw new IllegalStateException("The generated history file '" + name + "' is missing in the report zip");
        }
        final JsonNode node;
        try (InputStream in = zip.getInputStream(entry)) {
            node = mapper.readTree(in);
        } catch (JacksonException e) {
            throw new IllegalStateException("The generated history file '" + name + "' is not valid JSON", e);
        }
        final boolean valid = array ? node.isArray() && !node.isEmpty() : node.isObject();
        if (!valid) {
            throw new IllegalStateException("The generated history file '" + name + "' has not the expected content");
        }
        return node;
    }

    /** Cuts a value to the length of its column. A longer client value must not fail the save. */
    private static String cut(String value, int max) {
        return value != null && value.length() > max ? value.substring(0, max) : value;
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asString();
    }

    private static Long longOrNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asLong();
    }
}
