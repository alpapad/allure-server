package ru.iopump.qa.allure.service;

import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import org.apache.commons.io.FileUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Serves the report content and the archive download from a zip file. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:report-serving-test-db;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=false",
    "spring.jpa.hibernate.ddl-auto=create-drop",
    "allure.reports.dir=build/report-serving-test/reports/",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class ReportServingIntegrationTest {

    private static final String INDEX = "<html><body>index</body></html>";
    private static final byte[] VIDEO = new byte[4096];
    private static final String BIG = "repeated text line\n".repeat(2000);

    static {
        for (int i = 0; i < VIDEO.length; i++) {
            VIDEO[i] = (byte) (i % 251);
        }
    }

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private AllureProperties cfg;
    @Autowired
    private ReportStore store;
    @Autowired
    private JpaReportRepository repository;

    private UUID uuid;
    private String base;

    @BeforeEach
    void seed() throws IOException {
        uuid = UUID.randomUUID();
        base = "/" + cfg.reports().dir() + uuid;
        try (ZipReportOutput out = new ZipReportOutput(store.zipPath(uuid), DuplicatePolicy.KEEP_FIRST)) {
            out.put("index.html", INDEX.getBytes(StandardCharsets.UTF_8));
            out.put("data/a.json", "{\"a\":1}".getBytes(StandardCharsets.UTF_8));
            out.put("my file.txt", "with space".getBytes(StandardCharsets.UTF_8));
            out.put("ü.txt", "umlaut".getBytes(StandardCharsets.UTF_8));
            out.put("widgets/v.mp4", VIDEO);
            out.put("data/big.txt", BIG.getBytes(StandardCharsets.UTF_8));
            out.put("img/x.svg", "<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8));
            out.commit();
        }
    }

    @AfterEach
    void clean() throws IOException {
        store.delete(uuid);
        repository.deleteAll();
    }

    @Test
    @DisplayName("should answer 206 with the right bytes for a Range request on a STORED video")
    void rangeOnStoredEntry() throws Exception {
        final MvcResult result = mockMvc.perform(get(base + "/widgets/v.mp4").header(HttpHeaders.RANGE, "bytes=100-199"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 100-199/4096"))
            .andReturn();
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(Arrays.copyOfRange(VIDEO, 100, 200));

        final MvcResult tail = mockMvc.perform(get(base + "/widgets/v.mp4").header(HttpHeaders.RANGE, "bytes=4000-"))
            .andExpect(status().isPartialContent())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 4000-4095/4096"))
            .andReturn();
        assertThat(tail.getResponse().getContentAsByteArray()).isEqualTo(Arrays.copyOfRange(VIDEO, 4000, 4096));
        assertThat(tail.getResponse().getContentType()).isEqualTo("video/mp4");
    }

    @Test
    @DisplayName("should answer 416 for a range that cannot be satisfied")
    void rangeNotSatisfiable() throws Exception {
        mockMvc.perform(get(base + "/widgets/v.mp4").header(HttpHeaders.RANGE, "bytes=5000-6000"))
            .andExpect(status().isRequestedRangeNotSatisfiable())
            .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */4096"));
    }

    @Test
    @DisplayName("should answer a multipart response for two ranges")
    void multipleRanges() throws Exception {
        final MvcResult result = mockMvc.perform(get(base + "/widgets/v.mp4").header(HttpHeaders.RANGE, "bytes=0-9,20-29"))
            .andExpect(status().isPartialContent())
            .andReturn();
        assertThat(result.getResponse().getContentType()).startsWith("multipart/byteranges");
    }

    @Test
    @DisplayName("should answer a Range request on a DEFLATED entry with the right bytes")
    void rangeOnDeflatedEntry() throws Exception {
        final byte[] all = BIG.getBytes(StandardCharsets.UTF_8);
        final MvcResult result = mockMvc.perform(get(base + "/data/big.txt").header(HttpHeaders.RANGE, "bytes=1000-1999"))
            .andExpect(status().isPartialContent())
            .andReturn();
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(Arrays.copyOfRange(all, 1000, 2000));
    }

    @Test
    @DisplayName("should serve index.html for the folder URL and for the index URL, byte for byte")
    void servesIndex() throws Exception {
        for (String url : new String[]{base + "/", base + "/index.html"}) {
            final MvcResult result = mockMvc.perform(get(url)).andExpect(status().isOk()).andReturn();
            assertThat(result.getResponse().getContentType()).startsWith("text/html");
            assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo(INDEX);
        }
    }

    @Test
    @DisplayName("should redirect a report URL without the trailing slash and keep the query")
    void redirectWithoutTrailingSlash() throws Exception {
        mockMvc.perform(get(base))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.LOCATION, base + "/"));
        mockMvc.perform(get(base).queryParam("a", "1").queryParam("b", "x y"))
            .andExpect(status().is3xxRedirection())
            .andExpect(header().string(HttpHeaders.LOCATION, base + "/?a=1&b=x%20y"));
    }

    @Test
    @DisplayName("should set the content types")
    void contentTypes() throws Exception {
        assertThat(contentType(base + "/data/a.json")).startsWith("application/json");
        assertThat(contentType(base + "/img/x.svg")).startsWith("image/svg+xml");
        assertThat(contentType(base + "/widgets/v.mp4")).startsWith("video/mp4");
        assertThat(contentType(base + "/my%20file.txt")).startsWith("text/plain");
    }

    private String contentType(String url) throws Exception {
        return mockMvc.perform(get(URI.create(url))).andExpect(status().isOk()).andReturn().getResponse().getContentType();
    }

    @Test
    @DisplayName("should support ETag, Last-Modified, conditional requests and HEAD")
    void conditionalRequests() throws Exception {
        final MvcResult first = mockMvc.perform(get(base + "/data/a.json")).andExpect(status().isOk()).andReturn();
        final String etag = first.getResponse().getHeader(HttpHeaders.ETAG);
        final String lastModified = first.getResponse().getHeader(HttpHeaders.LAST_MODIFIED);
        assertThat(etag).startsWith("\"").endsWith("\"");
        assertThat(lastModified).isNotBlank();

        mockMvc.perform(get(base + "/data/a.json").header(HttpHeaders.IF_NONE_MATCH, etag))
            .andExpect(status().isNotModified());
        mockMvc.perform(get(base + "/data/a.json").header(HttpHeaders.IF_MODIFIED_SINCE, lastModified))
            .andExpect(status().isNotModified());

        final MvcResult headResult = mockMvc.perform(head(base + "/data/a.json")).andExpect(status().isOk()).andReturn();
        assertThat(headResult.getResponse().getHeader(HttpHeaders.CONTENT_LENGTH)).isEqualTo("7");
        assertThat(headResult.getResponse().getContentAsByteArray()).isEmpty();
    }

    @Test
    @DisplayName("should resolve percent-encoded names and an upper-case uuid")
    void encodedNamesAndUpperCase() throws Exception {
        mockMvc.perform(get(URI.create(base + "/my%20file.txt"))).andExpect(status().isOk());
        final MvcResult umlaut = mockMvc.perform(get(URI.create(base + "/%C3%BC.txt"))).andExpect(status().isOk()).andReturn();
        assertThat(umlaut.getResponse().getContentAsString(StandardCharsets.UTF_8)).isEqualTo("umlaut");

        final String upper = "/" + cfg.reports().dir() + uuid.toString().toUpperCase() + "/index.html";
        mockMvc.perform(get(URI.create(upper))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("should answer 404 for unknown reports, entries and bad names")
    void notFound() throws Exception {
        final String prefix = "/" + cfg.reports().dir();
        for (String url : new String[]{
            prefix + UUID.randomUUID() + "/index.html",
            base + "/missing.txt",
            base + "/data/",
            prefix + "not-a-uuid/index.html"}) {
            mockMvc.perform(get(URI.create(url))).andExpect(status().isNotFound());
        }
        // names that the servlet container or the handler refuse: never 200
        for (String url : new String[]{
            base + "/%2e%2e/%2e%2e/etc/passwd",
            base + "/..%5Cx",
            base + "/a%00b"}) {
            assertThat(mockMvc.perform(get(URI.create(url))).andReturn().getResponse().getStatus())
                .as(url).isBetween(400, 499);
        }
    }

    @Test
    @DisplayName("should not serve a folder that has no zip")
    void folderIsNotServed() throws Exception {
        final UUID folderOnly = UUID.randomUUID();
        final Path folder = store.zipPath(folderOnly).getParent().resolve(folderOnly.toString());
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("index.html"), "folder");
        try {
            mockMvc.perform(get("/" + cfg.reports().dir() + folderOnly + "/index.html")).andExpect(status().isNotFound());
        } finally {
            FileUtils.deleteDirectory(folder.toFile());
        }
    }

    @Test
    @DisplayName("should answer 404 after the report is deleted, also when a read happened before")
    void deletedReportIsNotFound() throws Exception {
        mockMvc.perform(get(base + "/widgets/v.mp4")).andExpect(status().isOk());

        store.delete(uuid);

        assertThat(store.zipPath(uuid)).doesNotExist();
        mockMvc.perform(get(base + "/widgets/v.mp4")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("should download the zip file of a report")
    void archiveDownload() throws Exception {
        repository.saveAndFlush(ReportEntity.builder().uuid(uuid).path("p").url("http://x/").active(true)
            .createdDateTime(LocalDateTime.now()).build());

        final MvcResult result = mockMvc.perform(get("/api/report/" + uuid + "/archive"))
            .andExpect(status().isOk())
            .andExpect(header().exists(HttpHeaders.LAST_MODIFIED))
            .andReturn();
        assertThat(result.getResponse().getContentType()).isEqualTo("application/zip");
        assertThat(result.getResponse().getContentAsByteArray()).isEqualTo(Files.readAllBytes(store.zipPath(uuid)));

        mockMvc.perform(get("/api/report/" + UUID.randomUUID() + "/archive")).andExpect(status().isNotFound());
    }
}
