# W15: Incremental generator (only if measured)

**Depends on:** W09  
**Design:** `../incremental-runs.md`, Feasibility study section 11  
**Estimate (agent time):** to estimate after the measurement

## Scope

- Decision of the user (2026-12-07): the incremental live render is the default. The full generation runs once, when the run completes.
- Semi-incremental first: persisted summaries, only new and affected tests and attachments written, global files recomputed.

## Out of scope

- The final report and the golden tests stay on the full generator, unchanged.

## Acceptance criteria

- [x] A live render of the 313 MB-style set in incremental mode takes under 1 s (measured about 773 ms: generate 390 ms, materialize 383 ms).
- [x] The incremental output equals the full output for the same inputs over 4 pushes, except the attachments that the segments serve (`LiveIncrementalOracleTest`).
- [x] A viewer on an older version still gets its attachments (`keep-minutes` and the fallback; assertions in `LiveIncrementalOracleTest`).
- [x] The final report and the golden tests are unchanged (the golden tests pass in `./gradlew build`).

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Measurement (2026-12-07)

Time of a full live render (`LiveReportGenerator.generate`, writes the zip), history read from the database, and history write.

| Case | Tests | Attachments | Render min / median (ms) | Zip | Heap peak |
|---|---|---|---|---|---|
| Golden set `data/allure-results` | 9 | 29 files, 268 KB | 90 / 91 | 1.0 MB | 119 MB |
| Synthetic | 504 | copied, about 0.3 MB per 9 tests | 224 / 237 | 3.1 MB | 227 MB |
| Synthetic | 2007 | copied | 659 / 666 | 9.4 MB | 420 MB |
| Synthetic | 5004 | copied | 1541 / 1557 | 21.5 MB | 387 MB |
| Synthetic, volume of a full real run | 2007 | 6913 files, 313 MB | 5394 / 5404 | 201 MB | 342 MB |

Phase breakdown of the median run (ms, a second set of runs, so the totals differ a little from the table above):

| Case | Total | 1 Read results | 2 Aggregation and web compute | 3 JSON entries into the zip | 4 Attachment bytes into the zip | 5 Zip commit |
|---|---|---|---|---|---|---|
| Golden (9 tests) | 104 | 4 | 25 | 70 | 2 | 0 |
| 504 tests | 275 | 39 | 77 | 95 | 59 | 1 |
| 2007 tests | 685 | 99 | 190 | 180 | 211 | 3 |
| 5004 tests | 1792 | 360 | 501 | 382 | 542 | 4 |
| 2007 tests, 313 MB attachments | 5665 | 99 | 176 | 177 | 5207 | 2 |

Phase method: the test used a subclass of `ZipReportOutput` that times each `put` (a `data/attachments/` entry counts as attachment, other `byte[]` entries as JSON, the 14 static UI files are below 1 ms) and `commit`. A temporary timer in `ReportGenerator.generate` timed the read, aggregate and web steps (reverted after the run). Column 2 is the aggregate plus web time minus all the `put` time. Entries are DEFLATED when the name has no stored extension (txt, html, json), so the time of the zip write includes the deflate. Commit is small because the data is already written. The golden JSON write time (70 ms) is mostly first-run warm-up of a small set. In the 313 MB set the attachment copy and deflate is 92 percent of the time. In the sets with small attachments the four phases are of similar size (read 14-20 percent, compute 28-29, JSON 21-27, attachments 21-30).

History step (50 builds in the database, so 25,200 rows for 504 tests and 100,350 rows for 2007 tests):

| DB | Tests | Write of one build (ms, build 50) | `findNewestPerHistoryId` query (median ms) | `writeSnapshot` (median ms) | Render with history (min / median ms) |
|---|---|---|---|---|---|
| H2 (PostgreSQL mode) | 504 | 12 | 32 | 45 | 325 / 334 |
| H2 (PostgreSQL mode) | 2007 | 43 | 137 | 178 | 909 / 928 |
| PostgreSQL 17 (Testcontainers) | 504 | 41 | 49 | 61 | 290 / 295 |
| PostgreSQL 17 (Testcontainers) | 2007 | 180 | 195 | 242 | 880 / 910 |

Total live cycle for 2007 tests (snapshot plus render with history): about 1.1 s on H2 and 1.2 s on PostgreSQL. Retention (the 51st build) was not measured.

Machine: AMD Ryzen 9 7940HS, 16 threads (`nproc` 16), 60 GB RAM, Fedora (Linux 7.3), JDK 25.0.4 (OpenJDK), test JVM heap 256 MB to 2 GB (`gradle/testing.gradle`), `/tmp` on tmpfs.

Method:
- A temporary test (now deleted) called the real `LiveReportGenerator.generate` with the golden folder or a synthetic folder. One warm-up, then 3 runs; min and median. Heap peak is the maximum of `totalMemory - freeMemory`, sampled every 20 ms after `System.gc()`.
- Synthetic sets: each copy of the 52 golden files gets new uuids (file names and references), and each result gets its own `historyId`, `fullName` and `testCaseId`. Copies: 504, 2007 and 5004 results.
- Volume set: 2000 tests (223 copies, 2007 results, 6913 attachment files). Each attachment got random letters appended (the same size for each file), so the total is 313 MB, the volume of the raw data of a full run (385 MB single-file HTML divided by 4/3 base64 is about 290 MB). Random letters compress to about 60 percent, so the zip is 201 MB. Real binary attachments can compress less.
- History: `HistoryService.saveFinalBuild` filled 50 builds for each size on H2 (PostgreSQL mode, as in `application.yaml`) and on PostgreSQL 17 (`postgres:17-alpine`). `writeSnapshot` and the repository query were timed 3 times after one warm-up. Render with history uses the golden-based results plus the snapshot folder.
- Not measured: `RunFileStore.materialize` (copy of the segments to the work folder), the disk was warm (page cache), and one render at a time.

Decision 2026-12-07 (user): W15 is needed. The incremental live render is the default; the full generation runs once at completion. These numbers are the baseline of the full render.

## Decisions during the work

- 2026-12-07 (user): W15 is needed. Incremental is the default; the full generation runs at completion.
- 2026-12-07: the run segments are the attachment store; a live version zip holds no attachment.
- 2026-12-07: the plugin `LiveAttachmentsPlugin` writes `data/live-attachments.json` (source to file name in the run storage); `LiveAttachments` serves from it.
- 2026-12-07: `materialize` makes placeholders for the large attachment files, so no bytes are copied for them.
- 2026-12-07: live renders always use stable uids.
- 2026-12-07: an incremental JSON writer (only new and changed test cases) is deferred; the measurements do not need it.
- 2026-12-07: the switch is `allure.run.live.mode` (`incremental` default, `full` fallback).
- 2026-12-07: the `live` option of the plugin and the CLI defaults to true; the Gradle plugin has a `testTasks` selector.
- 2026-12-07: deviations of the generate stage: the oracle test normalises JSON before the comparison, and attachments are compared by the bytes that the segments serve.
- 2026-12-07 (user defect, orchestrator fix): `keep-minutes`: an old live version is deleted only when it is also older than the keep time.
- 2026-12-07 (user defect, orchestrator fix): fallback: a request for a deleted version is served from the newest version for `data/attachments/*` and `data/test-cases/*`.
- 2026-12-07 (orchestrator, unattended): the CSV rows are sorted in the oracle test (flaky test fix).
- 2026-12-07 (orchestrator, unattended): age retention is for the incremental mode only.
- 2026-12-07 (orchestrator, unattended): a failed read of the attachment map is not cached.
- 2026-12-07 (orchestrator, unattended): a second fallback attempt when the version is deleted during the request; the window between `open()` and `getInputStream()` after a compaction is accepted.
- 2026-12-07 (orchestrator, unattended): `MAX_OPEN_SEGMENTS` is 256.
- 2026-12-07 (orchestrator, unattended): a fallback response gets `Cache-Control: no-cache`.
