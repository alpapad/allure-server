package ru.iopump.qa.allure.service;

import io.qameta.allure.golden.GoldenSupport;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.helper.ServeRedirectHelper;
import ru.iopump.qa.allure.repo.JpaReportRepository;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * An uploaded built report is stored as one zip file with branding, and it is served like a generated one.
 * The reports folder is not the default one, so the test also covers the URL of the redirect (it is a URL
 * path and not a file path).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:jpa-report-upload-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/jpa-upload-test/reports/",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class JpaReportServiceUploadTest {

    private static final String BASE_URL = "http://localhost:8080/";
    private static final String DIR = "build/jpa-upload-test/reports/";
    private static final String INDEX = "<html><head><title>r</title></head><body>uploaded</body></html>";

    @Autowired
    private JpaReportService service;
    @Autowired
    private JpaReportRepository reports;
    @Autowired
    private HistoryService history;
    @Autowired
    private MockMvc mockMvc;
    @MockitoSpyBean
    private ReportStore store;
    @MockitoSpyBean
    private ServeRedirectHelper redirection;

    @BeforeEach
    void clean() throws IOException {
        history.deleteAll();
        reports.deleteAll();
        FileUtils.deleteDirectory(service.getReportsDir().toFile());
    }

    @Test
    @DisplayName("should store an uploaded report as a zip with branding, and serve it")
    void uploadMakesZip() throws Exception {
        final ReportEntity report = service.uploadReport("upl-path", archive(""), null, BASE_URL);

        assertUploaded(report);
    }

    @Test
    @DisplayName("should store an uploaded report whose files are in a nested allure-report folder")
    void uploadNestedFolder() throws Exception {
        final ReportEntity report = service.uploadReport("upl-nested", archive("allure-report/"), null, BASE_URL);

        assertUploaded(report);
    }

    private void assertUploaded(ReportEntity report) throws Exception {
        final UUID uuid = report.getUuid();
        final Path zip = store.zipPath(uuid);
        assertThat(zip).isRegularFile();
        assertThat(service.getReportsDir().resolve(uuid.toString())).doesNotExist();
        assertThat(service.getReportsDir().resolve(uuid + "_tmp")).doesNotExist();
        try (Stream<Path> files = Files.list(service.getReportsDir())) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly(uuid + ".zip");
        }

        final String index = GoldenSupport.readZipEntry(zip, "index.html");
        assertThat(index).contains("brew-brand.css", "brew-brand.js", "rel=\"icon\"", "uploaded");
        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (String name : List.of("brew-brand.css", "brew-brand.js", "favicon.svg", "ci-executor.json", "data/x.json", "widgets/v.mp4")) {
                assertThat(file.getEntry(name)).as(name).isNotNull();
            }
            assertThat(file.getEntry("widgets/v.mp4").getMethod()).isEqualTo(ZipEntry.STORED);
        }
        assertThat(GoldenSupport.readZipEntry(zip, "ci-executor.json")).contains(BASE_URL + DIR + uuid + "/index.html");
        assertThat(report.getSize()).isEqualTo(store.sizeKB(uuid));
        assertThat(reports.findOneByUuid(uuid).orElseThrow().getSize()).isEqualTo(store.sizeKB(uuid));

        verify(redirection).mapRequestTo(report.getPath(), join(DIR, uuid.toString()));

        final MvcResult served = mockMvc.perform(get("/" + DIR + uuid + "/")).andExpect(status().isOk()).andReturn();
        assertThat(served.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(index);

        // the "latest" URL redirects to the zip content
        mockMvc.perform(get("/reports/" + report.getPath()).servletPath("/reports/" + report.getPath()))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.LOCATION, "/" + DIR + uuid + "/index.html"));
        mockMvc.perform(get("/" + DIR + uuid + "/index.html")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("should redirect the latest URL of a generated report to its zip content")
    void generatedReportRedirect(@TempDir Path work) throws Exception {
        final Path results = work.resolve("results");
        GoldenSupport.writeResult(results, UUID.nameUUIDFromBytes("redirect".getBytes()).toString(),
            "h-1", "passed", null, 1_700_000_000_000L, 1_700_000_000_010L);

        final ReportEntity report = service.generate("gen-path", List.of(results), false, null, BASE_URL);

        verify(redirection).mapRequestTo(report.getPath(), join(DIR, report.getUuid().toString()));
        mockMvc.perform(get("/reports/gen-path").servletPath("/reports/gen-path"))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.LOCATION, "/" + DIR + report.getUuid() + "/index.html"));
        mockMvc.perform(get("/" + DIR + report.getUuid() + "/index.html")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("should reject an archive without index.html and leave nothing on disk")
    void archiveWithoutIndex() throws IOException {
        final byte[] bytes = zip(Map.of("data/x.json", "{}"));

        assertThatThrownBy(() -> service.uploadReport("no-index", new ByteArrayInputStream(bytes), null, BASE_URL))
            .isInstanceOf(IllegalArgumentException.class);

        assertNothingLeft();
    }

    @Test
    @DisplayName("should leave no zip, no tmp file, no folder and no row when the pack fails")
    void packFailure() throws Exception {
        doThrow(new IllegalStateException("pack failed")).when(store).pack(any(), any());

        assertThatThrownBy(() -> service.uploadReport("pack-fails", archive(""), null, BASE_URL))
            .isInstanceOf(IllegalStateException.class);

        assertNothingLeft();
    }

    private void assertNothingLeft() throws IOException {
        try (Stream<Path> files = Files.list(service.getReportsDir())) {
            assertThat(files).isEmpty();
        }
        assertThat(reports.count()).isZero();
    }

    private static String join(String dir, String uuid) {
        return dir.replaceAll("/+$", "") + "/" + uuid;
    }

    private static ByteArrayInputStream archive(String prefix) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            put(zip, prefix + "index.html", INDEX.getBytes(StandardCharsets.UTF_8));
            put(zip, prefix + "data/x.json", "{\"x\":1}".getBytes(StandardCharsets.UTF_8));
            put(zip, prefix + "widgets/v.mp4", new byte[2048]);
        }
        return new ByteArrayInputStream(bytes.toByteArray());
    }

    private static byte[] zip(Map<String, String> entries) throws IOException {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> e : entries.entrySet()) {
                put(zip, e.getKey(), e.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return bytes.toByteArray();
    }

    private static void put(ZipOutputStream zip, String name, byte[] data) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(data);
        zip.closeEntry();
    }
}
