# W03: History in the database (D3)

**Depends on:** W00  
**Design:** `../incremental-runs.md`, Section 6 (D3), Q9  
**Estimate (agent time):** 10-15 min

New deployment (Decided (user, 2026-12-06)): the database is the history from the first report on.
There are no existing `history/` folders to import.

## Scope

- Tables `report_build`, `test_history`, `test_history_stat` (a Flyway migration after the baseline, W00 convention).
- Before a generation: synthesise `history/*.json` from the database (or a HistoryStore in the fork).
- After a FINAL generation: insert the build row and one row for each test.
- Remove `copyHistory` and the move of `history/` (`JpaReportService.java:262-264,360-375`): the history
  input comes only from the database.
- `clearAllHistory` deletes history rows, not folders.
- Retention: keep N builds for each path (default 50); display depth 20 (Q9).

## Out of scope

- Live generations write nothing (W09).
- No import of existing history folders on upgrade (new deployment).

## Acceptance criteria

- [x] The trend survives the deletion of the newest report. (Proved by `JpaReportServiceHistoryTest.trendSurvivesDeletionOfTheNewestReport` and the full `./gradlew build`.)
- [x] Golden test: the history files that the database gives are the same as the files of the upstream
      folder chain for the same sequence of result sets. (Proved by `GoldenHistoryTest.sameAsUpstreamChain`: 6 result sets, random uids mapped; and the full `./gradlew build`.)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (user): `uploadReport` writes no history rows. Only server generations make history.
- 2026-12-06 (orchestrator, unattended run): `clearAllHistory` takes no path lock. The race with a running generation is documented as a single-instance best-effort limit.
- 2026-12-06 (orchestrator): `pathLocks` entries are not removed (one small entry for each path, accepted).
- 2026-12-06 (orchestrator): A failed history save deletes the new report folder. The request mapping and the max-history trim run only after the commit.
- 2026-12-06 (orchestrator): Executor, build and category strings are truncated to their column length.
- 2026-12-06 (implementation): Only `allure.history.keep-builds` (default 50) is configurable. The display depth stays 20, fixed in the generator (Q9).
