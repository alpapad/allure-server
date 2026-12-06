# SPDD Analysis: W08 Run completion and re-open (D8)

Stage: analysis. Task key: W08. Depends on: W07 (done). Design: `docs/design/incremental-runs.md` sections 12, 13, 10.1, 11.2; decisions Q1, Q2, Q16, Q17, Q18, Q19 (section 19).

Earlier artifacts used: `spdd/analysis/W07-run-api.md`, `spdd/prompt/W07-run-api.md` (carry-overs C-1, C-2, C-3, C-13), `spdd/prompt/W03-history-in-db.md`, `spdd/prompt/W05-serve-zip.md` (generate path, `ReportStore`).

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W08-completion.md`.)

# W08: Run completion and re-open (D8)

**Depends on:** W07  
**Design:** `../incremental-runs.md`, Section 12, Q1, Q2, Q16, Q17, Q18  
**Estimate (agent time):** 15-25 min

## Scope

- `POST .../batches/{b}/done` with `expectedBatches`, and `POST .../complete?waitSeconds=`.
- Idle timeout: a run with no new file for 1 hour (`allure.run.idle-timeout-minutes`, default 60) completes;
  the report is marked "(incomplete)" if expected batches are missing (Decided (user, 2026-12-06), Q1/Q2).
  No `expire` choice.
- Final generation through the existing `generate` path (history, active flag, trend).
- Re-open (Decided (user, 2026-12-06), Q1): a file push to a COMPLETED (also timed-out) run sets it back to
  OPEN with its files. Its next completion makes a **new** report for the same run (a new trend point).
  No time window, no 409.
- Proposals (design section 10.1, 12.3): a file push to a FAILED run also re-opens it; open/join never
  re-opens a run; pushes during COMPLETING re-open the run after the generation.
- Batches after a re-open: a batch that pushes goes back to "not done" (proposal, Q18).
- Recovery after a server restart (`pending_report_uuid`).
- Retention: FAILED runs keep files 7 days, terminal rows deleted after 90 days (Q16); files of COMPLETED
  runs kept for `keep-files-after-complete` (proposal 7 days, Q17).

## Acceptance criteria

- [ ] One report for each completion; `report_uuid` points to the newest, `report_count` counts them.
- [ ] A second complete changes nothing.
- [ ] A push after complete re-opens the run; the next completion makes a second report and a second trend point that holds the old and the new results.
- [ ] Idle timeout after 60 minutes (fake clock) completes the run, with "(incomplete)" when batches are missing.
- [ ] A restart during an open run loses no file.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

Carried from W07 (see spdd/prompt/W07-run-api.md): compaction of run segments under the per-run write lock; remove the allure.run.max-segments stop-gap once compaction exists; app_run_batch table; sweep run dirs of ABORTED/EXPIRED runs; RunService.ensureAcceptsFiles is the hook for re-open.

## Facts checked in the code

| Fact | Where | Meaning for W08 |
|---|---|---|
| `JpaReportService.generate(path, List<Path> resultDirs, clearResults, ExecutorInfo, baseUrl)` takes result **folders**. It takes a per-path `ReentrantLock`, writes `executor.json` into `resultDirs.get(0)`, adds the DB history snapshot, writes the zip, saves report + history in one transaction, sets the previous report inactive, maps the "latest" redirect, applies `history-level`. It returns the `ReportEntity`. It is not `@Transactional` (NOT_SUPPORTED). | `service/JpaReportService.java:280-420` | The run's segments must be **materialized** into one folder, and that folder is the only element of `resultDirs`. `clearResults=true` deletes it. The generate call needs no change. It generates its own report uuid, so `pending_report_uuid` cannot be known before the call (see D-6). |
| `addExecutionInfo`: a blank `reportName` is not set to the report name (a bug: the second `if` sets `name`, not `reportName`). | `JpaReportService.java:466-473` | W08 sets `reportName` itself when it needs the "(incomplete)" mark. W08 does not fix this bug. |
| `RunFileStore` has `ensureLoaded, stage, commit, discard, find, names, segmentCount, deleteRun, sweepStale`. Manifest in memory (`name -> Entry(seq,size,crc,segment)`), per-run `ReentrantReadWriteLock`, push holds the read lock from `stage` to `close()`. `SEGMENT_NAME = (\d+)-.*\.zip`. | `service/RunFileStore.java`, `ZipSegmentRunFileStore.java` | No `compact`, no `materialize`, no list of run folders. `base-<seq>.zip` does **not** match `SEGMENT_NAME`: the loader pattern must change. |
| `RunService.ensureAcceptsFiles(run)` -> `ensureAcceptsStatus`: COMPLETED and FAILED throw `UnsupportedOperationException("re-open is added by W08")`. `RunStatus.acceptsFiles()` is true for OPEN and COMPLETING only. `repository.addFiles` has `WHERE status IN ('OPEN','COMPLETING')`. | `RunService.java:386-403`, `RunRepository.java:53-61` | The re-open goes into this one method (CAS to OPEN). `addFiles` stays as it is; a race with a completion that lands between the re-open and `addFiles` needs one retry (see D-5). |
| `RunRepository` has `casStatus(id, from, to, now)`, `findStatusById`, `setCounters` (OPEN/COMPLETING only), `countByStatusIn`. No query for the idle sweep, for retention, or for batches. | `repo/RunRepository.java` | New native `UPDATE`/`SELECT` methods. |
| `app_run` already has all columns (`done_batches`, `report_uuid`, `report_count`, `pending_report_uuid`, `files_deleted_at`, `completed_at`, `reopened_at`, `error`, `last_file_at`, `updated_at`). `app_run_batch` does not exist. Latest migration is `V20261206_1852__run.sql`. | `db/migration/` | One new migration for `app_run_batch` only. No `ALTER` of `app_run`. |
| There is **no `Clock` bean** and no test clock. All code uses `Instant.now()` (`RunService` has none now, the `now` comes from the callers; `ReportStore.sweepStale` uses `Instant.now()`). | grep over `src` | W08 adds one `Clock` bean (`Clock.systemUTC()`, `@ConditionalOnMissingBean`). The new run code reads time only from it. A test config provides a settable `Clock` as `@Primary` (the pattern of `HistoryTestConfiguration`). |
| Scheduling: `@EnableScheduling` is already on `CleanUpServiceConfiguration` (trigger task, daily). `ReportStore.sweepOnStartup` is an `@EventListener(ApplicationReadyEvent.class)`. `ZipSegmentRunFileStore.init` (`@PostConstruct`) deletes `*.zip.tmp` and `allure/tmp/*`. | `CleanUpServiceConfiguration.java`, `ReportStore.java:254` | Use `@Scheduled(fixedDelayString=...)` on a new component (scheduling is already on). Use `ApplicationReadyEvent` for the restart recovery. The startup sweep of `tmp` already ran when the recovery starts. |
| Cache of reports: `AllureReportController.CACHE = "reports"` (package-private constant). `JpaReportService` does not touch the cache. | `AllureReportController.java:65` | The completion service clears the cache `reports` through `CacheManager` (design 12.2 step 3). The constant must be made visible. |
| `RunOpenRequest.ExecutorInfo` (nested, strings) is stored as JSON text in `executor_info`. `JpaReportService.generate` needs `io.qameta.allure.entity.ExecutorInfo`. | `model/RunOpenRequest.java`, `JpaReportService.java:6` | Convert with the application `ObjectMapper` (the field names `name, type, buildName, buildUrl, reportName` match). |
| `RunService` is built with `new` in `RunServiceTest` (3 places), `RunServicePostgresTest` and uses `new ZipSegmentRunFileStore(properties)` in `RunApiConcurrencyTest`. | `src/test` | A new constructor argument breaks these tests. The implementation updates them. |
| `max-segments`: `RunProperties.maxSegments`, `RunLimitException` thrown in `stage`, caught in `RunService.stageAndCountLocked` (413), tests `ZipSegmentRunFileStoreTest.maxSegments`, `RunServiceTest.maxSegments`, `application.yaml` line 154. | grep | All of these are removed with the compaction. |

## Domain Concept Identification

### Existing Concepts (from codebase)
- **Run** (`RunEntity`, `app_run`): one CI build for one report path. Status OPEN, COMPLETING, COMPLETED, FAILED, ABORTED, EXPIRED. Owns the segments and the counters. W08 adds the transitions COMPLETING, COMPLETED, FAILED and the re-open.
- **Segment / manifest** (`RunFileStore`): the stored result files of a run. W08 adds compaction, materialization and a commit counter.
- **Report** (`ReportEntity`, one zip) and **history** (`HistoryService`, DB): made by `JpaReportService.generate`. One completion = one `generate` call = one report = one trend point.
- **Report cache** `reports` and the "latest" redirect: refreshed after a new report.
- **Scheduling** (`@EnableScheduling`) and **startup hook** (`ApplicationReadyEvent`).

### New Concepts Required
- **Batch** (`app_run_batch`, PK `(run_id, batch_id)`, status OPEN or DONE): one CI step that pushes files. "Done" is a signal of the client. `app_run.done_batches` = number of DONE rows.
- **Completion** (`RunCompletionService`): the final generation of a run in its own executor thread, with a snapshot, success and failure paths.
- **Re-open**: CAS COMPLETED or FAILED to OPEN on a file push.
- **Idle sweep**: a scheduled job that completes OPEN runs with no activity for `allure.run.idle-timeout-minutes`.
- **Retention jobs**: FAILED to EXPIRED after `keep-failed`, files of COMPLETED runs deleted after `keep-files-after-complete`, rows deleted after 90 days, orphan run folders deleted.
- **Recovery**: startup handling of runs in COMPLETING.
- **Clock**: the injected time source.
- **Incomplete mark**: " (incomplete)" at the end of the report name.

### Key Business Rules
- One completion makes exactly one report. `report_uuid` = newest, `report_count` = number of reports (Q1).
- `complete` is idempotent: COMPLETING gives 202, COMPLETED gives 200 and changes nothing (design 12.3).
- Only a file push re-opens a run (COMPLETED, FAILED). Open/join, batch done and complete never re-open it (design 10.1).
- A batch that pushes goes back to "not done" (Q18). A batch done on a COMPLETED run changes nothing.
- Completion triggers: explicit `complete`; `done_batches >= expected_batches` (only when `expected_batches > 0`); the idle timeout. No `expire` choice (Q2).
- The final report is a snapshot of the files at the time of the completion; files that arrive after the snapshot make the run re-open at once (design 12.2).
- Status changes use CAS only (`UPDATE ... WHERE status = :expected`).
- Files of a FAILED run stay for 7 days (`keep-failed`), then EXPIRED (Q16). Files of a COMPLETED run stay for `keep-files-after-complete` (7 days, Q17). Rows of COMPLETED, ABORTED and EXPIRED runs are deleted 90 days after the last change (Q16). A re-open after the files are gone makes a report from the new files only, marked "(incomplete)" (Q17).
- The `max-segments` stop-gap must be removed in the same task that adds compaction (W07 C-13).

## Strategic Approach

### Solution Direction
- Keep `JpaReportService.generate` unchanged. A new `RunCompletionService` does: CAS to COMPLETING, then in an executor thread: compact (write lock), materialize the effective files into a folder under `allure/tmp/`, call `generate` with that folder and `clearResults=true`, then one CAS update that sets COMPLETED, `report_uuid`, `report_count + 1`, `completed_at`, clears `error` and `pending_report_uuid`. Then clear the cache, check for pushes after the snapshot (re-open), drop the manifest from memory.
- `RunService.ensureAcceptsFiles` re-opens COMPLETED and FAILED runs. `RunService` also records the batch of each push (batch row upsert, DONE goes back to OPEN) when a batch id is present.
- One scheduled component (`RunMaintenance`) with an idle sweep (every minute) and a retention sweep (every hour). Both read time from the `Clock` and have a public method with the "now" taken from the clock, so tests move the fake clock and call the method.
- One new Flyway migration for `app_run_batch` (PostgreSQL SQL that also runs on H2, idempotent, W00 rules).
- Compaction lives in the file store (new `compact`, `materialize`, `commitCount`, `unload`, `runIds` methods), runs under the per-run write lock, and replaces the stop-gap.

### Key Design Decisions

All are "(orchestrator, unattended)": no user is available, the choice follows the design doc or the smallest safe behavior.

- **D-1 Time source: one `Clock` bean.** Trade-off: touching `Instant.now()` in old code (not needed) vs. new code only. Decision: new and changed run code (`RunService` timestamps, completion, maintenance) uses the `Clock`; old code (`ReportStore`, tokens) is not changed. Reason: the acceptance criterion needs a fake clock only for the idle timeout. `RunService` gets the `Clock` as a constructor argument.
- **D-2 Idle reference = `updated_at`.** The design says "no new file and no batch call". `addFiles`, the batch calls, the re-open and every status change already set `updated_at`. The sweep selects `status = 'OPEN' AND updated_at < :limit`. No new column. Rule for W09: a live render must **not** touch `updated_at` (a render is not activity). `setCounters` does not touch it (it runs at load, not at activity).
- **D-3 "(incomplete)" by state, not by trigger.** The design marks the idle timeout case only. But the trigger is not stored, and a restart recovery would lose it. Rule: the final generation marks the report "(incomplete)" when (`expected_batches > 0` and `done_batches < expected_batches`) or `files_deleted_at` is not null (Q17). Without `expected_batches` there is no mark (design 12.1). Explicit `complete` with missing batches is marked too; it is true (the batches are not done) and the same rule applies after a restart. The name is `executorInfo.reportName` + " (incomplete)"; when `reportName` is blank, the base is `"<path> #<externalId>"`. The mark is applied only when the report is incomplete, so the normal case keeps the existing behavior of `/api/report`.
- **D-4 Batch rows are written at open/join (when `batch` is set) and at every push with a batch id.** Q18 says a pushing batch goes back to "not done". Not done: open/join does not mark a batch "not done" on a COMPLETED run (design 10.1). Batch done for a batch that has no row creates the row as DONE (a client can call done for a batch that never pushed). A push without a batch id records no batch row; the run then completes only by `complete` or the idle timeout (documented).
  - The upsert uses `INSERT ... SELECT ... WHERE NOT EXISTS` or target-less `ON CONFLICT DO NOTHING` (Q15), then `UPDATE ... SET status='OPEN', done_at=NULL WHERE status='DONE'`. After each change `done_batches` is recounted by one `UPDATE app_run SET done_batches = (SELECT count(*) ...)`. Cost: 2-3 short statements for each push with a batch. Optimization (a per-run in-memory set of batches that are known OPEN) is left to the implementation if a test shows a problem; not needed now.
  - The trigger `done_batches >= expected_batches` is checked only after a **done** call, only when status is OPEN and `expected_batches > 0`.
- **D-5 Re-open inside `ensureAcceptsFiles` with one retry.** CAS `COMPLETED|FAILED -> OPEN` (sets `reopened_at`, `updated_at`; `completed_at` and `report_uuid` stay; `error` stays until the next completion). A CAS that returns 0 rows is not an error (a parallel push did it); read the status again. A push whose `addFiles` is refused because a completion moved COMPLETING to COMPLETED between the re-open and the counter update gets one retry that re-opens again; a second failure is the existing 409/413 logic. The re-open also resets the in-memory state: if the manifest is loaded, nothing to do; if not, `loadCounters` recounts from the disk after the re-open (so a run whose files were deleted starts with 0).
- **D-6 `pending_report_uuid`.** `generate` creates its own uuid, so the service cannot write it before the call without a change of `generate`. Options: (a) add an optional `UUID reportUuid` parameter to `generate` (design 12.2 shows this signature), (b) a callback, (c) find the report after a crash by other means. Decision: (a), as the design says: a new overload `generate(path, resultDirs, clearResults, executorInfo, baseUrl, reportUuid)`; the old signature calls it with `null`. The service stores the uuid in `pending_report_uuid` before the call. The rest of the method does not change. Existing tests keep passing.
- **D-7 Restart recovery** (`ApplicationReadyEvent`, after the file-store sweep of `@PostConstruct`):
  - `COMPLETING` run with `pending_report_uuid` and a `ReportEntity` with that uuid: only the success update (COMPLETED, `report_uuid`, `report_count + 1`).
  - `COMPLETING` run with no such report (crash before the commit): the zip, if any, is an orphan; `ReportStore.sweepStale` handles it; run the final generation again in the executor. A recovery that fails gives FAILED.
  - `OPEN` runs: nothing to do. The manifest is rebuilt lazily by `ensureLoaded` at the first push, from the central directories; counters are rewritten (W07). No file is lost because each segment is an atomic rename (W07).
  - `*.tmp` and `allure/tmp/*` are already removed by W07 `init`. A materialized folder is in `allure/tmp/`, so it is removed too.
- **D-8 Compaction.** New `RunFileStore.compact(UUID runId)`: under the **write** lock, write `base-<maxSeq>.zip` with the newest entry of each name (via `ZipReportOutput`: tmp, fsync, atomic rename), update the manifest to point to the base segment, delete the segments with `seq <= maxSeq`, set `segments = 1`. A crash between the rename and the deletes leaves old segments below the base seq: the loader reads in `seq` order, so the result is the same, and the loader deletes segments with `seq` <= the highest `base-` seq. `SEGMENT_NAME` changes to accept `base-<seq>.zip`. A failure is logged and keeps the segments (nothing is deleted before the base is committed).
  - Triggers: (1) at completion (inside the completion thread, before the materialization); (2) after a push when `segmentCount > allure.run.compact-after-segments` (default **256**, design 11.2), started **after** `Staged.close()` (the write lock cannot be taken while the push holds the read lock: lock upgrade would deadlock). It runs in the same completion executor, single flight for each run (a `Set<UUID>` of runs in compaction; a trigger for a run in compaction is dropped). Pushes of that run wait for the write lock while it runs; accepted (bounded by 256 small segments; the cost is a rewrite of the run's data).
  - Remove: `maxSegments`, `RunLimitException` use in `stage`/`RunService` (the class may stay only if nothing uses it; remove it if unused), the `application.yaml` key, and the two tests of the 413. Add `compact-after-segments` with a comment.
- **D-9 Materialization.** New `RunFileStore.materialize(UUID runId, Path targetDir)` returns a record `(long commitCount, int files, long bytes)`. It takes the **read** lock (excludes compaction, allows pushes), copies the manifest (name -> entry) and `commitCount` under the manifest monitor, then extracts each newest entry to `targetDir/<name>` (names are already validated `RunFileNames`, so no traversal; still resolve and check `startsWith`). `commitCount` is a per-manifest `AtomicLong` that `commit` increments. After the generation the service compares: if `commitCount` is higher, a push arrived after the snapshot; the run is re-opened (CAS COMPLETED to OPEN) at once. A `seq` comparison is **not** used, because a push with a lower `seq` can commit after the snapshot. The target folder is `Files.createTempDirectory(tmpDir, runId + "-")`; a disk check (`ensureDiskSpace`) is done with `byte_count` first. The folder is deleted by `generate(clearResults=true)` and again in a `finally`.
- **D-10 Executor.** A dedicated `ThreadPoolExecutor` (bean `runCompletionExecutor`) with `allure.run.completion-threads` (default 2) and a bounded queue; a daemon thread factory with a name prefix; closed at shutdown. Same pool for compaction. One in-flight work item for each run (a `ConcurrentHashMap<UUID, ReentrantLock>` per-run lock shared with W09 live renders later: W09 reuses it). `complete?waitSeconds=N`: N is capped at `allure.run.max-wait-seconds` (default 120; proposal); the request thread polls the status in the DB every 250 ms until it is not COMPLETING or the time ends. Polling needs no in-memory future and works after a restart.
- **D-11 Complete semantics.**
  - OPEN: CAS to COMPLETING, submit, 202 (or 200 if the wait ends with COMPLETED).
  - COMPLETING: 202 (or wait).
  - COMPLETED: 200, no change.
  - FAILED: CAS to COMPLETING, run again (design 12.1: "`complete` can be called again").
  - ABORTED, EXPIRED: 409.
  - After a wait that ends with FAILED: 500 with a problem detail without paths ("the final report failed"). Without a wait the answer stays 202 and the client reads the status.
  - A run with `result_count == 0` at completion: no `generate` (the generator cannot make a useful report from nothing); the run goes to FAILED with `error = "the run has no result files"`; a later push re-opens it. The idle timeout on a run with no results also gives this FAILED (then EXPIRED after 7 days). Reason: no report with no data; no silent COMPLETED without a report.
- **D-12 Batch done endpoint.** `POST /api/run/{runId}/batches/{batchId}/done`: validate `batchId` with the batch pattern (400); 404 run; 409 ABORTED/EXPIRED; COMPLETED, FAILED: 200 and no change (no batch row change; design says no change); OPEN, COMPLETING: set the batch DONE, recount `done_batches`; if OPEN and `expected_batches > 0` and `done >= expected` then the same path as `complete` (CAS to COMPLETING and submit). Response: the `RunResponse` (status shows COMPLETING or not). Done twice is idempotent. `RunResponse` already carries `doneBatches`; it also needs a field for the incomplete mark? No: the mark is in the report name only.
- **D-13 Retention (`RunMaintenance.retentionSweep`, hourly, `allure.run.retention-interval-minutes` default 60).**
  - FAILED with `updated_at < now - keep-failed` (`allure.run.keep-failed-days`, default 7): CAS to EXPIRED, then `deleteRun`.
  - COMPLETED with `completed_at < now - keep-files-after-complete` (`allure.run.keep-files-after-complete-days`, default 7) and `files_deleted_at` null: `deleteRun` (files and manifest), set `files_deleted_at = now`. The row stays.
  - Rows of COMPLETED, ABORTED, EXPIRED with `updated_at < now - allure.run.row-retention-days` (default 90): `deleteRun`, delete batch rows, delete the row. COMPLETED re-open sets `updated_at`, so "last change" holds.
  - Folder sweep (carry-over of W07 C-13 (4)): list the run folders (new `RunFileStore.runIds()`); for each folder whose id has no row, or whose row is ABORTED or EXPIRED, call `deleteRun`. A folder with no row is deleted only when its last-modified time is older than one day (a row is always inserted before the folder exists, so this is a safety margin). Each deletion is logged with the full path.
  - Every sweep catches `RuntimeException` for each run, logs it, and goes on with the next run.
- **D-14 Properties** (`RunProperties`, `application.yaml` with comments): `idle-timeout-minutes` 60, `idle-sweep-interval-seconds` 60, `compact-after-segments` 256, `completion-threads` 2, `max-wait-seconds` 120, `keep-failed-days` 7, `keep-files-after-complete-days` 7, `row-retention-days` 90, `retention-interval-minutes` 60. `max-segments` is removed. Scheduled methods read the interval from the properties; tests set a large interval and call the sweep method directly.
- **D-15 Memory of finished runs.** After a successful completion, if `commitCount` has not changed, `store.unload(runId)` drops the manifest (under the write lock). A later push or re-open reloads it (`ensureLoaded`) and recounts the counters. This keeps memory bounded for COMPLETED runs.
- **D-16 Migration.** `V<date -u +V%Y%m%d_%H%M>__run_batch.sql`, sorts after `V20261206_1852__run.sql`: `app_run_batch (run_id uuid NOT NULL, batch_id varchar(64) NOT NULL, status varchar(16) NOT NULL, file_count bigint NOT NULL DEFAULT 0, byte_count bigint NOT NULL DEFAULT 0, created_at ..., done_at ..., PK (run_id, batch_id))`. No foreign key (W00/W07 rule). `file_count` and `byte_count` of a batch are updated by the push (design 10.2 "per-batch counters") only if cheap: proposal is to keep the columns and update them in the same upsert statement; the implementation may leave them 0 if it adds a measurable cost (not an acceptance criterion). An entity `RunBatchEntity` and a repository. `MigrationChecks` and the Hibernate `validate` must pass.
- **D-17 Cache and redirect.** After the success update: `CacheManager.getCache("reports").clear()` (make the constant in `AllureReportController` public or use the literal in one place). The redirect map is set by `generate`.
- **D-18 Security.** The new endpoints are under `/api/run/**`: the guard filter and the matcher of W07 already cover them (token only). No change in `SecurityConfiguration`.

### Alternatives Considered
- **Generate straight from the segments (no extraction):** needs the fork's `ResultsSource`; the design says extraction now, direct read later (W15). Rejected for W08.
- **Plain `Instant.now()` and a sleeping test:** rejected; a 60-minute idle timeout cannot be tested, and the task asks for a fake clock.
- **Spring `@Scheduled` with `fixedRate` and a one-shot `TaskScheduler` per run for the idle timeout:** rejected; one sweep job is simpler, survives a restart (state is in the DB) and needs no timer cleanup.
- **A new column `last_activity_at`:** rejected for now (D-2); `updated_at` is enough as long as W09 does not touch it. The canvas states this as a constraint for W09.
- **Store the completion trigger to decide "(incomplete)":** rejected (D-3); the state rule is the same after a restart.
- **Hold the write lock during the whole generation:** rejected; it would block all pushes during the render. Only compaction takes the write lock; the materialization takes the read lock; the snapshot check handles later pushes.
- **Mark the batch "not done" at open/join with a batch id (shorter race window, Q18):** rejected; the design forbids a re-open by open/join (10.1).

## Risk & Gap Analysis

### Requirement Ambiguities
- **Trigger and the "(incomplete)" rule:** the task names only the idle timeout; D-3 widens it to all triggers by state. Reason: the trigger is not stored; restart recovery needs the same answer. Low risk; the canvas states it.
- **Report name when `reportName` is blank:** the task does not say. D-3 proposes `"<path> #<externalId> (incomplete)"`, only for incomplete reports.
- **Empty run:** the task does not say. D-11 (FAILED with a clear `error`).
- **Failed wait response:** design says 200/202 only. D-11 adds 500 for a failed wait. Proposal; no client exists yet (W11 decides how it reads it).
- **Batch row for a push with no batch id:** no row (D-4); such a run cannot complete by batch count.
- **Per-batch counters (`file_count`, `byte_count` of `app_run_batch`):** the design lists them but no criterion uses them. Left optional (D-16).
- **`done_batches >= expected_batches` after a re-open when a batch pushes without a batch id:** the run does not complete again by count (documented; `complete` or idle timeout ends it).

### Edge Cases
- **Push while COMPLETING:** accepted; the generation uses its snapshot; the `commitCount` check re-opens the run (D-9). The new report does not include the file; the next completion does.
- **Two pushes re-open at the same time:** the CAS is safe; the loser reads OPEN.
- **Completion CAS races with a push that was refused by `addFiles`:** one retry (D-5).
- **Idle sweep and a push at the same moment:** the sweep CAS is `OPEN -> COMPLETING` with the `updated_at < limit` condition inside the same `UPDATE` (so a fresh push wins); a push that lands after the CAS is the "push while COMPLETING" case.
- **Abort during COMPLETING:** the existing abort CAS accepts COMPLETING; the generation ends with a report for an aborted run. The success update has `WHERE status = 'COMPLETING'`, so it changes 0 rows; the service then deletes the new report (`JpaReportService.internalDeleteByUUID`) and logs it. Needs a test.
- **Generation failure:** FAILED, `error` text (<= 1024, no paths), files kept, `pending_report_uuid` cleared; `complete` again retries. The new report is already cleaned by `generate`.
- **Success update fails (DB error after `generate` committed the report):** the report exists but the run stays COMPLETING; the next recovery or the next `complete` finds `pending_report_uuid` and only sets COMPLETED (D-7). The service retries the update once and logs.
- **Server stops during compaction:** base segment is atomic; old segments are removed by the loader (D-8).
- **Re-open after the files are gone (`files_deleted_at` set):** the manifest is empty; the report has only the new files and is marked incomplete (D-3). `files_deleted_at` is not cleared on re-open.
- **Run row deleted after 90 days while files exist:** the retention deletes files first.
- **A run with the same `(path, externalId)` after row deletion:** a new run (design 12.3); nothing special.
- **`history-level` and re-opens:** each completion is a report of the path; the earlier report of the same run stays a normal report and may be deleted by `handleMaxHistory` (design 12.3). No special case.
- **Batch id case or invalid:** 400 by the batch pattern.
- **Idle sweep clock jump:** a fake clock set forward gives completions; a clock set back does nothing. Acceptable.

### Technical Risks
- **Write lock during compaction blocks pushes:** bounded to a rewrite of the run's data; trigger at 256 segments keeps each rewrite small after the first. Mitigation: the trigger is async, single flight; measure in the test with 300 pushes.
- **Lock upgrade deadlock:** compaction must start after `Staged.close()`; a test calls the trigger from the push path with parallel pushes.
- **Memory of manifests:** solved by `unload` after completion (D-15). OPEN runs stay loaded.
- **Transactions:** `generate` is `NOT_SUPPORTED`; the completion service must not be `@Transactional`; every DB step is a short transaction (the W07 rule). File I/O never runs inside a transaction.
- **Hibernate first-level cache:** the `@Modifying` queries use `clearAutomatically`; the service reads status with `findStatusById` (no cached entity). Keep this rule for the new methods.
- **Fake clock and DB time:** the sweep passes `:limit` as a parameter computed from the clock; no SQL `now()` is used in W08 queries. Tests that write `updated_at` through the service with the fake clock are consistent.
- **Scheduled jobs in all `@SpringBootTest`:** the first run is delayed by the interval; tests that start many contexts are not affected. The job catches all exceptions.
- **H2 vs PostgreSQL SQL:** `INSERT ... SELECT ... WHERE NOT EXISTS`, `UPDATE ... SET x = (SELECT count(*) ...)` and `status IN (:list)` run on both; target-less `ON CONFLICT DO NOTHING` is allowed (Q15). The PostgreSQL test (`RunServicePostgresTest`) runs the same rules when Docker is available.
- **Test constructors:** adding `Clock` to `RunService` changes 5+ call sites in tests. The implementation updates them (mechanical).
- **Native (W16):** new classes: `RunBatchEntity`, the new `RunProperties` fields (plain types), the executor, `@Scheduled`. Note for W16; no native build here.
- **`generate` overload (D-6):** the only change of `JpaReportService`; the existing tests for `generate` must keep passing.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|---|---|---|---|
| 1 | One report for each completion; `report_uuid` newest, `report_count` counts | Yes | Success update `report_count + 1`, `report_uuid = new`; test with 2 completions. |
| 2 | A second complete changes nothing | Yes | D-11: COMPLETED gives 200 with no write; COMPLETING gives 202; test counts `ReportEntity` rows and `report_count`. |
| 3 | Push after complete re-opens; next completion makes second report and second trend point with old and new results | Yes | D-5, D-9 (materialization of base + new segments), `generate` writes the history point; test reads the history rows for the path (2 builds) and the new zip contains both results. Needs a real small result set (as `JpaReportServiceHistoryTest` does). |
| 4 | Idle timeout 60 min (fake clock) completes the run, "(incomplete)" when batches are missing | Yes | D-1, D-2, D-3, D-13; test sets the fake clock +59 min (no change), +61 min (COMPLETING then COMPLETED), with `expectedBatches = 2`, `done = 1`; report name ends in " (incomplete)"; a run without expected batches has no mark. |
| 5 | A restart during an open run loses no file | Yes | D-7: test builds a new `ZipSegmentRunFileStore` and a new `RunService` on the same folder and database after pushes; names, counters and a final report hold all files. Also a COMPLETING run with `pending_report_uuid` set to an existing report (set COMPLETED only) and one with no report (generation again). |
| Scope: batch done endpoint, `complete`, `waitSeconds` | Yes | D-10, D-11, D-12. |
| Scope: retention (7 d, 90 d), keep-files | Yes | D-13; tests with the fake clock. |
| Scope: compaction, remove `max-segments`, `app_run_batch`, sweep of ABORTED/EXPIRED dirs (W07 carry-overs) | Yes | D-8, D-13, D-16. |
| Check: `./gradlew build` | Yes | Run with the Java path of the task file, foreground. No native. |

## Open questions

None. All items that were not settled are decided above as "(orchestrator, unattended)" (D-1 to D-18) with the reason; the user can change them at review.

## Tasks for the implementation (found by the analysis, not open questions)

- Choose the exact SQL for the idle sweep and the batch recount; run both on H2 and PostgreSQL.
- Make `AllureReportController.CACHE` usable by the completion service.
- Fix all test call sites of `RunService` and `ZipSegmentRunFileStore` for the new constructor arguments.
- Add `Clock` test configuration (settable, `@Primary`) in `src/test`.
- Update `application.yaml` (new keys with comments, remove `max-segments`) and add `docs`: a short note in `docs/design/incremental-tasks/W08-completion.md` is done by the sync stage.
