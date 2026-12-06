package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import ru.iopump.qa.allure.entity.UserRole;
import ru.iopump.qa.allure.service.JpaReportService;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Four waiting {@code complete?waitSeconds=} calls must not use up a small connection pool: a normal read of a
 * run still answers at once.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-completion-pool-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.datasource.hikari.maximum-pool-size=2",
    "spring.datasource.hikari.connection-timeout=5000",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "allure.reports.dir=build/run-completion-pool-test/reports/",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunCompletionPoolTest extends RunApiTestSupport {

    private static final String TOKEN_HEADER = "X-API-Token";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @MockitoSpyBean
    private JpaReportService reportService;

    private <B extends AbstractMockHttpServletRequestBuilder<B>> B auth(B builder, String token) {
        return builder.header(TOKEN_HEADER, token);
    }

    @Test
    @DisplayName("should answer a normal GET at once while 4 complete calls wait and the pool has 2 connections")
    void waitingCompleteCallsDoNotBlockReads() throws Exception {
        final String token = tokenFor(UserRole.USER);
        final MvcResult opened = mockMvc.perform(auth(post("/api/run").contentType(MediaType.APPLICATION_JSON)
            .content("{\"path\":[\"api\",\"pool\"],\"externalId\":\"" + UUID.randomUUID() + "\"}"), token))
            .andExpect(status().isCreated()).andReturn();
        final String runId = mapper.readTree(opened.getResponse().getContentAsString()).get("runId").asString();
        final String uuid = UUID.randomUUID().toString();
        final String json = "{\"uuid\":\"" + uuid + "\",\"historyId\":\"h\",\"fullName\":\"t\",\"name\":\"t\","
            + "\"status\":\"passed\",\"stage\":\"finished\",\"start\":1700000000000,\"stop\":1700000000010}";
        mockMvc.perform(auth(put("/api/run/{id}/files/{name}", runId, uuid + "-result.json")
            .contentType(MediaType.APPLICATION_OCTET_STREAM).content(json.getBytes(StandardCharsets.UTF_8)), token))
            .andExpect(status().is2xxSuccessful());
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        doAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(reportService).generate(anyString(), anyList(), anyBoolean(), any(), any(), any());

        final ExecutorService callers = Executors.newFixedThreadPool(4);
        try {
            final List<Future<Integer>> waiting = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                waiting.add(callers.submit(() -> mockMvc.perform(auth(post("/api/run/{id}/complete", runId)
                    .param("waitSeconds", "60"), token)).andReturn().getResponse().getStatus()));
                // The token check of a request needs two connections one after the other (the stamp of the last
                // use has its own transaction). Start the calls one by one so that this test checks the wait only.
                Thread.sleep(300);
            }
            assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(1000);

            final long start = System.nanoTime();
            mockMvc.perform(auth(get("/api/run/{id}", runId), token)).andExpect(status().isOk());
            final Duration took = Duration.ofNanos(System.nanoTime() - start);

            assertThat(took).isLessThan(Duration.ofSeconds(3));
            release.countDown();
            for (Future<Integer> call : waiting) {
                assertThat(call.get(60, TimeUnit.SECONDS)).isEqualTo(200);
            }
        } finally {
            release.countDown();
            callers.shutdownNow();
        }
    }
}
