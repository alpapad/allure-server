package ru.iopump.qa.allure.controller;

import org.mockito.invocation.InvocationOnMock;
import org.springframework.beans.factory.annotation.Autowired;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.helper.LiveReportGenerator;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.RunBatchRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import ru.iopump.qa.allure.service.HistoryService;
import ru.iopump.qa.allure.service.LiveRenderService;
import ru.iopump.qa.allure.service.LiveVersionStore;
import ru.iopump.qa.allure.service.MutableClock;
import ru.iopump.qa.allure.service.RunCompletionService;
import ru.iopump.qa.allure.service.RunFileStore;
import ru.iopump.qa.allure.service.RunService;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.doAnswer;

/** Helpers of the live render tests: open a live run, push results, a generator double that blocks. */
public abstract class LiveRenderTestBase extends RunApiTestSupport {

    protected static final String BASE_URL = "http://localhost:8080/";

    @Autowired
    protected RunService service;
    @Autowired
    protected RunCompletionService completion;
    @Autowired
    protected RunRepository runs;
    @Autowired
    protected RunBatchRepository batches;
    @Autowired
    protected JpaReportRepository reports;
    @Autowired
    protected HistoryService history;
    @Autowired
    protected LiveRenderService live;
    @Autowired
    protected LiveVersionStore versions;
    @Autowired
    protected RunFileStore store;
    @Autowired
    protected RunProperties properties;
    @Autowired
    protected MutableClock clock;

    private final AtomicInteger resultSeq = new AtomicInteger();

    protected void cleanDatabase() {
        batches.deleteAll();
        runs.deleteAll();
        history.deleteAll();
        reports.deleteAll();
        clock.set(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
    }

    protected RunEntity open(boolean liveEnabled) {
        final RunOpenRequest request = new RunOpenRequest();
        request.setPath(List.of("it", "live", UUID.randomUUID().toString()));
        request.setExternalId(UUID.randomUUID().toString());
        request.setLive(liveEnabled);
        final RunOpenRequest.ExecutorInfo info = new RunOpenRequest.ExecutorInfo();
        info.setReportName("Live build");
        request.setExecutorInfo(info);
        return service.openOrJoin(request, "ci", BASE_URL).run();
    }

    protected RunEntity openLive() {
        return open(true);
    }

    protected void pushResult(UUID runId) {
        final int n = resultSeq.incrementAndGet();
        final String uuid = UUID.nameUUIDFromBytes(("live-result-" + n + "-" + runId).getBytes(StandardCharsets.UTF_8))
            .toString();
        final String json = "{\"uuid\":\"" + uuid + "\",\"historyId\":\"h-" + n + "\",\"fullName\":\"t" + n
            + "\",\"name\":\"t" + n + "\",\"status\":\"passed\",\"stage\":\"finished\",\"start\":1700000000000,"
            + "\"stop\":1700000000010}";
        final byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        service.pushOne(runId, uuid + "-result.json", bytes.length, new ByteArrayInputStream(bytes), null);
    }

    protected void waitUntilIdle(UUID runId) {
        await().atMost(Duration.ofSeconds(60)).until(() -> !live.status(runId).orElseThrow().rendering());
    }

    protected List<String> tmpFoldersOf(UUID runId) throws IOException {
        final Path tmp = properties.getTmpDir();
        if (!Files.isDirectory(tmp)) {
            return List.of();
        }
        try (var list = Files.list(tmp)) {
            return list.map(p -> p.getFileName().toString()).filter(name -> name.contains(runId.toString())).toList();
        }
    }

    protected static void writeTinyZip(Path zip) throws IOException {
        Files.createDirectories(zip.toAbsolutePath().getParent());
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            out.putNextEntry(new ZipEntry("index.html"));
            out.write("<html>double</html>".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    /** A generator double. Each call waits for {@link #release} and counts the calls that run at the same time. */
    protected static final class Gate {
        public final CountDownLatch release = new CountDownLatch(1);
        public final Semaphore entered = new Semaphore(0);
        public final AtomicInteger current = new AtomicInteger();
        public final AtomicInteger max = new AtomicInteger();
        public final AtomicInteger calls = new AtomicInteger();

        public void install(LiveReportGenerator generator) {
            doAnswer(this::generate).when(generator).generate(any(), anyList(), anyMap(), any());
        }

        private Path generate(InvocationOnMock invocation) throws Exception {
            calls.incrementAndGet();
            max.accumulateAndGet(current.incrementAndGet(), Math::max);
            entered.release();
            try {
                assertThat(release.await(60, TimeUnit.SECONDS)).isTrue();
            } finally {
                current.decrementAndGet();
            }
            final Path zip = invocation.getArgument(0);
            writeTinyZip(zip);
            return zip;
        }

        public boolean awaitEntered(int seconds) throws InterruptedException {
            return entered.tryAcquire(seconds, TimeUnit.SECONDS);
        }
    }

    protected static void unchecked(IORunnable action) {
        try {
            action.run();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** An action that can throw an IOException. */
    protected interface IORunnable {
        void run() throws IOException;
    }
}
