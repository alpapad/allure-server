package ru.iopump.qa.allure.controller;

import io.qameta.allure.golden.GoldenSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.helper.LiveReportGenerator;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.TestHistoryRepository;
import ru.iopump.qa.allure.service.LiveRenderPolicy;
import ru.iopump.qa.allure.service.LiveViewerRegistry;
import ru.iopump.qa.allure.service.RunTestClockConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The live render with the real generator, the policy with the database, and the HTTP surface of the live run
 * (entry, version.json, version content). The clock is a {@link ru.iopump.qa.allure.service.MutableClock}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(RunTestClockConfiguration.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:live-publish-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "app.security.require-api-auth=false",
    "basic.auth.enable=false",
    "allure.reports.dir=build/live-publish-test/reports/",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "allure.run.live.keep-warm-interval-seconds=1000000",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class LiveRenderPublishTest extends LiveRenderTestBase {

    @MockitoSpyBean
    private LiveReportGenerator generator;
    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private LiveViewerRegistry viewers;
    @Autowired
    private ReportBuildRepository builds;
    @Autowired
    private TestHistoryRepository tests;
    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        reset(generator);
        cleanDatabase();
        properties.getLive().setKeepWarm(false);
    }

    private RunEntity runWithResults(int results) {
        final RunEntity run = openLive();
        for (int i = 0; i < results; i++) {
            pushResult(run.getId());
        }
        clock.advance(Duration.ofSeconds(10));
        return run;
    }

    private RunEntity row(UUID id) {
        return runs.findById(id).orElseThrow();
    }

    private void renderAndWait(UUID id) {
        live.signal(id);
        waitUntilIdle(id);
    }

    ///// AC 1 /////

    @Test
    @DisplayName("should make no render for pushes that nobody looks at, and one render after one look (AC 1)")
    void noLookNoRender() {
        final RunEntity run = runWithResults(2);
        for (int i = 0; i < 5; i++) {
            pushResult(run.getId());
            clock.advance(Duration.ofSeconds(60));
        }
        verify(generator, never()).generate(any(), anyList(), anyMap(), any());
        assertThat(row(run.getId()).getLiveVersion()).isZero();

        renderAndWait(run.getId());

        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());
        assertThat(row(run.getId()).getLiveVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("should keep warm only with the flag on, only inside the window, and never render a clean run")
    void keepWarm() {
        final RunEntity run = runWithResults(1);
        live.keepWarm();
        verify(generator, never()).generate(any(), anyList(), anyMap(), any());

        // The flag is off: a look 4 minutes ago does nothing.
        viewers.touch(run.getId(), clock.instant().minus(Duration.ofMinutes(4)));
        live.keepWarm();
        verify(generator, never()).generate(any(), anyList(), anyMap(), any());
        assertThat(row(run.getId()).getLiveVersion()).isZero();

        properties.getLive().setKeepWarm(true);
        viewers.forget(run.getId());
        viewers.touch(run.getId(), clock.instant().minus(Duration.ofMinutes(6)));
        live.keepWarm();
        verify(generator, never()).generate(any(), anyList(), anyMap(), any());

        viewers.touch(run.getId(), clock.instant().minus(Duration.ofMinutes(4)));
        viewers.forget(run.getId());
        viewers.touch(run.getId(), clock.instant().minus(Duration.ofMinutes(4)));
        live.keepWarm();
        waitUntilIdle(run.getId());
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());
        assertThat(row(run.getId()).getLiveVersion()).isEqualTo(1);

        // The run is clean now: keep-warm renders nothing, also with a fresh look.
        clock.advance(Duration.ofSeconds(100));
        viewers.touch(run.getId(), clock.instant());
        live.keepWarm();
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());
    }

    ///// PUBLISH /////

    @Test
    @DisplayName("should publish versions with the real generator, keep the newest two, not touch updated_at and write no history")
    void publish() throws Exception {
        final RunEntity run = runWithResults(3);
        final UUID id = run.getId();
        final var updatedAt = row(id).getUpdatedAt();
        final long trendRows = builds.count();
        final long testRows = tests.count();

        renderAndWait(id);

        RunEntity r = row(id);
        assertThat(r.getLiveVersion()).isEqualTo(1);
        assertThat(r.getLiveResults()).isEqualTo(3);
        assertThat(r.getLiveRenderMs()).isPositive();
        assertThat(r.getLiveRenderedAt()).isNotNull();
        assertThat(r.getLiveViewedAt()).isNotNull();
        assertThat(r.getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(versions.zipPath(id, 1)).isRegularFile();
        assertThat(GoldenSupport.readZipEntry(versions.zipPath(id, 1), "index.html")).contains("<html");
        assertThat(GoldenSupport.readZipEntry(versions.zipPath(id, 1), "widgets/executors.json")).contains("(live)")
            .contains("/allure/runs/" + id + "/v1/");
        assertThat(tmpFoldersOf(id)).isEmpty();

        // No new file: the run is clean and a look renders nothing.
        clock.advance(Duration.ofSeconds(100));
        renderAndWait(id);
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());

        pushResult(id);
        clock.advance(Duration.ofSeconds(31));
        renderAndWait(id);
        assertThat(row(id).getLiveVersion()).isEqualTo(2);
        assertThat(row(id).getLiveResults()).isEqualTo(4);

        pushResult(id);
        // v1 is deleted when it is not among the newest two and it is older than keep-minutes (15).
        clock.advance(Duration.ofMinutes(16));
        renderAndWait(id);

        assertThat(row(id).getLiveVersion()).isEqualTo(3);
        assertThat(versions.zipPath(id, 1)).doesNotExist();
        assertThat(versions.zipPath(id, 2)).isRegularFile();
        assertThat(versions.zipPath(id, 3)).isRegularFile();
        assertThat(builds.count()).isEqualTo(trendRows);
        assertThat(tests.count()).isEqualTo(testRows);
        assertThat(jdbc.queryForObject("select count(*) from report_entity", Long.class)).isZero();
    }

    @Test
    @DisplayName("should keep the old version after a failed render, and count the failure for the interval")
    void failedRender() throws IOException {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);
        assertThat(row(id).getLiveVersion()).isEqualTo(1);

        pushResult(id);
        clock.advance(Duration.ofSeconds(31));
        doThrow(new IllegalStateException("boom")).when(generator).generate(any(), anyList(), anyMap(), any());
        final var failedAt = clock.instant();
        renderAndWait(id);

        final RunEntity failed = row(id);
        assertThat(failed.getLiveVersion()).isEqualTo(1);
        assertThat(failed.getLiveAttemptedAt()).isEqualTo(failedAt);
        assertThat(failed.getLiveRenderedAt()).as("the publish time stays").isBefore(failedAt);
        assertThat(versions.highestNumber(id)).isEqualTo(1);
        assertThat(tmpFoldersOf(id)).isEmpty();

        // The interval holds: a look 10 seconds later starts nothing.
        clock.advance(Duration.ofSeconds(10));
        pushResult(id);
        live.signal(id);
        verify(generator, times(2)).generate(any(), anyList(), anyMap(), any());
    }

    @Test
    @DisplayName("should retry a failed first render after the interval, and publish version 1")
    void failedFirstRenderIsRetried() {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        doThrow(new IllegalStateException("boom")).when(generator).generate(any(), anyList(), anyMap(), any());
        renderAndWait(id);

        assertThat(row(id).getLiveVersion()).isZero();
        assertThat(row(id).getLiveRenderedAt()).isNull();
        assertThat(row(id).getLiveAttemptedAt()).isNotNull();

        clock.advance(Duration.ofSeconds(10));
        live.signal(id);
        waitUntilIdle(id);
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());

        reset(generator);
        clock.advance(Duration.ofSeconds(31));
        renderAndWait(id);
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());
        assertThat(row(id).getLiveVersion()).isEqualTo(1);
        assertThat(versions.zipPath(id, 1)).isRegularFile();
    }

    @Test
    @DisplayName("should not start a render when the fresh run is inside the interval (the policy is checked again)")
    void policyCheckedAgainInRender() {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);
        pushResult(id);
        // A stale read says the run may render. The fresh run is inside the interval.
        final RunEntity stale = row(id);
        clock.advance(Duration.ofSeconds(5));
        assertThat(LiveRenderPolicy.shouldRender(stale, clock.instant(), clock.instant(), Duration.ofSeconds(120),
            properties.getLive())).isFalse();
        live.signal(id);
        waitUntilIdle(id);
        verify(generator, times(1)).generate(any(), anyList(), anyMap(), any());
    }

    @Test
    @DisplayName("should delete the live zips after the run is COMPLETED, and send the entry to the final report")
    void liveZipsDeletedAfterCompletion() throws Exception {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);
        assertThat(versions.zipPath(id, 1)).isRegularFile();

        service.complete(id);
        completion.awaitCompletion(id, 60);

        assertThat(row(id).getStatus()).isEqualTo(RunStatus.COMPLETED);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(versions.liveDir(id)).doesNotExist());
        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location",
                "/build/live-publish-test/reports/" + row(id).getReportUuid() + "/"));
    }

    @Test
    @DisplayName("should redirect a live version without the trailing slash and keep the query")
    void versionRedirect() throws Exception {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);

        mockMvc.perform(get("/allure/runs/{id}/v1?x=1", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/allure/runs/" + id + "/v1/?x=1"));
    }

    ///// HTTP /////

    @Test
    @DisplayName("should answer 404 without a signal for a bad id, an unknown run, a run without live and a dead run")
    void notFoundCases() throws Exception {
        final UUID unknown = UUID.randomUUID();
        mockMvc.perform(get("/allure/runs/{id}/", unknown)).andExpect(status().isNotFound());
        mockMvc.perform(get("/allure/runs/{id}/version.json", unknown)).andExpect(status().isNotFound());
        mockMvc.perform(get("/allure/runs/not-a-uuid/")).andExpect(status().isNotFound());
        assertThat(viewers.lastLook(unknown)).isEmpty();

        final RunEntity plain = open(false);
        pushResult(plain.getId());
        mockMvc.perform(get("/allure/runs/{id}/", plain.getId())).andExpect(status().isNotFound());
        mockMvc.perform(get("/allure/runs/{id}/version.json", plain.getId())).andExpect(status().isNotFound());
        assertThat(viewers.lastLook(plain.getId())).isEmpty();

        final RunEntity dead = runWithResults(1);
        service.abort(dead.getId());
        mockMvc.perform(get("/allure/runs/{id}/", dead.getId())).andExpect(status().isNotFound());
        mockMvc.perform(get("/allure/runs/{id}/version.json", dead.getId())).andExpect(status().isNotFound());
        assertThat(viewers.lastLook(dead.getId())).isEmpty();
        verify(generator, never()).generate(any(), anyList(), anyMap(), any());
    }

    @Test
    @DisplayName("should show the rendering page before the first render, redirect without a slash, and answer version.json with no-store")
    void renderingPageAndVersionJson() throws Exception {
        final RunEntity run = openLive();
        final UUID id = run.getId();

        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isOk())
            .andExpect(header().string("Refresh", "3"))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andExpect(header().string("Content-Type", "text/html;charset=UTF-8"));
        final String page = mockMvc.perform(get("/allure/runs/{id}/", id)).andReturn().getResponse()
            .getContentAsString();
        assertThat(page).contains("Rendering, 0 results so far").contains("http-equiv=\"refresh\"");

        mockMvc.perform(get("/allure/runs/{id}", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/allure/runs/" + id + "/"));

        final MvcResult result = mockMvc.perform(get("/allure/runs/{id}/version.json", id))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        final JsonNode json = mapper.readTree(result.getResponse().getContentAsString());
        assertThat(json.get("status").asString()).isEqualTo("OPEN");
        assertThat(json.get("version").asInt()).isZero();
        assertThat(json.get("resultsNow").asLong()).isZero();
        assertThat(json.get("rendering").asBoolean()).isFalse();
        assertThat(json.get("resultsInVersion").asLong()).isZero();
        assertThat(json.has("renderedAt")).isTrue();
        assertThat(json.get("reportUrl").isNull()).isTrue();
    }

    @Test
    @DisplayName("should redirect to the version, serve its files with ETag, cache header and Range, and refuse bad paths")
    void versionContent() throws Exception {
        final RunEntity run = runWithResults(2);
        final UUID id = run.getId();
        renderAndWait(id);

        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/allure/runs/" + id + "/v1/"))
            .andExpect(header().string("Cache-Control", "no-store"));
        final MvcResult json = mockMvc.perform(get("/allure/runs/{id}/version.json", id))
            .andExpect(status().isOk()).andReturn();
        final JsonNode node = mapper.readTree(json.getResponse().getContentAsString());
        assertThat(node.get("version").asInt()).isEqualTo(1);
        assertThat(node.get("resultsInVersion").asLong()).isEqualTo(2);
        assertThat(node.get("resultsNow").asLong()).isEqualTo(2);

        final MvcResult index = mockMvc.perform(get("/allure/runs/{id}/v1/", id))
            .andExpect(status().isOk())
            .andExpect(header().string("Cache-Control", "max-age=3600, private"))
            .andExpect(header().exists("ETag")).andReturn();
        final String indexBody = index.getResponse().getContentAsString();
        assertThat(indexBody).contains("<html");
        assertThat(mockMvc.perform(get("/allure/runs/{id}/v1/index.html", id)).andReturn().getResponse()
            .getContentAsString()).isEqualTo(indexBody);

        final MvcResult range = mockMvc.perform(get("/allure/runs/{id}/v1/index.html", id)
            .header("Range", "bytes=0-9")).andExpect(status().isPartialContent()).andReturn();
        assertThat(range.getResponse().getContentAsByteArray()).hasSize(10);
        assertThat(range.getResponse().getContentAsString()).isEqualTo(indexBody.substring(0, 10));

        for (String bad : new String[]{"v1/../v1/index.html", "v1/%2e%2e/index.html", "v1/a%5cb", "v1/a%00b",
            "v0000000000/index.html", "v-1/index.html", "v5/index.html", "v0/index.html", "v1/missing.json"}) {
            final int code = mockMvc.perform(get("/allure/runs/" + id + "/" + bad)).andReturn().getResponse()
                .getStatus();
            assertThat(code).as(bad).isBetween(400, 404);
            assertThat(code).as(bad).isNotEqualTo(200);
        }
    }

    @Test
    @DisplayName("should give the previous version when the file of the pointer is lost")
    void lostFile() throws Exception {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);
        pushResult(id);
        clock.advance(Duration.ofSeconds(31));
        renderAndWait(id);
        assertThat(row(id).getLiveVersion()).isEqualTo(2);

        Files.delete(versions.zipPath(id, 2));

        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/allure/runs/" + id + "/v1/"));
        final JsonNode node = mapper.readTree(mockMvc.perform(get("/allure/runs/{id}/version.json", id)).andReturn()
            .getResponse().getContentAsString());
        assertThat(node.get("version").asInt()).isEqualTo(1);
        mockMvc.perform(get("/allure/runs/{id}/v2/index.html", id)).andExpect(status().isNotFound());

        // A lost file never gives a reused number: the next version is above the pointer.
        pushResult(id);
        clock.advance(Duration.ofSeconds(31));
        renderAndWait(id);
        assertThat(row(id).getLiveVersion()).isEqualTo(3);
    }

    @Test
    @DisplayName("should send a COMPLETED run to its final report, and go back to live versions when it is re-opened")
    void completedAndReopened() throws Exception {
        final RunEntity run = runWithResults(1);
        final UUID id = run.getId();
        renderAndWait(id);

        service.complete(id);
        completion.awaitCompletion(id, 60);

        final RunEntity completed = row(id);
        assertThat(completed.getStatus()).isEqualTo(RunStatus.COMPLETED);
        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/build/live-publish-test/reports/" + completed.getReportUuid() + "/"));
        final JsonNode node = mapper.readTree(mockMvc.perform(get("/allure/runs/{id}/version.json", id)).andReturn()
            .getResponse().getContentAsString());
        assertThat(node.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(node.get("reportUrl").asString()).endsWith("/build/live-publish-test/reports/" + completed.getReportUuid() + "/");

        pushResult(id);
        assertThat(row(id).getStatus()).isEqualTo(RunStatus.OPEN);
        clock.advance(Duration.ofSeconds(31));
        renderAndWait(id);
        assertThat(row(id).getLiveVersion()).as("the re-opened run goes on with live_version + 1").isEqualTo(2);
        mockMvc.perform(get("/allure/runs/{id}/", id))
            .andExpect(status().isFound())
            .andExpect(header().string("Location", "/allure/runs/" + id + "/v2/"));
    }

    @Test
    @DisplayName("should leave no tmp file of a live render in the live folder")
    void noTmpLeft() throws IOException {
        final RunEntity run = runWithResults(1);
        renderAndWait(run.getId());

        try (Stream<Path> files = Files.list(versions.liveDir(run.getId()))) {
            assertThat(files.map(p -> p.getFileName().toString())).containsExactly("v1.zip");
        }
    }
}
