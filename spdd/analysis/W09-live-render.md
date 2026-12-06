# SPDD Analysis: W09 Live render (D5, D9)

Sources: `docs/design/incremental-tasks/W09-live-render.md`, design sections 8 (D5), 10.2, 10.3, 11.4, 11.5, 14, 15 and decision Q10 (section 19). Earlier artifacts used: `spdd/prompt/W08-completion.md`, `spdd/prompt/W05-serve-zip.md`, `spdd/analysis/W06-stable-uids.md`, `spdd/prompt/W07-run-api.md`. The facts below were checked in the code of branch `incremental-runs` (HEAD `986df6f`).

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W09-live-render.md`.)

> # W09: Live render (D5, D9)
>
> **Depends on:** W08, W06
> **Design:** `../incremental-runs.md`, Section 8 (D5), section 11, Q10
> **Estimate (agent time):** 15-20 min
>
> ## Scope
>
> - A separate live generator: no GA, no Jira/Xray/YouTrack export, never writes history.
> - A bounded executor (`max-concurrent` 1), single-flight for each run.
> - Dirty + lazy policy: render only when a viewer asks and the last render is older than `min-interval` (30 s, adaptive); optional keep-warm (off).
> - Versioned live outputs `/allure/runs/{id}/v{n}/` with a pointer, and `/allure/runs/{id}/version.json`.
> - A "rendering, N results so far" page before the first render.
>
> ## Acceptance criteria
>
> - [ ] No render when nobody looks.
> - [ ] At most one render at a time for each run.
> - [ ] The final render is never blocked by a live render.
>
> ## Checks
>
> - `./gradlew build` (JVM, all tests) passes.
> - No native build in this task.

Design rules that the task uses (design 8.1, quoted in short): a render starts only when the run is dirty, the last render started at least `min-interval` ago (adaptive: at least 3 x the last render time), somebody looks (a request of the live entry URL or a poll of `version.json` in the last `viewer-window`), and a slot of the bounded live executor is free. Keep-warm is optional. The viewer gets the last finished version at once. Q10 (decided): `min-interval` 30 s (adaptive x3), `viewer-window` 2 min, `max-concurrent` 1, keep-warm off. Q4 (decided): live content has the same gate as reports.

Carried notes of the task context: W06 flag `allure.reports.stable-uids` (default off); a live render must not change `app_run.updated_at` (W08 C-10); `RunFileStore.materialize` and `commitCount` exist; `RunCompletionService` has its own executor; the GA plugin is deleted (W02); Jira and Xray export plugins exist.

## Domain Concept Identification

### Existing Concepts (from codebase)

- **Run** (`RunEntity`, table `app_run`): already has the live columns `live_enabled`, `live_version`, `live_rendered_at`, `live_viewed_at`, `live_render_ms` (W07 migration `V20261206_1852__run.sql`). `RunResponse.liveUrl` is already `<baseUrl>/allure/runs/<id>/` when `live_enabled` is true; `liveVersion` and `liveRenderedAt` are already in the response. `live_enabled` is set at open only (`RunOpenRequest.live`, default false). Nothing writes the other live columns yet.
- **Run file store** (`RunFileStore`, `ZipSegmentRunFileStore`): `materialize(runId, dir)` copies the newest entry of each name under a read lock and returns `commitCount`, files, bytes. Layout `<runs dir>/<runId>/segments/...`; `deleteRun` deletes the whole run folder, so a sibling folder `live/` is deleted with the run. `ensureLoaded` and the manifest are lazy.
- **Main generator** (`AllureReportGenerator`, final class, `@Component`): one `ReportGenerator`, plugins loaded from `allure/plugins` (`loadPlugins`, a private static method), extensions `AggregatorGrabber` and `ExecutorCiPlugin`, flag-driven `withStableUids`. `generate(Path zip, List<Path> dirs, String reportUrl)` takes a global `synchronized (aggregatorGrabber)` and then calls the `AllureServerPlugin` listeners (YouTrack). This global lock is the reason for the separate live generator (design 8.3, 2.3). The Jira and Xray exports are not listeners: they are Allure `Extension`s that come from the plugin folders `jira-plugin` and `xray-plugin` (`allure-plugin.yml` with `extensions:`). So "no export" for the live generator means: no listeners AND a plugin list without the ids `jira` and `xray`.
- **Generator fork** (`allure-generator`): `ConfigurationBuilder.bundled()/empty()`, `withPlugins`, `withExtensions`, `withReportName`, `withStableUids`; `ZipReportOutput` writes `<zip>.tmp` and moves it on `commit()`, so a file `v<n>.zip` that exists is complete.
- **History service** (`HistoryService`): `writeSnapshot(path, linkFn, targetRoot)` is read-only (`@Transactional(readOnly = true)`) and writes `history/*.json` into a folder. Only `saveFinalBuild` writes rows, and only `JpaReportService.generateLocked` calls it. So a live render that calls the generator and `writeSnapshot` directly, never `JpaReportService.generate`, writes no history and takes no `pathLocks` lock.
- **Serving zips**: `ReportStore` (own `ZipHandleCache`, `openEntry(UUID, name)`), `ZipEntryResource` (constructor package-private), `ReportArchiveResolver` (decodes once, lazy store through `ObjectProvider`, never calls the chain), registered in `RedirectConfiguration.addResourceHandlers` for `/<reports dir>/**` with an ETag generator and `resourceChain(false)`. `ZipHandleCache` is package-private in `service`.
- **Security**: `SecurityConfiguration` always has the literal pattern `/allure/**` (plus the pattern of `allure.reports.dir`) behind `apiAuthorizationManager`; in legacy basic mode `/allure/**` is `authenticated()`. CSRF ignores `/allure/**`. `RunApiGuardFilter` and the token-only rule are for `/api/run/**` only. So `/allure/runs/**` is already gated like reports (Q4) with no change; the live URL prefix is the fixed text `/allure/runs/` (as `RunResponse` builds it), not derived from `allure.reports.dir`.
- **Completion** (`RunCompletionService`): own `runCompletionExecutor` (2 threads), per-run `RunLock`, final generation through `JpaReportService.generate`, `executorInfo(run, incomplete)` (private) converts the stored JSON to `ExecutorInfo`. `RunMaintenance` has the `@Scheduled` sweeps. The idle reference is `updated_at` (C-10).
- **Run counters**: `last_file_at` (set by every push in `addFiles`), `result_count`, `file_count`, `status` (OPEN, COMPLETING, COMPLETED, FAILED, ABORTED, EXPIRED), `clock` bean `Clock`.

### New Concepts Required

- **Live render service**: decides when a render runs (dirty + lazy), owns the bounded live executor and the single-flight state of each run, and does one render: materialize, history snapshot (read-only), generate with the live generator into `live/v<n>.zip`, publish the pointer.
- **Live generator**: a second generator instance with its own configuration (no export plugins, no listeners, no grabber, no global lock, stable uids on) and, later (W10), the banner plugin.
- **Live version store**: knows the paths `<runs dir>/<runId>/live/v<n>.zip`, opens entries through its own `ZipHandleCache`, deletes old versions.
- **Viewer signal**: an in-memory time stamp of the last look for each run; the hook that the live HTTP endpoints call.
- **Live HTTP surface**: entry `/allure/runs/{id}/`, `version.json`, version content `v{n}/**`, the "rendering" page.
- **Live settings**: nested `allure.run.live.*` in `RunProperties`.
- **Result count of a version** (`resultsInVersion` of `version.json`): one new column (see D-9).

### Key Business Rules

- **No look, no render**: no viewer signal inside `viewer-window` means no render, even for a dirty run (AC 1). Keep-warm is the only exception and it is off by default.
- **Single-flight for each run**: at most one live render of a run at a time, in memory and by an atomic claim, across the entry hook, the version hook and keep-warm (AC 2).
- **Bounded**: at most `max-concurrent` (1) live renders over all runs; the others wait, newest viewer first.
- **Final never waits for live**: no shared executor, no shared lock (`pathLocks`, `aggregatorGrabber`, the per-run `RunLock` of completion), no shared generator instance. The only shared resource is the read lock of the run file store during `materialize` (a short copy; compaction of the final waits only for that copy) (AC 3).
- **Live never writes history, never exports, never touches `updated_at`**.
- **Only an OPEN run renders live.** COMPLETING, COMPLETED, FAILED, ABORTED, EXPIRED do not start a live render and a finished render does not publish for such a run (the final report is coming or is there).
- **Versions are immutable and numbered**: `v<n>` is never rewritten; the pointer (`live_version`) only grows; the newest 2 versions stay.
- **The viewer is never blocked**: the entry and `version.json` answer at once from the last finished version; a render runs in the background.
- **Same gate as reports** (Q4).

## Strategic Approach

### Solution Direction

1. A new `LiveRenderService` receives the viewer signals. On a signal it records the time and, if the policy allows, claims the run and submits one render task to a dedicated bounded executor (`max-concurrent` threads, priority queue by newest viewer time). The task materializes the run into a temp folder under `allure/tmp`, writes `ci-executor.json` for the live case (`reportUrl` = live URL, `reportName` = "<name> (live)"), writes a read-only history snapshot from the database, runs the live generator into `<runs dir>/<runId>/live/v<n>.zip`, and publishes the pointer with a conditional SQL update that requires the run to be OPEN and does not set `updated_at`. Then it deletes versions older than the newest 2 and the temp folders.
2. A new `LiveRunController` answers `GET /allure/runs/{id}/` (302 to `v<n>/`, or the small "Rendering, N results so far" HTML page with a 3 s refresh), and `GET /allure/runs/{id}/version.json` (`Cache-Control: no-store`; fields of design 10.3). Both call the viewer hook. A view redirect handles `/allure/runs/{id}` without the slash.
3. Version content `GET /allure/runs/{id}/v{n}/**` is a second resource handler in `RedirectConfiguration`, with a `LiveArchiveResolver` that follows the rules of `ReportArchiveResolver` (decode once, regex for the UUID and for `v<digits>`, `ReportOutput.checkName` for the entry name, no file path built from text, lazy bean through `ObjectProvider`, never calls the chain). It reads the zip through the live version store. Controller mappings win over the resource handler (handler mapping order), so the entry and `version.json` never reach the resolver.
4. The final path is not touched: `JpaReportService`, `AllureReportGenerator`, `RunCompletionService` keep their code. Only small refactors that the live code needs: share the plugin loading (`loadPlugins` and the plugin folder extraction) and the `ExecutorInfo` conversion with the live code.

### Key Design Decisions

All decisions are "(orchestrator, unattended)": the design and Q10 do not settle them, and the run is unattended.

- **D-1 Live output is a zip, not a folder (orchestrator, unattended).** Reason: design 11.1 and 11.4 already name `live/v<n>.zip`; `ZipReportOutput` is the only output of the generator now (Q5); a zip gives one inode for each version and atomic publish (`.tmp` then move). A folder would cost thousands of inodes for each version and need its own serving code. Alternative rejected: folder with atomic swap (design 11.4 explains why not).
- **D-2 Serve live zips with a separate handler and a separate `ZipHandleCache` (orchestrator, unattended).** Reuse of `ReportArchiveResolver` as it is does not work: it resolves a UUID to `<reports dir>/<uuid>.zip` through `ReportStore`. Choice: a new `LiveVersionStore` (package `service`, so it can use the package-private `ZipHandleCache` and `ZipEntryResource`) with its own cache and small limits, and a `LiveArchiveResolver`. The entry-opening code (about 15 lines in `ReportStore.openEntry`) is extracted into one shared package-private helper so there is no copy. Alternative rejected: add a path argument to `ReportStore` (mixes final and live handles, and live zips are deleted often, which invalidates the shared cache).
- **D-3 Cache headers (orchestrator, unattended).** Versions never change, so the `v<n>/**` handler sets `Cache-Control: private, max-age=3600`; the ETag generator of W05 stays. The entry 302, the "rendering" page and `version.json` are `no-store`. `private` because the content is behind the report gate.
- **D-4 The live generator drops plugins by id and has no listeners (orchestrator, unattended).** The live configuration is `ConfigurationBuilder.bundled()` plus the plugins of the plugin folder without the ids `jira` and `xray`, plus `ExecutorCiPlugin` (needed for executor info), no `AggregatorGrabber`, no `AllureServerPlugin` listeners (no YouTrack, no future listener), report name from `allure.title`. A deny list by id is chosen over an allow list so that the branding, logo and the result readers keep working; a unit test asserts that no extension class of the packages `io.qameta.allure.jira` and `io.qameta.allure.xray` and no listener is in the live configuration, so a new export plugin cannot slip in without a failing test. There is no GA plugin (deleted in W02). The live generator is its own object, built once; it has no global lock (its `ReportGenerator` is used from the live executor threads only; the number of threads is `max-concurrent`).
- **D-5 Live renders always use stable uids (orchestrator, unattended; the "decide" of the task context).** Reason: the banner offers a reload to the newer version; with stable uids the `#testresult/<uid>` route of the open test is still valid in the new version, so the reader keeps the place. Versions have separate URLs, so the stale-cache problem of one fixed folder (design 11.4) does not appear. This does not depend on the global flag `allure.reports.stable-uids` (final reports keep the flag, default off). Risk: history links inside the live report come from the database (final reports, random uids if the flag is off); they carry their own `reportUrl`, so they stay correct (W06 analysis).
- **D-6 Dirty is decided from the database (orchestrator, unattended).** A run is dirty when `last_file_at >= live_rendered_at`, or `live_rendered_at` is null and `result_count > 0`. `live_rendered_at` is the clock time taken BEFORE `materialize` of the render, so a push that arrives during the render is dirty again. `>=` (not `>`) is the safe side: a push in the same instant is never lost; the cost is at most one extra render. This survives a restart (in-memory state is not needed for dirty). The in-memory `commitCount` is not used because it is 0 for an unloaded manifest. A run with `result_count == 0` is never rendered (the generator needs results); the entry shows the "rendering" page with 0 results.
- **D-7 Viewer signals stay in memory (orchestrator, unattended).** A `ConcurrentHashMap<UUID, Instant>` of the last look. A poll of `version.json` every 10 s from each tab must not write the database. `live_viewed_at` is written only when a render starts (one column update, no `updated_at`). After a restart the map is empty; the next poll sets it again.
- **D-8 The interval rule (orchestrator, unattended).** The earliest next start is `max(min-interval, factor x last render ms)` after the START of the last render (`live_rendered_at`), with the factor 3 (settable). `last render ms` is `live_render_ms` of the run row (survives a restart). A failed render counts as a render for the interval, so a broken run cannot be retried in a loop; the old version stays. The first render has no interval. The viewer window is `viewer-window` (120 s).
- **D-9 One new column `live_results` (orchestrator, unattended).** `version.json` has `resultsInVersion` (design 10.3). The count belongs to the version and must survive a restart; deriving it from the zip would read the zip at each poll. One new migration `ALTER TABLE app_run ADD COLUMN IF NOT EXISTS live_results bigint NOT NULL DEFAULT 0` (name with the next timestamp, after `V20261206_1921__run_batch.sql`; PostgreSQL SQL that H2 accepts; W07 C-3 said "no later task alters it", but that note did not list this value). The value is the result count of the snapshot: the number of `*-result.json` files in the materialized folder (an Allure 2 result file name). `RunEntity` gets the field; `RunResponse` does not change.
- **D-10 The pointer is a conditional SQL update (orchestrator, unattended).** `UPDATE app_run SET live_version = :n, live_rendered_at = :t0, live_render_ms = :ms, live_results = :r, live_viewed_at = :viewed WHERE id = :id AND status = 'OPEN' AND live_version < :n`. No `updated_at` (W08 C-10), no `version` column bump issue: the entity `version` column is a plain counter in this table; the update is native and, like `setPending`, is allowed to leave it (implementation checks that no `@Version` annotation is on the field). 0 rows: delete the new zip, log. `RunRepository` gets this method with `@Modifying(clearAutomatically = true)` like the others.
- **D-11 Where a COMPLETED run's live URL leads (orchestrator, unattended).** The entry of a run with a report (`report_uuid` not null and status COMPLETED) redirects to the final report `/allure/reports/<uuid>/`; `version.json` then has `status` COMPLETED and `reportUrl`. A run with `live_enabled` false, an unknown id, or an ABORTED or EXPIRED run gives 404 and does not start anything. A FAILED run with a version shows the last version. COMPLETING shows the last version (or the "rendering" page) and starts nothing.
- **D-12 Keep-warm (orchestrator, unattended).** `allure.run.live.keep-warm` (false). When true, one `@Scheduled` method (interval = `min-interval`, read by the same placeholder rule as `RunMaintenance`) treats each OPEN live run that was viewed in the last 5 min (`keep-warm-window`) as if a viewer signal came, so the same single policy decides (dirty, interval, slot). Keep-warm never renders a run that is not dirty.
- **D-13 Queue order and bounds (orchestrator, unattended).** `ThreadPoolExecutor` with `max-concurrent` threads and a `PriorityBlockingQueue` ordered by last viewer time (newest first); one queued task for each run at most (the single-flight claim), so the queue is bounded by the number of open runs (`max-open-runs`, 20). A rejected submit releases the claim and is only logged; the next viewer signal retries. Daemon threads named `live-render-N`, shutdown at context close (same pattern as `RunCompletionExecutorConfiguration`).
- **D-14 What happens when the run changes state during a render (orchestrator, unattended).** At the start the render checks `status = OPEN`; at the publish the SQL does it again (D-10). A final completion that starts during a live render does not wait: the live render finishes (or loses the publish) and its temp folder is its own. A final that deletes the run (abort) while a render writes: the render's zip is created inside the run folder; if the folder was deleted the write fails or recreates a folder; the publish fails (not OPEN) and deletes the zip; the existing folder sweep of `RunMaintenance` removes a folder of an ABORTED or EXPIRED run later. A run COMPLETED later keeps its live files until `deleteRunIf` removes the run folder (retention, 7 days). No extra job.
- **D-15 Executor info of a live render (orchestrator, unattended).** Same stored JSON as the final (`app_run.executor_info`), with `reportUrl` = live URL of the version and `reportName` = `<name> (live)` (design 11.5). The code that converts the JSON to `ExecutorInfo` is extracted from `RunCompletionService.executorInfo` into a small package-private helper that both use (no change of the final behavior; W08 tests must stay green). The "(incomplete)" rule does not apply to live.
- **D-16 The `data/live-run.json` file for the banner (orchestrator, unattended).** It is a part of the banner plugin (W10), not of W09. W09 serves `version.json`, which holds all banner fields (`status`, `version`, `renderedAt`, `resultsInVersion`, `resultsNow`, `rendering`, `reportUrl`), and reserves the extension point: the live generator takes a list of extra plugin folders (empty in W09) that W10 fills with `live-run-plugin`. Reason: the banner plugin does not exist yet; design 11.5 says the render writes `data/live-run.json`, and W10 owns the plugin that reads it. W10 can write it with a live-only generator extension. This is recorded in the W09 canvas as a hand-off, not built.
- **D-17 Settings (orchestrator, unattended).** Nested class `Live` in `RunProperties` (`allure.run.live.*`): `min-interval-seconds` 30, `adaptive-factor` 3, `viewer-window-seconds` 120, `max-concurrent` 1, `keep-warm` false, `keep-warm-window-minutes` 5, `keep-versions` 2. All in `application.yaml` with comments. Values are plain `int`, `boolean`: no native hint beyond the existing `RunProperties` handling (W16 checks the nested class like the other new fields of W08 C-12).
- **D-18 Security (orchestrator, unattended).** No change to the matchers: `/allure/runs/**` is under `/allure/**`. Added: tests that anonymous and guest requests get the same answer as for `/allure/reports/**` under `requireApiAuth` true and false and in legacy basic mode; a request for an unknown id or a bad id gives 404 without a viewer signal and without a DB write. Input rules: the id path variable has the regex of a UUID, the version is `v` plus digits (no sign, at most 9 digits), the entry name passes `ReportOutput.checkName`, and no file path is built from request text (only the UUID and an int). The viewer hook has no side effect for a run that has `live_enabled` false. Abuse: a guest can start renders only for live runs and only at the rate of D-8 and D-13, so the CPU cost is bounded by `max-concurrent` and `min-interval`.

### Alternatives Considered

- **Render on a timer for every open live run**: rejected (design 8.2: 16 to 120 CPU-minutes for a 2 h run; AC 1).
- **One fixed folder with atomic swap**: rejected in design 11.4 (random uids, resource cache, symlinks). With stable uids it becomes possible later; versioned URLs stay.
- **Reuse the main generator with a flag "live"**: rejected. Its `synchronized (aggregatorGrabber)` would block the final (AC 3), and its plugin list has the export extensions.
- **Take `live_viewed_at` from the database for the viewer window**: rejected (D-7: one DB write for each poll).
- **Use `commitCount` for dirty**: rejected (D-6).
- **Block the first visit until the first render ends**: rejected; design 8.1 says the entry returns the small "rendering" page at once.

## Risk & Gap Analysis

### Requirement Ambiguities

- "No GA": GA is deleted (W02); nothing to switch off. Recorded so that the canvas does not add a GA check.
- "Never writes history": the final path uses `saveFinalBuild`; the live path never calls it. A test with a spy or a row count must prove it (D-4, D-10).
- "Adaptive": the task and Q10 give "x3" for the render time; D-8 fixes what the base is (the last render duration of the same run, `live_render_ms`).
- "Pointer": the DB column `live_version` plus the existence of the file; the entry also checks that the zip file exists (a deleted version file leads to the previous number, see Edge Cases).
- The task does not say what `/allure/runs/{id}/` returns for a run without `live: true`. Decided in D-11 (404).
- The task does not say if live content is deleted at completion. Decided in D-14 (stays until run retention).

### Edge Cases

- A push arrives during a render: `last_file_at >= live_rendered_at` (taken before `materialize`), so the run is dirty again; the next viewer poll after `min-interval` renders it.
- The viewer polls but the run is not dirty: nothing renders; `version.json` shows `rendering: false`.
- Restart: the in-memory viewer map and claims are gone, the version files and `live_version` stay; the pointer is valid. A render that was in progress left a `.tmp` zip and a temp folder: `RunFileStore`'s startup sweep removes `allure/tmp/*` and `*.tmp` of segments; the live code must also remove `live/*.tmp` at its first use or in the stale sweep (implementation task; proposal: in `LiveVersionStore` when it lists a run's live folder).
- The `live_version` in the DB points to a file that is gone (manual delete, disk restore): the entry shows the "rendering" page and triggers a render with the next number. Proposal: entry and `version.json` use the highest existing file not above the pointer, or the page when none exists.
- Re-open of a COMPLETED run: the run is OPEN again and `live_enabled` is still true; live resumes from `live_version + 1`; the entry returns to the live versions (no redirect to the old final report while OPEN).
- Run with a huge result set: render time `g` grows; the adaptive interval (D-8) keeps the CPU share near 33 %; the temp folder holds a copy of the results (bounded by `max-concurrent` + one final, design 11.2); `ensureDiskSpace`-like check before materialize (reuse the check of W08 with `byte_count`; failing means skip and log, not an error for the viewer).
- Two generators in one JVM (final and live) use memory at the same time: heap risk. Mitigation: `max-concurrent` 1 and a note in the docs (W13). A test cannot measure heap; recorded.
- Abort during a render: D-14.
- Version zip deleted while a viewer reads an entry: the open file handle stays valid on Linux; `LiveVersionStore` invalidates the cache entry on delete; later requests give 404, as design 10.2 says.
- Clock: all time values come from `Clock` (W08 C-7); tests use `MutableClock`.
- Entry `Location` and a reverse proxy: the 302 uses a path without host, `/allure/runs/<id>/v<n>/`, like the redirect view controller of W05. A deployment under a path prefix is not supported by the existing redirects either (recorded, no change).
- A `HEAD` request or a prefetch counts as a viewer signal like a `GET`. Accepted: same gate, same bounds.
- The "rendering" page must not contain unescaped input: the only dynamic values are the run id (validated UUID) and the result count (a number).

### Technical Risks

- **Concurrency of the single-flight claim**: use one atomic claim for each run (`ConcurrentHashMap.compute` or a `Set` `add`) released in `finally`; the entry hook, the version hook and keep-warm all call the same method. A concurrency test (many threads signal at once, count overlapping renders with a blocking fake generator) proves AC 2.
- **Final never blocked (AC 3)**: needs a test where the live generator is blocked (latch) and a final completion finishes meanwhile; also a structure test that the live executor is a different bean from `runCompletionExecutor` and that live code does not call `JpaReportService.generate` or take `pathLocks`. The remaining shared point is the store read lock of `materialize`; `materialize` copies out and releases it, so no lock is held during generation.
- **Allure generator thread safety with two instances**: no static mutable state was found in `ReportGenerator`; each configuration builds its own contexts. The live generator instance is used by at most `max-concurrent` threads; with 1 there is no sharing. For `max-concurrent` > 1 a single `ReportGenerator` is shared: implementation must either build one generator for each worker thread or limit the generator to calls that are safe; proposal: build a new `ReportGenerator` for each render (the configuration is cheap, the plugin list is loaded once and shared read-only). Check `AllurePluginLoader` output objects for shared mutable state.
- **Plugin folder extraction** (`extractDefaultPlugin`) writes into `allure/plugins` at construction of `AllureReportGenerator`; the live generator reuses the same folder, so it must run after the main generator, or the extraction code moves into a shared helper that runs once (implementation task).
- **Test slices**: `@WebMvcTest` slices list their controllers, so a new controller does not enter them; the resource handler in `RedirectConfiguration` must take the new store lazily (`ObjectProvider`) as W05 C-2 does, or the ten slices that load `RedirectConfiguration` fail.
- **DB cost of polls**: each `version.json` poll reads one run row. At 10 s for a few viewers this is fine; no cache needed. The viewer hook must not write.
- **Native image (note for W16, not done now)**: new nested settings class, one `ThreadPoolExecutor` with a `PriorityBlockingQueue`, the new column on `RunEntity` (same entity), the extra resource handler, an HTML page built from a string constant (no new template, so no JTE hint). W16 checks them.
- **`@Scheduled` keep-warm**: a method that is called also when the flag is off must return at once; placeholders must resolve at run time (W08 C-12 rule).
- **Migration on both databases**: `ADD COLUMN IF NOT EXISTS` is supported by H2 2.x and PostgreSQL; the PostgreSQL migration test must run it.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | No render when nobody looks | Yes | Viewer signal is the only trigger (and keep-warm, off). Test: push many files with no look, advance the clock, assert 0 renders; then one look, assert 1. |
| 2 | At most one render at a time for each run | Yes | Atomic claim (D-13, Technical Risks). Test with many concurrent signals and a blocking fake generator. |
| 3 | The final render is never blocked by a live render | Yes | Separate executor, generator, no shared lock (D-4, D-13). Test with a blocked live render and a completing run. |
| Scope: separate live generator, no export, no history | Yes | D-4, D-5; tests for the extension list and for no history rows. |
| Scope: bounded executor, single-flight | Yes | D-13. |
| Scope: dirty + lazy, adaptive, keep-warm | Yes | D-6, D-8, D-12; fake clock tests for dirty, interval, viewer window, slot. |
| Scope: versioned outputs, pointer, `version.json` | Yes | D-1, D-2, D-9, D-10; entry 302, content from the zip, Range through `ZipEntryResource`, deleted version 404. |
| Scope: "rendering, N results so far" page | Yes | D-11 and the entry rules; page refreshes every 3 s and its visit triggers the first render. |
| Checks: `./gradlew build` passes, no native build | Yes | Gradle with the `-Porg.gradle.java.installations.paths=...` option of the task context, in the foreground. |

Boundary of W09: no banner plugin and no `data/live-run.json` (W10), no `/app/runs` page (W10), no incremental generator (W15), no client (W11), no native build (W16).

## Open questions

None. Every point that was not settled is decided above as "(orchestrator, unattended)" with its reason.

## Implementation tasks (found, not questions)

- Check that `RunEntity.version` is not a JPA `@Version` field that the native updates of D-10 would break (W08's `setPending` already updates without it).
- Choose the exact shared helper names for the plugin loading and the `ExecutorInfo` conversion.
- Measure the render time of the 496-test golden set with the live generator and record it in the canvas evidence (design 1: about 4 s).
- Remove `live/*.tmp` files left by a crash (D-14, Edge Cases).
