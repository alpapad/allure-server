# SPDD Analysis: W03 History in the database (D3)

## Original Business Requirement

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

- [ ] The trend survives the deletion of the newest report.
- [ ] Golden test: the history files that the database gives are the same as the files of the upstream
      folder chain for the same sequence of result sets.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

(Context from the prompt: design doc Section 6 and Q9 in Section 19. Q9 (decided): display depth 20 (upstream), configurable after W3 with the fork; keep 50 builds for each path. Q15 / Section 9.2 (decided): one SQL dialect, H2 in PostgreSQL mode; no `ON CONFLICT (cols)`, no `ON CONFLICT ... DO UPDATE`; upserts are done in JPA inside one transaction.)

## Domain Concept Identification

### Existing Concepts (from codebase)

- History folder chain: `JpaReportService.generate` (`service/JpaReportService.java:240-326`) calls `copyHistory` (`:262-264`). `copyHistory` (`:359-375`) MOVES `<reportsDir>/<prevUuid>/history` into `<reportsDir>/history/<newUuid>` and passes this folder as an extra results folder (`:277-279`). The `finally` block (`:288`) deletes it. So the previous report loses its `history/` folder (the T1 problem of the design). When the generation fails, the history is already gone from the previous report.
- `clearAllHistory` (`:90-103`): deletes the `history` folder of every active report and deletes the inactive entities plus their folders. It is called by `DELETE /api/report/history` (`controller/AllureReportController.java:142-146`).
- `handleMaxHistory` (`:331-357`) with `allure.reports.history-level` (`AllureProperties.Reports.historyLevel`, default 20, `application.yaml:116`) keeps N report folders for each path. This is a different thing from the trend depth. The design says so (Section 6.1).
- `ReportEntity` (`entity/ReportEntity.java`) and `JpaReportRepository` (`repo/`): one row for each report; `path`, `active`, `level`. There is no history entity yet.
- How the generator reads history (fork, `allure-generator/src/main/java/io/qameta/allure/`):
  - `history/HistoryPlugin` is a `Reader`. For each results folder it reads `<dir>/history/history.json` (a map `historyId -> HistoryData{statistic, items[]}`). `getData` merges the maps of all folders (last folder wins for the same key), then for each test result updates the statistic, sets `flaky/newFailed/newBroken/newPassed`, and puts the new item first (limit 20). It writes `history/history.json` into the report. Item `reportUrl` is built from `ExecutorInfo.reportUrl`.
  - `HistoryTrendPlugin`, `DurationTrendPlugin`, `RetryTrendPlugin`, `CategoriesTrendPlugin` (all `AbstractTrendPlugin`) read `<dir>/history/{history-trend,duration-trend,retry-trend,categories-trend}.json`, put the current build first and limit to 20. Each item has `buildOrder`, `reportUrl`, `reportName`. `buildOrder` and `reportName` come from `ExecutorInfo` of the **client**, not from the server (and can be null).
  - The depth 20 is fixed in code; the flaky window 5 is fixed in code (`HistoryPlugin`).
- Executor info: `addExecutionInfo` (`:378-401`) writes `executor.json` into the first results folder, with `reportUrl` = `baseUrl + <reports dir>/<uuid>/index.html`. (Note: there is an existing quirk. The second `isBlank(getReportName())` check sets `setName` instead of `setReportName`; not in scope.)
- Flyway (W00): `src/main/resources/db/migration/` has `V20261206_1610__baseline.sql` and a README with the rules (PostgreSQL SQL that also runs on H2, no `ON CONFLICT (cols)`, name format `V<YYYYMMDD>_<HHmm>__<description>.sql`, `ddl-auto: validate`). The baseline has `report_entity`, `app_user`, `app_api_token`, `app_system_settings`. Hibernate only validates, so each new table needs an entity that matches the migration.
- Golden infrastructure (W01): `src/test/java/io/qameta/allure/golden/` (`GoldenReportTest`, `GoldenReportNormalizer`) runs the fork in the test JVM and upstream 2.39.0 as a separate process (no Spring context). It is a base for the W03 golden test.
- A FINAL vs live notion does **not** exist in the code yet (`generate` is the only generation path; the run API is W07, live render is W09). `uploadReport` (`:172-238`) does not generate; it unzips a built report.

### New Concepts Required

- Build (`report_build`): one row for each FINAL report of a path. It holds the data of one trend point: statistic, duration, retry counts, categories (child table `report_build_category`), executor and report names, and a per-path sequence (`build_order`). No foreign key to `report_entity`, so the row survives the deletion of the report.
- Test history entry (`test_history`): one row for each test (`history_id`) of each final build: uid, status, status details (truncated), times.
- Cumulative test statistic (`test_history_stat`): one row for each `(path, history_id)`. It keeps the upstream cumulative semantics when the retention job deletes old entries.
- History snapshot: the temporary `history/*.json` folder that the server writes from the database before a generation (the 5 files), with `reportUrl` computed at that time (`null` for a report that is deleted).
- History retention: a per-path limit of builds to keep (`allure.history.keep-builds`, default 50) and a display depth (`allure.history.depth`, default 20).

### Key Business Rules

- The database is the only history input. The server never copies or moves a `history/` folder between reports (design 6.2, 6.5).
- The trend survives the deletion of a report, and the cleanup of a report (`handleMaxHistory`, the age cleanup, the delete API). History rows have no foreign key to the report.
- Fidelity: the history that the generator makes from the database must be the same as the history of the upstream folder chain for the same sequence of result sets (golden test).
- Only FINAL generations write history. Live generations write nothing (W09). For W03 every `generate` call is FINAL because live generations do not exist yet.
- The insert of history and the `ReportEntity` are in one transaction. The insert is idempotent by `report_uuid` (design 6.4 step 4). Final generations of one path are serialized (design 9.2), so no upsert race exists.
- Links are not stored as text. Store `report_uuid` + `test_uid`; compute the URL at render from the current base URL (design 6.5). A deleted report gives `reportUrl = null`.
- `clearAllHistory` (the API `DELETE /api/report/history`) deletes the history rows (and keeps the existing semantic for report entities; see decision D-3 below).

## Strategic Approach

### Solution Direction

- Use the design option "without the fork" (design 6.4, steps 1-4). The fork is not changed in W03. The server writes the 5 history files into a temporary folder from the database, and passes the folder as an extra results folder (the same slot that `copyHistory` used). After the generation, the server reads the generated `history/history.json` and the four trend files of the new report, and stores the rows. This gives fidelity by construction: the server stores what the generator computed, including the retry behavior, the 20-item limit, and the cumulative statistic.
- Data flow of one final generation: read DB (history snapshot for the path) -> write temp folder -> generator -> read the 5 generated files -> one transaction: `ReportEntity` + `report_build` + `report_build_category` + `test_history` + upsert `test_history_stat` + retention -> delete temp folder.
- New code is in a small service/repository layer in the existing packages (`entity/`, `repo/`, `service/`), in the same style as `ReportEntity` / `JpaReportRepository`. `JpaReportService` calls it. `copyHistory` and its move are deleted.
- The flyway migration is one file after the baseline with the three tables plus `report_build_category`, indexes as in design 6.3.
- Retention runs inside the transaction of the final generation for that path (not a new scheduler job), so the size is bounded without a new thread. Settings: `allure.history.keep-builds` (50) and `allure.history.depth` (20).

### Key Design Decisions

- D-1. Without the fork vs `HistoryStore` in the fork: the task allows both. A HistoryStore changes the vendored generator (FORK.md entries) and the plugin API; it is the right place later for a configurable depth and for W15. For W03 the file route proves independence from the fork, is smaller, and the golden test (database files vs upstream chain) fits it. **Recommendation: file synthesis in W03.** The depth setting then limits only the **display of the snapshot**: the server writes at most `depth` items for each test, and the generator keeps its fixed 20. So `depth` values above 20 are not effective until the fork (Q9 says "configurable after W3 with the fork"). W03 therefore documents depth as fixed 20 and does not add `allure.history.depth`; it adds only `allure.history.keep-builds`.
- D-2. `build_order`: the design gives a per-path sequence from the server (6.3). The generator's trend items carry the `buildOrder` of the client executor info (can be null), and the trend chart displays it. **Recommendation:** `build_order` (server sequence, `max+1` for the path, in the same transaction) is the sort key only. Additionally store the generator's own value (column `executor_build_order`, nullable) so the synthesised trend files give the same `buildOrder`, `reportName` and `reportUrl` as the upstream chain. The golden test needs this.
- D-3. `clearAllHistory`: today it deletes inactive report entities and their folders, and deletes `history/` of active reports. After W03 the history is in the tables. **Recommendation:** delete all rows of the three history tables (and the category table), keep the rest of the existing behavior (delete inactive entities; the folder deletion of inactive reports stays, because that is a report, not history; W04 turns it into zip deletion). Active reports keep their files. Resulting API semantics: the next generation of every path starts a new trend.
- D-4. Reading the generated files after generation: from the report folder now (`<reportsDir>/<uuid>/history/*.json`). W04 changes the report to a zip; the reader then moves to a `ReportStore.readEntry`. **Recommendation:** put the read behind one small method that takes the report directory now and is easy to change in W04.
- D-5. Which tests get a row: one row for each `history_id` whose item 0 of the new `history.json` belongs to this report (design 6.4). Compare item 0 with the uid set of the new report (the generator adds the item with the result uid and a `reportUrl` that ends with the new uuid). **Recommendation:** match by `reportUrl` containing the new uuid or, when the item has no URL, by the uid; the implementation decides the exact test and covers it with a unit test.
- D-6. `uploadReport` (a pre-built report): no generation, so the history tables are **not** written. The uploaded report carries its own history inside the zip, and the server no longer serves it as input. Assumption, because the design is silent; the old behaviour (`copyHistory` from an uploaded report) disappears with the removal of `copyHistory`. See the risk below.
- D-7. FINAL flag: no live generation exists. In W03 `generate` always writes history. **Recommendation:** do not add a flag now; W09 adds the parameter that skips the insert (task "Live generations write nothing").

### Alternatives Considered

- `HistoryStore` in the fork (design 6.4 "with the fork"): rejected for W03 (changes the vendored generator before the golden baseline for history exists; does not prove independence). It stays the target for W09/W15 where the live render needs read-only history.
- Fix `copyHistory` to copy instead of move: rejected (design 6.2 option A; keeps the other problems).
- Build the history inside the generator process by passing JSON in memory: rejected (needs the fork; the 5 files are the stable interface).
- Keep retention as a scheduled job: rejected for W03 (a second scheduler, more concurrency). A per-path trim in the final transaction is enough; it can move into a job later without a schema change.

## Risk & Gap Analysis

### Requirement Ambiguities

- Item URLs in synthesised history. Upstream items hold the full URL of the old report at that time. The design says compute at render from the current base URL, `null` when the report is gone. The golden test compares with the upstream chain, where the URLs hold the temp report URLs. **Resolution (assumption, source: design 6.5 and golden infrastructure):** the golden test normalizes the host/uuid part of `reportUrl` (the existing `GoldenReportNormalizer` approach) or uses a fixed `reportUrl` in `executor.json` for both sides. The implementation decides. The Allure 2 UI check "history tab shows an item without a link" (design 6.5 [V]) is a manual or UI check; the implementation notes the result in the canvas sync.
- `build_order` source: see D-2 (resolved by assumption, no product decision).
- Depth setting: see D-1 (`allure.history.depth` is not added in W03; Q9 says configurable after W3 with the fork).
- Status details are truncated to 4000 characters (design 6.3). Truncation changes the item text for very long messages. The golden test uses short messages. Accepted, because it is in the design.

### Edge Cases

- Deleting the newest report of a path (AC 1): rows have no FK, so the next generation reads the same history. The test needs three generations, then deletion of the newest `ReportEntity` and a fourth generation, with the trend length 4.
- A failed generation: the snapshot folder is temporary and the database is not written, because the insert comes after a successful generation and is in the transaction with `ReportEntity`. The previous history stays (before: it was lost, because of the move).
- Two paths with the same `history_id`: all queries and keys include `path`.
- A test result without `historyId`: the generator skips it; so no row.
- The same `history_id` twice in one build (retries): the unique key `(report_uuid, history_id)` holds one row; the generator already has one item for each `history_id` per build, so this matches the item 0. Use "insert if not exists" (no `ON CONFLICT (cols)`).
- Empty path history (first report): no snapshot folder, or an empty one; the generator then starts a new trend (same as an empty `history/`). Check that an absent folder and a folder with `[]`/`{}` give the same output as upstream with no history.
- Retention vs the cumulative statistic: `test_history_stat` is not trimmed with `test_history`, by design. A test removed from the code stays in the stat table forever. Accepted (the same as upstream, where the entry stays in `history.json` for ever). Note it.
- Concurrent final generations of the same path (two `POST /api/report` calls): the per-path sequence and the stat upsert can race. The design says final generations of one path are serialized (W07/W08). W03 runs in the existing `generate`, which has no lock. **Proposal for the implementation:** a unique constraint on `(path, build_order)` makes a lost race fail loudly; add a simple per-path lock (in-memory, single instance, design 2.12) around "snapshot -> generate -> insert" to avoid two builds with the same snapshot. Record as an implementation task.
- `report_entity.path` is `varchar(255)`: use the same length in the new tables.

### Technical Risks

- Hibernate `validate` fails the start if the entity and the migration differ. Mitigation: a test that starts the context (existing Spring/Flyway test from W00) covers it.
- SQL for "last N items for each `history_id`" with `ROW_NUMBER() OVER (PARTITION BY ... )` is native SQL; it must run on H2 (PostgreSQL mode) and PostgreSQL. Only H2 runs in the build. Mitigation: plain SQL only, no vendor functions; the PostgreSQL run is outside the JVM build (the same limit as W00; the native/PostgreSQL check is W16).
- Volume: 500 tests x 50 builds -> one insert of about 500 rows for each report plus the snapshot read of up to 20 x tests rows. Use batch inserts in one transaction. Not a risk at this scale; measure in the implementation if the snapshot takes more than a second (design 6.6).
- Report size/time: before the generation, the server reads `ReportEntity` of the path; the snapshot adds one query for each generation.
- Uploaded reports (D-6): a path that uses only `uploadReport` has no history in the database. Before W03 such history continued through the folder chain. This is accepted because the design says no old data and the deployment is new, but it is a behavior change for upload clients. The implementation notes it in the docs of the API (W13 collects docs).
- Native image (W16): the new entities and repositories use plain JPA; the native SQL needs no reflection (design 16). New JSON reading of the 5 files should use `ObjectMapper` with the fork's `HistoryData` / `HistoryTrendItem` classes or `JsonNode`, so no new reflection hints are needed beyond those the generator already has. Not built in this task.
- `uploadReport` and `generate` both use `handleMaxHistory`; report deletion does not touch history tables. Ensure no code path deletes history rows except `clearAllHistory` and the retention.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | The trend survives the deletion of the newest report | Yes | Needs an integration test with generations through `JpaReportService` and the delete API (3 generations, delete newest, 4th generation; trend of 4 points, items of the deleted report have `reportUrl` null). |
| 2 | Golden test: history files from the database equal the files of the upstream folder chain for the same sequence of result sets | Yes | Run upstream 2.39.0 as a process with the folder chain (history copied from report N-1 to results N) for 3+ result sets, including a retry and a status change; run the server route (DB snapshot) with the same sets; compare `history.json` and the four trend files after normalization of the URL parts. Sets must include more than 20 builds in one case or a unit test for the depth limit (limit comes from the generator; the test shows the snapshot gives max 20). Needs the fixed `executor.json` for both sides (D-2). |
| Scope: `clearAllHistory` deletes rows | Yes | See D-3 for the open semantic detail (resolved by assumption). |
| Scope: retention 50 / display 20 | Yes | Unit test of the trim with 60 builds. |

### Tasks left to the implementation (not open questions)

- Name of the migration file: from `date -u +V%Y%m%d_%H%M` at implementation time.
- Column types for the status and the extra `executor_build_order` column (proposal in D-2).
- Exact "item 0 belongs to this report" test (D-5) and the per-path lock (see edge cases).
- Whether the snapshot folder name stays `reportsDir/history/<uuid>` (same as before) or moves to a temp dir; proposal: a temp dir under `reportsDir/history/` to keep the existing clean-up and to avoid new paths.

## Open questions

None. Every point above is settled by the task, the design (Sections 6, 9.2, 18, Q9) or by an assumption with its source; the assumptions are D-1 to D-7. If the user does not agree with D-3 (the exact meaning of `clearAllHistory` for report entities) or D-6 (uploaded reports write no history), the canvas can change them without a change to the schema.
