package ru.iopump.qa.allure.service;

import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.repo.JpaReportRepository;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Every way to delete a report removes its zip file and its tmp file. The history level is 1. */
@SpringBootTest
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:jpa-report-delete-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/jpa-delete-test/reports/",
    "allure.reports.history-level=1",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class JpaReportServiceDeleteTest {

    private static final String BASE_URL = "http://localhost:8080/";

    @Autowired
    private JpaReportService service;
    @Autowired
    private JpaReportRepository reports;
    @Autowired
    private ReportStore store;
    @Autowired
    private HistoryService history;

    @BeforeEach
    void clean() throws IOException {
        history.deleteAll();
        reports.deleteAll();
        FileUtils.deleteDirectory(service.getReportsDir().toFile());
    }

    private ReportEntity upload(String path) throws IOException {
        final ReportEntity report = service.uploadReport(path, archive(), null, BASE_URL);
        Files.writeString(store.zipPath(report.getUuid()).resolveSibling(report.getUuid() + ".zip.tmp"), "tmp");
        return report;
    }

    private void assertGone(ReportEntity report) throws IOException {
        assertThat(store.zipPath(report.getUuid())).doesNotExist();
        assertThat(store.zipPath(report.getUuid()).resolveSibling(report.getUuid() + ".zip.tmp")).doesNotExist();
    }

    @Test
    @DisplayName("should remove the zip with deleteByUuid, also when a stream is open")
    void deleteByUuid() throws IOException {
        final ReportEntity report = upload("d1");
        try (InputStream open = store.openEntry(report.getUuid(), "index.html").orElseThrow().getInputStream()) {
            service.deleteByUuid(report.getUuid().toString());
            assertThat(open.readAllBytes()).isNotEmpty();
        }
        assertGone(report);
        assertThat(reports.findOneByUuid(report.getUuid())).isEmpty();
    }

    @Test
    @DisplayName("should remove the zip with internalDeleteByUUID")
    void internalDelete() throws IOException {
        final ReportEntity report = upload("d2");

        service.internalDeleteByUUID(report.getUuid());

        assertGone(report);
    }

    @Test
    @DisplayName("should remove all zip files with deleteAll")
    void deleteAll() throws IOException {
        final ReportEntity first = upload("d3");
        final ReportEntity second = upload("d4");

        service.deleteAll();

        assertThat(store.zipPath(first.getUuid())).doesNotExist();
        assertThat(store.zipPath(second.getUuid())).doesNotExist();
    }

    @Test
    @DisplayName("should remove the zip files of old reports")
    void deleteOlderThanDate() throws IOException {
        final ReportEntity report = upload("d5");

        service.deleteAllOlderThanDate(LocalDateTime.now().plusDays(1));

        assertGone(report);
    }

    @Test
    @DisplayName("should remove the zip files of the inactive reports with clearAllHistory")
    void clearAllHistory() throws IOException {
        final ReportEntity first = upload("d6");
        final ReportEntity second = service.uploadReport("d6", archive(), null, BASE_URL);

        service.clearAllHistory();

        assertGone(first);
        assertThat(store.zipPath(second.getUuid())).exists();
    }

    @Test
    @DisplayName("should remove the zip file of the oldest report when the history level is exceeded")
    void maxHistory() throws IOException {
        final ReportEntity first = upload("d7");
        service.uploadReport("d7", archive(), null, BASE_URL);
        final ReportEntity third = service.uploadReport("d7", archive(), null, BASE_URL);

        assertGone(first);
        assertThat(store.zipPath(third.getUuid())).exists();
    }

    private static InputStream archive() throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("index.html"));
            zip.write(("<html><head></head><body>" + UUID.randomUUID() + "</body></html>").getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }
}
