package ru.iopump.qa.allure.service;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunBatchRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The run queries on a real PostgreSQL: the optional filters of the list ({@code :param is null}), the atomic counter
 * update and the compare-and-set of the status. Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(HistoryTestConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestPropertySource(properties = {
    "spring.jpa.database=postgresql",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate"
})
class RunServicePostgresTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    @TempDir
    Path root;

    @Autowired
    private RunRepository runs;
    @Autowired
    private RunBatchRepository batches;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private EntityManager entityManager;

    @Test
    @DisplayName("should open, push, list with optional filters, join, and abort on PostgreSQL")
    void runLifecycle() {
        final RunProperties properties = new RunProperties();
        properties.setDir(root.resolve("runs"));
        properties.setTmpDir(root.resolve("tmp"));
        properties.setMinFreeBytes(0);
        final ZipSegmentRunFileStore store = new ZipSegmentRunFileStore(properties);
        store.init();
        final RunService service = new RunService(runs, batches, store, properties,
            new AllureProperties(null, null, null, null, null, null, null), mapper, Clock.systemUTC(),
            org.mockito.Mockito.mock(RunCompletionService.class), entityManager);
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("pg", "main"));
        request.setExternalId("pg-1");
        request.setExecutorInfo(new RunOpenRequest.ExecutorInfo());

        final RunEntity run = service.openOrJoin(request, "ci", "http://host/").run();
        final var joined = service.openOrJoin(request, "ci", "http://host/");
        service.pushOne(run.getId(), "a-result.json", 2, new ByteArrayInputStream(new byte[]{'{', '}'}), "b1");

        assertThat(joined.created()).isFalse();
        assertThat(joined.run().getId()).isEqualTo(run.getId());
        final RunEntity stored = service.get(run.getId());
        assertThat(stored.getFileCount()).isEqualTo(1);
        assertThat(stored.getResultCount()).isEqualTo(1);
        assertThat(service.list(null, null, null)).extracting(RunEntity::getId).contains(run.getId());
        assertThat(service.list("pg/main", "pg-1", RunStatus.OPEN)).extracting(RunEntity::getId)
            .containsExactly(run.getId());
        assertThat(service.list("pg/main", null, RunStatus.ABORTED)).isEmpty();
        assertThat(service.abort(run.getId()).getStatus()).isEqualTo(RunStatus.ABORTED);
        assertThat(service.abort(run.getId()).getStatus()).isEqualTo(RunStatus.ABORTED);
    }

    private RunEntity newRun(String external, RunStatus status, Instant at) {
        return runs.saveAndFlush(RunEntity.builder().id(UUID.randomUUID()).path("pg/sql").externalId(external)
            .status(status).createdBy("ci").createdAt(at).updatedAt(at).build());
    }

    @Test
    @DisplayName("should run the batch SQL on PostgreSQL: insert if absent, done, back to open, recount, delete")
    void batchSql() {
        final Instant now = Instant.parse("2026-12-06T10:00:00Z");
        final RunEntity run = newRun("pg-batch", RunStatus.OPEN, now);
        final UUID id = run.getId();

        assertThat(batches.insertIfAbsent(id, "b1", now)).isEqualTo(1);
        assertThat(batches.insertIfAbsent(id, "b1", now)).as("second insert changes nothing").isZero();
        assertThat(batches.insertIfAbsent(id, "b2", now)).isEqualTo(1);
        assertThat(batches.markDone(id, "b1", now)).isEqualTo(1);
        assertThat(batches.markDone(id, "b1", now)).as("done twice").isZero();
        assertThat(batches.markDone(id, "b2", now)).isEqualTo(1);
        assertThat(batches.countDone(id)).isEqualTo(2);
        assertThat(runs.recountDoneBatches(id, now.plusSeconds(1))).isEqualTo(1);
        assertThat(runs.findById(id).orElseThrow().getDoneBatches()).isEqualTo(2);
        assertThat(batches.reopenBatch(id, "b1")).isEqualTo(1);
        assertThat(batches.reopenBatch(id, "b1")).isZero();
        runs.recountDoneBatches(id, now.plusSeconds(2));
        assertThat(runs.findById(id).orElseThrow().getDoneBatches()).isEqualTo(1);
        assertThat(batches.deleteByRunId(id)).isEqualTo(2);
        assertThat(batches.countDone(id)).isZero();
    }

    @Test
    @DisplayName("should run the live publish and the failed-attempt SQL on PostgreSQL and never change updated_at")
    void liveSql() {
        final Instant t0 = Instant.parse("2026-12-06T10:00:00Z");
        final RunEntity run = newRun("pg-live", RunStatus.OPEN, t0);
        final UUID id = run.getId();
        final Instant rendered = t0.plusSeconds(5);
        final Instant viewed = t0.plusSeconds(6);

        assertThat(runs.publishLive(id, 1, rendered, 1234, 7, viewed)).isEqualTo(1);

        final RunEntity published = runs.findById(id).orElseThrow();
        assertThat(published.getLiveVersion()).isEqualTo(1);
        assertThat(published.getLiveRenderedAt()).isEqualTo(rendered);
        assertThat(published.getLiveAttemptedAt()).isEqualTo(rendered);
        assertThat(published.getLiveRenderMs()).isEqualTo(1234);
        assertThat(published.getLiveResults()).isEqualTo(7);
        assertThat(published.getLiveViewedAt()).isEqualTo(viewed);
        assertThat(published.getUpdatedAt()).as("the idle reference is not moved").isEqualTo(t0);
        assertThat(runs.publishLive(id, 1, rendered, 1, 1, viewed)).as("same version").isZero();
        assertThat(runs.publishLive(id, 0, rendered, 1, 1, viewed)).as("lower version").isZero();

        assertThat(runs.touchLiveAttempt(id, t0.plusSeconds(40), 99)).isEqualTo(1);

        final RunEntity touched = runs.findById(id).orElseThrow();
        assertThat(touched.getLiveVersion()).isEqualTo(1);
        assertThat(touched.getLiveRenderedAt()).as("a failed attempt does not move the publish time").isEqualTo(rendered);
        assertThat(touched.getLiveAttemptedAt()).isEqualTo(t0.plusSeconds(40));
        assertThat(touched.getLiveRenderMs()).isEqualTo(99);
        assertThat(touched.getUpdatedAt()).isEqualTo(t0);

        runs.casStatus(id, List.of(RunStatus.OPEN.name()), RunStatus.COMPLETING.name(), t0.plusSeconds(50));
        assertThat(runs.publishLive(id, 2, rendered, 1, 1, viewed)).as("run is not OPEN").isZero();
        assertThat(runs.touchLiveAttempt(id, rendered, 1)).as("run is not OPEN").isZero();
        assertThat(runs.findById(id).orElseThrow().getLiveVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("should run the completion, re-open and retention SQL on PostgreSQL with the time as a parameter")
    void completionAndRetentionSql() {
        final Instant t0 = Instant.parse("2026-12-06T10:00:00Z");
        final RunEntity run = newRun("pg-complete", RunStatus.OPEN, t0);
        final UUID id = run.getId();

        assertThat(runs.findIdleOpenIds(t0.minusSeconds(1))).doesNotContain(id);
        assertThat(runs.findIdleOpenIds(t0.plusSeconds(1))).contains(id);
        assertThat(runs.casIdle(id, t0.minusSeconds(1), t0.plusSeconds(5))).as("not idle yet").isZero();
        assertThat(runs.casIdle(id, t0.plusSeconds(1), t0.plusSeconds(5))).isEqualTo(1);
        assertThat(runs.findCompletingIds()).contains(id);
        final UUID report = UUID.randomUUID();
        assertThat(runs.setPending(id, report)).isEqualTo(1);
        assertThat(runs.findById(id).orElseThrow().getPendingReportUuid()).isEqualTo(report);
        assertThat(runs.markCompleted(id, report, t0.plusSeconds(10))).isEqualTo(1);
        assertThat(runs.markCompleted(id, report, t0.plusSeconds(11))).as("second success update").isZero();
        RunEntity stored = runs.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(stored.getReportUuid()).isEqualTo(report);
        assertThat(stored.getReportCount()).isEqualTo(1);
        assertThat(stored.getPendingReportUuid()).isNull();
        assertThat(stored.getCompletedAt()).isEqualTo(t0.plusSeconds(10));

        assertThat(runs.findCompletedFilesBefore(t0.plus(Duration.ofDays(7)))).contains(id);
        assertThat(runs.findCompletedFilesBefore(t0)).doesNotContain(id);
        assertThat(runs.reopen(id, t0.plusSeconds(20))).isEqualTo(1);
        assertThat(runs.reopen(id, t0.plusSeconds(21))).as("already OPEN").isZero();
        stored = runs.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(stored.getReopenedAt()).isEqualTo(t0.plusSeconds(20));
        assertThat(stored.getReportUuid()).as("the report of the first completion stays").isEqualTo(report);

        assertThat(runs.casStatus(id, List.of("OPEN"), "COMPLETING", t0.plusSeconds(30))).isEqualTo(1);
        assertThat(runs.markFailed(id, "the run has no result files", t0.plusSeconds(31))).isEqualTo(1);
        assertThat(runs.markFailed(id, "again", t0.plusSeconds(32))).isZero();
        assertThat(runs.findFailedBefore(t0.plus(Duration.ofDays(8)))).contains(id);
        assertThat(runs.findFailedBefore(t0)).doesNotContain(id);
        assertThat(runs.reopen(id, t0.plusSeconds(40))).as("FAILED re-opens too").isEqualTo(1);

        assertThat(runs.casStatus(id, List.of("OPEN"), "COMPLETING", t0.plusSeconds(50))).isEqualTo(1);
        assertThat(runs.markCompleted(id, UUID.randomUUID(), t0.plusSeconds(51))).isEqualTo(1);
        assertThat(runs.markFilesDeleted(id, t0.plusSeconds(60))).isEqualTo(1);
        assertThat(runs.markFilesDeleted(id, t0.plusSeconds(61))).isZero();
        assertThat(runs.findCompletedFilesBefore(t0.plus(Duration.ofDays(30)))).doesNotContain(id);
        assertThat(runs.countCompletedWithDeletedFiles(id)).isEqualTo(1);
        // Re-open and complete again: the files are there again and the retention takes them once more.
        assertThat(runs.reopen(id, t0.plusSeconds(70))).isEqualTo(1);
        assertThat(runs.countCompletedWithDeletedFiles(id)).isZero();
        assertThat(runs.casStatus(id, List.of("OPEN"), "COMPLETING", t0.plusSeconds(71))).isEqualTo(1);
        assertThat(runs.findCompletingBefore(t0.plusSeconds(72))).contains(id);
        assertThat(runs.findCompletingBefore(t0)).doesNotContain(id);
        assertThat(runs.markCompleted(id, UUID.randomUUID(), t0.plusSeconds(80))).isEqualTo(1);
        assertThat(runs.findCompletedFilesBefore(t0.plus(Duration.ofDays(30)))).contains(id);
        assertThat(runs.markFilesDeleted(id, t0.plusSeconds(90))).isEqualTo(1);
        assertThat(runs.markFilesDeleted(id, t0.plusSeconds(91))).isZero();
        assertThat(runs.findCompletedFilesBefore(t0.plus(Duration.ofDays(30)))).doesNotContain(id);
        assertThat(runs.findTerminalBefore(t0.plus(Duration.ofDays(91)))).contains(id);
        assertThat(runs.findTerminalBefore(t0)).doesNotContain(id);
        assertThat(runs.deleteRow(id, t0)).as("changed after the limit").isZero();
        assertThat(runs.deleteRow(id, t0.plus(Duration.ofDays(91)))).isEqualTo(1);
        assertThat(runs.findById(id)).isEmpty();
    }

    @Test
    @DisplayName("should re-open a COMPLETED run with a push, send the batch back to not done, and make the done call work on PostgreSQL")
    void reopenAndBatchesThroughService() {
        final RunProperties properties = new RunProperties();
        properties.setDir(root.resolve("runs2"));
        properties.setTmpDir(root.resolve("tmp2"));
        properties.setMinFreeBytes(0);
        final ZipSegmentRunFileStore store = new ZipSegmentRunFileStore(properties);
        store.init();
        final RunCompletionService completion = org.mockito.Mockito.mock(RunCompletionService.class);
        final RunService service = new RunService(runs, batches, store, properties,
            new AllureProperties(null, null, null, null, null, null, null), mapper, Clock.systemUTC(), completion,
            entityManager);
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("pg", "reopen"));
        request.setExternalId("pg-reopen");
        request.setExpectedBatches(3);
        final RunEntity run = service.openOrJoin(request, "ci", "http://host/").run();
        final byte[] one = {'{', '}'};
        service.pushOne(run.getId(), "a-result.json", 2, new ByteArrayInputStream(one), "b1");
        service.batchDone(run.getId(), "b1");
        assertThat(service.get(run.getId()).getDoneBatches()).isEqualTo(1);
        runs.casStatus(run.getId(), List.of("OPEN"), "COMPLETING", Instant.now());
        runs.markCompleted(run.getId(), UUID.randomUUID(), Instant.now());

        service.pushOne(run.getId(), "b-result.json", 2, new ByteArrayInputStream(one), "b1");

        final RunEntity after = service.get(run.getId());
        assertThat(after.getStatus()).isEqualTo(RunStatus.OPEN);
        assertThat(after.getReopenedAt()).isNotNull();
        assertThat(after.getDoneBatches()).as("b1 pushed again: not done").isZero();
        assertThat(after.getFileCount()).isEqualTo(2);
    }
}
