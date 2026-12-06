package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import ru.iopump.qa.allure.entity.UserRole;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The endpoints {@code batches/{b}/done} and {@code complete} through the real security chain. */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-completion-api-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "allure.reports.dir=build/run-completion-api-test/reports/",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunCompletionApiTest extends RunApiTestSupport {

    private static final String TOKEN_HEADER = "X-API-Token";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;

    private String token;

    @BeforeEach
    void setUp() {
        token = tokenFor(UserRole.USER);
    }

    private <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B builder) {
        return builder.header(TOKEN_HEADER, token);
    }

    private String openRun(int expectedBatches) throws Exception {
        final MvcResult result = mockMvc.perform(auth(post("/api/run").contentType(MediaType.APPLICATION_JSON)
            .content("{\"path\":[\"api\",\"complete\"],\"externalId\":\"" + UUID.randomUUID()
                + "\",\"expectedBatches\":" + expectedBatches + "}"))).andExpect(status().isCreated()).andReturn();
        return mapper.readTree(result.getResponse().getContentAsString()).get("runId").asString();
    }

    private void pushResult(String runId, String batch) throws Exception {
        final String uuid = UUID.randomUUID().toString();
        final String json = "{\"uuid\":\"" + uuid + "\",\"historyId\":\"h-" + uuid + "\",\"fullName\":\"t\",\"name\":\"t\","
            + "\"status\":\"passed\",\"stage\":\"finished\",\"start\":1700000000000,\"stop\":1700000000010}";
        mockMvc.perform(auth(put("/api/run/{id}/files/{name}", runId, uuid + "-result.json")
            .header("X-Allure-Batch", batch).contentType(MediaType.APPLICATION_OCTET_STREAM)
            .content(json.getBytes(StandardCharsets.UTF_8)))).andExpect(status().is2xxSuccessful());
    }

    @Test
    @DisplayName("should answer batch done with 200 and the count, 404 for an unknown run, 400 for a bad batch id, 409 for an aborted run")
    void batchDone() throws Exception {
        final String runId = openRun(3);
        pushResult(runId, "b1");

        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", runId, "b1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.doneBatches").value(1)).andExpect(jsonPath("$.status").value("OPEN"));
        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", runId, "b1"))).andExpect(status().isOk())
            .andExpect(jsonPath("$.doneBatches").value(1));
        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", UUID.randomUUID(), "b1")))
            .andExpect(status().isNotFound());
        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", runId, "bad id")))
            .andExpect(status().isBadRequest());
        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk());
        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", runId, "b1"))).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("should complete with a wait: 200 with the report URL, 200 again for a second call, and a new push re-opens the run")
    void completeWithWait() throws Exception {
        final String runId = openRun(0);
        pushResult(runId, "b1");

        mockMvc.perform(auth(post("/api/run/{id}/complete", runId).param("waitSeconds", "60")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"))
            .andExpect(jsonPath("$.reportCount").value(1)).andExpect(jsonPath("$.reportUrl").isNotEmpty());
        mockMvc.perform(auth(post("/api/run/{id}/complete", runId))).andExpect(status().isOk())
            .andExpect(jsonPath("$.reportCount").value(1));
        pushResult(runId, "b1");
        mockMvc.perform(auth(get("/api/run/{id}", runId))).andExpect(jsonPath("$.status").value("OPEN"));
        mockMvc.perform(auth(post("/api/run/{id}/complete", runId).param("waitSeconds", "60")))
            .andExpect(status().isOk()).andExpect(jsonPath("$.reportCount").value(2));
    }

    @Test
    @DisplayName("should answer 202 or 200 for complete without a wait")
    void completeWithoutWait() throws Exception {
        final String runId = openRun(0);
        pushResult(runId, "b1");

        final int code = mockMvc.perform(auth(post("/api/run/{id}/complete", runId))).andReturn().getResponse()
            .getStatus();

        assertThat(code).isIn(200, 202);
    }

    @Test
    @DisplayName("should answer 500 with a generic text and no path when a waited completion fails, and 400 for a bad waitSeconds")
    void completeFailedAndBadWait() throws Exception {
        final String runId = openRun(0);

        final MvcResult failed = mockMvc.perform(auth(post("/api/run/{id}/complete", runId).param("waitSeconds", "30")))
            .andExpect(status().isInternalServerError()).andReturn();
        final JsonNode problem = mapper.readTree(failed.getResponse().getContentAsString());
        assertThat(problem.get("detail").asString()).isEqualTo("the final report failed");
        assertThat(failed.getResponse().getContentAsString()).doesNotContain(ROOT.toString());
        mockMvc.perform(auth(get("/api/run/{id}", runId))).andExpect(jsonPath("$.status").value("FAILED"));

        mockMvc.perform(auth(post("/api/run/{id}/complete", runId).param("waitSeconds", "-1")))
            .andExpect(status().isBadRequest());
        mockMvc.perform(auth(post("/api/run/{id}/complete", runId).param("waitSeconds", "abc")))
            .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("should answer 404 for an unknown run and 409 for an aborted run on complete")
    void completeNotFoundAndAborted() throws Exception {
        final String runId = openRun(0);
        mockMvc.perform(auth(post("/api/run/{id}/abort", runId))).andExpect(status().isOk());

        mockMvc.perform(auth(post("/api/run/{id}/complete", UUID.randomUUID()))).andExpect(status().isNotFound());
        mockMvc.perform(auth(post("/api/run/{id}/complete", runId))).andExpect(status().isConflict());
    }

    @Test
    @DisplayName("should complete by the count of done batches")
    void completeByCount() throws Exception {
        final String runId = openRun(1);
        pushResult(runId, "only");

        mockMvc.perform(auth(post("/api/run/{id}/batches/{b}/done", runId, "only"))).andExpect(status().isOk());

        for (int i = 0; i < 120; i++) {
            final String status = mapper.readTree(mockMvc.perform(auth(get("/api/run/{id}", runId))).andReturn()
                .getResponse().getContentAsString()).get("status").asString();
            if ("COMPLETED".equals(status)) {
                return;
            }
            Thread.sleep(250);
        }
        throw new AssertionError("the run did not complete by the batch count");
    }
}
