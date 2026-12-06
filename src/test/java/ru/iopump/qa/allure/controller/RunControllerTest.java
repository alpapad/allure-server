package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.RequestBuilder;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import ru.iopump.qa.allure.entity.UserRole;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Status codes of the run API (design 10.2) through the real security chain, with an API token. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-controller-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunControllerTest extends RunApiTestSupport {

    private static final String TOKEN_HEADER = "X-API-Token";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private RunProperties properties;
    @Autowired
    private RunRepository runs;
    @Autowired
    private ru.iopump.qa.allure.service.RunFileStore fileStore;
    @Autowired
    private jakarta.servlet.MultipartConfigElement multipartConfig;

    private String token;
    private long maxFileBytes;
    private int maxOpenRuns;
    private long minFreeBytes;

    @BeforeEach
    void setUp() {
        token = tokenFor(UserRole.USER);
        maxFileBytes = properties.getMaxFileBytes();
        maxOpenRuns = properties.getMaxOpenRuns();
        minFreeBytes = properties.getMinFreeBytes();
    }

    @AfterEach
    void restore() {
        properties.setMaxFileBytes(maxFileBytes);
        properties.setMaxOpenRuns(maxOpenRuns);
        properties.setMinFreeBytes(minFreeBytes);
    }

    private <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B builder) {
        return builder.header(TOKEN_HEADER, token);
    }

    private static String openBody(String externalId) {
        return "{\"path\":[\"proj\",\"main\"],\"externalId\":\"" + externalId + "\"}";
    }

    private MvcResult open(String body, int expected) throws Exception {
        return mockMvc.perform(auth(post("/api/run").contentType(MediaType.APPLICATION_JSON).content(body)))
            .andExpect(status().is(expected)).andReturn();
    }

    private String openRun() throws Exception {
        final MvcResult result = open(openBody(UUID.randomUUID().toString()), 201);
        return mapper.readTree(result.getResponse().getContentAsString()).get("runId").asString();
    }

    private int putStatus(String runId, String name, byte[] body) throws Exception {
        return mockMvc.perform(auth(put("/api/run/{id}/files/{name}", runId, name)
            .contentType(MediaType.APPLICATION_OCTET_STREAM).content(body))).andReturn().getResponse().getStatus();
    }

    @Test
    @DisplayName("should answer 201 with Location for a new run and 200 with the same runId for a join")
    void openAndJoin() throws Exception {
        final String externalId = UUID.randomUUID().toString();

        final MvcResult created = open(openBody(externalId), 201);
        final MvcResult joined = open("{\"path\":[\"proj\",\"main\"],\"externalId\":\"" + externalId
            + "\",\"expectedBatches\":4}", 200);

        final JsonNode createdJson = mapper.readTree(created.getResponse().getContentAsString());
        final JsonNode joinedJson = mapper.readTree(joined.getResponse().getContentAsString());
        assertThat(created.getResponse().getHeader("Location")).isEqualTo("/api/run/" + createdJson.get("runId").asString());
        assertThat(joinedJson.get("runId")).isEqualTo(createdJson.get("runId"));
        assertThat(createdJson.get("status").asString()).isEqualTo("OPEN");
        assertThat(createdJson.get("path").asString()).isEqualTo("proj/main");
        assertThat(createdJson.has("warnings")).as("no warnings: the field is omitted").isFalse();
        assertThat(createdJson.get("latestUrl").asString()).endsWith("/reports/proj/main");
        assertThat(createdJson.path("liveUrl").isNull() || createdJson.path("liveUrl").isMissingNode())
            .as("live is off: no live URL").isTrue();
        assertThat(joinedJson.get("warnings").get(0).asString()).isEqualTo("expectedBatches differs: kept 0");
    }

    @Test
    @DisplayName("should ignore an unknown field in the open body, for example the old idleTimeoutMinutes")
    void unknownFieldIgnored() throws Exception {
        open("{\"path\":[\"proj\"],\"externalId\":\"" + UUID.randomUUID() + "\",\"idleTimeoutMinutes\":30}", 201);
    }

    @Test
    @DisplayName("should answer 400 for a bad open body")
    void openBadRequest() throws Exception {
        open("{\"externalId\":\"x\"}", 400);
        open("{\"path\":[],\"externalId\":\"x\"}", 400);
        open("{\"path\":[\"a\",\" \"],\"externalId\":\"x\"}", 400);
        open("{\"path\":[\"a\"],\"externalId\":\" \"}", 400);
        open("{\"path\":[\"a\"],\"externalId\":\"x\",\"batch\":\"a/b\"}", 400);
        open("{\"path\":[\"a\"],\"externalId\":\"x\",\"expectedBatches\":-1}", 400);
        open("not json", 400);
    }

    @Test
    @DisplayName("should answer 409 for open/join of an aborted run and 429 for a new run over max-open-runs")
    void openConflictAndLimit() throws Exception {
        final String externalId = UUID.randomUUID().toString();
        final String runId = mapper.readTree(open(openBody(externalId), 201).getResponse().getContentAsString())
            .get("runId").asString();
        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk());

        open(openBody(externalId), 409);

        properties.setMaxOpenRuns((int) runs.countByStatusIn(java.util.List.of(
            ru.iopump.qa.allure.entity.RunStatus.OPEN, ru.iopump.qa.allure.entity.RunStatus.COMPLETING)));
        open(openBody(UUID.randomUUID().toString()), 429);
    }

    @Test
    @DisplayName("should answer 200 for a get, 404 for an unknown run and 400 for a bad id")
    void getRun() throws Exception {
        final String runId = openRun();

        mockMvc.perform(auth(get("/api/run/{id}", runId))).andExpect(status().isOk())
            .andExpect(jsonPath("$.runId").value(runId)).andExpect(jsonPath("$.files").value(0));
        mockMvc.perform(auth(get("/api/run/{id}", UUID.randomUUID()))).andExpect(status().isNotFound());
        mockMvc.perform(auth(get("/api/run/not-a-uuid"))).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("should list runs newest first with the filters, give 400 for an unknown status and [] when nothing matches")
    void list() throws Exception {
        final String externalId = "list-" + UUID.randomUUID();
        final String older = mapper.readTree(open(openBody(externalId), 201).getResponse().getContentAsString())
            .get("runId").asString();
        Thread.sleep(5);
        final String newer = mapper.readTree(open("{\"path\":[\"proj\",\"main\"],\"externalId\":\"" + externalId
            + "-b\"}", 201).getResponse().getContentAsString()).get("runId").asString();

        mockMvc.perform(auth(get("/api/run").param("path", "proj/main").param("status", "open")))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].runId").value(newer))
            .andExpect(jsonPath("$[1].runId").value(older));
        mockMvc.perform(auth(get("/api/run").param("externalId", externalId)))
            .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].runId").value(older));
        mockMvc.perform(auth(get("/api/run").param("status", "nonsense"))).andExpect(status().isBadRequest());
        mockMvc.perform(auth(get("/api/run").param("path", "no/such/path"))).andExpect(status().isOk())
            .andExpect(content_json("[]"));
    }

    @Test
    @DisplayName("should answer 201 for a new file, 200 for a replaced one, and count the files of the run")
    void putFile() throws Exception {
        final String runId = openRun();

        assertThat(putStatus(runId, "a-result.json", "{}".getBytes(StandardCharsets.UTF_8))).isEqualTo(201);
        assertThat(putStatus(runId, "a-result.json", "{\"x\":1}".getBytes(StandardCharsets.UTF_8))).isEqualTo(200);
        assertThat(putStatus(runId, "b.txt", new byte[]{1, 2, 3})).isEqualTo(201);

        mockMvc.perform(auth(get("/api/run/{id}", runId))).andExpect(jsonPath("$.files").value(2))
            .andExpect(jsonPath("$.results").value(1));
    }

    @Test
    @DisplayName("should answer 400 for a bad name, also a percent-encoded one, and for a bad batch header")
    void putBadName() throws Exception {
        final String runId = openRun();

        assertThat(putStatus(runId, ".hidden", new byte[]{1})).isEqualTo(400);
        assertThat(putStatus(runId, "executor.json", new byte[]{1})).isEqualTo(400);
        assertThat(putStatus(runId, "ci-executor.json", new byte[]{1})).isEqualTo(400);
        mockMvc.perform(auth(put("/api/run/{id}/files/a.txt", runId).header("X-Allure-Batch", "a b")
            .content(new byte[]{1}))).andExpect(status().isBadRequest());
        for (String encoded : new String[]{"%2e%2e", "%2F", "a%2Fb", "%00", "..%2F..%2Fx"}) {
            assertRefused(auth(put(URI.create("/api/run/" + runId + "/files/" + encoded)).content(new byte[]{1})));
        }
    }

    /** A bad name is refused with a 4xx, or by the firewall of Spring Security before the controller. Never 2xx. */
    private void assertRefused(RequestBuilder builder) throws Exception {
        try {
            final int code = mockMvc.perform(builder).andReturn().getResponse().getStatus();
            assertThat(code).isBetween(400, 499);
        } catch (Exception e) {
            assertThat(e).hasMessageContaining("rejected");
        }
    }

    @Test
    @DisplayName("should answer 404 for an unknown run, 409 for an aborted run and 413 for a file over the limit")
    void putErrors() throws Exception {
        final String runId = openRun();
        assertThat(putStatus(UUID.randomUUID().toString(), "a.txt", new byte[]{1})).isEqualTo(404);

        properties.setMaxFileBytes(5);
        assertThat(putStatus(runId, "big.txt", new byte[6])).isEqualTo(413);
        assertThat(putStatus(runId, "ok.txt", new byte[5])).isEqualTo(201);

        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk());
        assertThat(putStatus(runId, "late.txt", new byte[1])).isEqualTo(409);
    }

    @Test
    @DisplayName("should answer 507 with a generic problem detail when the free space is too low")
    void putDiskFull() throws Exception {
        final String runId = openRun();
        properties.setMinFreeBytes(Long.MAX_VALUE);

        mockMvc.perform(auth(put("/api/run/{id}/files/a.txt", runId).content(new byte[]{1})))
            .andExpect(status().is(507))
            .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("problem+json")))
            .andExpect(jsonPath("$.detail").value("The server has no room for the files"));
    }

    @Test
    @DisplayName("should answer 200 for a multipart push, 400 for no accepted file, 409 and 413")
    void postFiles() throws Exception {
        final String runId = openRun();
        final MockMultipartFile one = new MockMultipartFile("file", "one-result.json", "application/json", "{}".getBytes());
        final MockMultipartFile bad = new MockMultipartFile("file", "bad name", "text/plain", new byte[]{1});

        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId).file(one).file(bad)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1))
            .andExpect(jsonPath("$.rejected[0].name").value("bad name"));
        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId).file(bad))).andExpect(status().isBadRequest());
        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId).file(archive("a-result.json", "{}"))))
            .andExpect(status().isOk()).andExpect(jsonPath("$.accepted").value(1));

        properties.setMaxFileBytes(1);
        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId)
            .file(new MockMultipartFile("file", "big.txt", "text/plain", new byte[10]))))
            .andExpect(status().isBadRequest());
        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId).file(archive("big.txt", "xxxxxxxxxx"))))
            .andExpect(status().isPayloadTooLarge());

        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk());
        mockMvc.perform(auth(multipart("/api/run/{id}/files", runId).file(one))).andExpect(status().isConflict());
    }

    private static MockMultipartFile archive(String name, String content) throws Exception {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry(name));
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return new MockMultipartFile("archive", "r.zip", "application/zip", bytes.toByteArray());
    }

    @Test
    @DisplayName("should answer 200 for an abort, 200 again, and 404 for an unknown run")
    void abort() throws Exception {
        final String runId = openRun();
        putStatus(runId, "a.txt", new byte[]{1});

        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ABORTED"));
        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("ABORTED"));
        mockMvc.perform(auth(post("/api/run/{id}/abort", UUID.randomUUID()))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("should store the exact bytes of a PUT with the type application/x-www-form-urlencoded")
    void putWithFormContentType() throws Exception {
        final String runId = openRun();
        final byte[] body = "a=1&b=%C3%A4 and more".getBytes(StandardCharsets.UTF_8);

        mockMvc.perform(auth(put("/api/run/{id}/files/{name}", runId, "form.txt")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body)))
            .andExpect(status().isCreated());

        try (var in = fileStore.find(UUID.fromString(runId), "form.txt").orElseThrow().open()) {
            assertThat(in.readAllBytes()).isEqualTo(body);
        }
    }

    @Test
    @DisplayName("should answer 415 for a POST /api/run with text/plain")
    void unsupportedMediaType() throws Exception {
        mockMvc.perform(auth(post("/api/run").contentType(MediaType.TEXT_PLAIN).content("x")))
            .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @DisplayName("should answer 404 for an unknown path under /api/run and 405 for a wrong method")
    void notFoundAndMethodNotAllowed() throws Exception {
        mockMvc.perform(auth(get("/api/run/{id}/nothing/here", UUID.randomUUID())))
            .andExpect(status().isNotFound());
        mockMvc.perform(auth(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .delete("/api/run/{id}", UUID.randomUUID())))
            .andExpect(status().isMethodNotAllowed());
        mockMvc.perform(auth(get("/api/run/{id}/abort", UUID.randomUUID())))
            .andExpect(status().isMethodNotAllowed());
    }

    @Test
    @DisplayName("should use the absolute allure.run.tmp-dir as the multipart location")
    void multipartLocation() {
        assertThat(multipartConfig.getLocation()).isEqualTo(properties.getTmpDir().toAbsolutePath().normalize().toString());
        assertThat(java.nio.file.Path.of(multipartConfig.getLocation())).isAbsolute();
    }

    private static org.springframework.test.web.servlet.ResultMatcher content_json(String json) {
        return org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().json(json);
    }
}
