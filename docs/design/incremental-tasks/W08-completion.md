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

- [x] One report for each completion; `report_uuid` points to the newest, `report_count` counts them.
- [x] A second complete changes nothing.
- [x] A push after complete re-opens the run; the next completion makes a second report and a second trend point that holds the old and the new results.
- [x] Idle timeout after 60 minutes (fake clock) completes the run, with "(incomplete)" when batches are missing.
- [x] A restart during an open run loses no file.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): The completion flow uses a compare-and-set of the status (OPEN or FAILED to COMPLETING) and a bounded executor (`runCompletionExecutor`).
- 2026-12-06 (orchestrator, unattended): "(incomplete)" is set by state: expected batches are missing, or `files_deleted_at` is set.
- 2026-12-06 (orchestrator, unattended): A push to a COMPLETED run whose files were deleted re-opens the run with only the new files. The next report is "(incomplete)" (Q1, Q17).
- 2026-12-06 (orchestrator, unattended): An empty run goes to FAILED.
- 2026-12-06 (orchestrator, unattended): Compaction runs at 256 segments and at completion. It replaces `max-segments`.
- 2026-12-06 (orchestrator, unattended): Retention values are 7 days (FAILED), 7 days (files of COMPLETED runs) and 90 days (rows).
- 2026-12-06 (orchestrator, unattended): A refused push never re-opens a run.
- 2026-12-06 (orchestrator, unattended): The idle reference is `updated_at`, so a batch call keeps a run alive.
- 2026-12-06 (orchestrator, unattended): The wait of `complete` is capped at 120 s (`allure.run.max-wait-seconds`). A FAILED run after a wait gives 500.
- 2026-12-06 (orchestrator, unattended): The connection handling mode is `DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION`, so a waiting request holds no database connection.
