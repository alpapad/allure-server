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
import ru.iopump.qa.allure.helper.ServeRedirectHelper;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.ReportBuildRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * A failing save of the history leaves no report folder, no request mapping and no deleted old report (W03).
 * The history level is 1, so a third generation would delete the oldest report.
 */
@SpringBootTest
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:jpa-report-save-failure-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/jpa-save-failure-test/reports/",
    "allure.reports.history-level=1",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class JpaReportServiceSaveFailureTest {

    private static final String BASE_URL = "http://localhost:8080/";
    private static final String PATH = "save-failure";

    @Autowired
    private JpaReportService service;
    @Autowired
    private JpaReportRepository reports;
    @Autowired
    private ReportBuildRepository builds;
    @MockitoSpyBean
    private HistoryService history;
    @MockitoSpyBean
    private ServeRedirectHelper redirection;

    @BeforeEach
    void clean() throws IOException {
        history.deleteAll();
        reports.deleteAll();
        FileUtils.deleteDirectory(service.getReportsDir().toFile());
    }

    @Test
    @DisplayName("should leave no zip, no mapping and no deleted report when the save fails")
    void failedSaveLeavesNothing(@TempDir Path work) throws IOException {
        final ReportEntity first = generate(work, 1);
        final ReportEntity second = generate(work, 2);
        final long buildRows = builds.count();
        final List<String> filesBefore = files();
        clearInvocations(redirection);
        doThrow(new IllegalStateException("save failed")).when(history).saveFinalBuild(any(), any(), any());

        assertThatThrownBy(() -> generate(work, 3)).isInstanceOf(IllegalStateException.class);

        assertThat(files()).containsExactlyInAnyOrderElementsOf(filesBefore)
            .contains(first.getUuid() + ".zip", second.getUuid() + ".zip");
        verify(redirection, never()).mapRequestTo(any(), any());
        assertThat(reports.findOneByUuid(first.getUuid())).isPresent();
        assertThat(reports.findOneByUuid(second.getUuid())).isPresent();
        assertThat(reports.count()).isEqualTo(2);
        assertThat(builds.count()).isEqualTo(buildRows);
    }

    /** The report files in the reports folder (zip files and tmp files). The history folder is left out. */
    private List<String> files() throws IOException {
        try (Stream<Path> list = Files.list(service.getReportsDir())) {
            return list.map(p -> p.getFileName().toString())
                .filter(name -> !"history".equals(name)).toList();
        }
    }

    private ReportEntity generate(Path work, int k) throws IOException {
        final Path results = work.resolve("r-" + k);
        final long start = 1_700_000_000_000L + k * 100_000L;
        GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes(("sf-" + k).getBytes()).toString(),
            "h-1", "passed", null, start, start + 10);
        return service.generate(PATH, List.of(results), false, null, BASE_URL);
    }
}
