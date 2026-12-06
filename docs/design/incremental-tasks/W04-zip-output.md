# W04: Write reports directly into a zip (D1, D2)

**Depends on:** W02  
**Design:** `../incremental-runs.md`, Section 5 (D2), section 11, Q5  
**Estimate (agent time):** 10-15 min

## Scope

- `ReportOutput` abstraction in the fork, with `ZipReportOutput` and `DirectoryReportOutput`.
- The zip is the **only** report storage of the server from day 1 (Q5, new deployment). No
  `allure.reports.storage` setting. `DirectoryReportOutput` is used only by the tests (golden test).
- Already-compressed entries STORED, text entries DEFLATED.
- Branding, title and logo applied inside the generation.

## Acceptance criteria

- [x] The zip content equals the folder content (golden test). (Proved by `GoldenZipTest`: normalized for random uids in `data/` and `widgets/`, byte compare for all other files, unique entry names; and the full `./gradlew build`.)
- [x] No duplicate entries. (Proved by `ZipReportOutputTest`: `THROW` and `KEEP_FIRST` leave no duplicate entry; and `GoldenZipTest`.)
- [x] `POST /api/report` (generate) makes `<uuid>.zip` and no report folder. (Proved by `AllureReportGeneratorZipTest` and `JpaReportServiceHistoryTest.generateMakesOneZip`: the service writes `<uuid>.zip` and no folder and no `.tmp` file.)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): The branding is the report plugin `zz-brew-brand-plugin`. The name sorts after `custom-logo-plugin`, so the brand CSS wins the cascade.
- 2026-12-06 (orchestrator, unattended): The logo is added by a `LogoPlugin` decorator with a private temporary folder. It is not written into the shared plugins folder.
- 2026-12-06 (orchestrator, unattended): The upload path does not change until W05.
- 2026-12-06 (orchestrator, unattended): A small static helper `ReportFiles` handles the report files. W05 replaces it with `ReportStore`.
- 2026-12-06 (orchestrator, unattended): The listeners get the logical path `reportsDir/<uuid>` (the zip path without `.zip`). No folder with that name exists.
- 2026-12-06 (orchestrator, unattended): The duplicate policy is `THROW` in tests and `KEEP_FIRST` in the server.
- 2026-12-06 (orchestrator, unattended): The sweep of stale `*.zip.tmp` files is deferred (W05 or W07).
- 2026-12-06 (orchestrator, unattended): A logo name outside `[A-Za-z0-9._-]` gets the safe name `logo.<ext>` (or `logo.png`).
- 2026-12-06 (orchestrator, unattended): `generate(Path zipFile, ...)` keeps its arity and returns the zip file.
- 2026-12-06 (orchestrator, unattended): `readGenerated` reads the history from the zip file.
- 2026-12-06 (orchestrator, unattended): `FileSystemReportStorage` is deleted (no user). `OutputReportStorage` and `DirectoryReportOutput` replace it.
