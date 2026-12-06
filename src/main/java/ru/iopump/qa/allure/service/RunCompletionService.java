package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.controller.AllureReportController;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The final report of a run. A completion is: the status goes to COMPLETING (compare and set), then one work item
 * in the executor compacts the run, extracts a snapshot of its files, makes the report with
 * {@link JpaReportService#generate} and sets the status to COMPLETED. A push that arrives after the snapshot
 * re-opens the run at once.
 * <p>
 * No method is {@code @Transactional}. Each database step is one short transaction of the repository. File work
 * and the generation never run in a transaction.
 * <p>
 * This class does not depend on {@link RunService}.
 */
@Slf4j
@Service
public class RunCompletionService {

    /** The text of the error of an empty run. */
    static final String EMPTY_RUN_ERROR = "the run has no result files";
    static final String INCOMPLETE_MARK = " (incomplete)";
    private static final int MAX_ERROR = 1024;
    private static final long POLL_MS = 250;

    /** The answer of {@link #requestCompletion}: the status after the call, and if this call started the work. */
    public record CompletionRequest(RunStatus status, boolean started) {
    }

    private final RunRepository runs;
    private final RunFileStore store;
    private final JpaReportService reportService;
    private final JpaReportRepository reports;
    private final CacheManager cacheManager;
    private final ObjectMapper objectMapper;
    private final RunProperties properties;
    private final Clock clock;
    private final ExecutorService executor;

    /** The lock of a run with the number of work items that use it (queued or running). */
    private static final class RunLock {
        private final ReentrantLock lock = new ReentrantLock();
        private int users;
    }

    /** An entry exists as long as one work item of the run is queued or running. */
    private final ConcurrentHashMap<UUID, RunLock> runLocks = new ConcurrentHashMap<>();
    private final Set<UUID> compacting = ConcurrentHashMap.newKeySet();

    public RunCompletionService(RunRepository runs, RunFileStore store, JpaReportService reportService,
                                JpaReportRepository reports, CacheManager cacheManager, ObjectMapper objectMapper,
                                RunProperties properties, Clock clock,
                                @Qualifier("runCompletionExecutor") ExecutorService executor) {
        this.runs = runs;
        this.store = store;
        this.reportService = reportService;
        this.reports = reports;
        this.cacheManager = cacheManager;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.clock = clock;
        this.executor = executor;
    }

    ///// REQUEST /////

    /**
     * Starts the completion of a run: OPEN to COMPLETING, and also FAILED to COMPLETING when {@code explicit}
     * is true (a client calls {@code complete} again). It never re-opens a run. A run that is already COMPLETING
     * or COMPLETED, or dead, is not changed.
     *
     * @param explicit true for the {@code complete} call, false for the batch counter
     * @throws ResponseStatusException 404 when the run does not exist, 503 when the executor is full
     */
    public CompletionRequest requestCompletion(UUID runId, boolean explicit) {
        if (runs.casStatus(runId, List.of(RunStatus.OPEN.name()), RunStatus.COMPLETING.name(),
            clock.instant()) == 1) {
            submit(runId, RunStatus.OPEN);
            return new CompletionRequest(RunStatus.COMPLETING, true);
        }
        if (explicit && runs.casStatus(runId, List.of(RunStatus.FAILED.name()), RunStatus.COMPLETING.name(),
            clock.instant()) == 1) {
            submit(runId, RunStatus.FAILED);
            return new CompletionRequest(RunStatus.COMPLETING, true);
        }
        final RunStatus status = runs.findStatusById(runId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found"));
        return new CompletionRequest(status, false);
    }

    /**
     * Submits the work item of a run that is COMPLETING now. When the executor refuses, the status goes back to
     * {@code revertTo} and the call fails with 503.
     */
    public void submit(UUID runId, RunStatus revertTo) {
        if (!enqueue(runId)) {
            log.warn("Run {}: the completion executor is full, the run goes back to {}", runId, revertTo);
            runs.casStatus(runId, List.of(RunStatus.COMPLETING.name()), revertTo.name(), clock.instant());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "the server is busy; try again later");
        }
    }

    /** Queues the work item of a run. Returns false when the executor refuses it. */
    private boolean enqueue(UUID runId) {
        final RunLock runLock = retain(runId);
        try {
            executor.execute(() -> runWorkItem(runId, runLock));
            return true;
        } catch (RejectedExecutionException e) {
            release(runId);
            return false;
        }
    }

    /** Counts one more user of the lock of the run. The entry stays in the map while a user exists. */
    private RunLock retain(UUID runId) {
        return runLocks.compute(runId, (id, present) -> {
            final RunLock runLock = present == null ? new RunLock() : present;
            runLock.users++;
            return runLock;
        });
    }

    private void release(UUID runId) {
        runLocks.compute(runId, (id, present) -> {
            if (present == null) {
                return null;
            }
            present.users--;
            return present.users <= 0 ? null : present;
        });
    }

    /**
     * Waits until the run is not COMPLETING, or until the time ends. The wait polls the database, so it works
     * after a restart.
     *
     * @param waitSeconds the wait; a value above {@code allure.run.max-wait-seconds} is cut to that value
     * @return the last status that was read
     */
    public RunStatus awaitCompletion(UUID runId, int waitSeconds) {
        final long wait = Math.min(Math.max(waitSeconds, 0), properties.getMaxWaitSeconds());
        final long deadline = System.nanoTime() + wait * 1_000_000_000L;
        RunStatus status = statusOf(runId);
        while (status == RunStatus.COMPLETING) {
            final long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
            if (leftMs <= 0) {
                break;
            }
            try {
                Thread.sleep(Math.min(POLL_MS, leftMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            status = statusOf(runId);
        }
        return status;
    }

    private RunStatus statusOf(UUID runId) {
        return runs.findStatusById(runId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found"));
    }

    ///// COMPACTION /////

    /**
     * Compacts the run in the executor. One compaction runs for each run: a call for a run that is compacted
     * now does nothing. Call it only after the push released its read lock.
     */
    public void triggerCompaction(UUID runId) {
        if (!compacting.add(runId)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    store.compact(runId);
                } catch (RuntimeException e) {
                    log.warn("Run {}: compaction failed: {}", runId, e.toString());
                } finally {
                    compacting.remove(runId);
                }
            });
        } catch (RejectedExecutionException e) {
            compacting.remove(runId);
            log.debug("Run {}: compaction is not started, the executor is full", runId);
        }
    }

    ///// RECOVERY /////

    /**
     * After a restart: each COMPLETING run gets its success update when its report exists, else the final
     * generation runs again. OPEN runs need nothing: each segment is an atomic file, and the manifest loads when
     * it is needed.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void recoverOnStartup() {
        final List<UUID> ids;
        try {
            ids = runs.findCompletingIds();
        } catch (RuntimeException e) {
            log.warn("Recovery of the runs failed: {}", e.toString());
            return;
        }
        recoverAll(ids);
    }

    /**
     * Retries each run that is COMPLETING for {@code allure.run.completing-retry-minutes} or longer. A run with a
     * work item that is queued or running is skipped.
     */
    public void recoverStuck() {
        final Instant limit = clock.instant().minus(Duration.ofMinutes(properties.getCompletingRetryMinutes()));
        final List<UUID> ids = runs.findCompletingBefore(limit).stream()
            .filter(id -> !runLocks.containsKey(id)).toList();
        recoverAll(ids);
    }

    private void recoverAll(List<UUID> ids) {
        for (UUID id : ids) {
            try {
                recover(id);
            } catch (RuntimeException e) {
                log.warn("Run {}: recovery failed: {}", id, e.toString());
            }
        }
    }

    private void recover(UUID id) {
        final RunEntity run = runs.findById(id).orElse(null);
        if (run == null || run.getStatus() != RunStatus.COMPLETING) {
            return;
        }
        final UUID pending = run.getPendingReportUuid();
        final ReportEntity report = pending == null ? null : reports.findOneByUuid(pending).orElse(null);
        if (report != null) {
            if (runs.markCompleted(id, pending, clock.instant()) == 1) {
                log.info("Run {}: recovered, the report {} exists", id, pending);
                clearReportCache();
                reopenWhenNewerFiles(id, report);
            }
            return;
        }
        if (pending != null) {
            // The generation stopped before the report was saved: an orphan zip of the old id can exist.
            try {
                reportService.internalDeleteByUUID(pending);
            } catch (IOException | RuntimeException e) {
                log.warn("Run {}: the orphan report {} cannot be deleted: {}", id, pending, e.toString());
            }
        }
        log.info("Run {}: recovered, the final report is made again", id);
        if (!enqueue(id)) {
            // The run stays COMPLETING. A later call of recoverStuck tries again.
            log.warn("Run {}: the completion executor is full, the run stays COMPLETING and is retried", id);
        }
    }

    /** A file that arrived after the report was created is not in the report: the run is re-opened. */
    private void reopenWhenNewerFiles(UUID id, ReportEntity report) {
        final RunEntity fresh = runs.findById(id).orElse(null);
        if (fresh == null || fresh.getLastFileAt() == null) {
            return;
        }
        final Instant created = report.getCreatedDateTime().toInstant(ZoneOffset.UTC);
        if (fresh.getLastFileAt().isAfter(created) && runs.reopen(id, clock.instant()) == 1) {
            log.info("Run {}: files arrived after the report {} was created, the run is OPEN again", id,
                report.getUuid());
        }
    }

    ///// WORK ITEM /////

    private void runWorkItem(UUID runId, RunLock runLock) {
        final ReentrantLock lock = runLock.lock;
        lock.lock();
        try {
            complete(runId);
        } catch (RuntimeException e) {
            log.error("Run {}: the completion stopped with an unexpected error", runId, e);
            fail(runId, "the final report failed: " + e.getClass().getSimpleName());
        } finally {
            lock.unlock();
            release(runId);
        }
    }

    private void complete(UUID runId) {
        final RunEntity run = runs.findById(runId).orElse(null);
        if (run == null || run.getStatus() != RunStatus.COMPLETING) {
            log.info("Run {}: the completion is skipped, the run is not COMPLETING", runId);
            return;
        }
        if (run.getResultCount() <= 0) {
            log.warn("Run {}: no result files, the run is FAILED", runId);
            fail(runId, EMPTY_RUN_ERROR);
            return;
        }
        Path dir = null;
        try {
            store.compact(runId);
            ensureDiskSpace(run.getByteCount());
            Files.createDirectories(properties.getTmpDir());
            dir = Files.createTempDirectory(properties.getTmpDir(), runId + "-");
            final RunFileStore.Materialized snapshot = store.materialize(runId, dir);
            log.info("Run {}: snapshot of {} files, {} bytes", runId, snapshot.files(), snapshot.bytes());

            // The counters and the batches can change until now: read the run again.
            final RunEntity fresh = runs.findById(runId).orElse(run);
            final ExecutorInfo info = executorInfo(fresh, isIncomplete(fresh));
            final UUID reportUuid = UUID.randomUUID();
            if (runs.setPending(runId, reportUuid) == 0) {
                log.info("Run {}: the run is not COMPLETING any more, the generation is not started", runId);
                return;
            }
            // The generator deletes the folder (clearResults = true).
            reportService.generate(fresh.getPath(), List.of(dir), true, info, fresh.getBaseUrl(), reportUuid);
            finish(runId, reportUuid);
            clearReportCache();
            afterCompletion(runId, snapshot.commitCount());
        } catch (RunStorageFullException e) {
            log.warn("Run {}: no room for the final report: {}", runId, e.getMessage());
            fail(runId, "the server has no room for the final report");
        } catch (IOException | RuntimeException e) {
            log.error("Run {}: the final report failed", runId, e);
            fail(runId, "the final report failed: " + e.getClass().getSimpleName());
        } finally {
            if (dir != null) {
                deleteTree(dir);
            }
        }
    }

    /** The success update. One retry. An aborted run loses the new report. */
    private void finish(UUID runId, UUID reportUuid) {
        int changed;
        try {
            changed = runs.markCompleted(runId, reportUuid, clock.instant());
        } catch (RuntimeException e) {
            log.warn("Run {}: the success update failed, one more try: {}", runId, e.toString());
            changed = runs.markCompleted(runId, reportUuid, clock.instant());
        }
        if (changed == 1) {
            log.info("Run {}: COMPLETED with the report {}", runId, reportUuid);
            return;
        }
        final RunStatus status = runs.findStatusById(runId).orElse(null);
        log.warn("Run {}: the success update changed nothing, the status is {}; the new report {} is deleted",
            runId, status, reportUuid);
        try {
            reportService.internalDeleteByUUID(reportUuid);
        } catch (IOException | RuntimeException e) {
            log.warn("Run {}: the report {} cannot be deleted: {}", runId, reportUuid, e.toString());
        }
    }

    /** A push after the snapshot re-opens the run at once. Else the manifest is dropped from the memory. */
    private void afterCompletion(UUID runId, long snapshotCommits) {
        if (store.commitCount(runId) > snapshotCommits) {
            if (runs.reopen(runId, clock.instant()) == 1) {
                log.info("Run {}: files arrived during the generation, the run is OPEN again", runId);
            }
        } else {
            store.unload(runId);
        }
    }

    private void fail(UUID runId, String error) {
        final String text = error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR) : error;
        try {
            if (runs.markFailed(runId, text, clock.instant()) == 1) {
                log.warn("Run {}: FAILED: {}", runId, text);
            }
        } catch (RuntimeException e) {
            log.error("Run {}: cannot set the status FAILED: {}", runId, e.toString());
        }
    }

    ///// HELPERS /////

    /** True when batches are missing (with {@code expected_batches > 0}) or when the files were deleted. */
    static boolean isIncomplete(RunEntity run) {
        return (run.getExpectedBatches() > 0 && run.getDoneBatches() < run.getExpectedBatches())
            || run.getFilesDeletedAt() != null;
    }

    private ExecutorInfo executorInfo(RunEntity run, boolean incomplete) {
        final ExecutorInfo info = new ExecutorInfo();
        if (run.getExecutorInfo() != null && !run.getExecutorInfo().isBlank()) {
            try {
                final RunOpenRequest.ExecutorInfo stored =
                    objectMapper.readValue(run.getExecutorInfo(), RunOpenRequest.ExecutorInfo.class);
                info.setName(stored.getName());
                info.setType(stored.getType());
                info.setBuildName(stored.getBuildName());
                info.setBuildUrl(stored.getBuildUrl());
                info.setReportName(stored.getReportName());
            } catch (RuntimeException e) {
                log.warn("Run {}: the stored executor info cannot be read and is ignored: {}", run.getId(),
                    e.toString());
            }
        }
        if (incomplete) {
            final String base = info.getReportName() == null || info.getReportName().isBlank()
                ? run.getPath() + " #" + run.getExternalId()
                : info.getReportName();
            info.setReportName(base + INCOMPLETE_MARK);
        }
        return info;
    }

    private void ensureDiskSpace(long needed) throws IOException {
        Path existing = properties.getTmpDir().toAbsolutePath();
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return;
        }
        final FileStore fileStore = Files.getFileStore(existing);
        final long required = needed + properties.getMinFreeBytes();
        if (fileStore.getUsableSpace() < (required < 0 ? Long.MAX_VALUE : required)) {
            throw new RunStorageFullException("Free space is below the limit for the final report of a run");
        }
    }

    private void clearReportCache() {
        final Cache cache = cacheManager.getCache(AllureReportController.CACHE);
        if (cache != null) {
            cache.clear();
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("Cannot delete the folder '{}': {}", root.toAbsolutePath(), e.toString());
        }
    }
}
