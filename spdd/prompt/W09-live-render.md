# W09: Live render (D5, D9)

## Requirements

Let a viewer of an OPEN run see the results so far in a real Allure report, without any cost when nobody looks and without any effect on the final report. A live render is made only when a viewer asks, only when the run has new files, at most one at a time for each run and a bounded number at a time over all runs. The final render of a run never waits for a live render.

Boundary: W09 delivers the live generator, the live render service, the live version store, the live HTTP surface (entry, `version.json`, version content, "rendering" page), the settings and one new column. It does not deliver the banner plugin or `data/live-run.json` (W10), the `/app/runs` page (W10), the client (W11) or the incremental generator (W15). No native build in this task; native needs for W16 are in C-12.

### Decisions of this canvas

All decisions D-1 to D-18 of the analysis (`spdd/analysis/W09-live-render.md`) stay. Each decision below is "(orchestrator, unattended)". Facts below were checked in the code of HEAD `986df6f`.

- **C-1 AC 3 is proved by structure, not by luck.** The final path and the live path share nothing that a render can hold for a long time. The table lists every shared point and what the live render does with it.

  | Shared point | What live does | Why the final never waits |
  |---|---|---|
  | Executor | Own `liveRenderExecutor` (bean name `liveRenderExecutor`, `max-concurrent` threads). It never uses `runCompletionExecutor`. | A live task cannot take a thread of the 2 completion threads, and a full live queue cannot reject a completion. |
  | Per-run lock | Never uses `runLocks` or `RunLock` of `RunCompletionService`. Never calls `RunCompletionService`. | The completion work item of a run does not wait for a live render of the same run. |
  | `pathLocks`, `aggregatorGrabber` | Never calls `JpaReportService.generate` and never calls `AllureReportGenerator.generate`. It has its own `LiveReportGenerator` with its own `ReportGenerator`. | The global `synchronized (aggregatorGrabber)` of the main generator is not taken. |
  | Run file store lock | `RunFileStore.materialize` takes the read lock of the run, copies the files and releases the lock in `finally` (checked in `ZipSegmentRunFileStore.materialize`, line 389 to the end of the method). The generation runs after the release. `ensureLoaded` (write lock) runs before and is short. | `compact` (write lock) and `deleteRunIf` wait at most for one copy of the files, never for a generation. Pushes (`stage`/`commit`) also wait at most for the copy. |
  | Database | The live code uses only short repository calls and one `@Transactional(readOnly = true)` call (`HistoryService.writeSnapshot`) that ends before the generation. No connection is held during the generation (`handling_mode` `DELAYED_ACQUISITION_AND_RELEASE_AFTER_TRANSACTION`, W08 C-11). | A live render cannot take the connection pool away from the completion. |
  | Disk | Before the copy, the live render needs `byte_count + min-free-bytes` free, more than the final needs. | A live render cannot take the room that the final render needs. |
  | Final state change | The final path does not call the live service and does not wait for it. The live render checks `status = OPEN` before the copy, after the generation and in the SQL of the publish. A finished live render of a run that is not OPEN deletes its zip and publishes nothing. | The final path "ignores" an in-flight live render by design. No cancel call and no interrupt: they would add a dependency and a risk. |

  There is no code path from the live render into the completion, and none from the completion into the live render. The final report and the live render of one run can run at the same moment.
- **C-2 Seam for the generator.** The live service calls the generator only through `LiveReportGenerator.generate(Path zipFile, List<Path> resultDirs)`. A test replaces this bean with a blocking double (`@MockitoBean`). The class is not `final`. (Mockito 5 can also mock a final class, but the seam is explicit.)
- **C-3 The live executor is a bean with its own qualifier** (`LiveRenderExecutorConfiguration`, like `RunCompletionExecutorConfiguration`): `ThreadPoolExecutor(maxConcurrent, maxConcurrent, 0, ms, PriorityBlockingQueue)`, daemon threads `live-render-N`, `destroyMethod` shutdown. The queue order is the newest viewer time first. The queue elements are `Comparable` task objects.
- **C-4 Package and names.** `ru.iopump.qa.allure.service`: `LiveRenderService`, `LiveVersionStore`, `LiveViewerRegistry` (the in-memory last-look map; a small class so the policy is easy to test), `LiveRenderPolicy` (pure functions: dirty, interval, viewer window). `ru.iopump.qa.allure.helper`: `LiveReportGenerator`. `ru.iopump.qa.allure.config`: `LiveRenderExecutorConfiguration`, `LiveArchiveResolver`, `LiveRenderMaintenance` (keep-warm scheduler, can be a part of `RunMaintenance` if it is simpler; implementation decides). `ru.iopump.qa.allure.controller`: `LiveRunController`. `ru.iopump.qa.allure.properties`: nested class `RunProperties.Live`.
- **C-5 Shared helper names (implementation task of the analysis, now fixed).** In `AllureReportGenerator` `loadPlugins(Resource logo)` and `extractDefaultPlugin()` change from `private static` to package-private static and stay in that class (no move). `LiveReportGenerator` is in the same package `helper` and calls `AllureReportGenerator.loadPlugins(logo)`, then drops plugins by id. The folder extraction runs once per JVM in the static call at the first use; the second call finds the folder and copies the same files again (same content, same as a restart). To avoid the second copy, `extractDefaultPlugin` is `synchronized` on the class and keeps a static boolean `defaultPluginsExtracted`: after the first copy it returns the folder, but it copies again when the folder is gone (re-copy). The `ExecutorInfo` conversion is extracted from `RunCompletionService.executorInfo(RunEntity, boolean)` into the package-private static method `RunExecutorInfos.toExecutorInfo(RunEntity run, ObjectMapper mapper, boolean incomplete)` in package `service`; `RunCompletionService.executorInfo` calls it (same output; the W08 tests stay green).
- **C-6 `@Version` check (implementation task of the analysis, now answered).** `RunEntity.version` is a JPA `@Version` field (line 40). The native update methods of `RunRepository` (`addFiles`, `casStatus`, `setPending`) already change rows without touching it and always clear the persistence context (`clearAutomatically = true`). The publish method `publishLive` does the same and is allowed to leave it. No entity is saved from stale state in the live code: the live code reads the row, never saves it.
- **C-7 The live URL and the paths.** The URL prefix is the fixed text `/allure/runs/` (as in `RunResponse`). Files: `<RunProperties.dir>/<runId>/live/v<n>.zip`. The `live` folder is a sibling of `segments`, so `RunFileStore.deleteRun` removes it with the run. `LiveVersionStore` builds the path only from a `UUID` and an `int`.
- **C-8 Render sequence of one task** (`LiveRenderService.render(runId, task)`), all in the executor thread, the claim held:
  1. Read the run (`runs.findById`). Stop (and release the claim) when it is not OPEN, `live_enabled` is false or `result_count <= 0`.
  2. `t0 = clock.instant()`. Check the policy again on this fresh run (`LiveRenderPolicy.shouldRender` with the look and the window of the task, at `t0`): the policy of `signal` was checked on a run that was read before the claim, and the run can have changed. When it says no, stop (no attempt is recorded). Then `startNanos = System.nanoTime()`, `versions.sweepTmp(runId)`, and `n = max(live_version, highest existing file number) + 1`, so a number is never reused.
  3. Disk check: `usableSpace >= byte_count + min-free-bytes`; if not, log and stop (no error for the viewer).
  4. `dir = Files.createTempDirectory(tmpDir, "live-" + runId + "-")`. `store.materialize(runId, dir)` (read lock inside, released at return).
  5. Count `*-result.json` files in `dir` (this is `live_results`). Write `ci-executor.json` with `RunExecutorInfos` (`reportUrl` = `/allure/runs/<id>/v<n>/`, base URL from `fresh.getBaseUrl()` when not blank (`fresh` is the run read again after the copy), `reportName` = `<name> (live)`, no "(incomplete)" mark).
  6. History: `HistoryService.writeSnapshot(run.getPath(), id -> alive.contains(id) ? indexUrl : null, dir.resolveSibling("live-history-<uuid>"))` is a read-only call. The `alive` set and the index URL function are those of `JpaReportService` (`repository.findByPathOrderByCreatedDateTimeDesc` and the same URL rule). To avoid a second copy of the URL rule, `JpaReportService` gets the package-private static overload `indexUrl(String baseUrl, String reportsDir, UUID uuid)` (the instance method calls it) and the live service calls it with `AllureProperties.reports().dir()`. The snapshot folder is added to the result dirs. This call never writes a row.
  7. `LiveReportGenerator.generate(liveDir/v<n>.zip, dirs)`. This is the only long step. No lock and no transaction is held.
  8. Re-read the run status. If it is not OPEN: delete the zip, stop.
  9. `ms` is the elapsed time from `System.nanoTime()` (`startNanos`), not from the `Clock`: the clock can be a test clock that does not move. `runs.publishLive(runId, n, t0, ms, results, viewedAt)` (D-10); it sets `live_rendered_at = t0` and `live_attempted_at = t0`. 0 rows: delete the zip, log, stop. 1 row: delete versions older than the newest `keep-versions`; `store`-side cache invalidation for the deleted versions.
  10. `finally`: delete the temp folders, release the claim. A `RuntimeException` is logged; the old version stays and the zip of the failed number is deleted; a failed render counts for the interval (D-8) by `runs.touchLiveAttempt(runId, t0, ms)`, which sets only `live_attempted_at` and `live_render_ms` (never `live_rendered_at`, `updated_at` or `live_version`). So the run stays dirty and is rendered again after the interval. No attempt is recorded when `t0` is not set (the task stopped before the render began).
- **C-9 Single-flight claim.** `ConcurrentHashMap<UUID, Boolean> claims`; `claim(runId)` is `claims.putIfAbsent(runId, TRUE) == null`. The claim is taken in `signal` before the submit and released in the `finally` of the task, or at once when the submit is rejected. The claim covers "queued" and "running", so a second signal for a queued run does not queue a second task. This is the only state that decides AC 2.
- **C-10 Policy, exact.** `LiveRenderPolicy.shouldRender(run, lastLook, now, props)` is true when all hold: status OPEN; `live_enabled`; `result_count > 0`; dirty (D-6: `last_file_at >= live_rendered_at`, OR `live_version == 0` and `result_count > 0`; so a run with no published version and a result is always dirty, also after a failed attempt); the viewer window (`now - lastLook <= viewer-window`); the interval (no render was made, or `now >= last + max(min-interval, adaptive-factor * live_render_ms)`, where `last = max(live_rendered_at, live_attempted_at)`). The claim and the free slot come after the policy. A signal that fails the policy changes nothing. The same method is called again in `render` on the fresh run (C-8 step 2).
- **C-11 `signal(runId)` and what the HTTP layer does.** `LiveRenderService.signal(UUID runId)`: read the run (one row); if not found or `live_enabled` false: return `Optional.empty()` and record nothing; else `viewers.touch(runId, now)`; if the policy allows, `claim` and submit; return a `LiveStatus` (record: status, version, renderedAt, resultsInVersion, resultsNow, rendering, reportUuid, baseUrl; the controller builds the report URL from `reportUuid` and `baseUrl`). `rendering` is `claims.containsKey(runId)`. The controller methods call `signal` and build the answer from `LiveStatus`; the "rendering" page uses `resultsNow`.
- **C-12 Native metadata for W16 (note, not done now).** W16 must check, one by one: the new nested class `RunProperties.Live` (plain `int`/`boolean` fields, same kind as the W08 fields); the new field `live_results` on `RunEntity` (same entity, same reflection hint) and the two new native update methods of `RunRepository` (`publishLive`, `touchLiveAttempt`; named parameters, same kind as the W08 ones); the `liveRenderExecutor` bean (`ThreadPoolExecutor` with a `PriorityBlockingQueue` of `Comparable` objects: no reflection); the `@Scheduled` keep-warm method (placeholder `${allure.run.live.keep-warm-interval-seconds:30}` with `timeUnit`; confirm that the placeholder resolves at run time, and that the method returns at once when the flag is off); the second resource handler in `RedirectConfiguration` and `LiveArchiveResolver` (no reflection); `LiveReportGenerator` (a second `ReportGenerator` with the plugin list of the plugin folder minus `jira` and `xray`; the plugin loader needs the same hints as the main generator; the native build already packs the plugin folders via `META-INF/allure-server/plugins.idx`; the Jackson mapper for `version.json` uses a `record` response, which native needs registered like the other response records); the "rendering" page (a Java string constant, no JTE template, no hint); `ZipFile` and `java.nio.file` need no hint; the migration is covered by the pattern `db/migration/*`. W09 runs JVM tests only.
- **C-13 `version.json` content.** Fields: `status` (run status), `version` (the pointer that really has a file), `renderedAt` (ISO-8601 or null), `resultsInVersion`, `resultsNow` (`result_count`), `rendering` (claim exists), `reportUrl` (the final report URL, when COMPLETED, else null). `Cache-Control: no-store`. A `record LiveVersionResponse` in `model`. It does not change `RunResponse`.
- **C-14 Entry rules.** `GET /allure/runs/{id}/`: (1) unknown id or `live_enabled` false or ABORTED/EXPIRED: 404, no signal; (2) COMPLETED with `report_uuid`: 302 to `/allure/reports/<uuid>/` (path from `AllureProperties.reports().dir()`), no signal; (3) otherwise `signal`; when a version file exists: 302 to `/allure/runs/<id>/v<n>/`; else the "rendering" HTML page (status 200, `Refresh: 3`, `no-store`). The 302 is `no-store` too. `GET /allure/runs/{id}` (no slash) redirects with 302 to the slash form, and `GET /allure/runs/{id}/v{n}` (no slash) redirects to `v{n}/`: both are view-controller redirects in `RedirectConfiguration` (`addRedirectViewController`, `setKeepQueryParams(true)`, like W05), so the query is kept. `LiveArchiveResolver` returns null for `v{n}` without the slash (relative assets need the slash).
- **C-15 "Highest existing file" rule.** `LiveVersionStore.latest(runId, pointer)` returns the highest `n <= pointer` for which `v<n>.zip` exists, or empty. Entry and `version.json` use it, so a lost file gives the previous version or the page (analysis, Edge Cases). `LiveVersionStore.sweepTmp(runId)` removes `live/*.tmp`; it runs before each render of the run. `sweepTmp(runId, limit)` removes only the `.tmp` files that did not change since `limit`; `RunMaintenance` calls it for every run folder in the stale sweep that already exists, with `now - ORPHAN_AGE` (no new job). A render that runs writes its `.tmp` file all the time, so the file is newer than the limit and stays. `LiveVersionStore.deleteAll(runId)` removes all `v<n>.zip` and `.tmp` files and the empty `live` folder (best effort, a failure is logged); `RunCompletionService` calls it after the COMPLETED commit (C-18). `delete(runId, n)` removes one version and an empty `live` folder; `highestNumber(runId)` gives the highest file number or 0.
- **C-16 Keep-warm.** `LiveKeepWarm` (or a method of `LiveRenderService`) with `@Scheduled(fixedDelayString = "${allure.run.live.keep-warm-interval-seconds:30}", timeUnit = SECONDS)`. When `keep-warm` is false it returns at once. When true, it walks `LiveViewerRegistry.snapshot()` (a copy of the looks); for each run whose last look is inside `keep-warm-window` and that is OPEN with live enabled, it calls `submitIfAllowed` with the keep-warm window instead of the viewer window, then the same policy (dirty, interval, claim, slot); it ends with `viewers.prune`. The scheduled method is `scheduledKeepWarm()` in `LiveRenderService` and calls the public `keepWarm()`. One new setting `keep-warm-interval-seconds` (30) is added to `Live`. (orchestrator, unattended)
- **C-17 Order of the final render and a live render that wins the claim.** If a completion starts while a live render is queued (not running), the queued task finds the run not OPEN at step 1 and stops. If it is running, it ends by step 8 or by the SQL of step 9. Both cases need no code in the completion.
- **C-18 Live zips after COMPLETED (orchestrator, unattended).** After the COMPLETED commit `RunCompletionService` calls `LiveVersionStore.deleteAll(runId)` (best effort; it takes `ObjectProvider<LiveVersionStore>` so slices without the bean still load; the call runs only when the run status in the database is COMPLETED). The entry of a COMPLETED run already redirects to the final report (C-14), so the live zips are not needed. A live render that runs at the same moment deletes its own zip at step 8 or by the SQL of step 9. The final path still does not wait for the live code: `deleteAll` takes no lock.
- **C-19 Differences from the first canvas (found at sync).** (a) `live_attempted_at` is a second new column (migration `V20261206_2018__run_live_attempt.sql`); `live_rendered_at` is moved only by a published version. (b) `LiveReportGenerator` takes `AllureProperties` through its constructor. (c) The `LiveStatus` record carries `reportUuid` and `baseUrl`. (d) `LiveVersionResponse` has `@JsonInclude(ALWAYS)`, so null fields are in the JSON. (e) The task object `RenderTask` is a non-static inner class of `LiveRenderService` (it calls `render` and the claim map). (f) `LiveRenderExecutorConfiguration` calls `RunProperties.Live.validate()` (bad value: start fails with a clear message).

### Known gaps (recorded, not fixed in W09)

1. Two generators run in one JVM (final and live): heap use adds up. Mitigation is `max-concurrent` 1 and a note for the docs (W13). Not measurable in a unit test.
2. A live render that is running when the run is aborted writes into a folder that may be deleted: the write fails or recreates the folder; the publish fails and deletes the zip; the folder sweep of `RunMaintenance` cleans the rest later (analysis D-14).
3. `history` links in the live report point to final reports that carry random uids when `allure.reports.stable-uids` is off (analysis D-5). Links are correct; only the open-test anchor between a live and a final report is not stable.

### Evidence (to fill at sync)

Full `./gradlew build` passed: 596 tests, 0 skipped, 0 failures. The golden tests and the PostgreSQL tests ran. AC 1: `LiveRenderPublishTest` ("no render for pushes nobody looks at"). AC 2: `LiveRenderTwoSlotsTest` and the single-flight tests. AC 3: `LiveRenderBlockingTest` (a live render is blocked in the generator while a completion runs to COMPLETED). The live render time on the golden set was not measured (the analysis expects about 4 s).

## Entities

```mermaid
classDiagram
direction TB

class RunEntity {
    +boolean liveEnabled
    +int liveVersion
    +Instant liveRenderedAt
    +Instant liveAttemptedAt  (new)
    +Instant liveViewedAt
    +long liveRenderMs
    +long liveResults  (new)
    +Instant lastFileAt
    +long resultCount
    +RunStatus status
}

class RunProperties_Live {
    +int minIntervalSeconds = 30
    +int adaptiveFactor = 3
    +int viewerWindowSeconds = 120
    +int maxConcurrent = 1
    +boolean keepWarm = false
    +int keepWarmWindowMinutes = 5
    +int keepWarmIntervalSeconds = 30
    +int keepVersions = 2
}

class LiveRenderService {
    +Optional~LiveStatus~ signal(UUID runId)
    +Optional~LiveStatus~ status(UUID runId)
    +void keepWarm()
    ~void scheduledKeepWarm()
    -void submitIfAllowed(RunEntity, Instant, Duration)
    -void render(UUID, Instant lastLook, Duration window)
}

class LiveRenderPolicy {
    +boolean shouldRender(RunEntity, Instant lastLook, Instant now, Duration window, Live props)
    +boolean isDirty(RunEntity)
    +Instant nextAllowedStart(RunEntity, Live props)
}

class LiveViewerRegistry {
    +void touch(UUID, Instant)
    +Optional~Instant~ lastLook(UUID)
    +void forget(UUID)
    +void prune(Instant before)
    +Map~UUID,Instant~ snapshot()
}

class LiveVersionStore {
    +Path zipPath(UUID, int)
    +OptionalInt latest(UUID, int pointer)
    +Optional~ZipEntryResource~ openEntry(UUID, int, String)
    +void deleteOlder(UUID, int keep)
    +void sweepTmp(UUID)
    +void sweepTmp(UUID, Instant limit)
    +Path liveDir(UUID)
    +Path ensureDir(UUID)
    +int highestNumber(UUID)
    +void delete(UUID, int)
    +void deleteAll(UUID)
}

class LiveReportGenerator {
    +Path generate(Path zip, List~Path~ dirs)
}

class AllureReportGenerator {
    +Path generate(zip, dirs, url)
}

class LiveRunController {
    +ResponseEntity entry(UUID)
    +ResponseEntity~LiveVersionResponse~ version(UUID)
}

class LiveArchiveResolver {
    +Resource resolveResource(...)
}

class LiveStatus {
    <<record>>
    +RunStatus status
    +int version
    +Instant renderedAt
    +long resultsInVersion
    +long resultsNow
    +boolean rendering
    +UUID reportUuid
    +String baseUrl
}

class LiveVersionResponse {
    +RunStatus status
    +int version
    +Instant renderedAt
    +long resultsInVersion
    +long resultsNow
    +boolean rendering
    +String reportUrl
}

class RunFileStore {
    +Materialized materialize(UUID, Path)
}

class RunCompletionService {
    +runLocks
    +runCompletionExecutor
}

RunEntity "1" --> "0..*" LiveVersionStore : v{n}.zip files
LiveRunController --> LiveRenderService : signal / status
LiveRunController --> LiveVersionStore : latest
LiveRenderService --> LiveRenderPolicy : decides
LiveRenderService --> LiveViewerRegistry : last look
LiveRenderService --> LiveReportGenerator : generates
LiveRenderService --> RunFileStore : materialize copies then releases the lock
LiveRenderService --> LiveVersionStore : writes, prunes
LiveArchiveResolver --> LiveVersionStore : openEntry
LiveRenderService ..> RunCompletionService : NEVER
LiveRenderService ..> AllureReportGenerator : NEVER
LiveReportGenerator ..> AllureReportGenerator : uses loadPlugins only
RunProperties_Live --> LiveRenderService : configures
LiveRunController --> LiveVersionResponse : maps to
LiveRenderService --> LiveStatus : returns
RunCompletionService --> LiveVersionStore : deleteAll after COMPLETED
```

Conservative notes: `RunResponse` is not changed. `RunEntity` gets two fields (`liveResults`, `liveAttemptedAt`). No existing class gets new behavior except the small refactors of C-5 (`loadPlugins` visibility, `RunExecutorInfos` extraction, `JpaReportService.indexUrl` overload, the `ZipEntries` extraction, and the `deleteAll` call in `RunCompletionService`).

## Approach

1. Trigger and policy:
   - The only trigger is a viewer signal (request of the entry, or a poll of `version.json`). Keep-warm (off) feeds the same method.
   - The signal is kept in memory (a poll every 10 s from a tab must not write the database). Dirty and the interval come from the database columns, so a restart loses no policy state.
   - The policy is a pure class (`LiveRenderPolicy`) with the clock as an argument, so every rule has a fast unit test with `MutableClock`.
2. Single-flight and bounds:
   - One `ConcurrentHashMap` claim for each run covers queued and running. One bounded executor (`max-concurrent` 1) with a priority queue (newest viewer first). A rejected submit releases the claim.
3. The final never waits (AC 3), by structure (C-1):
   - Own executor, own generator instance, own temp folder. No call to the completion service or to `JpaReportService.generate`. No `runLocks`, no `pathLocks`, no `aggregatorGrabber`.
   - The store lock is held only during the copy of `materialize`. The long step (generation) holds no lock and no database connection.
   - The final path "ignores" the live render: the live render checks `status = OPEN` before the copy, after the generation, and in the SQL of the publish. A live render that loses the race deletes its own zip.
4. Output and serving:
   - Output is a zip `live/v<n>.zip` (`ZipReportOutput` commits it atomically: a zip that exists is complete). Versions are immutable. The pointer is `live_version`, moved by one conditional native update (OPEN only, no `updated_at`).
   - Content is served by a second resource handler with `LiveArchiveResolver`, which follows the rules of `ReportArchiveResolver` and reads zips through `LiveVersionStore` (own `ZipHandleCache`; the live outputs are zips `live/v<n>.zip`, and live always uses stable uids). The entry, `version.json` and the page are controller methods that always answer at once.
5. The live generator:
   - Own `ReportGenerator`, plugins of the plugin folder minus the ids `jira` and `xray`, `ExecutorCiPlugin`, no `AggregatorGrabber`, no listeners, stable uids always on (D-5), report name from `allure.title`. A guard test fails when an export extension or a listener is in the live configuration. It never writes history: the history snapshot is a read-only call and `saveFinalBuild` is never called.
6. Security and errors:
   - `/allure/runs/**` is under `/allure/**`: same gate as reports (Q4), no matcher change. A bad id, an unknown run, a run without `live: true` and a dead run give 404 with no signal and no write. Failures of a render are logged and never reach the viewer. Errors from the controller go through the existing `GlobalExceptionHandler`/`ResponseStatusException` pattern of `RunController` (no path or exception text in the answer).

## Structure

### Inheritance Relationships
1. `LiveArchiveResolver` implements `ResourceResolver` (like `ReportArchiveResolver`).
2. `LiveRenderExecutorConfiguration` is a `@Configuration` with one `ExecutorService` bean `liveRenderExecutor`.
3. `LiveVersionResponse` is a `record`.
4. The task object of the executor is a private inner (non-static) class `RenderTask implements Runnable, Comparable<RenderTask>` inside `LiveRenderService`; the order is the newest look first.
5. `LiveReportGenerator` is a plain `@Component` class (no interface).

### Dependencies
1. `LiveRunController` injects `LiveRenderService`, `LiveVersionStore` and `AllureProperties`.
2. `LiveRenderService` injects `RunRepository`, `RunFileStore`, `HistoryService`, `JpaReportRepository` (for the alive set only), `LiveReportGenerator`, `LiveVersionStore`, `LiveViewerRegistry`, `ObjectMapper`, `RunProperties`, `AllureProperties` (reports dir for the history links), `Clock` and `@Qualifier("liveRenderExecutor") ExecutorService`. It must not inject `RunCompletionService`, `JpaReportService`, `AllureReportGenerator` or the `runCompletionExecutor` (test T-2).
3. `LiveReportGenerator` depends on `AllureProperties` (title, logo) and calls the static `AllureReportGenerator.loadPlugins`.
4. `LiveVersionStore` depends on `RunProperties` and the package-private `ZipHandleCache` and `ZipEntryResource`; the entry-opening code of `ReportStore.openEntry` is extracted to one shared package-private helper `ZipEntries.open(...)` (analysis D-2) so there is no copy.
5. `RedirectConfiguration` takes `ObjectProvider<LiveVersionStore>` lazily (the ten web slices that load it have no such bean). `LiveArchiveResolver` takes the same `ObjectProvider`.
6. `RunCompletionService` takes `ObjectProvider<LiveVersionStore>` (last constructor parameter) and calls `deleteAll` after the COMPLETED commit. `RunMaintenance` injects `LiveVersionStore` and calls `sweepTmp(id, limit)`.

### Layered Architecture
1. Controller layer: `LiveRunController` (entry, `version.json`, no-slash redirect), the resource handler of `RedirectConfiguration` (version content).
2. Service layer: `LiveRenderService` (signals, claim, render), `LiveRenderPolicy` (pure rules), `LiveViewerRegistry` (memory), `LiveVersionStore` (files and zip handles).
3. Generator layer: `LiveReportGenerator`.
4. Repository layer: `RunRepository.publishLive`, `RunRepository.touchLiveAttempt`.
5. Data access: the migrations `V20261206_2001__run_live_results.sql` and `V20261206_2018__run_live_attempt.sql`.
6. Exception handling layer: `ResponseStatusException` (404) in the controller as in `RunController`; render errors are caught in the task.

## Operations

### O-1 Create migrations - `V20261206_2001__run_live_results.sql` and `V20261206_2018__run_live_attempt.sql`
1. Responsibility: the count of results of the published version, and the start time of the last failed attempt.
2. SQL: `ALTER TABLE app_run ADD COLUMN IF NOT EXISTS live_results bigint NOT NULL DEFAULT 0;` and `ALTER TABLE app_run ADD COLUMN IF NOT EXISTS live_attempted_at timestamp(6) with time zone;` Both work on H2 and PostgreSQL. The file names are later than `V20261206_1921__run_batch.sql`.
3. `RunEntity`: add `@Column(name = "live_results", nullable = false) private long liveResults;` and `@Column(name = "live_attempted_at") private Instant liveAttemptedAt;` with the other live fields.
4. Verify: the migration test on PostgreSQL and H2 (the existing migration tests) pass; the entity maps (the Hibernate `validate` of the tests passes).

### O-2 Update `RunRepository`
1. `int publishLive(UUID id, int version, Instant renderedAt, long renderMs, long results, Instant viewedAt)`: native, `@Transactional`, `@Modifying(clearAutomatically = true, flushAutomatically = true)`. SQL: `UPDATE app_run SET live_version = :version, live_rendered_at = :renderedAt, live_attempted_at = :renderedAt, live_render_ms = :renderMs, live_results = :results, live_viewed_at = :viewedAt WHERE id = :id AND status = 'OPEN' AND live_version < :version`. No `updated_at`. No SQL `now()`.
2. `int touchLiveAttempt(UUID id, Instant attemptedAt, long renderMs)`: `UPDATE app_run SET live_attempted_at = :attemptedAt, live_render_ms = :renderMs WHERE id = :id AND status = 'OPEN'`. Used by a failed render. It never changes `live_rendered_at`, `live_version` or `updated_at`.
3. Verify: a repository test shows `updated_at` is unchanged after both calls; `publishLive` with a lower or equal version or a non-OPEN run returns 0.

### O-3 Update `RunProperties` - nested class `Live`
1. Add `private Live live = new Live();` with getter/setter and a static nested class `Live` (Lombok `@Getter @Setter` like the parent): `minIntervalSeconds` 30, `adaptiveFactor` 3, `viewerWindowSeconds` 120, `maxConcurrent` 1, `keepWarm` false, `keepWarmWindowMinutes` 5, `keepWarmIntervalSeconds` 30, `keepVersions` 2.
2. `application.yaml` under `allure.run.live:` with one comment for each key (kebab-case: `min-interval-seconds`, `adaptive-factor`, `viewer-window-seconds`, `max-concurrent`, `keep-warm`, `keep-warm-window-minutes`, `keep-warm-interval-seconds`, `keep-versions`).
3. Validation at start (the existing properties validation pattern, if any; else a check in `LiveRenderExecutorConfiguration`): `max-concurrent >= 1`, `keep-versions >= 1`, the other values `>= 1` (`adaptive-factor >= 1`). A bad value fails the start with a clear message.
4. Verify: a properties test binds the defaults and the overrides.

### O-4 Create `LiveRenderExecutorConfiguration`
1. Bean `liveRenderExecutor` of type `ExecutorService`: `new ThreadPoolExecutor(n, n, 0L, MILLISECONDS, new PriorityBlockingQueue<>())` with a thread factory (daemon, name `live-render-N`), `n = properties.getLive().getMaxConcurrent()`; `destroyMethod = "shutdownNow"`.
2. Note: `PriorityBlockingQueue<Runnable>` needs `Comparable` elements; the executor passes the `RenderTask` object itself (use `execute`, not `submit`, so the element is not wrapped in a `FutureTask`).
3. Verify: the bean name differs from `runCompletionExecutor`; two different instances (test T-2).

### O-5 Update `AllureReportGenerator` (small refactor, no behavior change)
1. `loadPlugins(Resource logo)` and `extractDefaultPlugin()` become package-private static. `extractDefaultPlugin` is `synchronized` on the class and a static boolean `defaultPluginsExtracted` makes the copy run once for each JVM; the second call returns the folder, or copies again when the folder is gone.
2. No other change. The final path keeps its code.
3. Verify: the existing generator tests and the golden tests stay green.

### O-6 Create `LiveReportGenerator` (package `helper`)
1. Responsibility: generate one live report zip. Never writes history, never exports, no global lock.
2. Constructor: `@Autowired LiveReportGenerator(AllureProperties allureProperties)` (calls the package-private constructor with an empty extra list); builds the configuration once: `ConfigurationBuilder.bundled().withPlugins(plugins).withExtensions(List.of(new ExecutorCiPlugin())).withStableUids(true)`, `withReportName(title)` when the title is not blank. `plugins` = `AllureReportGenerator.loadPlugins(logo)` without the plugins with config id `jira` or `xray` (a constant set `EXCLUDED_PLUGIN_IDS`), then `+` a list of extra plugin folders (empty in W09; the extension point of D-16: a method `withExtraPlugins(List<Plugin>)` is not needed now; the list field is a constructor argument of a package-private constructor that W10 uses).
3. Method `Path generate(Path zipFile, List<Path> dirs)`: `new ReportGenerator(configuration)` for each call (cheap; avoids shared state if `max-concurrent > 1`), then `try (ZipReportOutput out = new ZipReportOutput(zipFile, DuplicatePolicy.KEEP_FIRST)) { generator.generate(out, dirs); out.commit(); }`. Returns `zipFile`. No `synchronized`.
4. Methods `List<Extension> extensions()` and `List<Plugin> plugins()` (package-private, for the guard test T-9).
5. Verify: tests T-5 and T-6.

### O-7 Create `LiveViewerRegistry`
1. `ConcurrentHashMap<UUID, Instant>`. `touch(id, now)` keeps the larger value. `lastLook(id)`. `forget(id)`. `prune(Instant before)` removes old entries (called by `keepWarm` and at each 256th touch with a limit of 24 hours, so the map stays small). `snapshot()` returns a copy of the map (for keep-warm).
2. No Spring dependency except `@Component`.

### O-8 Create `LiveRenderPolicy`
1. Static pure methods as in C-10. `isDirty(run)`: false when `result_count <= 0`; true when `live_rendered_at == null` or `live_version == 0`; else `last_file_at != null && !last_file_at.isBefore(live_rendered_at)`.
2. `nextAllowedStart(run, props)`: `null` when neither `liveRenderedAt` nor `liveAttemptedAt` is set; else `max(liveRenderedAt, liveAttemptedAt) + max(minInterval, adaptiveFactor * liveRenderMs ms)`.
3. `shouldRender(run, lastLook, now, window, props)`: all rules of C-10, in that order.
4. Verify: unit tests T-3 with plain objects and a `MutableClock`.

### O-9 Create `LiveVersionStore` (package `service`)
1. Attributes: `RunProperties`, own `ZipHandleCache` (small, for example 16 handles; check its constructor), `Clock` not needed.
2. Methods:
   - `Path zipPath(UUID runId, int n)`: `<dir>/<runId>/live/v<n>.zip`. Only a `UUID` and an `int` are used.
   - `Path newTmpZip(UUID runId, int n)` is not needed: `ZipReportOutput` writes `<zip>.tmp` itself. `liveDir(runId)` gives the folder and `ensureDir(runId)` creates it. `highestNumber(runId)` gives the highest file number or 0. `delete(runId, n)` deletes one version and an empty `live` folder.
   - `OptionalInt latest(UUID runId, int pointer)`: list `v*.zip` names, parse the digits, return the highest `<= pointer` (C-15). Parse failures are ignored.
   - `Optional<ZipEntryResource> openEntry(UUID runId, int n, String name)`: through the shared `ZipEntries.open` helper and the own cache. Empty when the file or the entry is missing. A request for a version above the highest existing file is empty (404).
   - `void deleteOlder(UUID runId, int keep)`: delete all but the newest `keep` `v<n>.zip` files; invalidate the cache entries first.
   - `void sweepTmp(UUID runId)`: delete `live/*.tmp`. `void sweepTmp(UUID runId, Instant limit)`: delete only the `.tmp` files that did not change since `limit` (used by `RunMaintenance`).
   - `void deleteAll(UUID runId)`: delete all version and `.tmp` files, invalidate the cache entries first, and remove the empty `live` folder. Best effort: a failure is logged and ignored. `RunCompletionService` calls it after the COMPLETED commit.
3. Constraints: no file path from request text; IO errors give `Optional.empty()` and a log line without the path in the answer.
4. Verify: unit tests with a temp folder: latest, prune, tmp sweep, entry with Range through the resource.

### O-10 Create `LiveRenderService`
1. Attributes: the dependencies of Structure/Dependencies 2; `ConcurrentHashMap<UUID, Boolean> claims`.
2. `Optional<LiveStatus> signal(UUID runId)`:
   - `run = runs.findById(runId)`; empty or `!liveEnabled`: return empty, no touch.
   - If the status is not OPEN: return the `LiveStatus` of the run (private `describe`), no touch, no start.
   - `now = clock.instant()`; `viewers.touch(runId, now)`; `submitIfAllowed(run, now, props.viewerWindow)`.
   - Return the `LiveStatus` (it reads `latest(runId, run.getLiveVersion())` for `version`).
3. `Optional<LiveStatus> status(UUID runId)`: the same read without a touch and without a start (used by a status path that must not signal; the controller uses `signal` for both live endpoints).
4. `void keepWarm()` (C-16): `scheduledKeepWarm()` is the `@Scheduled` method and calls it. Returns at once when the flag is off. Else for every entry of `viewers.snapshot()` that is within `keep-warm-window` and has an OPEN run with `live_enabled`: `submitIfAllowed(run, now, keepWarmWindow)`; a failure of one run is logged and does not stop the loop; then `viewers.prune(now - keepWarmWindow)`.
5. `submitIfAllowed(run, now, window)`: `LiveRenderPolicy.shouldRender(...)`; then the claim (`claims.putIfAbsent`); then `executor.execute(new RenderTask(runId, lastLook, window))`; on `RejectedExecutionException` release the claim and log.
6. `render(runId, lastLook, window)`: the sequence of C-8 (the policy is checked again on the fresh run). All steps in one `try/finally` that deletes temp folders and releases the claim. `RunStorageFullException` and `IOException`/`UncheckedIOException`: log without stack for the expected case, call `failed(...)`, which deletes the zip of the failed number and calls `touchLiveAttempt`. Any `RuntimeException`: log with the stack, `touchLiveAttempt` (its own failure is caught and logged).
7. Time stamps (`t0`, the look) come from `Clock`; `live_render_ms` comes from `System.nanoTime()`. `live_viewed_at` = last look (from the registry) at the start of the render.
8. Annotations: `@Service`, `@Slf4j`. No `@Transactional` on any method. The method `writeSnapshot` has its own transaction.
9. Constraints: no import of `RunCompletionService`, `JpaReportService`, `AllureReportGenerator`; `render` calls no method that takes a lock other than `store.materialize` and short repository calls.
10. Verify: T-1 to T-9.

### O-11 Create `LiveRunController`
1. `@RestController`, mappings:
   - `GET /allure/runs/{id:<uuid regex>}/`: C-14. Produces a `ResponseEntity<Void>` 302 with `Location` and `Cache-Control: no-store`, or the "rendering" page `text/html;charset=UTF-8`. The page is a string constant with `%d` for the result count; the only dynamic values are the number `resultsNow` and, if needed, the validated UUID (`html` escape not needed, but built with `String.format` only from a number). Page text: "Rendering, N results so far", `<meta http-equiv="refresh" content="3">`.
   - `GET /allure/runs/{id}/version.json`: `LiveVersionResponse`, `Cache-Control: no-store`. 404 for the cases of C-14 (1). For a COMPLETED run: `status` COMPLETED and `reportUrl`; no signal.
   - `GET /allure/runs/{id}` (no slash) and `GET /allure/runs/{id}/v{n}` (no slash): not controller methods; they are redirects of `RedirectConfiguration` (O-12) that keep the query.
2. The path variable regex is `PathUtil.UUID_PATTERN`; anything else is 404 (no controller match, so the request falls to the resource handler, which also returns null: 404).
3. Order check: controller mappings win over resource handlers, so `v{n}/**` and only that goes to `LiveArchiveResolver`. A test proves it (T-10).

### O-12 Update `RedirectConfiguration` and create `LiveArchiveResolver`
1. A second handler in `addResourceHandlers`: pattern `/allure/runs/**` with the ETag generator of W05, `resourceChain(false)`, `addResolver(new LiveArchiveResolver(liveStore))`, `setCacheControl(CacheControl.maxAge(1h).cachePrivate())` (D-3).
2. `LiveArchiveResolver`: path `<uuid>/v<digits>/<entry>`. Same rules as `ReportArchiveResolver` (decode once, `UUID_SEGMENT`, lower case, `ReportOutput.checkName` for a non-empty entry, empty entry means `index.html`, null instead of an exception, never calls the chain). Second segment: `^v([0-9]{1,9})$`, else null. `liveStore.getObject().openEntry(uuid, n, rest)`.
3. The handler registration takes `ObjectProvider<LiveVersionStore>` (lazy).
4. Two redirect view controllers in `addViewControllers` (302, `setKeepQueryParams(true)`): `/allure/runs/{uuid:[0-9a-fA-F-]+}` to `/allure/runs/{uuid}/`, and `/allure/runs/{uuid}/{version:v[0-9]{1,9}}` to `/allure/runs/{uuid}/{version}/`. `LiveArchiveResolver` returns null for `v{n}` without the slash (it checks the request URI), so the redirect is the only way.
5. Verify: T-10 and the slices still load.

### O-13 Update `RunCompletionService` and `JpaReportService` (refactor only)
1. `RunCompletionService.executorInfo` calls `RunExecutorInfos.toExecutorInfo(...)`; no behavior change.
2. `JpaReportService` gets the package-private static overload `indexUrl(baseUrl, reportsDir, uuid)`; the instance method calls it and the live service uses it.
3. `ReportStore.openEntry` calls the shared `ZipEntries.open(cache, zip, entryName, label)` (same behavior).
4. `RunCompletionService` takes `ObjectProvider<LiveVersionStore>` and, after the COMPLETED commit, deletes the live versions (C-18).
5. Verify: `RunCompletionTest` and the report tests stay green.

### O-14 Update `RunMaintenance`
1. The existing stale sweep calls `liveVersions.sweepTmp(id, now.minus(ORPHAN_AGE))` for each run folder it visits (no new job; `LiveVersionStore` is injected into `RunMaintenance`). The `@Scheduled` keep-warm method `scheduledKeepWarm()` (C-16) lives in `LiveRenderService`; it returns at once when `keep-warm` is false.

## Test design

All tests use the clock bean `MutableClock` of `RunTestClockConfiguration` and real H2 beans like `RunCompletionTest` unless stated. The golden results of the existing tests are used as live input.

### AC 3: "the final render is never blocked by a live render"

- **T-1 `LiveRenderDoesNotBlockFinalTest` (the proof).** Setup: `@SpringBootTest`; `@MockitoBean LiveReportGenerator` whose `generate` counts down `entered`, then awaits `release` (a `CountDownLatch`, 60 s safety timeout) and then writes a minimal valid zip (or just returns the zip path of a tiny file, since the live service only moves nothing: the zip is created by the generator; the double creates a one-entry zip so the publish step works).
  1. Open a live run, push the golden results, advance the clock, call `liveRenderService.signal(runId)`. Assert `entered` is reached within 10 s: a live render is now inside the generator. Assert `version.json` answers at once with `rendering: true` (the viewer is also not blocked).
  2. While the live render is blocked: `runCompletionService.requestCompletion(runId, true)` and `awaitCompletion(runId, 60)`. Assert `COMPLETED` within 60 s. `entered` count is still 1 and `release` is still closed: the final finished while the live render was blocked.
  3. Assert that compaction does not wait: in a separate thread call `store.compact(runId)` (a run with more than one segment: push a second batch before `complete`; or compact before step 2) and assert it ends in less than 5 s (`assertTimeoutPreemptively`). Also assert `store.commit` of a push to another open run is not slowed.
  4. Release the latch. Wait until the live task ends (poll `claims` through `liveRenderService.status(runId).rendering == false`, 10 s).
  5. Assert: the run is COMPLETED; `live_version` is still 0 (the publish lost: status not OPEN); no `v<n>.zip` and no `.tmp` remain in `live/`; the temp folder of the live render is deleted; `report_count` is 1 and the history rows of the path are 1 (the final trend point only; live wrote none); `app_run.updated_at` is the value that the completion set (live did not move it).
  The test fails if any code in the live path takes a lock or a thread that the completion needs: the completion then times out in step 2.
- **T-2 `LiveRenderStructureTest` (structure).** Reflection checks: (a) the bean `liveRenderExecutor` and the bean `runCompletionExecutor` are different objects; (b) no constructor parameter or field of `LiveRenderService`, `LiveReportGenerator`, `LiveVersionStore`, `LiveRunController` has the type `RunCompletionService`, `JpaReportService`, `AllureReportGenerator`; (c) `LiveRenderService` has no field qualified with `runCompletionExecutor`; (d) the executor of live has `maxConcurrent` threads and the completion executor has `completionThreads` threads (separate pools). A source-level check (read the class files with ASM or the plain text of the source) that `LiveRenderService` does not contain the words `runLocks`, `pathLocks` or `saveFinalBuild` is optional.
- **T-3 `LiveRenderThreadIsolationTest`.** With the live executor busy (block one live render with the latch of T-1) and the live queue holding one more task, a completion still gets a free thread of `runCompletionExecutor` (the two completion threads are not used by live) and a second completion of another run also finishes. Both completions end while live is blocked.
- **T-4 `LiveRenderNoLockDuringGenerationTest`.** While the live generator is blocked (latch), take the write lock path of the store: `store.compact(runId)`, `store.stage` plus `commit` of a push to the same run, and `store.deleteRunIf(runId, () -> true)` on a second run. Each ends within 5 s. This proves `materialize` released the read lock before the generation (analysis, Technical Risks).
- **T-4b `LiveRenderFinalWinsRaceTest`.** The run goes to COMPLETING while a live render is queued but not started (the executor has its only thread blocked by a render of another run): the queued task stops at step 1 with no zip. And: the run is aborted (`casStatus` to ABORTED) while the render is in the generator; at the release the render deletes its zip, `publishLive` returns 0, and no `v<n>.zip` remains.

### AC 2 and AC 1 and the policy

- **T-5 `LiveRenderSingleFlightTest` (AC 2).** A blocking double of `LiveReportGenerator` that counts the number of calls inside at the same time (`AtomicInteger current`, `max`). 32 threads call `signal(runId)` at once (a `CyclicBarrier`) on a dirty run with a recent look. Assert `max == 1` and total calls `== 1` after release. Then with 2 runs and `max-concurrent` 1: `max == 1` over both runs (the bound); with `max-concurrent` 2 in a second test class: `max <= 2` and at most 1 for each run.
- **T-6 `LiveRenderPolicyTest` (pure, no Spring).** Table tests with `MutableClock`: not OPEN gives no render; `result_count` 0 gives no render; not dirty gives no render; dirty without a look gives no render (AC 1); a look older than `viewer-window` gives no render; a look inside the window with `live_rendered_at` 10 s ago gives no render (interval 30 s); at 31 s gives a render; adaptive: `live_render_ms` 20 000 gives next start after 60 s; `last_file_at == live_rendered_at` is dirty (`>=`); a push after the render start is dirty again; the first render has no interval.
- **T-7 `LiveRenderNoLookNoRenderTest` (AC 1).** Push many files over several clock steps with no `signal`: the double generator has 0 calls and `live_version` stays 0. Then one `signal`: exactly 1 call. Keep-warm off: the scheduled method with an empty registry does nothing; keep-warm on, with a look 4 min ago: one render; with a look 6 min ago: none; keep-warm never renders a clean run.
- **T-8 `LiveRenderPublishTest`.** A real generator (`LiveReportGenerator` with the golden input): after one signal and wait, `live_version` is 1, `live_results` equals the number of `*-result.json` files, `live_render_ms > 0`, `v1.zip` exists and `index.html` can be read from it; `app_run.updated_at` is unchanged; a second render after a push gives `v2.zip` and `live_version` 2; `keep-versions` 2 deletes `v1.zip` after `v3`; a failed generator (double throws) leaves the old version, moves `live_rendered_at` (interval rule) and does not change `live_version`.
- **T-9 `LiveGeneratorConfigurationTest`.** The live configuration has no extension from the packages `io.qameta.allure.jira` and `io.qameta.allure.xray` and no `AllureServerPlugin` listener; the plugin ids `jira` and `xray` are not loaded; `withStableUids` is true even when `allure.reports.stable-uids` is false; the title is used; no history row is written by a live render (row counts before and after are equal).

### HTTP and security

- **T-10 `LiveRunControllerTest` and `LiveArchiveResolverTest`.** Entry: unknown id 404 with no signal and no DB write; `live_enabled` false 404; ABORTED/EXPIRED 404; COMPLETED with a report 302 to `/allure/reports/<uuid>/`; OPEN without a version: 200 page with "Rendering, N results so far" and the refresh header; with a version: 302 to `v<n>/` with `no-store`; the no-slash form 302 to the slash form. `version.json` fields and `no-store`. `v{n}/index.html` from the zip with `Cache-Control: private, max-age=3600`, ETag, and a Range request gives 206 and a correct slice; `v{n}/` equals `index.html`; `../`, `%2e%2e`, `%5c`, a NUL, a version `v0000000000`, `v-1`, a deleted version: all 404; the controller mapping wins over the handler (the entry never reaches the resolver). A lost zip file (pointer above the files) gives the previous version or the page (C-15).
- **T-11 `LiveRunSecurityTest`.** Same answers as for `/allure/reports/**` for: anonymous and guest users under `requireApiAuth` true and false, and in legacy basic mode (anonymous 401/redirect as for reports; guest allowed as for reports). The test copies the existing report security test cases and changes the URL. A bad id gives 404 without a viewer signal.
- **T-12 Migration and entity.** The PostgreSQL migration test and the H2 test apply `V20261206_2001__run_live_results.sql` and `V20261206_2018__run_live_attempt.sql`; `RunEntity.liveResults` and `liveAttemptedAt` map; `RunResponse` is unchanged (its JSON test stays green).

### Regression

`./gradlew build` with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`, in the foreground, all tests green; W08 `RunCompletionTest` and the golden tests stay green (they prove the refactors of O-5 and O-13).

## Norms

1. Annotation standards: `@Service`/`@Component` with constructor injection (Lombok `@RequiredArgsConstructor` only where the classes of W07/W08 do the same; `@Qualifier("liveRenderExecutor")` on the executor parameter). `@Slf4j` for logs. No `@Transactional` on live methods. Native `@Modifying(clearAutomatically = true, flushAutomatically = true)` for the new repository methods, as the existing ones.
2. Dependency injection: lazy `ObjectProvider` where a web slice has no bean (the resource handler). Settings from `RunProperties.Live` only; no `@Value`, except the placeholder of the `@Scheduled` annotation.
3. Exception handling: 404 with `ResponseStatusException` in the controller, same as `RunController`; the answer has no path and no exception text. In the render task: catch `RuntimeException` and `IOException`, log, call `touchLiveAttempt`, never rethrow into the executor. `RunStorageFullException` is a log line at WARN.
4. Data validation: the path variable is the UUID regex of `PathUtil`; the version is `v` plus 1 to 9 digits; the entry name passes `ReportOutput.checkName`; no file path is built from request text.
5. Time: every time value comes from the `Clock` bean; SQL has no `now()` (W08 C-7).
6. Logging: INFO at the start and the end of a render with run id, version, result count and milliseconds (no paths); WARN for a skipped render (disk, a lost publish); DEBUG for a signal that did not start a render.
7. Documentation: Javadoc on each new class that states the AC 3 rule (what it does not hold). The settings have a comment in `application.yaml`. The Javadoc and this canvas use ASD-STE100 Simplified Technical English.
8. Style: the code style of the neighbor classes (4 spaces, final locals, `var` only where the neighbors use it).

## Safeguards

1. Functional constraints: no render when nobody looks (AC 1); at most one render at a time for each run and at most `max-concurrent` over all runs (AC 2); the final render is never blocked by a live render (AC 3, C-1 and tests T-1 to T-4b); only an OPEN run with `live_enabled` and `result_count > 0` renders; versions are immutable and numbered, the pointer only grows, the newest `keep-versions` (2) stay.
2. Final-path constraints (AC 3): live code never uses `runCompletionExecutor`, `runLocks`, `RunCompletionService`, `JpaReportService.generate`, `AllureReportGenerator.generate`, `pathLocks` or `aggregatorGrabber`; no store lock and no database connection is held during a generation; the live render does not cancel, interrupt or wait for the final path, and the final path does not call or wait for the live code. The temp folder of a live render is its own.
3. Never writes history, never calls `saveFinalBuild`, never calls a listener or an export plugin (`jira`, `xray`, YouTrack), never changes `app_run.updated_at` (W08 C-10), never changes `status`.
4. Performance constraints: the entry, `version.json` and the page answer without waiting for a render (one run row read, no write); a poll of `version.json` writes nothing; the render CPU share is bounded by `max-concurrent` and by the interval `max(30 s, 3 x last render time)`; the live disk use is bounded by `keep-versions` zips and one temp folder for each running render.
5. Security constraints: `/allure/runs/**` has the same gate as `/allure/reports/**` (Q4) and no new matcher; unknown, bad or dead runs give 404 and start nothing; a guest can start a render only for a live run and only at the rate of the policy; the cache header is `private`; no path or exception text in any answer.
6. Integration constraints: the generator fork API (`ConfigurationBuilder`, `ZipReportOutput`) is used as the main generator uses it; the W05 resource handler and its tests are not changed (only a second handler is added); `RunResponse` JSON is not changed; the ten web slices still load `RedirectConfiguration`.
7. Business rule constraints: dirty is `last_file_at >= live_rendered_at` (or no version is published and the run has a result) with `live_rendered_at` taken before the copy (no lost push); a failed render counts for the interval (`live_attempted_at`) and the run stays dirty, so it is retried after the interval; a COMPLETED run's entry goes to the final report; a re-opened run goes back to live versions with `live_version + 1`.
8. Exception handling constraints: errors of a render never reach the viewer; the old version stays; the claim is always released (`finally`); a rejected submit never leaves a claim; the answers of the controller use the existing generic error pattern.
9. Technical constraints: two new columns and two migrations only; JVM tests only, no native build (the blocked-command rule of `.claude/work-task.json`); native metadata needs are in C-12 for W16; no new template, no new dependency; live zips are written only inside `<runs dir>/<runId>/live/`.
10. Data constraints: `live_results` is `bigint NOT NULL DEFAULT 0`; `live_attempted_at` is a nullable timestamp; `live_version` is monotonic; `v<n>.zip` exists only when complete (`.tmp` then move); a `live/*.tmp` left by a crash is removed (C-15).
11. API constraints: `version.json` has the fields of C-13 and is stable for W10; `Cache-Control: no-store` on the entry, the page and `version.json`; version content `private, max-age=3600` with an ETag; the entry 302 uses a path without host.
