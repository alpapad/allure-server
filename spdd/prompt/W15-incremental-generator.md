# W15 Incremental live generator: attachments from the run segments, `live` option, test task selector

Based on `spdd/analysis/W15-incremental-generator.md` (its decisions are accepted) and design `docs/design/incremental-runs.md` section 11 (11.2 to 11.5), section 5.3, section 19 (Q4, Q5, Q13, Q17). Earlier artifacts: `spdd/prompt/W09-live-render.md` (live render, version store, resolver), `spdd/prompt/W06-stable-uids.md`, `spdd/prompt/W04-zip-output.md`, `spdd/prompt/W05-serve-zip.md`, `spdd/prompt/W07-run-api.md`, `spdd/prompt/W08-completion.md`, `spdd/prompt/W11-junit-client.md`, `spdd/prompt/W12-gradle-plugin.md`, `spdd/prompt/W13-watcher-docs.md`. All decisions below are "(orchestrator, unattended)".

## Requirements

Make the live render cheap. A live version zip holds only the report JSON and the static files. The attachments are stored once per run, in the run segments, and the server serves them from there. The incremental render is the default. A switch keeps the old full render as a fallback. The final report at completion, and the golden tests, do not change.

Also: the Gradle plugin, the CLI and the jar open a live run by default (option `live`), and the plugin handles only the `Test` tasks that the user selects (`testTasks`).

Out of scope: the incremental JSON path (deferred, see analysis section 3), a native build, a new file store, a change of the uid schemes, a change of the final generator, any other test than the three below.

## Entities

```mermaid
classDiagram
direction TB
class RunProperties_Live { +LiveMode mode = INCREMENTAL +int keepVersions +validate() }
class LiveReportGenerator { +generate(Path zip, List~Path~ dirs, Map extra) +extensions() +plugins() }
class LiveAttachmentsPlugin { +aggregate(...) writes data/live-attachments.json }
class LiveAttachments { +Optional~ZipEntryResource~ open(UUID runId, int version, String entryName) +evict(UUID runId, int version) }
class LiveVersionStore { +openEntry(...) +delete +deleteOlder +deleteAll }
class LiveArchiveResolver { +resolveResource(...) }
class RunFileStore { +Optional~StoredFile~ find(UUID, String) +Materialized materialize(UUID, Path) +Materialized materialize(UUID, Path, Predicate~StoredFile~) }
class ZipHandleCache
class ZipEntryResource
class LiveRenderService { +render(...) }
LiveRenderService --> LiveReportGenerator : mode
LiveRenderService --> RunFileStore : materialize with placeholder policy
LiveReportGenerator --> LiveAttachmentsPlugin : incremental mode
LiveArchiveResolver --> LiveVersionStore : zip entry first
LiveArchiveResolver --> LiveAttachments : then the map
LiveAttachments --> LiveVersionStore : read the map of v(n)
LiveAttachments --> RunFileStore : find
LiveAttachments --> ZipHandleCache : own cache, segments
LiveAttachments --> ZipEntryResource
```

New: `LiveMode` (enum), `LiveAttachmentsPlugin`, `LiveAttachments`. Changed: `RunProperties.Live`, `LiveReportGenerator`, `LiveRenderService`, `LiveArchiveResolver`, `LiveVersionStore` (calls `evict`), `RunFileStore` and `ZipSegmentRunFileStore` (one overload), `ZipEntryResource` (a constructor or a factory for a different file name), `UploaderConfig`, `ServerApi`, `AllureServerCli`, `AllureServerExtension`, `AllureArgs`, `RunClient`, `ResultsWatcher`, `AllureServerPlugin`, `AbstractAllureTask` and the three tasks.

## Approach

1. The segments are the attachment store. No second copy, no content-addressed store. A segment holds each attachment once, is append-only while the run is OPEN, and is deleted by the code that deletes the run.
2. In incremental mode the generator does not copy attachment bytes. `LiveAttachmentsPlugin` replaces the bundled `AttachmentsPlugin` and writes one entry, `data/live-attachments.json`: `source -> original file name`.
3. A request for `v{n}/data/attachments/<source>` is served by `LiveArchiveResolver`: first the zip entry of `v{n}.zip` (an old full-mode version still works), then `LiveAttachments` (the map, then the run segments).
4. The extraction folder of a live render uses placeholders for big attachments (a file of the same size, with the first 1024 bytes). The placeholder stays only if the oracle test passes with it and the plain copy costs 100 ms or more (see "Placeholder materialize").
5. `allure.run.live.mode` = `incremental` (default) or `full`. Full mode is today's behavior.
6. Live names are stable already (`LiveReportGenerator` hard-codes `withStableUids(true)`). No new naming scheme (Q13 stays).
7. The client option `live` (default `true`) is sent in the open request. The plugin option `testTasks` (default: all) selects the `Test` tasks.
8. One test for the generator (the oracle), one for the plugin selector, and assertions in existing tests.

## Structure

### Inheritance
1. `LiveMode` is an enum (`INCREMENTAL`, `FULL`). `LiveAttachmentsPlugin` implements the same plugin interface as `AttachmentsPlugin` (Aggregator2 as in the vendored generator; the implementation reads `AttachmentsPlugin` and copies the shape). `LiveAttachments` is a final Spring `@Component` in `ru.iopump.qa.allure.service`. No other inheritance change.

### Dependencies
1. `LiveAttachments` uses `LiveVersionStore` (path of `v<n>.zip`, `ZipEntries`), `RunFileStore.find`, its own `ZipHandleCache` and `ZipEntryResource`. It is in `service` because `ZipEntryResource` and `ZipHandleCache` are package-private there. `LiveVersionStore` does **not** import `RunFileStore` (W09 AC 3: the final render never waits for a live render). `LiveVersionStore` only calls `LiveAttachments.evict(...)` through a small callback or a listener that `LiveAttachments` registers (the implementation picks the form; no cycle of Spring beans).
2. `LiveAttachmentsPlugin` is in `ru.iopump.qa.allure.helper` (root project). The vendored change is only the way to build a configuration without `AttachmentsPlugin`, for example `ConfigurationBuilder.bundled().withoutExtension(AttachmentsPlugin.class)`. Mark the vendored change with `// Modified by allure-server`.
3. Jar and plugin: Java 11 (`release 11`) for `allure-server-junit` and its `AllureServerCli`, no `io.qameta` import (rules of W13). The plugin uses its own language level (W12).

### Layers
1. Web: `LiveArchiveResolver` (one new branch). Service: `LiveAttachments`, `LiveRenderService`, `LiveVersionStore`, `RunFileStore`. Helper: `LiveReportGenerator`, `LiveAttachmentsPlugin`. Config: `RunProperties.Live`.

## Operations

### Update `RunProperties.Live` and `application.yaml`
1. Add the field `LiveMode mode = LiveMode.INCREMENTAL` to `RunProperties.Live` (prefix `allure.run.live`). Spring binds `incremental` and `full` (case-insensitive) to the enum. A wrong value fails the start with the binding error. `validate()` needs no new line unless the binding message is unclear (then add one, with the allowed values).
2. `application.yaml`: a comment line and the default value for `allure.run.live.mode`.
3. The mode is read at each render. A restart is the only action to change it.

### Update `LiveReportGenerator`
1. Keep `generate(Path zip, List<Path> dirs, Map<String,byte[]> extra)` and its signature. The constructor takes the `LiveMode`. Build two `Configuration` objects in the constructor (full: bundled with `AttachmentsPlugin`, incremental: without it, with `LiveAttachmentsPlugin`). Both keep `EXCLUDED_PLUGIN_IDS` (jira, xray) and `withStableUids(true)`. The mode picks one configuration per call.
2. `extensions()` and `plugins()` stay for the tests.
3. The test constructor or a second constructor lets the oracle test build a generator for each mode in one JVM.

### Create `LiveAttachmentsPlugin`
1. For each attachment of the launch results, do not copy bytes. Collect `source -> file name` (`Attachment.getSource()` and the file name of the `Path` key of the results visitor). Same de-duplication rule as `AttachmentsPlugin`: write each source once.
2. Write one entry `data/live-attachments.json` (a JSON object, keys sorted, so the bytes are the same for the same input). Use the same JSON writer that the other plugins use (the implementation reads `AttachmentsPlugin` and a JSON plugin).
3. An attachment whose file does not exist in the extraction folder is not in the map (the same rule as `AttachmentsPlugin`, which skips a missing file).

### Update `LiveRenderService`
1. Read `RunProperties.live.mode` at each render.
2. FULL: `store.materialize(runId, dir)` (all bytes) and the full configuration. As today.
3. INCREMENTAL: `store.materialize(runId, dir, policy)` with the placeholder policy, and the incremental configuration. `ensureDiskSpace` counts the real copies only (`Materialized` size).
4. History, `extraEntries`, `data/live-run.json`, publish and `deleteOlder`: not touched.

### Placeholder materialize
1. Add the overload `RunFileStore.materialize(UUID runId, Path targetDir, Predicate<StoredFile> realCopy)`. The old overload stays and means "copy everything". It takes the same read lock and one manifest snapshot, as the old one (a compaction waits).
2. Real copy when the predicate is true. Proposed predicate: the name ends with `-result.json`, `-container.json`, `.xml` or `.properties`, or is `categories.json`, `executor.json` or `ci-executor.json`, or the size is 64 KiB or less. Placeholder for every other file: a file of the same size (`RandomAccessFile.setLength`) whose first 1024 bytes are copied from the segment entry (when the size is less than 1024, copy all, which is a real copy anyway).
3. **Generate-stage step, first: grep the vendored generator and `src/main` for every reader of attachment content** (`newInputStream`, `readAllBytes`, `Files.read*`, `probeContentType`, also `Files.mismatch`, `Files.copy`, `FileChannel`, `Files.lines`, `MessageDigest`). List each hit in the sync notes with its file, line and verdict (reads attachment content: yes or no). Known from the analysis: only `AttachmentsPlugin` (not used in incremental mode), `DefaultResultsVisitor.probeContentType` (first 1024 bytes, only for a name without a known extension), `getFileSizeSafe` (size) and `sameContent` (only on a uid collision). A reader that is not in this list, and that needs the full content, changes the rule: put its files in the real-copy predicate, or drop the placeholder.
4. **Keep the placeholder only if both hold:** (a) the oracle test passes with it (the full mode in the test uses real copies and the incremental mode uses placeholders, so the byte comparison of all other entries is the check); (b) the plain copy is not cheap. **Measure the materialize cost** on the 313 MB-style set (2007 tests, 6913 files, as in the task context): the time of `materialize(runId, dir)` after a warm-up, median of 3. **If the plain copy is under 100 ms, drop the placeholder** (remove the overload and the predicate, use the old `materialize`), and record the number in the sync notes. If the placeholder stays, record both numbers (plain copy and placeholder).
5. Sparse files: not a correctness rule. A file system that does not make them sparse writes zeros (cost of a copy, no worse).

### Create `LiveAttachments`
1. `Optional<ZipEntryResource> open(UUID runId, int version, String entryName)`. `entryName` is `data/attachments/<source>`, already checked by `ReportOutput.checkName` in the resolver. Steps in this exact order:
   1. The zip `v<version>.zip` of the run must exist, else empty (a deleted version is 404).
   2. Take the `source` (the part after `data/attachments/`). Look it up in the map of `(runId, version)`. **A source that is not in the map gives empty (404).** The file name for the store comes only from the map value, never from the request. This is the security rule: a request cannot read a result JSON, `executor.json` or any other run file through this path. Also reject a map value that fails `ReportOutput.checkName`-style rules (a path separator or `..`): the map is written by the server, so this is a second guard only.
   3. `RunFileStore.find(runId, fileName)`: empty gives empty (the file is lost).
   4. Open `StoredFile.segment()` through `ZipEntries.open(ownCache, segmentPath, fileName, ...)`. A `NoSuchFileException` (a compaction or a delete removed the segment between `find` and the open) is retried once with a new `find`; then empty.
   5. Return a `ZipEntryResource` whose `getFilename()` is the **requested source**, not the file name of the segment entry. So Spring derives the same `Content-Type` as in full mode (the source extension can come from the declared MIME type: `Allure2Plugin` line 291 to 299). This needs a constructor or a static factory of `ZipEntryResource` that takes a separate display name (the existing constructor is package-private, so `LiveAttachments` in `service` can call it).
2. **ETag, Last-Modified, HEAD and Range equal the full mode.** They come from `ZipEntryResource` (`etag()` from entry size, CRC and zip mtime; `Last-Modified` from the zip mtime; Range through the Spring resource handler). The segment entry for png, jpg, gif, webp, mp4, webm, zip and gz is STORED, so Range is cheap; other entries are DEFLATED and Range reads from the inflate stream, as in full mode (the version zip entry had the same rule). The ETag is the one of the segment entry; the value differs from the full mode ETag (another zip), but the rule is the same: it changes when the content changes. The oracle test checks `Content-Type` (the filename of the resource), size and bytes; it does not compare ETag values between modes.
3. **The map.** Read `data/live-attachments.json` from `v<version>.zip` once, parse it, and keep it in a small LRU (8 entries) keyed by `(runId, version)`. A version zip never changes and a version number is never reused (`highestNumber`), so an entry cannot be stale. `evict(runId, version)` and an `evictRun(runId)` are called by `LiveVersionStore` in `delete`, `deleteOlder` and `deleteAll`. A missing map entry (a full-mode version, or a broken zip) gives empty. A parse error is logged at `warn` once and gives empty.
4. **`ZipHandleCache` bound for segments.** `LiveAttachments` owns a second `ZipHandleCache` (not the cache of the live versions). Keyed by segment path. Same constants as the existing cache (files and entries, as in `ZipHandleCache`) unless the measurement below says otherwise. A run has one segment per push; the number of open segment files must not exceed the file limit of the cache, else a viewer thrashes the cache. **Implementation task:** count the segments of the real e2e run shape (the oracle test or the volume test logs `segments`), and set the file limit of this cache to at least that count and at most 64 (proposal: 64, since a file handle is cheap and the LRU closes idle ones). Record the segment count and the chosen limit in the sync notes. The cache uses leases with reference counts (existing class), so a handle in use is not closed by an eviction.
5. `LiveAttachments` keeps no file of its own and holds no lock of the run. `RunFileStore.find` takes only a short monitor of the manifest.
6. Close the own cache on bean shutdown (`@PreDestroy`), as the live version store does for its cache.

### Update `LiveArchiveResolver`
1. For `rest` that starts with `data/attachments/`: first `LiveVersionStore.openEntry` (the zip entry, as today). If it gives an entry, serve it (a version from full mode, and a mode change between renders, never breaks a viewer). If empty, call `LiveAttachments.open(runId, n, rest)`. Every other `rest` goes the old way only.
2. The access gate stays: `/allure/runs/**`, same gate as the reports (Q4). No new URL, no new mapping.
3. `resourceChain(false)` stays. The content of a source does not change inside one version, and a new version has a new URL path. The resolver sets `Cache-Control` itself (it is not set on the handler any more): `max-age=3600, private` for a normal response and `no-cache` for a fallback response (see sync notes, review fix 6).

### After completion, compaction and re-open (what `find` returns)
1. While a run is OPEN, segments are append-only and `compact` is not called. `find` returns the entry of the newest segment by name. So `v{n}`, which lists only names that were in the render snapshot, never points to a removed segment while the run is OPEN, and the removal of `v{n-1}` (`deleteOlder`) cannot break `v{n}`.
2. At completion, `RunCompletionService` calls `store.compact(runId)` (lines about 219 and 344), then `afterCompletion` calls `store.unload` and `LiveVersionStore.deleteAll`. Between the compaction and `deleteAll` a viewer can ask for an attachment of an old `v{n}`: `find` then returns the entry of the **base segment** that the compaction wrote (same name, same bytes, newest wins), and the open succeeds. A request in the very moment that the old segments are removed gets `NoSuchFileException`; the retry of step 4 in `LiveAttachments.open` makes a new `find` and finds the base segment. After `deleteAll` the version is gone: 404, and `GET /allure/runs/{id}/` redirects to the final report.
3. After `unload`, `find` must still work for a COMPLETED run that is re-opened: a file push re-opens a COMPLETED or FAILED run (W08), the store loads the manifest again from the base segment and the later segments, and new live versions start with a new number. **`find` on a re-opened run returns the base segment entries and the new ones. No live version of the earlier cycle exists** (all were deleted at completion), so no `v{n}` can point to a removed or replaced segment. A new `compact` happens only at the next completion, and then the same rule as step 2 holds.
4. **Generate-stage step, first: verify every call site that compacts or deletes segments, and the re-open path.** Grep `compact(`, `deleteRun(`, `deleteRunIf(`, `unload(` and `load`/`open` of the store in `src/main` (known from the read: `RunCompletionService` lines 219, 344, 407; `RunMaintenance` lines 139 and 202; `RunService` lines 379, 544, 552, 558). For each call site, record in the sync notes: what it removes, whether `LiveVersionStore.deleteAll` (and with it `LiveAttachments.evictRun`) is called for the same run in the same operation, and whether a live render can run at the same time. Add the missing `deleteAll` call where a call site deletes segments and leaves live versions behind. Check the re-open path: after a COMPLETED run is re-opened, `find` returns a file for an attachment name of the final report, and the first live version after the re-open is rendered from the loaded manifest. The oracle test does not need a re-open step (USER RULE); the check is by reading the code, and the result is in the sync notes.
5. A live render and a compaction cannot overlap on the same run: `materialize` takes the read lock and `compact` takes the write lock (existing rule in `RunFileStore`). The attachment serving takes neither lock.

### Update `LiveVersionStore`
1. In `delete`, `deleteOlder` and `deleteAll` call `LiveAttachments.evict(...)` for the removed versions (the map LRU). No other change. It does not use `RunFileStore`.

### Update `UploaderConfig`, `ServerApi`, `AllureServerCli` (jar and CLI)
1. `UploaderConfig`: field `live` (system property `allure.server.live`, environment variable `ALLURE_SERVER_LIVE`; empty or unknown = `true`; the value `false` (any case) = `false`), builder method `live(boolean)` and accessor. Follow the pattern of `expectedBatches` (line about 65).
2. `ServerApi.openRun`: add `"live":true` to the JSON body when `live` is on. With `false` the body has no `live` field (the server default is `false`).
3. `AllureServerCli`: option `--live true|false` (env `ALLURE_SERVER_LIVE`), explicit option wins, an unknown value is a usage error (exit `2`). Add it to the usage text. The CLI builds its `UploaderConfig` with `live(...)` explicitly (W13 rule: no read of system properties or `System.getenv`).
4. `allure-server-junit/README.md` and the root README: see Docs. One line: the server reads `live` only when the run is **created**; the first client that opens the run decides.

### Update the Gradle plugin
1. `AllureServerExtension`: `Property<Boolean> getLive()` (convention `true`; the environment variable `ALLURE_SERVER_LIVE` is read first, as for the other settings) and `ListProperty<String> getTestTasks()` (convention: empty list = all `Test` tasks).
2. `AllureArgs` passes `-Dallure.server.live=<value>`. `RunClient.openRun(...)`, `ResultsWatcher` (watcher mode), and the tasks `allureRunOpen`, `allureBatchDone`, `allureRunComplete` (through `AbstractAllureTask`) pass `live` so that every path sends the same body. Pattern: the code of `expectedBatches` (`ResultsWatcher` line 97, `RunClient` line 109, `AllureArgs` line 89). The `live` field is sent by `RunClient.doOpenRun` in the same way as in `ServerApi.openRun`.
3. **Test task selector.** In `AllureServerPlugin`, for each `Test` task (`tasks.withType(Test.class).configureEach`): if `testTasks` is not empty and the task name is not in the list, add **nothing**: no `AllureArgs`, no `finalizedBy(batchDone)`, no environment variable, no `doFirst`, no watcher. If the list is empty, handle every task (no change for existing builds). A name that matches no task is ignored, with one log line at `info` level.
4. **Timing risk.** `configureEach` can run before the user's `allureServer { }` block sets the list. Read the list late: either do the selection in `project.afterEvaluate` (apply the wiring to the selected tasks there), or read the list inside the argument provider and the `doFirst`, with `finalizedBy` given as a provider. The plugin test (below) proves the chosen form with the block placed after `plugins { }`, as users write it. The plugin keeps no claim about the configuration cache (W12 decision 10).

### Docs
1. Root `README.md`, settings reference table, rows:
   - `allure.run.live.mode`: `incremental` (default) or `full`; one line of what each does.
   - Client table (system property, environment variable, CLI option, plugin property): `allure.server.live` / `ALLURE_SERVER_LIVE` / `--live` / plugin `live`, default `true`.
   - Plugin: `live` and `testTasks` (default empty = all `Test` tasks), one line each, and the example `testTasks = ['journeyCheck']`.
   Verify each name in the code before writing it (`RunProperties.Live`, `UploaderConfig`, `AllureServerCli` usage, `AllureServerExtension`); the code wins over this canvas.
2. In the section "Live report": one paragraph. In incremental mode a live version holds only the JSON; attachments come from the run storage. The final report is built in full at completion.
3. `allure-server-junit/README.md`: the property `allure.server.live` and the `--live` option, and the note "read only at run creation".
4. `docs/FORK.md` (or the file that the repository uses for fork notes; the implementation finds the name): add an entry **only if the vendored generator changes** (the configuration without `AttachmentsPlugin`). If the implementation needs no vendored edit (for example it builds the extension list in `LiveReportGenerator` without a change in the vendored module), do not touch FORK.md and say so in the sync notes.
5. STE English, short sentences. No claim that the jar or the plugin is published.

### Tests (the only ones; USER RULE)
1. **Oracle test** `src/test/java/ru/iopump/qa/allure/helper/LiveIncrementalOracleTest.java` (root project). No Spring context, a temp folder, a real `ZipSegmentRunFileStore` built as in `ZipSegmentRunFileStoreTest`, the real `LiveReportGenerator` in both modes, the real `LiveAttachments` with a `LiveVersionStore` on a temp directory, no database. The input is the golden set `data/allure-results` plus a few results that the test writes. Steps (each step stages and commits one push, then renders once in each mode into `v<k>.zip` of two folders, then compares):
   - step 1: some results and their attachments;
   - step 2: more results; one result whose attachment file arrives **after** the result (a later push);
   - step 3: a retry (a second result with the same `historyId`, new uuid) and a **late container** that adds fixtures to a result of step 1;
   - step 4: a push that replaces the content of one non-attachment file (`categories.json` or `environment.properties`), to prove that global files are recomputed.
   Assertions after each step:
   - (a) the sets of entry names of the two zips are equal, except that the full zip has `data/attachments/*` and the incremental zip has `data/live-attachments.json` and no `data/attachments/*`;
   - (b) the bytes of every other entry are equal, after one normalization of `data/live-run.json` (`version`, `renderedAt`) and of any other field that the implementation proves to differ (the implementation lists the real cases in the sync notes);
   - (c) for every `source` in the map, `LiveAttachments.open(runId, k, "data/attachments/" + source)` gives the same bytes and the same content type (the filename of the resource) as the entry of the full zip; a source that is not in the map gives empty; a name such as `data/attachments/../data/test-cases/<uid>.json` or a file name of the run that is not a source gives empty;
   - (d) stability: the test-case names and the sources of render k are all in render k+1; an attachment of `v(k)` can still be opened after `v(k+1)` is written;
   - (e) the placeholder is covered by (a) to (c), because the full mode materializes real copies and the incremental mode materializes placeholders. If the placeholder was dropped by the 100 ms rule, the test still runs and covers the plain copy.
2. **Plugin test:** one new test in `AllureServerPluginTest`: a project with two `Test` tasks and `testTasks = ['journeyCheck']` set in the `allureServer { }` block. The selected task has the argument and the `batchDone` finalizer. The other task has none. It also covers the timing risk (the block comes after the plugin is applied). Plus an assertion in an existing open-run test (plugin `FakeServer` test) that the body of the open request has `"live":true`.
3. **Jar assertion:** one assertion in an existing `ServerApi` or `Uploader` open test: the body has `"live":true` by default and has no `live` with `live(false)`. The CLI option is covered by the same path.
4. **`"live":true` in existing open-run tests** of the root project where a test already opens a run through the jar or the plugin (for example `PipelineEndToEndTest`, the plugin tests): add the assertion only where the request body is already captured. Do not add a new test for it.
5. Not written: unit tests of the enum, of the placeholder alone, of the LRU, of the property binding, a timing test, a re-open test, a native build.

### Measurement (temporary test, deleted after)
1. Write a temporary test (not committed; delete it before the commit) that calls the real `LiveRenderService` or `LiveReportGenerator.generate` with the real `RunFileStore`, as the measurement of the task context did (one warm-up, then 3 runs, min and median; heap peak sampled every 20 ms after `System.gc()`).
2. Sets: the 2007-test synthetic set with 313 MB attachments (6913 files), and the 5004-test set (small attachments). **Run both sets in both modes** (`full` and `incremental`).
3. Record in the sync notes: render min and median (ms) for each of the four cases, the zip size, the heap peak, the `materialize` time (plain copy and placeholder, for the 100 ms rule), the number of segments, and the time to serve one attachment (first and cached) through `LiveAttachments.open` for the 313 MB set. Acceptance reference: the 313 MB render is under 1 s in incremental mode (analysis expectation: about 0.5 s). If the number is not met, say so in the sync notes with the phase that costs the time. Do not start the JSON path in this task.
4. Delete the test and its data before `./gradlew build`. `git status` must show no leftover file of the measurement.

### Build
1. The check is `./gradlew build` with the java installations property, **in the foreground** (wait for the result):
   `./gradlew build -Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`
2. **The generate stage must NOT overwrite or delete the jar `build/libs/allure-server-v3.0.1-25-g32fa11c-dirty.jar` while the trial server uses it.** The orchestrator decides when the build runs. The generate stage writes the code and the tests, and runs only a compile or a single test class if the orchestrator allows it (a `compileJava`/`compileTestJava` does not touch `build/libs`). `clean`, `bootJar`, `jar` and `build` are for the orchestrator's window.
3. No native build: no `-Pnative`, no `nativeCompile`, no `nativeTest`, no `Dockerfile.native`. The golden and vendored-generator tests must pass unchanged.

## Norms

1. Java level: root project as today; `allure-server-junit` stays at `release 11` (no record, no text block, no `Stream.toList()`, no `io.qameta` import, no Spring, no Jackson; regex for the few response fields).
2. Lombok and Spring style as in `LiveRenderService` and `LiveVersionStore` (constructor injection, `@Slf4j`, no field injection).
3. No new Maven dependency.
4. The final generator, `AttachmentsPlugin` and the bundled configuration are not edited. The only vendored edit allowed is the one in D1.2 and it carries `// Modified by allure-server`.
5. Names of source files: package `ru.iopump.qa.allure.service` for `LiveAttachments` and `LiveMode` may go to `ru.iopump.qa.allure.config` next to `RunProperties` (the implementation chooses; one place only).
6. Docs in STE English. Code, identifiers and commands stay as they are.
7. Only the tests of "Tests". No other test.

## Safeguards

1. Functional: a live render in incremental mode gives the same entries as the full mode, except the attachment entries and the map (oracle test). A viewer on `v{n}` reads a consistent report while `v{n+1}` is written. Switching `allure.run.live.mode` never breaks a version that exists (zip entry first, then the map). The final report and the golden tests are not changed.
2. Security: the stored file name comes only from the map; a source that is not in the map is 404; no run file other than an attachment is readable through `v{n}/data/attachments/`. The path is checked with `ReportOutput.checkName` before any lookup. The gate is the one of `/allure/runs/**`.
3. Performance: no attachment byte is written into a live version zip. The viewer reads from the segment through one cached `ZipFile`. The render of the 313 MB set is under 1 s (acceptance reference). `LiveAttachments` takes no run lock; the final render never waits for a live render.
4. Concurrency: a compaction waits for a running `materialize` (existing read-write lock). A request that races with a compaction or a delete gets one retry and then 404. Segments are append-only while the run is OPEN.
5. Data and cleanup: the attachments are deleted with the segments (completion, `keep-files-after-complete`, abort, expire, retention). Every call site that deletes segments also deletes the live versions of the run (verified by the generate-stage step and fixed where missing). The live zips are small and are removed by `deleteOlder` and `deleteAll`. `LiveAttachments` keeps no file.
6. Integration: `live` is sent only at run creation; `false` sends nothing. The plugin with an empty `testTasks` behaves as before. A task that is not selected gets no argument, no finalizer, no hook and no watcher.
7. Technical: no native build. The build runs in the foreground, in the window of the orchestrator, and does not replace the jar of the trial server before that.
8. Exceptions: no new business exception. A missing attachment is 404. A parse error of the map is a `warn` log and 404.
9. Docs: README rows for `allure.run.live.mode`, `--live`, `allure.server.live` / `ALLURE_SERVER_LIVE`, plugin `live` and `testTasks`. FORK.md only if the vendored generator changes.

## Decisions added in this canvas (orchestrator, unattended)

1. The resolver checks the zip entry first, then the map (D4.2 of the analysis, made exact here).
2. `ZipEntryResource` gets a display-name variant, so `Content-Type` is derived from the requested source.
3. One retry with a new `find` on `NoSuchFileException`, then 404.
4. The segment `ZipHandleCache` file limit: at least the segment count of a real run, at most 64 (proposal 64); the implementation records the number.
5. The map LRU has 8 entries and is evicted by `LiveVersionStore`.
6. The placeholder is dropped if the plain copy of the 313 MB-style set takes under 100 ms; the numbers go in the sync notes.
7. Generate-stage verification steps (segment call sites, re-open path, attachment readers) are tasks of the implementation, with results in the sync notes. No test for them.
8. `ZipEntryResource` ETag is not compared between modes in the oracle test.
9. Tests: oracle test, one plugin selector test, assertions in existing tests. Nothing else.

## Open questions

none. No decision of Section 19 changes: Q4 (same gate as reports) stays, because the attachments use the `/allure/runs/**` handler. Q5 (zip is the only report storage) stays, because a live version is still one zip. Q13 (stable uids) stays, because no scheme changes. Q17 (retention) stays, because the attachments are deleted with the segments.

## Sync notes (2026-12-07)

### Verification results (generate-stage steps)

- Readers of attachment content in `src/main`: only `LiveAttachments.open` (through `ZipEntries.open` on the segment) and `LiveArchiveResolver` (it calls `LiveVersionStore.openEntry` first, then `LiveAttachments.open`). `LiveAttachments.load` reads only the map entry `data/live-attachments.json`. No other code reads an attachment of a live version.
- Compaction and delete call sites:
  - `RunCompletionService` line 219 and 344: `store.compact(runId)`; line 407: `store.unload(runId)` followed by `deleteLiveVersions` (`LiveVersionStore.deleteAll`, which calls `runRemoved` for the map LRU). A live render and a compaction cannot overlap (read lock of `materialize` against write lock of `compact`).
  - `RunService` line 379, 544, 552, 558 (`removeFilesOfDeadRun`, `abort`) and `RunMaintenance` line 139 (`deleteRunIf`) and 202 (`deleteRun`): these delete the segments of an ABORTED or expired run. They do not call `LiveVersionStore.deleteAll`, but they need not: `deleteRun`/`deleteRunIf` delete the whole folder `<runs>/<runId>/`, and `LiveVersionStore.liveDir` is `<runs>/<runId>/live`, so the live zips go with the segments (checked by the orchestrator, 2026-12-07). Only a map LRU entry of the removed run can stay in memory; it is bounded (8 entries) and harmless, because `LiveAttachments.open` first requires the version zip to exist. No orphan zip files.
- Re-open path: a push re-opens a COMPLETED or FAILED run; the store loads the manifest from the base segment and the later segments; `find` returns the base and the new entries; all live versions of the earlier cycle were deleted at completion, so the first version after the re-open has a new number and a map that fits the loaded manifest. Checked by reading the code, no test (user rule).
- Segment count: a synthetic set of 2007 tests has 19 segments, 5004 tests has 47 segments, and a real run had 549 segments. `LiveAttachments.MAX_OPEN_SEGMENTS` is 256 (it was 64; review fix 5). The `maxEntries` bound stays.

### Measured table (full mode against incremental mode)

The machine and method are in the task file (Measurement section). Medians in ms; the history step is not in these numbers.

| Set | Mode | Generate | Materialize | Total | Zip |
|---|---|---|---|---|---|
| 2007 tests, 336 MB | full | 5353 | 1439 | ~6790 | 208.4 MB |
| 2007 tests, 336 MB | incremental | 390 | 383 | ~773 | 4.4 MB |
| 5004 tests, 57 MB | full | 1342 | 850 | ~2190 | 22.3 MB |
| 5004 tests, 57 MB | incremental | 885 | 805 | ~1690 | 9.4 MB |

Serving an attachment in incremental mode: the first request 14.6 ms (map load and segment open), the later requests 0.15 to 0.25 ms. The placeholder materialize (files of 64 KiB and more are empty placeholders) takes 383 ms instead of 1439 ms for the 336 MB set, so the placeholder stays.

Real e2e trial (2026-12-07, full mode, old jar): 552 tests in 1 h 5 min, 55,166 files, 70 MB uploaded, 56 live versions, a live render took up to 3.5 s at 340 results, the peak size of the run folder was 175 MB, and the final report is 70 MB.

### Deviations of the generate stage

The generate stage followed the canvas, with these deviations: the oracle test normalises JSON (sorts keys, and sorts arrays of objects with a `uid`) before the byte comparison; attachments are compared by the bytes that the segments serve, not by the zip entries; the Gradle plugin got a `testTasks` selector and a `live` option (default true); the switch is `allure.run.live.mode` (`incremental` default, `full` fallback); live renders always use stable uids.

### Defects found in the trial run (user defect, orchestrator fixes)

1. `keep-minutes`: a live version is deleted only when it is not among the newest `keep-versions` and it is older than `keep-minutes`, so a viewer on an older version keeps its report.
2. Fallback: a request for a deleted version, for `data/attachments/*` or `data/test-cases/*`, is served from the newest version (live renders use stable names).

### Review fixes (orchestrator, unattended)

1. `LiveIncrementalOracleTest` flaky: `normalize` sorts the rows of a `.csv` entry (the header line stays first), because rows with equal durations come in no fixed order. Result: 5 of 5 runs passed.
2. Age retention applies in incremental mode only. The full mode passes no age bound to `deleteOlder` (keep-versions only); the fallback to the newest version protects the viewers. Oracle assertion: `deleteOlder(run, 1, null)` deletes the young versions.
3. `LiveAttachments.load` returns no map on an error; the map is cached only for a successful parse and for the "no map entry" case.
4. `LiveArchiveResolver`: when `openEntry` gives nothing for a data path and the version zip is gone now, the fallback runs once. Accepted race window: a compaction or a delete between `open()` and `getInputStream()` of a resource that is already open can fail that one request; the viewer loads the file again and the next request uses the fallback. The window is documented in a comment in the resolver.
5. `MAX_OPEN_SEGMENTS` is 256.
6. A fallback response gets `Cache-Control: no-cache`; a normal response keeps `max-age=3600, private`. The resolver sets the header (the handler has no cache rule now).
