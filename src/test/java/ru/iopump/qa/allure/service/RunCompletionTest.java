package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import io.qameta.allure.golden.GoldenSupport;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.repo.RunBatchRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

/**
 * Completion, re-open, idle timeout, recovery and retention of the runs with the real generator and the database
 * (H2 in PostgreSQL mode). The clock is a {@link MutableClock}. The sweeps are called by the test.
 */
@SpringBootTest
@Import(RunTestClockConfiguration.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:run-completion-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/run-completion-test/reports/",
    "allure.run.min-free-bytes=0",
    "allure.run.max-open-runs=100000",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class RunCompletionTest {

    private static final String BASE_URL = "http://localhost:8080/";
    private static final Path ROOT = createRoot();

    @TempDir
    Path work;

    @Autowired
    private RunService service;
    @Autowired
    private RunCompletionService completion;
    @Autowired
    private RunMaintenance maintenance;
    @Autowired
    private RunRepository runs;
    @Autowired
    private RunBatchRepository batches;
    @Autowired
    private JpaReportRepository reports;
    @Autowired
    private ReportBuildRepository builds;
    @Autowired
    private HistoryService history;
    @Autowired
    private ReportStore reportStore;
    @Autowired
    private RunProperties properties;
    @Autowired
    private RunFileStore store;
    @Autowired
    private MutableClock clock;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CacheManager cacheManager;
    @Autowired
    @Qualifier("runCompletionExecutor")
    private ExecutorService executor;
    @MockitoSpyBean
    private JpaReportService reportService;

    private int resultSeq;

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("run-completion-it");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void folders(DynamicPropertyRegistry registry) {
        registry.add("allure.run.dir", () -> ROOT.resolve("runs").toString());
        registry.add("allure.run.tmp-dir", () -> ROOT.resolve("tmp").toString());
    }

    @BeforeEach
    void clean() {
        reset(reportService);
        clock.set(Instant.now());
        batches.deleteAll();
        runs.deleteAll();
        history.deleteAll();
        reports.deleteAll();
        properties.setCompactAfterSegments(256);
    }

    ///// HELPERS /////

    private RunEntity open(int expectedBatches) {
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("it", "completion"));
        request.setExternalId(UUID.randomUUID().toString());
        request.setExpectedBatches(expectedBatches);
        final RunOpenRequest.ExecutorInfo info = new RunOpenRequest.ExecutorInfo();
        info.setReportName("Build report");
        request.setExecutorInfo(info);
        return service.openOrJoin(request, "ci", BASE_URL).run();
    }

    private RunEntity open() {
        return open(0);
    }

    private void pushResult(UUID runId, String batch) {
        final int n = ++resultSeq;
        final String uuid = UUID.nameUUIDFromBytes(("result-" + n).getBytes(StandardCharsets.UTF_8)).toString();
        final Path dir = work.resolve("src-" + n);
        try {
            GoldenSupport.writeResult(dir, uuid, "h-" + n, "passed", null, 1_700_000_000_000L + n,
                1_700_000_000_010L + n);
            final byte[] bytes = Files.readAllBytes(dir.resolve(uuid + "-result.json"));
            service.pushOne(runId, uuid + "-result.json", bytes.length, new ByteArrayInputStream(bytes), batch);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void pushText(UUID runId, String name, String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        service.pushOne(runId, name, bytes.length, new ByteArrayInputStream(bytes), null);
    }

    private RunEntity completeAndWait(UUID runId) {
        service.complete(runId);
        completion.awaitCompletion(runId, 60);
        return service.get(runId);
    }

    private long testCases(UUID reportUuid) throws IOException {
        try (ZipFile zip = new ZipFile(reportStore.zipPath(reportUuid).toFile())) {
            return Collections.list(zip.entries()).stream()
                .filter(e -> e.getName().startsWith("data/test-cases/") && e.getName().endsWith(".json")).count();
        }
    }

    private void waitForStatus(UUID runId, RunStatus expected) {
        await().atMost(Duration.ofSeconds(60)).untilAsserted(
            () -> assertThat(runs.findStatusById(runId)).contains(expected));
    }

    private String reportNameOfLastGeneration() throws IOException {
        final ArgumentCaptor<ExecutorInfo> captor = ArgumentCaptor.forClass(ExecutorInfo.class);
        verify(reportService, atLeastOnce()).generate(anyString(), anyList(), anyBoolean(), captor.capture(), any(),
            any());
        return captor.getValue().getReportName();
    }

    private Path runFolder(UUID id) {
        return ROOT.resolve("runs").resolve(id.toString());
    }

    ///// COMPLETION AND RE-OPEN /////

    @Test
    @DisplayName("should make one report for each completion, keep the newest in report_uuid and count them, and change nothing on a second complete")
    void completionsAndReopen() throws IOException {
        final RunEntity run = open();
        final UUID id = run.getId();
        pushResult(id, null);

        final RunEntity first = completeAndWait(id);

        assertThat(first.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(first.getReportCount()).isEqualTo(1);
        assertThat(first.getReportUuid()).isNotNull();
        assertThat(first.getCompletedAt()).isNotNull();
        assertThat(first.getPendingReportUuid()).isNull();
        assertThat(reports.findOneByUuid(first.getReportUuid())).isPresent();
        assertThat(testCases(first.getReportUuid())).isEqualTo(1);

        final RunEntity again = service.complete(id);

        assertThat(again.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(again.getReportCount()).isEqualTo(1);
        assertThat(again.getReportUuid()).isEqualTo(first.getReportUuid());
        assertThat(reports.findByPath("it/completion")).hasSize(1);

        // A push re-opens the run. The next completion makes a second report with the old and the new result.
        pushResult(id, null);
        final RunEntity reopened = service.get(id);
        assertThat(reopened.getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(reopened.getReopenedAt()).isNotNull();
        assertThat(reopened.getReportUuid()).as("the old report stays the newest until the next completion")
            .isEqualTo(first.getReportUuid());

        final RunEntity second = completeAndWait(id);

        assertThat(second.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(second.getReportCount()).isEqualTo(2);
        assertThat(second.getReportUuid()).isNotEqualTo(first.getReportUuid());
        assertThat(reports.findByPath("it/completion")).hasSize(2);
        final ReportEntity newest = reports.findByPathOrderByCreatedDateTimeDesc("it/completion").iterator().next();
        assertThat(newest.getUuid()).isEqualTo(second.getReportUuid());
        assertThat(testCases(second.getReportUuid())).as("old and new result").isEqualTo(2);
        assertThat(builds.count()).as("one trend point for each completion").isEqualTo(2);
        final JsonNode trend = mapper.readTree(GoldenSupport.readZipEntry(reportStore.zipPath(second.getReportUuid()),
            "history/history-trend.json"));
        assertThat(trend.size()).isEqualTo(2);
        assertThat(runFolder(id)).as("the files stay until the retention deletes them").exists();
    }

    @Test
    @DisplayName("should answer 202 for a second complete while the run is COMPLETING")
    void completeWhileCompleting() throws Exception {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        block(entered, release);

        service.complete(run.getId());
        assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
        final RunEntity second = service.complete(run.getId());
        release.countDown();
        waitForStatus(run.getId(), RunStatus.COMPLETED);

        assertThat(second.getStatus()).isEqualTo(RunStatus.COMPLETING);
        assertThat(service.get(run.getId()).getReportCount()).isEqualTo(1);
        assertThat(reports.findByPath("it/completion")).hasSize(1);
    }

    private void block(CountDownLatch entered, CountDownLatch release) throws IOException {
        doAnswer(invocation -> {
            entered.countDown();
            assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(reportService).generate(anyString(), anyList(), anyBoolean(), any(), any(), any());
    }

    @Test
    @DisplayName("should re-open the run after the generation when a push arrives during COMPLETING")
    void pushDuringCompleting() throws Exception {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        block(entered, release);

        service.complete(run.getId());
        assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
        pushResult(run.getId(), null);
        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.COMPLETING);
        release.countDown();

        waitForStatus(run.getId(), RunStatus.OPEN);
        final RunEntity after = service.get(run.getId());
        assertThat(after.getReportCount()).isEqualTo(1);
        assertThat(after.getReopenedAt()).isNotNull();
        assertThat(testCases(after.getReportUuid())).as("the snapshot had one result").isEqualTo(1);
        reset(reportService);
        final RunEntity second = completeAndWait(run.getId());
        assertThat(testCases(second.getReportUuid())).isEqualTo(2);
    }

    @Test
    @DisplayName("should delete the new report and keep the status ABORTED when the run is aborted during COMPLETING")
    void abortDuringCompleting() throws Exception {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        block(entered, release);

        service.complete(run.getId());
        assertThat(entered.await(30, TimeUnit.SECONDS)).isTrue();
        service.abort(run.getId());
        release.countDown();

        await().atMost(Duration.ofSeconds(60)).untilAsserted(
            () -> assertThat(reports.findByPath("it/completion")).isEmpty());
        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(after.getReportCount()).isZero();
        assertThat(runFolder(run.getId())).doesNotExist();
    }

    @Test
    @DisplayName("should set FAILED with an error text for an empty run, and let a later push re-open it")
    void emptyRunFails() {
        final RunEntity run = open();

        final RunEntity failed = completeAndWait(run.getId());

        assertThat(failed.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.getError()).isEqualTo("the run has no result files");
        assertThat(failed.getReportCount()).isZero();
        assertThat(reports.findByPath("it/completion")).isEmpty();

        pushResult(run.getId(), null);
        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.OPEN);
        final RunEntity done = completeAndWait(run.getId());
        assertThat(done.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(done.getError()).isNull();
    }

    @Test
    @DisplayName("should set FAILED without a path in the error when the generation fails, and complete again later")
    void generationFails() throws IOException {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        doAnswer(invocation -> {
            throw new IllegalStateException("boom at " + work);
        }).when(reportService).generate(anyString(), anyList(), anyBoolean(), any(), any(), any());

        final RunEntity failed = completeAndWait(run.getId());

        assertThat(failed.getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(failed.getError()).doesNotContain(work.toString()).contains("IllegalStateException");
        assertThat(failed.getPendingReportUuid()).isNull();
        reset(reportService);
        assertThat(completeAndWait(run.getId()).getStatus()).isEqualTo(RunStatus.COMPLETED);
    }

    @Test
    @DisplayName("should not re-open a run on open, join, batch done or complete")
    void onlyAPushReopens() {
        final RunEntity run = open();
        pushResult(run.getId(), "b1");
        completeAndWait(run.getId());

        final RunOpenRequest join = new RunOpenRequest();
        join.setPath(List.of("it", "completion"));
        join.setExternalId(run.getExternalId());
        join.setBatch("b2");
        service.openOrJoin(join, "ci", BASE_URL);
        service.batchDone(run.getId(), "b2");
        service.complete(run.getId());

        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(after.getReportCount()).isEqualTo(1);
        assertThat(after.getReopenedAt()).isNull();
    }

    ///// BATCHES /////

    @Test
    @DisplayName("should count done batches, be idempotent, and send a batch back to not done on a push")
    void batches() {
        final RunEntity run = open(5);
        pushResult(run.getId(), "b1");
        pushResult(run.getId(), "b2");

        service.batchDone(run.getId(), "b1");
        service.batchDone(run.getId(), "b1");
        assertThat(service.get(run.getId()).getDoneBatches()).isEqualTo(1);
        service.batchDone(run.getId(), "b2");
        assertThat(service.get(run.getId()).getDoneBatches()).isEqualTo(2);

        pushResult(run.getId(), "b1");

        assertThat(service.get(run.getId()).getDoneBatches()).as("b1 is not done after a new push").isEqualTo(1);
        assertThat(batches.countDone(run.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("should refuse a bad batch id with 400 and a dead run with 409, and create the row of a batch that never pushed")
    void batchDoneValidation() {
        final RunEntity run = open(5);

        assertThat(statusOf(() -> service.batchDone(run.getId(), "bad id!"))).isEqualTo(400);
        assertThat(statusOf(() -> service.batchDone(UUID.randomUUID(), "b1"))).isEqualTo(404);
        service.batchDone(run.getId(), "never-pushed");
        assertThat(service.get(run.getId()).getDoneBatches()).isEqualTo(1);
        service.abort(run.getId());
        assertThat(statusOf(() -> service.batchDone(run.getId(), "b1"))).isEqualTo(409);
        assertThat(statusOf(() -> service.complete(run.getId()))).isEqualTo(409);
        assertThat(statusOf(() -> service.complete(UUID.randomUUID()))).isEqualTo(404);
    }

    private static int statusOf(Runnable call) {
        try {
            call.run();
        } catch (ResponseStatusException e) {
            return e.getStatusCode().value();
        }
        return 200;
    }

    @Test
    @DisplayName("should complete by the batch count with no incomplete mark, and change nothing for done on a COMPLETED run")
    void completeByCount() throws IOException {
        final RunEntity run = open(2);
        pushResult(run.getId(), "b1");
        pushResult(run.getId(), "b2");

        service.batchDone(run.getId(), "b1");
        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.OPEN);
        service.batchDone(run.getId(), "b2");
        completion.awaitCompletion(run.getId(), 60);

        final RunEntity done = service.get(run.getId());
        assertThat(done.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(reportNameOfLastGeneration()).isEqualTo("Build report");

        final RunEntity same = service.batchDone(run.getId(), "b3");
        assertThat(same.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(same.getDoneBatches()).isEqualTo(2);
        assertThat(batches.countDone(run.getId())).isEqualTo(2);
    }

    ///// IDLE TIMEOUT /////

    @Test
    @DisplayName("should complete an idle run after 60 minutes with the mark (incomplete) when batches are missing")
    void idleTimeout() throws IOException {
        final RunEntity run = open(2);
        pushResult(run.getId(), "b1");
        service.batchDone(run.getId(), "b1");

        clock.advance(Duration.ofMinutes(59));
        maintenance.idleSweep();
        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.OPEN);

        clock.advance(Duration.ofMinutes(2));
        maintenance.idleSweep();
        completion.awaitCompletion(run.getId(), 60);

        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(reportNameOfLastGeneration()).isEqualTo("Build report (incomplete)");
    }

    @Test
    @DisplayName("should reset the idle time with a push, and not mark a run without expectedBatches")
    void idleTimeoutWithoutExpected() throws IOException {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        clock.advance(Duration.ofMinutes(50));
        pushResult(run.getId(), null);
        clock.advance(Duration.ofMinutes(50));
        maintenance.idleSweep();
        assertThat(service.get(run.getId()).getStatus()).as("the push 50 minutes ago is activity").isEqualTo(RunStatus.OPEN);

        clock.advance(Duration.ofMinutes(11));
        maintenance.idleSweep();
        completion.awaitCompletion(run.getId(), 60);

        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(reportNameOfLastGeneration()).isEqualTo("Build report");
    }

    ///// RECOVERY AND RESTART /////

    @Test
    @DisplayName("should lose no file when the store and the service are built again on the same folder and database")
    void restartLosesNoFile() throws IOException {
        final RunEntity run = open();
        pushResult(run.getId(), "b1");
        pushResult(run.getId(), "b1");

        final ZipSegmentRunFileStore restarted = new ZipSegmentRunFileStore(properties);
        final RunService afterRestart = new RunService(runs, batches, restarted, properties,
            new ru.iopump.qa.allure.properties.AllureProperties(null, null, null, null, null, null, null), mapper,
            clock, org.mockito.Mockito.mock(RunCompletionService.class), entityManager);
        final byte[] bytes = "{\"uuid\":\"x\"}".getBytes(StandardCharsets.UTF_8);
        afterRestart.pushOne(run.getId(), "extra.txt", bytes.length, new ByteArrayInputStream(bytes), "b1");

        assertThat(restarted.names(run.getId())).hasSize(3);
        final RunEntity stored = service.get(run.getId());
        assertThat(stored.getFileCount()).isEqualTo(3);
        assertThat(stored.getResultCount()).isEqualTo(2);

        final RunCompletionService restartedCompletion = new RunCompletionService(runs, restarted, reportService,
            reports, cacheManager, mapper, properties, clock, executor,
            org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class));
        restartedCompletion.requestCompletion(run.getId(), true);
        restartedCompletion.awaitCompletion(run.getId(), 60);
        final RunEntity done = service.get(run.getId());
        assertThat(done.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(testCases(done.getReportUuid())).isEqualTo(2);
    }

    @Test
    @DisplayName("should finish a COMPLETING run with only the success update when its pending report exists")
    void recoveryWithReport() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final UUID report = completeAndWait(run.getId()).getReportUuid();
        jdbc.update("UPDATE app_run SET status = 'COMPLETING', report_uuid = NULL, report_count = 0, "
            + "pending_report_uuid = ? WHERE id = ?", report, run.getId());

        completion.recoverOnStartup();

        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(after.getReportUuid()).isEqualTo(report);
        assertThat(after.getReportCount()).isEqualTo(1);
        assertThat(after.getPendingReportUuid()).isNull();
        assertThat(reports.findByPath("it/completion")).hasSize(1);
    }

    @Test
    @DisplayName("should run the final generation again for a COMPLETING run with no report")
    void recoveryWithoutReport() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        jdbc.update("UPDATE app_run SET status = 'COMPLETING', pending_report_uuid = ? WHERE id = ?",
            UUID.randomUUID(), run.getId());

        completion.recoverOnStartup();
        waitForStatus(run.getId(), RunStatus.COMPLETED);

        final RunEntity after = service.get(run.getId());
        assertThat(after.getReportCount()).isEqualTo(1);
        assertThat(reports.findByPath("it/completion")).hasSize(1);
        assertThat(reports.findOneByUuid(after.getReportUuid())).isPresent();
    }

    ///// COMPACTION TRIGGER /////

    @Test
    @DisplayName("should compact a run in the background after more segments than compact-after-segments")
    void compactionTrigger() {
        properties.setCompactAfterSegments(5);
        final RunEntity run = open();
        for (int i = 0; i < 8; i++) {
            pushText(run.getId(), "f" + i + ".txt", "x" + i);
        }

        await().atMost(Duration.ofSeconds(30)).untilAsserted(
            () -> assertThat(store.segmentCount(run.getId())).isLessThan(8));
        assertThat(store.names(run.getId())).hasSize(8);
    }

    ///// RETENTION /////

    @Test
    @DisplayName("should expire a FAILED run after 7 days and delete its files")
    void failedRetention() {
        final RunEntity run = open();
        pushText(run.getId(), "a.txt", "no result in this run");
        assertThat(completeAndWait(run.getId()).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(runFolder(run.getId())).exists();

        clock.advance(Duration.ofDays(6));
        maintenance.retentionSweep();
        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.FAILED);
        assertThat(runFolder(run.getId())).exists();

        clock.advance(Duration.ofDays(2));
        maintenance.retentionSweep();

        assertThat(service.get(run.getId()).getStatus()).isEqualTo(RunStatus.EXPIRED);
        assertThat(runFolder(run.getId())).doesNotExist();
        assertThat(statusOf(() -> pushText(run.getId(), "b.txt", "x"))).isEqualTo(409);
    }

    @Test
    @DisplayName("should delete the files of a COMPLETED run after 7 days, keep the row, and delete the row after 90 days")
    void completedRetention() {
        final RunEntity run = open();
        pushResult(run.getId(), "b1");
        service.batchDone(run.getId(), "b1");
        completeAndWait(run.getId());

        clock.advance(Duration.ofDays(8));
        maintenance.retentionSweep();

        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(after.getFilesDeletedAt()).isNotNull();
        assertThat(runFolder(run.getId())).doesNotExist();
        assertThat(reports.findOneByUuid(after.getReportUuid())).isPresent();

        clock.advance(Duration.ofDays(80));
        maintenance.retentionSweep();

        assertThat(runs.findById(run.getId())).as("88 days after the completion").isPresent();
        clock.advance(Duration.ofDays(3));
        maintenance.retentionSweep();
        assertThat(runs.findById(run.getId())).isEmpty();
        assertThat(batches.findAll()).isEmpty();
    }

    @Test
    @DisplayName("should re-open a COMPLETED run with deleted files, and make a report with the new files only, marked (incomplete)")
    void reopenAfterFilesDeleted() throws IOException {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        pushResult(run.getId(), null);
        final RunEntity first = completeAndWait(run.getId());
        assertThat(testCases(first.getReportUuid())).isEqualTo(2);
        clock.advance(Duration.ofDays(8));
        maintenance.retentionSweep();
        assertThat(runFolder(run.getId())).doesNotExist();

        pushResult(run.getId(), null);

        final RunEntity reopened = service.get(run.getId());
        assertThat(reopened.getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(reopened.getFilesDeletedAt()).as("never cleared").isNotNull();
        assertThat(reopened.getFileCount()).isEqualTo(1);
        assertThat(reopened.getResultCount()).isEqualTo(1);
        final RunEntity second = completeAndWait(run.getId());

        assertThat(second.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(second.getReportCount()).isEqualTo(2);
        assertThat(testCases(second.getReportUuid())).isEqualTo(1);
        assertThat(reportNameOfLastGeneration()).isEqualTo("Build report (incomplete)");
        assertThat(testCases(first.getReportUuid())).as("the first report stays as it was").isEqualTo(2);
    }

    @Test
    @DisplayName("should delete the files again after a re-open and a second completion")
    void retentionAfterRecompletion() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        completeAndWait(run.getId());
        clock.advance(Duration.ofDays(8));
        maintenance.retentionSweep();
        assertThat(runFolder(run.getId())).doesNotExist();

        pushResult(run.getId(), null);
        completeAndWait(run.getId());
        assertThat(runFolder(run.getId())).exists();
        clock.advance(Duration.ofHours(12));
        maintenance.retentionSweep();
        assertThat(runFolder(run.getId())).as("not old enough").exists();
        clock.advance(Duration.ofHours(13));
        maintenance.retentionSweep();

        assertThat(runFolder(run.getId())).doesNotExist();
        assertThat(service.get(run.getId()).getFilesDeletedAt()).isNotNull();
    }

    @Test
    @DisplayName("should keep the files when a push re-opens the run before the delete under the lock")
    void retentionKeepsFilesOfReopenedRun() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        completeAndWait(run.getId());
        runs.markFilesDeleted(run.getId(), clock.instant().plusSeconds(5));
        pushResult(run.getId(), null);

        final boolean deleted = store.deleteRunIf(run.getId(), () -> runs.countCompletedWithDeletedFiles(run.getId()) > 0);

        assertThat(deleted).isFalse();
        assertThat(runFolder(run.getId())).exists();
    }

    @Test
    @DisplayName("should re-open a recovered run when a file arrived after its report was created")
    void recoveryReopensForNewerFiles() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final UUID report = completeAndWait(run.getId()).getReportUuid();
        jdbc.update("UPDATE app_run SET status = 'COMPLETING', report_uuid = NULL, report_count = 0, "
            + "pending_report_uuid = ?, last_file_at = ? WHERE id = ?", report,
            java.sql.Timestamp.from(Instant.now().plus(Duration.ofHours(1))), run.getId());

        completion.recoverOnStartup();

        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(after.getReportUuid()).isEqualTo(report);
    }

    @Test
    @DisplayName("should delete the orphan zip of the old pending id, and retry a stuck COMPLETING run with the scheduled recovery")
    void recoveryDeletesOrphanAndRetriesStuck() throws IOException {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        final UUID orphan = UUID.randomUUID();
        final Path zip = reportStore.zipPath(orphan);
        Files.createDirectories(zip.getParent());
        Files.writeString(zip, "orphan");
        jdbc.update("UPDATE app_run SET status = 'COMPLETING', pending_report_uuid = ?, updated_at = ? WHERE id = ?",
            orphan, java.sql.Timestamp.from(clock.instant().minus(Duration.ofMinutes(40))), run.getId());

        maintenance.stuckSweep();
        waitForStatus(run.getId(), RunStatus.COMPLETED);

        assertThat(zip).doesNotExist();
        assertThat(service.get(run.getId()).getReportCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("should keep a run COMPLETING when the executor refuses the work item during recovery")
    void recoveryKeepsCompletingOnRejection() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        jdbc.update("UPDATE app_run SET status = 'COMPLETING' WHERE id = ?", run.getId());
        final ExecutorService full = org.mockito.Mockito.mock(ExecutorService.class);
        doAnswer(invocation -> {
            throw new java.util.concurrent.RejectedExecutionException("full");
        }).when(full).execute(any());
        final RunCompletionService rejecting = new RunCompletionService(runs, store, reportService, reports,
            cacheManager, mapper, properties, clock, full,
            org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class));

        rejecting.recoverOnStartup();

        assertThat(runs.findStatusById(run.getId())).contains(RunStatus.COMPLETING);
        completion.recoverOnStartup();
        waitForStatus(run.getId(), RunStatus.COMPLETED);
    }

    @Test
    @DisplayName("should delete a folder without a row only when it is older than one day, and the folder of an ABORTED run")
    void folderSweep() throws IOException {
        final UUID orphan = UUID.randomUUID();
        Files.createDirectories(runFolder(orphan).resolve("segments"));
        Files.writeString(runFolder(orphan).resolve("segments").resolve("000001--.zip"), "x");
        final RunEntity aborted = open();
        pushText(aborted.getId(), "a.txt", "x");
        service.abort(aborted.getId());
        Files.createDirectories(runFolder(aborted.getId()).resolve("segments"));

        maintenance.retentionSweep();

        assertThat(runFolder(orphan)).as("too young").exists();
        assertThat(runFolder(aborted.getId())).doesNotExist();

        clock.advance(Duration.ofDays(2));
        maintenance.retentionSweep();

        assertThat(runFolder(orphan)).doesNotExist();
    }

    @Test
    @DisplayName("should clear the report cache after a completion")
    void cacheCleared() {
        final RunEntity run = open();
        pushResult(run.getId(), null);
        cacheManager.getCache("reports").put("probe", "x");

        completeAndWait(run.getId());

        assertThat(cacheManager.getCache("reports").get("probe")).isNull();
    }
}
