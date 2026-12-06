# SPDD Analysis: W11 allure-server-junit client jar (D4)

Stage: analysis. Task key: W11. Depends on: W07 (done). Design: `docs/design/incremental-runs.md` section 7 (7.1 to 7.3, 7.5), section 10, section 19 (Q1, Q3, Q11, Q19).

Earlier artifacts used: `spdd/prompt/W07-run-api.md` (API contract, name rules), `spdd/prompt/W08-completion.md` (batch done, complete, re-open). Not touched: W10 files (plugin, `LiveRenderService`, `web/`, `jte/`).

## Original Business Requirement

(From `docs/design/incremental-tasks/W11-junit-client.md`.)

- A jar that hooks into Allure's own lifecycle listeners (`afterTestWrite`, `afterContainerWrite`). A JUnit `LauncherSessionListener` starts too late (design 7.1).
- A composite writer: the normal allure-results files stay; each file is also pushed through an async queue (batching, retry with backoff, bounded memory, spill to disk, streaming for big attachments).
- State files for each JVM, so several forks of one batch push into the same run.
- Never blocks or fails a test; flush on close.
- Acceptance: tests never fail when the server is down; all result files arrive at the server when it is up.
- Checks: `./gradlew build` (JVM, all tests); no native build. USER RULE: only the tests that the acceptance criteria and the Checks need.

## Verified facts

- allure-java-commons **2.35.5** (in the Gradle cache, classes are Java 8, major 52; `allure-model` 2.35.5 is also there). Sources read:
  - `AllureLifecycle.getDefaultNotifier()` loads `ContainerLifecycleListener`, `TestLifecycleListener`, `FixtureLifecycleListener`, `StepLifecycleListener` by `ServiceLoader` with the thread context class loader. `AllureLifecycle:173` calls `afterContainerWrite` and `:444` calls `afterTestWrite`, both after the writer wrote the file, on the test thread. `LifecycleNotifier:215` catches `Exception` of a listener, but not `Error`. So our listener must catch `Throwable` itself.
  - `FixtureLifecycleListener` has `afterFixtureStop(FixtureResult)` etc. The attachment of a fixture is in `FixtureResult.getAttachments()`. It is not needed: the container write gives the fixtures with their attachments. **Decision: no `FixtureLifecycleListener`.** (Design 7.2 also uses only the two listeners.)
  - No listener for attachments. `AllureLifecycle.writeAttachment(source, stream)` calls the writer at once, so an attachment file is complete on disk before the result that references it is written (same thread).
  - `AllureResultsWriter` (3 methods) and `FileSystemResultsWriter` (`Files.copy`, `mapper.writeValue`) write straight to `allure.results.directory` (default `allure-results`, read with `PropertiesUtils.loadAllureProperties()`: `allure.properties` on the class path, then system properties). The lifecycle is replaced only by `Allure.setLifecycle(new AllureLifecycle(writer))`, and `AllureJunitPlatform` takes the lifecycle in its constructor, so a wrapped writer is not reachable by SPI (design 7.1). **Decision (confirms design 7.2): lifecycle listeners by `META-INF/services`; no writer wrap, no composite class.** The "composite writer" of the task file is the pair of listeners plus the normal writer: the local files are the spool.
  - The listener gets only the model object, not the folder. It finds the folder the same way as the writer: `PropertiesUtils.loadAllureProperties().getProperty("allure.results.directory", "allure-results")` resolved against the current directory (the Gradle `Test` task working dir). Result file name = `<uuid>-result.json`, container `<uuid>-container.json` (`FileSystemResultsWriter.generateTestResultName`). Task for the implementation: take the names from the writer's naming and check them against a real lifecycle in the test.
- Server contract (W07/W08 canvases, design 10.2):
  - `POST /api/run` (JSON, `X-API-Token`): 201 new, 200 joined (also COMPLETED), 409 ABORTED/EXPIRED. Gives `runId`.
  - `PUT /api/run/{runId}/files/{name}` raw body, streamed: 201/200; 400 name, 404, 409, 413, 507.
  - `POST /api/run/{runId}/files` multipart: parts `file` (many) and/or `archive` (one zip). 200 with `{accepted, replaced, bytes, rejected[]}`. Header `X-Allure-Batch`. Archive entries: flat names or an `allure-results/` prefix (W07 canvas, zip entry rules).
  - File name rule on the server: `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`, and `executor.json` and `ci-executor.json` are rejected as "reserved name" (W07). So the client **never sends** names that start with `.` (the state files), `executor.json` and `ci-executor.json`. A name in `rejected[]` is not retried.
  - A push to a COMPLETED/FAILED run re-opens it (Q1); the server needs no order. `batches/{b}/done` and `complete` are sent by the Gradle side (W12), **not** by the jar (design 7.3).
  - Auth: only `X-API-Token` for `/api/run/**` (Q3). 401/403 is not retried (a wrong token does not heal); the circuit opens for the rest of the JVM.

## Gradle facts

- `settings.gradle`: `include 'allure-plugin-api', 'allure-generator'`; foojay resolver plugin. Both subprojects use `java-library`, `io.freefair.lombok`, and `toolchain { languageVersion = 25 }`; versions in `gradle/dependencies.gradle` (`ext`). The root applies `allureVersion = '2.33.0'` for `allure-model`.
- Root `gradle/testing.gradle` (`useJUnitPlatform()`); `./gradlew build` builds all subprojects, so a new subproject's tests run in the check.
- Server integration tests exist: `@SpringBootTest(webEnvironment = RANDOM_PORT)` (for example `LastLoginIntegrationTest`), with `RunApiTestSupport` (temp run folders by `@DynamicPropertySource`, `tokenFor(UserRole)` makes a real API token). So a real-server test can live in the **root** project tests and use the client classes from the subproject.

## Decisions (all "(orchestrator, unattended)")

1. **Subproject `allure-server-junit`** (design 7.5, Q11: subprojects in this repository; coordinates under the fork owner's namespace, group `io.github.alpapad`; no publishing now). Added to `settings.gradle`. Plain `java-library`, **no Lombok, no Spring, no Jackson dependency of our own** (keep it small and Java 11 source compatible; the allure-java-commons transitive Jackson stays).
2. **Release level: Java 11.** Compile with the toolchain 25 and `options.release = 11` (and `java { toolchain 25 }` as the other subprojects, so the build needs no second JDK). Reason: the JDK `java.net.http.HttpClient` exists from 11; clients on Java 8 are not supported (no Gradle plugin of the target runs on 8 either, Gradle 8+ needs 8 to run but test JVMs often are 11/17; documented limit). Not Java 17: it would exclude 11 test JVMs for no gain. No records, no `var` in lambda, no text blocks (those are 14/15/16+). The jar test runs on the toolchain JVM; the Java 11 level is held by `release`.
3. **allure-java-commons 2.35.5 as `compileOnly`**, not `api`: the client jar is a test-runtime add-on and the test project always has allure-java on its class path (a second copy would conflict). `testImplementation` has it for tests. Version in `gradle/dependencies.gradle` as `allureJavaVersion = '2.35.5'`.
   - Class-path risk: the root test class path would get `allure-model` 2.35.5 if the client is a root `testImplementation`, while the root pins 2.33.0 (highest wins). Task for the implementation: add `testImplementation project(':allure-server-junit')` and `allure-java-commons` to the root, run `./gradlew test`, and if the vendored generator tests break, set `allureVersion` to `2.35.5` (proposal) or isolate the client test in its own task. Measure, do not guess.
4. **No JSON library for the wire.** Open/join body is small and built by hand (escape of strings in one helper); the response is read for `runId` only with a tiny extraction (regex on `"runId"\s*:\s*"([^"]+)"`). Reason: no extra dependency, no clash with Jackson 2/3 of the host project. The `rejected[]` list is logged as a raw text, not parsed. (Alternative Jackson: rejected, version clash risk.)
5. **Run id handling.** The jar does `POST /api/run` itself on the first push if no `allure.server.runId` is set (join is idempotent). A `runId` property (set by the Gradle plugin, W12) skips the call. Properties (design 7.2): `allure.server.url`, `allure.server.token` (env `ALLURE_SERVER_TOKEN` as fallback), `allure.server.runId`, `allure.server.batch`, `allure.server.enabled`; for self-join also `allure.server.path` (comma/slash list), `allure.server.externalId`, `allure.server.expectedBatches`. No URL or no token or `enabled=false`: the jar does nothing (no thread, no file).
6. **Hook = two `ServiceLoader` listeners sharing one singleton `Uploader`** (`TestLifecycleListener.afterTestWrite`, `ContainerLifecycleListener.afterContainerWrite`). Each only computes the file names and calls `uploader.offer(name)`, inside `try { } catch (Throwable)`. `offer` is non-blocking and bounded (`ArrayBlockingQueue`, default 10000 names; on overflow the name stays on disk; the sync of W12 sends it).
   - Names of a result: `<uuid>-result.json` + every `attachments[].source` of the result and, recursively, of `steps`, plus the `befores/afters` of the result's `stage` lists (`TestResult.getSteps()`, `getAttachments()`). Container: `<uuid>-container.json` + attachments of `befores` and `afters` (steps recursive). Attachments are queued **before** the result/container file name. Only a name that exists as a regular file in the folder is queued.
7. **Uploader**, one daemon thread, started lazily on the first `offer`:
   - Batch window 2 s or 5 MB (design 7.2; configurable by `allure.server.batchMillis`, `allure.server.batchBytes`). A batch is sent as one in-memory-bounded zip (`POST .../files`, part `archive`, flat entry names, `X-Allure-Batch`); the zip is built into a temp file in the JVM temp dir, not memory, so memory stays bounded by the queue only.
   - A file above 5 MB is sent alone by `PUT .../files/{name}` with `HttpRequest.BodyPublishers.ofFile` (streamed, no memory copy). **Decision:** the threshold is a property, default 5 MB.
   - Retry: exponential backoff with jitter, 1 s to 60 s (design 7.2); a failed batch goes back to the head of the pending list; the files stay on disk, so there is no extra "spill" code. (Task text "spill to disk" is met by the results folder itself: design 7.2.)
   - Circuit breaker: after 5 consecutive failures the uploader stops sending for 60 s (names kept), then tries again. 401/403/404 on the run: stop for the JVM and log once. 409: stop for the JVM. 400/413: the file goes to a local "skipped" set (not retried), the rest continues.
   - Timeouts of the HTTP client: connect 5 s, request 60 s for a zip, 10 min for a single big file (property). Proposal; values are for the implementation to confirm.
   - A file that is changed after it was sent (same name, new size/mtime) is sent again (the server is last-write-wins by `seq`).
8. **Close and flush.** A JVM shutdown hook (registered on the first `offer`) drains the queue and waits at most `flushTimeout` (default 60 s; `allure.server.flushTimeoutSeconds`). Design 7.2 also names a `LauncherSessionListener.launcherSessionClosed`: **dropped** (decision): the shutdown hook covers a Gradle test worker JVM exit, and a second hook point adds a JUnit launcher dependency to the jar for no gain. The hook never throws.
9. **State file per JVM** `allure-results/.allure-server-uploaded-<pid>`: one line per accepted file, `<name>\t<size>\t<lastModified>`, appended after each accepted batch and flushed. W12 `allureBatchDone` reads all `.allure-server-uploaded-*` files, and sends every file that is not in them (by name + size + mtime). The leading `.` keeps the state files out of the server (name rule). It also lets a restart of the same fork skip the files that are done. `<pid>` is `ProcessHandle.current().pid()` (Java 9+, fine for release 11). Documented format is part of the contract with W12.
10. **Files that no result references** (`environment.properties`, `categories.json`, `executor.json`): not sent by the jar (the sync of W12 sends them, except the reserved names). Unchanged from design 7.2.
11. **Logging:** `java.lang.System.Logger` (no SLF4J binding assumed; Java 9+). One WARN per outage, not one per file.
12. **Tests (only what the acceptance criteria need):**
    - Subproject `allure-server-junit` test (JUnit 5, no server): **server down**. A real `AllureLifecycle` with the listeners and the properties set to a closed local port; write several results with attachments; assert that the calls return fast, nothing throws, the local files exist, and the shutdown/close returns within a bound.
    - Root project test `@SpringBootTest(RANDOM_PORT)` with `RunApiTestSupport` (real server, real API token): write results, a container and a big attachment through a real `AllureLifecycle` in a temp folder with the listeners; call the uploader flush; assert that the run on the server has every file (compare with the file list of the local folder, using `RunFileStore` or `GET /api/run/{id}` `files` count) and that the state file lists them. Include a second `Uploader` instance with another "pid" id to cover the "several forks, one run" rule only if it is a few lines (otherwise skip: not required by the acceptance criteria).
    - No further unit tests.

## Risks and notes

- `Allure.getLifecycle()` is built once per JVM; the listeners are created once by `ServiceLoader` for the default lifecycle, but `ServiceLoader` may create the listener objects more than once (two lifecycles). The uploader is a static singleton to keep one queue and one thread.
- allure-java may write a file with the same name twice (a result written again at the end). The name set de-duplicates in the queue; a repeat after send compares size and mtime.
- Gradle test workers have the results folder as the working directory of the project; the folder may be relative to a different cwd than the Gradle plugin assumes. W12 passes `allure.results.directory` as an absolute path to every fork (note for W12).
- The native build is out of scope (no native task in W11; the jar is a client library).

## Open questions

none (the choices above are decided: orchestrator, unattended).
