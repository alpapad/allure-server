package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.helper.AllureReportGenerator;
import ru.iopump.qa.allure.helper.LiveReportGenerator;
import ru.iopump.qa.allure.repo.ReportBuildRepository;
import ru.iopump.qa.allure.service.JpaReportService;
import ru.iopump.qa.allure.service.LiveRenderService;
import ru.iopump.qa.allure.service.LiveViewerRegistry;
import ru.iopump.qa.allure.service.RunCompletionService;
import ru.iopump.qa.allure.service.RunTestClockConfiguration;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/**
 * AC 2 (single flight) and AC 3 (the final render is never blocked by a live render). The live generator is a
 * double that waits, so a live render stays inside the generator while the test does the other work.
 */
@SpringBootTest
@Import(RunTestClockConfiguration.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:live-blocking-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/live-blocking-test/reports/",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "allure.run.live.keep-warm-interval-seconds=1000000",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class LiveRenderBlockingTest extends LiveRenderTestBase {

    @MockitoBean
    private LiveReportGenerator generator;
    @Autowired
    @Qualifier("liveRenderExecutor")
    private ExecutorService liveExecutor;
    @Autowired
    @Qualifier("runCompletionExecutor")
    private ExecutorService completionExecutor;
    @Autowired
    private ReportBuildRepository builds;
    @Autowired
    private LiveViewerRegistry viewers;

    private Gate gate;

    @BeforeEach
    void setUp() {
        cleanDatabase();
        gate = new Gate();
        gate.install(generator);
    }

    private RunEntity runWithResults(int results) {
        final RunEntity run = openLive();
        for (int i = 0; i < results; i++) {
            pushResult(run.getId());
        }
        clock.advance(Duration.ofSeconds(1));
        return run;
    }

    @Test
    @DisplayName("should finish the final render while a live render is blocked in the generator (AC 3)")
    void finalIsNotBlockedByLive() throws Exception {
        final UUID id = runWithResults(3).getId();
        live.signal(id);
        assertThat(gate.awaitEntered(10)).as("the live render is inside the generator").isTrue();
        assertThat(live.status(id).orElseThrow().rendering()).isTrue();
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            store.compact(id);
            pushResult(id);
        });

        service.complete(id);
        final RunStatus status = completion.awaitCompletion(id, 60);

        assertThat(status).isEqualTo(RunStatus.COMPLETED);
        assertThat(gate.current.get()).as("the live render is still blocked").isEqualTo(1);
        assertThat(gate.calls.get()).isEqualTo(1);
        final RunEntity completed = runs.findById(id).orElseThrow();

        gate.release.countDown();
        waitUntilIdle(id);

        final RunEntity after = runs.findById(id).orElseThrow();
        assertThat(after.getStatus()).isEqualTo(RunStatus.COMPLETED);
        assertThat(after.getLiveVersion()).as("the publish lost: the run is not OPEN").isZero();
        assertThat(versions.highestNumber(id)).isZero();
        assertThat(versions.liveDir(id)).satisfiesAnyOf(p -> assertThat(p).doesNotExist(), p -> {
            try (Stream<Path> files = Files.list(p)) {
                assertThat(files.toList()).isEmpty();
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        });
        assertThat(tmpFoldersOf(id)).as("the temp folders of the live render are deleted").isEmpty();
        assertThat(after.getReportCount()).isEqualTo(1);
        assertThat(builds.count()).as("only the final render writes a trend point").isEqualTo(1);
        assertThat(after.getUpdatedAt()).as("the live render did not touch updated_at")
            .isEqualTo(completed.getUpdatedAt());
    }

    @Test
    @DisplayName("should not take a completion thread, and let two completions finish while a live render runs and another waits")
    void liveDoesNotUseCompletionThreads() throws Exception {
        final UUID a = runWithResults(1).getId();
        final UUID b = runWithResults(1).getId();
        final UUID c = runWithResults(1).getId();
        final UUID d = runWithResults(1).getId();
        live.signal(a);
        assertThat(gate.awaitEntered(10)).isTrue();
        live.signal(b);
        assertThat(live.status(b).orElseThrow().rendering()).as("queued").isTrue();

        service.complete(c);
        service.complete(d);

        assertThat(completion.awaitCompletion(c, 60)).isEqualTo(RunStatus.COMPLETED);
        assertThat(completion.awaitCompletion(d, 60)).isEqualTo(RunStatus.COMPLETED);
        assertThat(gate.calls.get()).as("the live render of b still waits").isEqualTo(1);
        gate.release.countDown();
        waitUntilIdle(a);
        waitUntilIdle(b);
        assertThat(gate.calls.get()).isEqualTo(2);
        assertThat(gate.max.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("should hold no lock of the run during the generation: compact, push, abort of another run and the commit count end at once")
    void noLockDuringGeneration() throws Exception {
        final UUID a = runWithResults(3).getId();
        final UUID other = runWithResults(1).getId();
        live.signal(a);
        assertThat(gate.awaitEntered(10)).isTrue();

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> store.compact(a));
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> pushResult(a));
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            store.commitCount(a);
        });
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            store.deleteRunIf(other, () -> true);
        });

        gate.release.countDown();
        waitUntilIdle(a);
    }

    @Test
    @DisplayName("should stop a queued live task when the run is not OPEN any more, and delete the zip of a render that loses to an abort")
    void finalWinsTheRace() throws Exception {
        final UUID a = runWithResults(1).getId();
        final UUID b = runWithResults(1).getId();
        live.signal(a);
        assertThat(gate.awaitEntered(10)).isTrue();
        live.signal(b);
        assertThat(live.status(b).orElseThrow().rendering()).as("queued").isTrue();
        service.complete(b);
        assertThat(completion.awaitCompletion(b, 60)).isEqualTo(RunStatus.COMPLETED);

        service.abort(a);
        gate.release.countDown();
        waitUntilIdle(a);
        waitUntilIdle(b);

        assertThat(gate.calls.get()).as("the queued task of b stopped before the generator").isEqualTo(1);
        assertThat(versions.highestNumber(b)).isZero();
        assertThat(versions.highestNumber(a)).as("the render of a deleted its zip").isZero();
        assertThat(runs.findById(a).orElseThrow().getLiveVersion()).isZero();
        assertThat(tmpFoldersOf(a)).isEmpty();
        assertThat(tmpFoldersOf(b)).isEmpty();
    }

    @Test
    @DisplayName("should run one render at a time for each run when 32 viewers ask at once (AC 2)")
    void singleFlightForOneRun() throws Exception {
        final UUID id = runWithResults(2).getId();
        final int threads = 32;
        final CyclicBarrier barrier = new CyclicBarrier(threads);
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            final List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    barrier.await();
                    return live.signal(id);
                }));
            }
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(gate.awaitEntered(10)).isTrue();
        assertThat(gate.current.get()).isEqualTo(1);

        gate.release.countDown();
        waitUntilIdle(id);

        assertThat(gate.calls.get()).isEqualTo(1);
        assertThat(gate.max.get()).isEqualTo(1);
        assertThat(runs.findById(id).orElseThrow().getLiveVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("should run one render at a time over all runs when max-concurrent is 1")
    void boundOverAllRuns() throws Exception {
        final UUID a = runWithResults(1).getId();
        final UUID b = runWithResults(1).getId();
        live.signal(a);
        assertThat(gate.awaitEntered(10)).isTrue();
        live.signal(b);
        assertThat(gate.entered.tryAcquire(1, TimeUnit.SECONDS)).as("the second run waits for a slot").isFalse();

        gate.release.countDown();
        waitUntilIdle(a);
        waitUntilIdle(b);

        assertThat(gate.calls.get()).isEqualTo(2);
        assertThat(gate.max.get()).isEqualTo(1);
        assertThat(viewers.lastLook(a)).isPresent();
    }

    @Test
    @DisplayName("should use an own executor and no type of the final path in the live classes")
    void structure() {
        assertThat(liveExecutor).isNotSameAs(completionExecutor);
        assertThat(((ThreadPoolExecutor) liveExecutor).getMaximumPoolSize()).isEqualTo(1);
        assertThat(((ThreadPoolExecutor) completionExecutor).getMaximumPoolSize())
            .isEqualTo(properties.getCompletionThreads());
        final List<Class<?>> forbidden = List.of(RunCompletionService.class, JpaReportService.class,
            AllureReportGenerator.class);
        final List<Class<?>> live = List.of(LiveRenderService.class, LiveReportGenerator.class,
            ru.iopump.qa.allure.service.LiveVersionStore.class, LiveRunController.class);
        for (Class<?> type : live) {
            for (Field field : type.getDeclaredFields()) {
                assertThat(forbidden).as(type.getSimpleName() + "." + field.getName()).doesNotContain(field.getType());
            }
            for (Constructor<?> constructor : type.getDeclaredConstructors()) {
                for (Class<?> parameter : constructor.getParameterTypes()) {
                    assertThat(forbidden).as(type.getSimpleName() + " constructor").doesNotContain(parameter);
                }
            }
        }
    }

    @Test
    @DisplayName("should not start a render for a run that nobody looks at (AC 1)")
    void noRenderWithoutLook() throws Exception {
        final UUID id = runWithResults(2).getId();
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(3))
            .untilAsserted(() -> assertThat(gate.calls.get()).isZero());
        assertThat(live.status(id).orElseThrow().rendering()).isFalse();
        gate.release.countDown();
    }
}
