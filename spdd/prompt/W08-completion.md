# W08: Run completion and re-open (D8)

## Requirements

Let a run end in one final report: by a client signal (batch done, `complete`) or by an idle timeout. Let a file push to a finished run re-open it, so that the next completion makes a new report and a new trend point for the same run. Keep disk and database bounded (compaction, retention, sweeps). A restart must lose no file and no completion.

Boundary: W08 delivers completion, re-open, batches, compaction, retention and recovery. It does not render live pages (W09), has no UI banner (W10), no client (W11) and no incremental generator (W15). No native build in this task; native needs are noted for W16 (C-12).

### Decisions of this canvas

All decisions of the analysis (`spdd/analysis/W08-completion.md`, D-1 to D-18) stay. Each decision below is "(orchestrator, unattended)".

- **C-1 A push to a COMPLETED run whose files are deleted (`files_deleted_at` set): re-open, do not refuse.** Options: (a) re-open with only the new files and mark the next report "(incomplete)"; (b) refuse with 409. Choice: (a). Reason: Q1 says no 409 and no time window; Q17 and design 12.3 say a re-open after `keep-files-after-complete` makes a report from the new files only, marked "(incomplete)"; (b) would make a CI rerun fail for a reason that the client cannot fix. Rules: the re-open CAS is the same as for any COMPLETED run. `files_deleted_at` is NOT cleared. The manifest starts empty (the folder is gone); `loadCounters` recounts from the disk, so the counters are 0 plus the new push. The next completion marks the report "(incomplete)" because `files_deleted_at` is not null (analysis D-3). `report_count + 1`, `report_uuid` = the new report. The earlier report stays a normal report.
- **C-2 Trend point of a re-open holds old and new results.** The second completion materializes the compacted base zip (old results) plus the new segments (new results) into one folder, and `generate` writes history from that folder. So the second trend point has the old and the new results (new files win by name; same names replace). Only when `files_deleted_at` is set does the second point hold the new results only. The acceptance test must assert the result count of the second report (old + new) and the number of history rows of the path (2).
- **C-3 Unload after completion keeps the base.** `unload(runId)` drops only the in-memory manifest. The disk files stay until retention deletes them (C-8).
- **C-4 Package and names.** Use the packages of W07: `ru.iopump.qa.allure.service` (services, store), `.repo`, `.model`, `.properties`, `.controller`, `.entity`. New classes: `RunCompletionService`, `RunMaintenance`, `RunBatchEntity`, `RunBatchRepository`, `RunCompletionExecutorConfiguration` (beans `Clock`, executor), `RunNotAvailableException` only if the W07 exception set has no 409 type (check `RunService` for the existing one and reuse it).
- **C-5 Endpoints.** `POST /api/run/{runId}/batches/{batchId}/done` and `POST /api/run/{runId}/complete?waitSeconds=N` in `RunController`. Both return `RunResponse`. `complete` returns 202 for COMPLETING, 200 for COMPLETED, 409 for ABORTED and EXPIRED, 404 for an unknown run. A wait that ends with FAILED gives 500 with a problem detail without paths. `waitSeconds` is capped at `allure.run.max-wait-seconds` (120); a negative value or a non-number gives 400.
- **C-6 Failure rule for the success update.** If the success CAS changes 0 rows because the run is ABORTED: delete the new report with `JpaReportService.internalDeleteByUUID`, log, and do not change the run.
- **C-7 H2 and PostgreSQL SQL.** Use only: `INSERT ... SELECT ... WHERE NOT EXISTS`, `UPDATE ... SET x = (SELECT count(*) ...)`, `status IN (:list)`. No SQL `now()`; every time value is a parameter from the `Clock`.
- **C-8 Order of retention jobs** (D-13): FAILED to EXPIRED first, then delete files of old COMPLETED runs, then delete old rows, then the folder sweep. Each job catches `RuntimeException` for each run.
- **C-9 A refused push never re-opens a run.** The run goes back to OPEN only after the push stored its files and the counter update was refused because the run was COMPLETED or FAILED (method `reopenFinished` in `RunService`, then one more `addFiles`). A push that fails (too large, disk full, bad name, no file) leaves the run as it was. Reason: a refused push must not change the state (code review fix). (orchestrator, unattended)
- **C-10 The idle reference is `updated_at`, and a batch call keeps a run alive.** `recountDoneBatches` and a status change set `updated_at`, so a batch call (also a call that does not complete the run) resets the idle timer. `max-open-runs` limits the open runs. `setPending` and `markFilesDeleted` do not change `updated_at`. W09 must not change it. (orchestrator, unattended)
- **C-11 Waits hold no database connection.** `spring.jpa.properties.hibernate.connection.handling_mode` is `DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION` (`application.yaml`). A request that polls with `waitSeconds` does not hold a connection between the polls. `RunCompletionPoolTest` proves this with a small pool. `RunService.get` calls `EntityManager.clear()` before it reads, so a read sees the newest row. (orchestrator, unattended)
- **C-13 Retention rules.** Values 7 / 7 / 90 days. The files of a COMPLETED run are deleted when `completed_at < now - keep-files-after-complete-days` and (`files_deleted_at IS NULL OR files_deleted_at <= completed_at`); so a run that completed again after a deletion has files again. The job sets `files_deleted_at` (`markFilesDeleted`, keeps `updated_at`) and then calls `RunFileStore.deleteRunIf` with a fresh database check (`countCompletedWithDeletedFiles`) under the write lock; a re-open between the two steps keeps the files. The row retention deletes the row first (`deleteRow(id, limit)` with the guard `updated_at < :limit`), then the batch rows, then the files. (orchestrator, unattended)
- **C-14 Stuck completions.** A run that is COMPLETING for `allure.run.completing-retry-minutes` (30) or longer, with no queued or running work item, is retried by the scheduled `RunMaintenance.stuckSweep` (`RunCompletionService.recoverStuck`). A rejected submit during recovery keeps the run COMPLETING. (orchestrator, unattended)
- **C-15 Failure texts are generic.** The `error` of a FAILED run and the 500 of a failed wait contain no path and no exception message: "the run has no result files", "the server has no room for the final report", "the final report failed: <ExceptionClass>". A failed wait gives 500. (orchestrator, unattended)
- **C-12 Native metadata for W16 (note, not done now).** W16 must check, one by one: reflection for `RunBatchEntity` (JPA entity, `@IdClass` key `RunBatchEntity.Key`, same kind as `RunEntity`) and its enum column (`RunBatchStatus`, string, `varchar(16)`); the new plain fields of `RunProperties` (`allure.run.*`, `int`/`long`/`Path`); the `runCompletionExecutor` bean (a `ThreadPoolExecutor`, no reflection); the `@Scheduled` methods on `RunMaintenance` (`fixedDelayString` and `initialDelayString` with the placeholders `${allure.run.idle-sweep-interval-seconds:60}` and `${allure.run.retention-interval-minutes:60}` and `timeUnit`; Spring AOT registers them; confirm the placeholders resolve at run time); the `@EventListener(ApplicationReadyEvent)` recovery method; the `Clock` bean; the `CacheManager` use (no reflection); `RunResponse` has no new field. The new migration is covered by the resource pattern `db/migration/*`. `java.nio.file` and `java.util.zip` need no hint. W08 runs JVM tests only.

### Known gaps (recorded, not fixed in W08)

1. A skipped delete (the run was re-opened between `markFilesDeleted` and `deleteRunIf`) leaves `files_deleted_at` set. The next report of that run is then marked "(incomplete)" although the files are still there.
2. The API-token filter needs a second connection (the last-used stamp is written in its own transaction) while the request holds one. A very small connection pool can deadlock under simultaneous requests. This was in the code before W08. Follow-up task.

### Evidence (check results)

`./gradlew build` passed: 551 tests, 0 skipped; the golden tests and the PostgreSQL tests ran. `RunCompletionTest` proves: one report for each completion with `report_uuid` and `report_count`; a second `complete` changes nothing; a push after `complete` re-opens the run and the second report and trend point hold old and new results; the idle timeout at 60 minutes (`MutableClock`) with "(incomplete)" when batches are missing; a restart loses no file.

## Entities

```mermaid
classDiagram
direction TB

class RunEntity {
    +UUID id
    +RunStatus status
    +int expectedBatches
    +int doneBatches
    +UUID reportUuid
    +int reportCount
    +UUID pendingReportUuid
    +Instant completedAt
    +Instant reopenedAt
    +Instant filesDeletedAt
    +String error
    +Instant updatedAt
}

class RunBatchEntity {
    +UUID runId
    +String batchId
    +RunBatchStatus status
    +long fileCount
    +long byteCount
    +Instant createdAt
    +Instant doneAt
}

class RunBatchStatus {
    <<enumeration>>
    OPEN
    DONE
}

class RunProperties {
    +int idleTimeoutMinutes
    +int idleSweepIntervalSeconds
    +int compactAfterSegments
    +int completingRetryMinutes
    +int completionThreads
    +int maxWaitSeconds
    +int keepFailedDays
    +int keepFilesAfterCompleteDays
    +int rowRetentionDays
    +int retentionIntervalMinutes
}

class RunFileStore {
    <<interface>>
    +ensureLoaded(UUID, Consumer~RunCounts~)
    +deleteRunIf(UUID, BooleanSupplier) boolean
    +compact(UUID)
    +materialize(UUID, Path) Materialized
    +commitCount(UUID) long
    +unload(UUID)
    +runIds() Set~UUID~
}

class Materialized {
    <<record>>
    +long commitCount
    +int files
    +long bytes
}

class RunCompletionService {
    +requestCompletion(UUID, boolean) CompletionRequest
    +submit(UUID, RunStatus)
    +awaitCompletion(UUID, int) RunStatus
    +recoverOnStartup()
    +recoverStuck()
    +triggerCompaction(UUID)
}

class RunMaintenance {
    +idleSweep()
    +stuckSweep()
    +retentionSweep()
}

class RunService {
    +batchDone(UUID, String) RunEntity
    +complete(UUID) RunEntity
    +ensureAcceptsFiles(UUID, RunStatus)
}

class JpaReportService {
    +generate(path, dirs, clear, ExecutorInfo, baseUrl, UUID reportUuid) ReportEntity
}

RunEntity "1" -- "0..*" RunBatchEntity : batches (no FK)
RunService --> RunBatchEntity : upsert, done
RunService --> RunCompletionService : complete, done trigger
RunCompletionService --> RunFileStore : compact, materialize
RunCompletionService --> JpaReportService : generate
RunMaintenance --> RunCompletionService : idle completion
RunMaintenance --> RunFileStore : deleteRun, runIds
RunFileStore --> Materialized : returns
```

Conservative notes: `RunEntity`, `RunResponse`, `RunOpenRequest` and the `app_run` table do not change. `RunLimitException` and `RunProperties.maxSegments` are removed. `RunResponse` already has `doneBatches`; no new field.

## Approach

1. Completion flow (`RunCompletionService`):
   - `requestCompletion(UUID, boolean explicit)` does the CAS `OPEN -> COMPLETING` (`casStatus`); with `explicit` true (the `complete` call) it also does `FAILED -> COMPLETING`. The batch counter calls it with `explicit = false`, so a FAILED run is not retried by a batch call. It returns `CompletionRequest(status, started)` and submits one work item to `runCompletionExecutor` (`submit(runId, revertTo)`). The work item takes a per-run lock from a `ConcurrentHashMap<UUID, RunLock>`; a `RunLock` holds a `ReentrantLock` and a use count (`retain` and `release`). The entry is removed when the count is 0, so the map does not grow. One in-flight item for each run; W09 reuses it.
   - Work item: (1) if `result_count == 0`: FAILED with `error = "the run has no result files"` (D-11), stop. (2) `store.compact(runId)` (write lock). (3) `ensureDiskSpace` with `byte_count`. (4) `Files.createTempDirectory(tmpDir, runId + "-")`, then `store.materialize(runId, dir)` (read lock, snapshot and `commitCount`). (5) Build `ExecutorInfo` from `executor_info` JSON with the application `ObjectMapper`; apply the "(incomplete)" rule (analysis D-3). (6) Create `UUID reportUuid`, write `pending_report_uuid` (short transaction). (7) `generate(path, List.of(dir), true, executorInfo, baseUrl, reportUuid)`. (8) Success CAS `COMPLETING -> COMPLETED`: `report_uuid`, `report_count + 1`, `completed_at`, `pending_report_uuid = null`, `error = null`; retry once, log. (9) Clear cache `reports`. (10) If `store.commitCount(runId)` is greater than the snapshot value: CAS `COMPLETED -> OPEN` at once (set `reopened_at`); else `store.unload(runId)`. (11) `finally`: delete the temp folder.
   - Failure: FAILED, `error` (generic text, C-15; at most 1024 characters, no paths), clear `pending_report_uuid`, files stay.
   - `awaitCompletion` polls `findStatusById` every 250 ms until the status is not COMPLETING or the cap ends. No in-memory future; it works after a restart. It holds no connection between the polls (C-11).
2. Re-open: `RunService.ensureAcceptsFiles` and the `recheck` under the read lock only refuse a dead run (ABORTED, EXPIRED: 409); they never change the status (C-9). The re-open is the CAS `COMPLETED|FAILED -> OPEN` (`reopen`: sets `reopened_at`, `updated_at`; keeps `completed_at`, `report_uuid`, `files_deleted_at`) in `reopenFinished`. It runs only after the staged segment exists and `addFiles` returned 0 (`addFiles` accepts OPEN and COMPLETING only). Then `addFiles` runs once more and the files are committed. 0 rows of the CAS is not an error: read the status again (a dead run gives 409). `loadCounters` (via `ensureLoaded` with a callback, see Update Store) runs for COMPLETED and FAILED runs too, so `setCounters` also works for COMPLETED and FAILED. Open/join, batch done and complete never re-open (design 10.1). A push during COMPLETING is accepted; the `commitCount` check (step 10) re-opens the run.
3. Batches: a push with a batch id upserts the row and sets it OPEN (the batch goes back to "not done", Q18); then recounts `done_batches`. A push without a batch id writes no row. Batch done: validate the id, set the row DONE (create it if missing), recount; if the run is OPEN and `expected_batches > 0` and `done >= expected` then `requestCompletion`. COMPLETED and FAILED: 200, no change. ABORTED and EXPIRED: 409.
4. Idle timeout: `RunMaintenance.idleSweep()` runs by `@Scheduled(fixedDelayString = "${allure.run.idle-sweep-interval-seconds:60}000")`-style delay (use milliseconds computed in a `fixedDelayString` SpEL or a `SchedulingConfigurer`; implementation chooses) and reads `Clock`. `findIdleOpenIds(limit)` selects the ids; then `casIdle(id, limit, now)` (`UPDATE ... SET status='COMPLETING' WHERE status='OPEN' AND updated_at < :limit`) for each id (a fresh push wins). Each won id is submitted with `submit(id, OPEN)`. D-2 and C-10: `updated_at` is the idle reference; a push, a batch call and a status change set it; a live render (W09) must not change it. A second scheduled method `stuckSweep` (same interval) calls `recoverStuck` (C-14).
5. Compaction: `compact(runId)` under the write lock writes `base-<maxSeq>.zip` (tmp, fsync, atomic rename), points the manifest to it, deletes segments with `seq <= maxSeq`. The loader accepts `base-<seq>.zip` and deletes segments with a `seq` at or below the highest base seq. Triggers: at completion (inside the work item) and after a push when `segmentCount > compact-after-segments` (256), started after `Staged.close()` (no lock upgrade), single flight for each run in the same executor. `max-segments` and its 413 are removed.
6. Recovery (`@EventListener(ApplicationReadyEvent)` in `RunCompletionService.recoverOnStartup`, and `recoverStuck` for runs COMPLETING longer than `completing-retry-minutes`, skipping runs with an entry in `runLocks`): for each `COMPLETING` run: if `pending_report_uuid` has a `ReportEntity`, only the success update (`markCompleted`), clear the cache, and re-open the run when `last_file_at` is after the creation time of that report (`reopenWhenNewerFiles`); else delete the orphan report zip of `pending_report_uuid` (`internalDeleteByUUID`, errors logged) and run the final generation again in the executor. When the executor refuses the item, the run stays COMPLETING and `stuckSweep` tries again later. OPEN runs: nothing (the manifest loads lazily; each segment is an atomic rename, so no file is lost). The `@PostConstruct` of the store already removed `*.tmp` and `allure/tmp/*`.
7. Retention (`retentionSweep`, hourly; rules in C-13): FAILED with `updated_at < now - keep-failed-days` -> EXPIRED then `deleteRun`; COMPLETED with `completed_at < now - keep-files-after-complete-days` and (`files_deleted_at IS NULL OR files_deleted_at <= completed_at`) -> `markFilesDeleted` (keeps `updated_at`) then `deleteRunIf` with a fresh check; COMPLETED, ABORTED, EXPIRED with `updated_at < now - row-retention-days` -> `deleteRow(id, limit)` first (guard `updated_at < :limit`), then if one row was deleted: delete batch rows and `deleteRun`; folder sweep with `runIds()`: delete the folder of a run with no row (only if last-modified is older than one day) or with an ABORTED or EXPIRED row.
8. `generate` change: one new overload with `UUID reportUuid`; the old signature calls it with `null`. No other change in `JpaReportService`.
9. Error handling: reuse the W07 exception types and `GlobalExceptionHandler` mapping (400, 404, 409, 413, 507). Problem details never contain a path. New 500 for a failed wait uses a generic text (C-15).
10. Reads: `RunService.get` calls `EntityManager.clear()` and reads the row again. The push path reads only the status (`findStatusById`), never the entity, so it sees an abort or a completion at once.

## Structure

### Inheritance Relationships
1. `RunFileStore` interface gets `compact`, `materialize`, `commitCount`, `unload`, `runIds`; `ZipSegmentRunFileStore` implements them.
2. `RunBatchRepository extends JpaRepository<RunBatchEntity, RunBatchEntity.Key>` (embedded or `@IdClass` key `(runId, batchId)`).
3. `RunBatchEntity` is a JPA entity; `RunBatchStatus` is an enum stored as string.

### Dependencies
1. `RunService` depends on `RunRepository`, `RunBatchRepository`, `RunFileStore`, `RunProperties`, `Clock`, `RunCompletionService` (new constructor arguments).
2. `RunCompletionService` depends on `RunRepository`, `RunFileStore`, `JpaReportService`, `ReportRepository` (to find a report by uuid), `CacheManager`, `ObjectMapper`, `RunProperties`, `Clock`, executor `runCompletionExecutor`.
3. `RunMaintenance` (also `stuckSweep` through `RunCompletionService`) depends on `RunRepository`, `RunBatchRepository`, `RunFileStore`, `RunCompletionService`, `RunProperties`, `Clock`.
4. `RunController` injects `RunService` and `RunCompletionService` (for `awaitCompletion`).
5. Circular dependency: `RunService` -> `RunCompletionService` only. `RunCompletionService` must not depend on `RunService`.

### Layered Architecture
1. Controller: two endpoints, parameter validation, status mapping.
2. Service: `RunService` (state rules, batches, re-open), `RunCompletionService` (generation, recovery, compaction trigger), `RunMaintenance` (scheduled jobs).
3. Repository: `RunRepository` (new CAS and sweep queries), `RunBatchRepository`.
4. Data access: `ZipSegmentRunFileStore` (disk), Flyway migration.
5. Exception handling: existing `GlobalExceptionHandler`.

## Operations

### Create Migration - `run_batch`
1. File: `src/main/resources/db/migration/V20261206_1921__run_batch.sql` (sorts after `V20261206_1852__run.sql`, W00 convention).
2. Table `app_run_batch`: `run_id uuid NOT NULL`, `batch_id varchar(64) NOT NULL`, `status varchar(16) NOT NULL`, `file_count bigint NOT NULL DEFAULT 0`, `byte_count bigint NOT NULL DEFAULT 0`, `created_at timestamp(6) with time zone NOT NULL`, `done_at timestamp(6) with time zone`, `PRIMARY KEY (run_id, batch_id)`. No foreign key. Idempotent (`IF NOT EXISTS`). Runs on H2 and PostgreSQL.
3. Add the table to `MigrationChecks` / `FlywayH2MigrationTest` if they list tables.

### Create Entity and Repository - `RunBatchEntity`, `RunBatchStatus`, `RunBatchRepository`
1. Entity maps the table (types per W07 C-7). `file_count` and `byte_count` are updated by the push only if cheap; may stay 0 (not an acceptance criterion).
2. Repository methods (all `@Modifying(clearAutomatically = true)` native):
   - `insertIfAbsent(runId, batchId, status, now)`: `INSERT ... SELECT ... WHERE NOT EXISTS`.
   - `reopenBatch(runId, batchId)`: `UPDATE ... SET status='OPEN', done_at=NULL WHERE run_id=:r AND batch_id=:b AND status='DONE'`.
   - `markDone(runId, batchId, now)`: `UPDATE ... SET status='DONE', done_at=:now WHERE ... AND status='OPEN'`.
   - `countDone(runId)`: `SELECT count(*) ... WHERE status='DONE'`.
   - `deleteByRunId(runId)`.

### Update Repository - `RunRepository`
1. `recountDoneBatches(id, now)`: `UPDATE app_run SET done_batches = (SELECT count(*) FROM app_run_batch WHERE run_id=:id AND status='DONE'), updated_at=:now WHERE id=:id`.
2. `findIdleOpenIds(limit)`: `SELECT id FROM app_run WHERE status='OPEN' AND updated_at < :limit`.
3. Reuse `casStatus(id, from, to, now)` for OPEN/FAILED to COMPLETING and FAILED to EXPIRED; for the idle sweep add `casIdle(id, limit, now)` with the `updated_at < :limit` condition inside.
4. `markCompleted(id, reportUuid, now)`: `WHERE id=:id AND status='COMPLETING'`; sets `status`, `report_uuid`, `report_count = report_count + 1`, `completed_at`, `pending_report_uuid = NULL`, `error = NULL`, `updated_at`.
5. `markFailed(id, error, now)`: `WHERE status='COMPLETING'`.
6. `setPending(id, uuid)`: `WHERE status='COMPLETING'`; does not change `updated_at`.
7. `reopen(id, now)`: `status='OPEN', reopened_at=:now, updated_at=:now WHERE id=:id AND status IN ('COMPLETED','FAILED')`.
8. Retention: `findFailedBefore`, `findCompletedFilesBefore` (condition `files_deleted_at IS NULL OR files_deleted_at <= completed_at`), `findTerminalBefore` (COMPLETED, ABORTED, EXPIRED), `markFilesDeleted(id, now)` (`WHERE status='COMPLETED' AND (files_deleted_at IS NULL OR files_deleted_at <= completed_at)`; does not change `updated_at`), `countCompletedWithDeletedFiles(id)` (fresh check for `deleteRunIf`), `casStatus` for FAILED to EXPIRED, `deleteRow(id, limit)` (`WHERE id=:id AND status IN ('COMPLETED','ABORTED','EXPIRED') AND updated_at < :limit`; returns the number of rows).
9. `findCompletingIds()` for the recovery; `findCompletingBefore(limit)` for `recoverStuck`; `findStatusById(id)` (status only) for the push path and the wait.
10. `setCounters(id, files, results, bytes)` accepts the statuses OPEN, COMPLETING, COMPLETED and FAILED.
11. Every query takes time as a parameter; none uses SQL `now()`.

### Update Store - `RunFileStore`, `ZipSegmentRunFileStore`
1. `compact(UUID)`: as Approach 5. Failure is logged; nothing is deleted before the base is committed. No-op when `segmentCount <= 1` and the only segment is a base.
1a. `ensureLoaded(UUID, Consumer<RunCounts> onLoaded)`: the callback runs on every load of the manifest (also for a run with no segment, so the counters of a run with deleted files become 0), under the write lock, before the manifest is visible. `RunService.loadCounters` uses it to call `setCounters`. The default method `ensureLoaded(UUID)` returns the counts only when the run has segments.
1b. `deleteRunIf(UUID, BooleanSupplier)`: takes the write lock, runs the condition, and deletes the run like `deleteRun` only when it is true. Returns true when the files were deleted.
2. `materialize(UUID, Path targetDir)`: read lock; copy manifest and `commitCount` under the manifest monitor; extract the newest entry of each name to `targetDir/<name>`; resolve and check `startsWith(targetDir)`. Returns `Materialized`. Calls `ensureLoaded` first (loads the manifest after a restart or an unload).
3. `commitCount(UUID)`: per-manifest `AtomicLong`, incremented inside the `synchronized (manifest)` block of `commit`; 0 if not loaded. The call takes the write lock for a moment, so it waits for the running pushes: a push that has passed its counter update is counted before the check of the completion.
4. `unload(UUID)`: write lock; remove the manifest. A later `ensureLoaded` reloads it.
5. `runIds()`: names of the folders under `allure.run.dir` that parse as UUID.
6. `SEGMENT_NAME` accepts `base-<seq>.zip`. Loader deletes segments with `seq <= highest base seq`.
7. `maxSegments` and the class `RunLimitException` are removed (the file is deleted; `stage` has no segment limit).

### Update Service - `RunService`
1. Constructor gets `RunBatchRepository`, `Clock`, `RunCompletionService`. Replace timestamps with `clock.instant()` in `RunService` code.
2. `ensureAcceptsFiles(UUID, RunStatus)` and the `recheck` (`ensureAccepts`): refuse a dead run only (409). `reopenFinished` and `reopen` do the re-open after the files are staged (Approach 2, C-9). `loadCounters` calls `store.ensureLoaded(id, callback)` with `setCounters`. The `UnsupportedOperationException("re-open is added by W08")` is removed.
2a. `get(UUID)` calls `EntityManager.clear()` first (C-11). The push path reads the status with `findStatusById` (`statusOf`), not the entity.
3. After a successful push with a batch id: `insertIfAbsent`, `reopenBatch`, `recountDoneBatches` (D-4). After the commit and the counter update: if `store.segmentCount(id) > compactAfterSegments` call `completionService.triggerCompaction(id)` after `Staged.close()`.
4. `batchDone(UUID id, String batchId)`: per Approach 3 and C-5. Validates `batchId` with the existing batch pattern (400). It calls `requestCompletion(id, false)`.
5. `complete(UUID id)` delegates to `RunCompletionService.requestCompletion(id, true)`; states per C-5 and design 12.3.
6. The 413 branch for `max-segments` in `stageAndCountLocked` is removed.

### Create Service - `RunCompletionService`
1. Methods per Approach 1 and 6: `requestCompletion(UUID, boolean explicit)`, `submit(UUID, RunStatus revertTo)`, `awaitCompletion`, `triggerCompaction`, `recoverOnStartup`, `recoverStuck`. Not `@Transactional`; every DB step is one short transaction; file I/O never inside a transaction.
2. "(incomplete)" rule (analysis D-3): incomplete when (`expected_batches > 0` and `done_batches < expected_batches`) or `files_deleted_at` is not null. Name: `executorInfo.reportName` + " (incomplete)"; if `reportName` is blank, `"<path> #<externalId> (incomplete)"`. A complete run keeps the name as it is today. Do not fix `addExecutionInfo` here.
3. Convert `RunOpenRequest.ExecutorInfo` JSON to `io.qameta.allure.entity.ExecutorInfo` with the `ObjectMapper`; a null or invalid JSON gives an empty `ExecutorInfo` (log, no failure).
4. Executor bean `runCompletionExecutor` (in `RunCompletionExecutorConfiguration`): `ThreadPoolExecutor`, `allure.run.completion-threads` (2), bounded queue of 64, daemon threads named `run-completion-N`, shutdown at context close. A rejected submit from a request or the idle sweep: CAS the run back (OPEN or FAILED) and answer 503. A rejected submit during recovery keeps the run COMPLETING (C-14).
5. `AllureReportController.CACHE` becomes `public` (or the literal in one place) to clear the cache.

### Create Component - `RunMaintenance`
1. `idleSweep()`, `stuckSweep()` and `retentionSweep()` per Approach 4, 6 and 7. Public, no argument; they read `clock.instant()`. Scheduled methods only call them (`@Scheduled` with `fixedDelayString`, `initialDelayString` and `timeUnit`).
2. Intervals from `RunProperties`; tests set a large interval and call the methods.
3. Log each file deletion with the full path.

### Update `JpaReportService`
1. Add overload `generate(..., UUID reportUuid)`; the old method calls it with `null`; when not null, use it as the report id. No other change.

### Update Configuration
1. `Clock` bean (`Clock.systemUTC()`, `@ConditionalOnMissingBean`).
2. `RunProperties`: add the ten fields of the diagram with defaults 60 (idle timeout), 30 (completing retry), 60 (idle sweep seconds), 256, 2, 120, 7, 7, 90, 60 (retention interval minutes); remove `maxSegments`.
3. `application.yaml`: new keys with comments; remove `allure.run.max-segments`; set `spring.jpa.properties.hibernate.connection.handling_mode: DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION` (C-11).
4. Test configuration in `src/test`: a settable `Clock` bean (`@Primary`) in the pattern of `HistoryTestConfiguration`.

### Update Tests
1. Fix the call sites of `new RunService(...)` (`RunServiceTest` 3 places, `RunServicePostgresTest`) and `new ZipSegmentRunFileStore(properties)` (`RunApiConcurrencyTest`).
1a. Test classes: `RunCompletionTest` (service level, `RunTestClockConfiguration` with a settable clock), `RunCompletionApiTest` (HTTP), `RunCompletionPoolTest` (small connection pool: waits hold no connection), `RunServiceTest`, `RunServicePostgresTest`, `ZipSegmentRunFileStoreTest`, `MigrationChecks`.
2. Remove the two 413 tests for `max-segments` (`ZipSegmentRunFileStoreTest.maxSegments`, `RunServiceTest.maxSegments`).
3. New tests (JVM):
   - AC1 and AC2: two completions give two `ReportEntity` rows, `report_count = 2`, `report_uuid` = newest; a second `complete` on COMPLETED gives 200 and no new row; on COMPLETING gives 202.
   - AC3: push, complete, push a different result, complete: the second report has old + new results (assert the result count of the zip and 2 history rows for the path; trend point holds both); `reopened_at` set.
   - C-1: complete, run `retentionSweep` with the clock +8 days (`files_deleted_at` set, folder gone), push one result: run is OPEN, complete gives a report with only that result and the name ends " (incomplete)"; no 409.
   - AC4: `expectedBatches = 2`, one batch done; clock +59 min: no change; +61 min: `idleSweep` gives COMPLETING then COMPLETED; the name ends " (incomplete)". A run without `expectedBatches` has no mark. A run with all batches done by the done calls completes by count with no mark.
   - AC5: build a new store and service on the same folder and database after pushes; names, counters and the final report hold all files. Recovery: COMPLETING with `pending_report_uuid` of an existing report gives COMPLETED only; COMPLETING with no report runs the generation again.
   - FAILED re-open by push; open/join never re-opens; batch returns to not done on a push; done twice is idempotent; done on COMPLETED changes nothing.
   - Push during COMPLETING: the run re-opens after the generation (a blocking fake `generate` in the test).
   - Abort during COMPLETING: new report deleted, status stays ABORTED.
   - Empty run: FAILED with the error text; a later push re-opens.
   - Compaction: 300 pushes with parallel pushes, no deadlock; after compaction `segmentCount = 1`; a crash simulated between base rename and deletes loads correctly.
   - Retention: FAILED +8 days -> EXPIRED and files gone; COMPLETED +8 days -> files gone, row stays; +91 days -> row gone; folder with no row (older than 1 day) deleted; ABORTED folder deleted.
   - `RunServicePostgresTest` runs the new SQL when Docker exists.
4. Run: `./gradlew build -Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre` in the foreground; wait for the result.

## Norms

1. Annotation standards: entities `@Entity @Table`; services `@Service`; the maintenance component `@Component`; `@Scheduled` only on `RunMaintenance`; the recovery uses `@EventListener(ApplicationReadyEvent.class)`. `@Modifying(clearAutomatically = true)` on every update query.
2. Dependency injection: constructor injection, as in W07. No field injection.
3. Exception handling: reuse W07 types and `GlobalExceptionHandler`; no new handler unless the 500 and 503 mappings are missing. Problem details have no paths and no stack traces.
4. Data validation: batch id pattern as for push; `waitSeconds` range; state checks by CAS only (`UPDATE ... WHERE status = :expected`).
5. Logging: SLF4J; log each status change with the run id, each file deletion with the full path, each failed sweep item with the run id.
6. Time: new run code reads time only from the `Clock`. Old code (`ReportStore`, tokens) is not changed.
7. Transactions: no transaction around file I/O or `generate`; each DB step is short.
8. Documentation: Javadoc on new public methods; comments in `application.yaml` for every new key; text in ASD-STE100.

## Safeguards

1. Functional: one completion makes exactly one report; a second `complete` changes nothing; only a file push re-opens a run (COMPLETED, FAILED); a push to a COMPLETED run with deleted files re-opens it (C-1), it never returns 409; ABORTED and EXPIRED never re-open.
2. Performance: pushes are never blocked by a generation (only compaction, `commitCount` for a moment, `ensureLoaded` and `deleteRunIf` take the write lock); compaction is single flight for each run and starts after `Staged.close()`; the idle sweep is one indexed query each minute (check that `app_run` has an index on `status`; add one in the migration if W07 has none).
3. Security: the new endpoints are under `/api/run/**` and need an API token (W07 guard); no change in `SecurityConfiguration`. Extraction checks `startsWith(targetDir)`; entry names are already validated.
4. Integration: `generate` keeps its behavior for existing callers; the history, the active flag, the "latest" redirect and `history-level` work as for an upload. The cache `reports` is cleared after each success.
5. Business rules: a refused push never re-opens a run (C-9); "(incomplete)" only when batches are missing (with `expected_batches > 0`) or files were deleted; without `expected_batches` no mark. An empty run goes to FAILED, never to COMPLETED without a report. The idle timeout reference is `updated_at` (a batch call keeps a run alive, C-10); W09 must not change it.
6. Exception handling: errors map to 400, 404, 409, 413 (limits other than segments), 500 (failed wait), 503 (executor full); no paths or internals in a response; failure texts are generic (C-15); FAILED `error` has at most 1024 characters.
7. Technical: a request that waits holds no database connection (C-11); no `Instant.now()` in new run code; no SQL `now()`; no lock upgrade; temp folders live under `allure/tmp/` and are deleted in a `finally` and at startup; no native build.
8. Data: `app_run_batch` has no foreign key; rows are deleted with the run row; `files_deleted_at` is never cleared; `report_uuid` points to the newest report and `report_count` counts all reports of the run.
9. API: `POST .../batches/{b}/done` and `POST .../complete` are idempotent; `complete?waitSeconds` caps at `max-wait-seconds`; the response body is `RunResponse` and never changes its field names.
