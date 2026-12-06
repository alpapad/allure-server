package ru.iopump.qa.allure.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunBatchRepository;
import ru.iopump.qa.allure.repo.RunRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The scheduled jobs of the runs: the idle timeout and the retention. The scheduled methods only call the public
 * methods, so a test moves the {@link Clock} and calls them directly.
 * <p>
 * Each job catches {@link RuntimeException} for each run, logs it and goes on with the next run.
 * Order of the retention jobs: FAILED to EXPIRED, files of old COMPLETED runs, old rows, folder sweep.
 */
@Slf4j
@Component
public class RunMaintenance {

    /** A folder without a row is deleted only when it is older than this time (a row exists before the folder). */
    private static final Duration ORPHAN_AGE = Duration.ofDays(1);

    private final RunRepository runs;
    private final RunBatchRepository batches;
    private final RunFileStore store;
    private final RunCompletionService completionService;
    private final RunProperties properties;
    private final Clock clock;
    private final LiveVersionStore liveVersions;

    public RunMaintenance(RunRepository runs, RunBatchRepository batches, RunFileStore store,
                          RunCompletionService completionService, RunProperties properties, Clock clock,
                          LiveVersionStore liveVersions) {
        this.runs = runs;
        this.batches = batches;
        this.store = store;
        this.completionService = completionService;
        this.properties = properties;
        this.clock = clock;
        this.liveVersions = liveVersions;
    }

    @Scheduled(fixedDelayString = "${allure.run.idle-sweep-interval-seconds:60}",
        initialDelayString = "${allure.run.idle-sweep-interval-seconds:60}", timeUnit = TimeUnit.SECONDS)
    void scheduledIdleSweep() {
        idleSweep();
    }

    @Scheduled(fixedDelayString = "${allure.run.idle-sweep-interval-seconds:60}",
        initialDelayString = "${allure.run.idle-sweep-interval-seconds:60}", timeUnit = TimeUnit.SECONDS)
    void scheduledStuckSweep() {
        stuckSweep();
    }

    @Scheduled(fixedDelayString = "${allure.run.retention-interval-minutes:60}",
        initialDelayString = "${allure.run.retention-interval-minutes:60}", timeUnit = TimeUnit.MINUTES)
    void scheduledRetentionSweep() {
        retentionSweep();
    }

    /**
     * Completes each OPEN run that has no activity for {@code allure.run.idle-timeout-minutes}. The reference is
     * {@code updated_at}: a push, a batch call and a status change set it. So a batch call keeps a run alive. The
     * number of open runs is limited by {@code allure.run.max-open-runs}.
     */
    public void idleSweep() {
        final Instant now = clock.instant();
        final Instant limit = now.minus(Duration.ofMinutes(properties.getIdleTimeoutMinutes()));
        final List<UUID> ids;
        try {
            ids = runs.findIdleOpenIds(limit);
        } catch (RuntimeException e) {
            log.warn("The idle sweep cannot read the runs: {}", e.toString());
            return;
        }
        for (UUID id : ids) {
            try {
                // A push that arrived after the select changed updated_at: the update then changes nothing.
                if (runs.casIdle(id, limit, now) == 1) {
                    log.info("Run {}: no activity since {}, the idle timeout completes it", id, limit);
                    completionService.submit(id, RunStatus.OPEN);
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the idle sweep failed: {}", id, e.toString());
            }
        }
    }

    /** Retries each run that is COMPLETING for too long (for example after a refused start of the generation). */
    public void stuckSweep() {
        try {
            completionService.recoverStuck();
        } catch (RuntimeException e) {
            log.warn("The sweep of stuck completions failed: {}", e.toString());
        }
    }

    /** The retention jobs. */
    public void retentionSweep() {
        final Instant now = clock.instant();
        expireFailed(now);
        deleteFilesOfCompleted(now);
        deleteOldRows(now);
        sweepFolders(now);
    }

    private void expireFailed(Instant now) {
        final Instant limit = now.minus(Duration.ofDays(properties.getKeepFailedDays()));
        for (UUID id : runs.findFailedBefore(limit)) {
            try {
                if (runs.casStatus(id, List.of(RunStatus.FAILED.name()), RunStatus.EXPIRED.name(), now) == 1) {
                    log.info("Run {}: FAILED since {}, now EXPIRED", id, limit);
                    deleteFiles(id);
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the expiry of a FAILED run failed: {}", id, e.toString());
            }
        }
    }

    private void deleteFilesOfCompleted(Instant now) {
        final Instant limit = now.minus(Duration.ofDays(properties.getKeepFilesAfterCompleteDays()));
        for (UUID id : runs.findCompletedFilesBefore(limit)) {
            try {
                if (runs.markFilesDeleted(id, now) == 1) {
                    // A push that re-opened the run meanwhile keeps its files: the check runs under the write lock.
                    final boolean deleted = store.deleteRunIf(id, () -> runs.countCompletedWithDeletedFiles(id) > 0);
                    if (deleted) {
                        log.info("Run {}: the files of the completed run are deleted", id);
                    } else {
                        log.info("Run {}: the run was re-opened, its files are kept", id);
                    }
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the file retention failed: {}", id, e.toString());
            }
        }
    }

    private void deleteOldRows(Instant now) {
        final Instant limit = now.minus(Duration.ofDays(properties.getRowRetentionDays()));
        for (UUID id : runs.findTerminalBefore(limit)) {
            try {
                // The row goes first, with the time condition: a run that changed meanwhile is kept with its files.
                if (runs.deleteRow(id, limit) == 1) {
                    batches.deleteByRunId(id);
                    deleteFiles(id);
                    log.info("Run {}: the row is deleted, no change since {}", id, limit);
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the row retention failed: {}", id, e.toString());
            }
        }
    }

    private void sweepFolders(Instant now) {
        for (UUID id : store.runIds()) {
            try {
                // A tmp file of a live render that a crash stopped. A render that runs writes its file all the time.
                liveVersions.sweepTmp(id, now.minus(ORPHAN_AGE));
                final RunStatus status = runs.findStatusById(id).orElse(null);
                if (status == null) {
                    if (isOlderThanOrphanAge(id, now)) {
                        log.info("Run {}: the folder has no run row", id);
                        deleteFiles(id);
                    }
                } else if (status == RunStatus.ABORTED || status == RunStatus.EXPIRED) {
                    deleteFiles(id);
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the folder sweep failed: {}", id, e.toString());
            }
        }
    }

    private boolean isOlderThanOrphanAge(UUID id, Instant now) {
        final Path folder = properties.getDir().resolve(id.toString());
        try {
            return Files.getLastModifiedTime(folder).toInstant().isBefore(now.minus(ORPHAN_AGE));
        } catch (IOException e) {
            return false;
        }
    }

    private void deleteFiles(UUID id) {
        final Path folder = properties.getDir().resolve(id.toString());
        if (Files.exists(folder)) {
            log.info("Run {}: the files in '{}' are deleted", id, folder.toAbsolutePath());
        }
        store.deleteRun(id);
    }
}
