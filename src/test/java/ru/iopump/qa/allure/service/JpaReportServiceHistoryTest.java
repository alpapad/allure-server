package ru.iopump.qa.allure.service;

import io.qameta.allure.golden.GoldenSupport;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.helper.AllureReportGenerator;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.ReportBuildCategoryRepository;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.TestHistoryRepository;
import ru.iopump.qa.allure.repo.TestHistoryStatRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;

/**
 * {@link JpaReportService} with the real generator and the database as the only history source (W03).
 * Each test uses its own path. The tables are empty at the start of each test.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:jpa-report-history-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/jpa-history-test/reports/",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class JpaReportServiceHistoryTest {

    private static final String BASE_URL = "http://localhost:8080/";

    @Autowired
    private JpaReportService service;
    @Autowired
    private JpaReportRepository reports;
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
    @MockitoSpyBean
    private AllureReportGenerator generator;

    @BeforeEach
    void clean() throws IOException {
        history.deleteAll();
        reports.deleteAll();
        FileUtils.deleteDirectory(service.getReportsDir().toFile());
    }

    @Test
    @DisplayName("should keep the trend when the newest report is deleted")
    void trendSurvivesDeletionOfTheNewestReport(@TempDir Path work) throws IOException {
        final String path = "survive";
        generate(path, work, 1);
        generate(path, work, 2);
        final ReportEntity third = generate(path, work, 3);

        service.deleteByUuid(third.getUuid().toString());
        final ReportEntity fourth = generate(path, work, 4);

        assertThat(builds.count()).isEqualTo(4);
        final Path zip = ReportFiles.zip(service.getReportsDir(), fourth.getUuid());
        final JsonNode trend = mapper.readTree(GoldenSupport.readZipEntry(zip, "history/history-trend.json"));
        assertThat(trend.size()).isEqualTo(4);
        assertThat(trend.get(0).get("reportUrl").asString()).contains(fourth.getUuid().toString());
        assertThat(hasLink(trend.get(1))).as("link of the deleted report").isFalse();
        assertThat(hasLink(trend.get(2))).isTrue();
        final JsonNode items = mapper.readTree(GoldenSupport.readZipEntry(zip, "history/history.json")).get("h-1").get("items");
        assertThat(items.size()).isEqualTo(4);
        assertThat(hasLink(items.get(0))).isTrue();
        assertThat(hasLink(items.get(1))).as("item of the deleted report").isFalse();
        assertThat(hasLink(items.get(2))).isTrue();
        assertThat(tests.count()).isEqualTo(4 * 2);
        assertThat(reports.findOneByUuid(third.getUuid())).isEmpty();
    }

    @Test
    @DisplayName("should write no history and no database row when the generation fails")
    void failedGenerationChangesNothing(@TempDir Path work) throws IOException {
        final String path = "failing";
        generate(path, work, 1);
        final long buildRows = builds.count();
        final long testRows = tests.count();
        final long statRows = stats.count();
        final long reportRows = reports.count();
        doThrow(new IllegalStateException("generator failed")).when(generator).generate(any(), anyList(), any());

        assertThatThrownBy(() -> generate(path, work, 2)).isInstanceOf(IllegalStateException.class);

        assertThat(builds.count()).isEqualTo(buildRows);
        assertThat(tests.count()).isEqualTo(testRows);
        assertThat(stats.count()).isEqualTo(statRows);
        assertThat(categories.count()).isGreaterThanOrEqualTo(0);
        assertThat(reports.count()).isEqualTo(reportRows);
        assertThat(service.getReportsDir().resolve("history")).isDirectoryNotContaining("glob:**/*");
    }

    @Test
    @DisplayName("should make one zip file with index.html and no report folder")
    void generateMakesOneZip(@TempDir Path work) throws IOException {
        final Path results = work.resolve("zip-results");
        GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes("zip-a".getBytes()).toString(),
            "h-1", "passed", null, 1_700_000_000_000L, 1_700_000_000_010L);
        // an attachment of a few KB, so that the size in KB is more than 0
        final byte[] noise = new byte[8 * 1024];
        new java.util.Random(1).nextBytes(noise);
        Files.write(results.resolve("big-attachment.txt"), noise);
        Files.writeString(results.resolve("a2-result.json"), """
            {"uuid":"a2","historyId":"h-2","fullName":"x.h2","name":"h-2","status":"passed","stage":"finished",
            "start":1700000000020,"stop":1700000000030,
            "attachments":[{"name":"big","source":"big-attachment.txt","type":"text/plain"}]}""");

        final ReportEntity report = service.generate("zip", List.of(results), false, null, BASE_URL);

        final Path reportsDir = service.getReportsDir();
        final Path zip = ReportFiles.zip(reportsDir, report.getUuid());
        assertThat(zip).isRegularFile();
        assertThat(GoldenSupport.readZipEntry(zip, "index.html")).contains("<html");
        assertThat(ReportFiles.folder(reportsDir, report.getUuid())).doesNotExist();
        try (Stream<Path> files = Files.list(reportsDir)) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(name -> name.endsWith(".tmp"));
        }
        assertThat(report.getSize()).isGreaterThan(0L);
        assertThat(reports.findOneByUuid(report.getUuid()).orElseThrow().getSize()).isGreaterThan(0L);
    }

    @Test
    @DisplayName("should write no history rows for an uploaded report")
    void uploadWritesNoHistory() throws IOException {
        final ReportEntity uploaded = service.uploadReport("uploaded", zipWithIndex(), null, BASE_URL);

        assertThat(reports.findOneByUuid(uploaded.getUuid())).isPresent();
        assertThat(builds.count()).isZero();
        assertThat(tests.count()).isZero();
        assertThat(stats.count()).isZero();
        assertThat(categories.count()).isZero();
    }

    @Test
    @DisplayName("should empty the history tables with clearAllHistory and keep the active report")
    void clearAllHistoryDeletesRows(@TempDir Path work) throws IOException {
        final ReportEntity first = generate("clear", work, 1);
        final ReportEntity second = generate("clear", work, 2);
        assertThat(builds.count()).isEqualTo(2);

        final var deleted = service.clearAllHistory();

        assertThat(deleted).extracting(ReportEntity::getUuid).containsExactly(first.getUuid());
        assertThat(builds.count()).isZero();
        assertThat(tests.count()).isZero();
        assertThat(stats.count()).isZero();
        assertThat(categories.count()).isZero();
        assertThat(ReportFiles.zip(service.getReportsDir(), second.getUuid())).exists();
        assertThat(ReportFiles.zip(service.getReportsDir(), first.getUuid())).doesNotExist();
    }

    @Test
    @DisplayName("should not touch the history rows when reports are deleted")
    void deletingReportsKeepsHistory(@TempDir Path work) throws IOException {
        final ReportEntity first = generate("keep", work, 1);
        generate("keep", work, 2);
        generate("keep", work, 3);
        final long buildRows = builds.count();
        final long testRows = tests.count();
        final long statRows = stats.count();

        service.internalDeleteByUUID(first.getUuid());
        service.deleteAllOlderThanDate(LocalDateTime.now().plusDays(1));
        service.deleteAll();

        assertThat(reports.count()).isZero();
        assertThat(builds.count()).isEqualTo(buildRows);
        assertThat(tests.count()).isEqualTo(testRows);
        assertThat(stats.count()).isEqualTo(statRows);
    }

    ///// helpers /////

    /** The generator leaves out a null field, so a missing {@code reportUrl} is the same as null. */
    private static boolean hasLink(JsonNode item) {
        return item.get("reportUrl") != null && !item.get("reportUrl").isNull();
    }

    /** Generates build k of a path from two tests: h-k (passed or failed) and h-stable. */
    private ReportEntity generate(String path, Path work, int k) throws IOException {
        final Path results = work.resolve(path + "-" + k);
        final long start = 1_700_000_000_000L + k * 100_000L;
        GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes((path + "-a-" + k).getBytes()).toString(),
            "h-1", k % 2 == 0 ? "failed" : "passed", null, start, start + 10);
        GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes((path + "-b-" + k).getBytes()).toString(),
            "h-2", "passed", null, start + 20, start + 30);
        return service.generate(path, List.of(results), false, null, BASE_URL);
    }

    private static ByteArrayInputStream zipWithIndex() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("index.html"));
            zip.write("<html><body>uploaded</body></html>".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }
}
