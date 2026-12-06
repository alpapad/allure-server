# W11 allure-server-junit client jar: push Allure results to a run while the tests run

Based on `spdd/analysis/W11-junit-client.md` (its decisions are accepted) and design `docs/design/incremental-runs.md` section 7 (D4), section 10, section 19. Earlier artifacts: `spdd/prompt/W07-run-api.md` (API, name rules), `spdd/prompt/W08-completion.md` (re-open, batch done).

## Requirements

Create a small client jar that pushes each Allure result file to a server run while the tests run. It never blocks and never fails a test. When the server is down, no test fails and the local files stay. When the server is up, every result file arrives.

Out of scope: `batches/{b}/done` and `complete` (W12 sends them), the Gradle plugin, any native build.

## Entities

```mermaid
classDiagram
direction TB
class ResultsTestListener { +afterTestWrite(TestResult) }
class ResultsContainerListener { +afterContainerWrite(TestResultContainer) }
class ResultFiles { +static List~String~ namesOf(TestResult) +static List~String~ namesOf(TestResultContainer) }
class UploaderConfig { +String url +String token +String runId +String batch +Path resultsDir +long batchMillis +long batchBytes +long bigFileBytes +int flushTimeoutSeconds +static UploaderConfig fromEnvironment() +boolean enabled() }
class Uploader { +static Uploader shared() +void offer(List~String~ names) +boolean flush(Duration) +void close() }
class StateFile { +Set~String~ load() +void append(name,size,mtime) }
class ServerApi { +String openRun() +Result putFile(name,Path) +Result postArchive(Path zip,batch) }
Uploader --> UploaderConfig
Uploader --> ServerApi
Uploader --> StateFile
ResultsTestListener --> ResultFiles
ResultsContainerListener --> ResultFiles
ResultsTestListener --> Uploader : offer
ResultsContainerListener --> Uploader : offer
```

State file line: `<name>\t<size>\t<lastModified>` in `<resultsDir>/.allure-server-uploaded-<pid>` (contract with W12).

## Approach

1. Hook: two `META-INF/services` listeners (`io.qameta.allure.listener.TestLifecycleListener`, `io.qameta.allure.listener.ContainerLifecycleListener`). Both run after the file is written, on the test thread. No writer wrap, no `LauncherSessionListener`, no `FixtureLifecycleListener` (analysis decisions 6, 8).
2. Allure-free core: `Uploader`, `UploaderConfig`, `ServerApi`, `StateFile` import no `io.qameta.allure` class. Only `ResultFiles` and the two listeners do. Reason: the root project test can then use the core without `allure-java-commons` (see Class path).
3. Wire: JDK `java.net.http.HttpClient`, no JSON library. Open/join `POST /api/run` by hand-built JSON, `runId` by regex. Batches: one temp-file zip, `POST /api/run/{id}/files`, part `archive`, flat names, header `X-Allure-Batch`. A file above `bigFileBytes` (5 MB): `PUT /api/run/{id}/files/{name}` with `BodyPublishers.ofFile`.
4. Reliability: one daemon thread, bounded `ArrayBlockingQueue` (10000 names, overflow stays on disk), backoff 1 s to 60 s with jitter, circuit open 60 s after 5 failures, 401/403/404/409 stop for the JVM (one WARN), 400/413 skip the file. The results folder is the spill. Shutdown hook drains for at most `flushTimeoutSeconds` (60).
5. Run id: `allure.server.runId` if set; else `POST /api/run` on the first push.

## Structure

### Inheritance
1. `ResultsTestListener implements TestLifecycleListener`; `ResultsContainerListener implements ContainerLifecycleListener` (allure-java-commons 2.35.5).

### Dependencies
1. Listeners call `ResultFiles` then `Uploader.shared().offer`. `Uploader` uses `ServerApi`, `StateFile`, `UploaderConfig`.
2. Subproject `allure-server-junit`: `java-library`, no Lombok, no Spring. `compileOnly "io.qameta.allure:allure-java-commons:$allureJavaVersion"`; `testImplementation` the same, plus `org.junit.jupiter:junit-jupiter` and `testRuntimeOnly org.junit.platform:junit-platform-launcher` (versions from the Spring Boot BOM as in the other subprojects).
3. Root project: `testImplementation project(':allure-server-junit')` only. Because `allure-java-commons` is `compileOnly`, it is not transitive, so the root class path gets no `allure-java-commons` and no `allure-model` 2.35.5.

### Layers
1. Hook layer (listeners, `ResultFiles`), core layer (`Uploader`, `StateFile`, `UploaderConfig`), wire layer (`ServerApi`). No exception passes the hook layer.

## Operations

### Update settings and build files
1. `settings.gradle`: `include 'allure-plugin-api', 'allure-generator', 'allure-server-junit'`.
2. `gradle/dependencies.gradle`: add `allureJavaVersion = '2.35.5'` (comment: client jar only; the server keeps `allureVersion` 2.33.0).
3. `allure-server-junit/build.gradle`: as `allure-plugin-api/build.gradle` (toolchain 25, UTF-8) without Lombok; `tasks.withType(JavaCompile) { options.release = 11 }`; `test { useJUnitPlatform() }`; `description`.
4. Root `build.gradle` dependencies: `testImplementation project(':allure-server-junit')`.
5. Class path check (task for the implementation, keep it as a short note in the canvas sync): run `./gradlew dependencies --configuration testRuntimeClasspath | grep -E "allure-(model|java-commons)"` and `./gradlew :dependencyInsight --configuration testRuntimeClasspath --dependency allure-model`. Expect `allure-model` 2.33.0 only and no `allure-java-commons`. Fallback if a later change adds it: `configurations.testRuntimeClasspath.resolutionStrategy.force 'io.qameta.allure:allure-model:2.33.0'` (the simplest pin). Do not change `allureVersion`.

### Create `UploaderConfig`
1. `fromEnvironment()` reads system properties then env: `allure.server.url`, `allure.server.token` (env `ALLURE_SERVER_TOKEN`), `allure.server.runId`, `allure.server.batch`, `allure.server.enabled`, `allure.server.path`, `allure.server.externalId`, `allure.server.expectedBatches`, `allure.server.batchMillis` (2000), `allure.server.batchBytes` (5 MB), `allure.server.bigFileBytes` (5 MB), `allure.server.flushTimeoutSeconds` (60). `resultsDir` from `PropertiesUtils`-equivalent: system property `allure.results.directory`, else `allure.properties` on the class path, else `allure-results` (read the properties file by `Properties`, no allure import).
2. `enabled()` false when no URL, no token or `enabled=false`. Disabled: `offer` returns at once, no thread, no file.
3. A package-private constructor/builder for tests.

### Create `ResultFiles`
1. `namesOf(TestResult)`: attachment `source` values of the result, of its `steps` (recursive), then `<uuid>-result.json`. `namesOf(TestResultContainer)`: attachments of `befores` and `afters` (steps recursive), then `<uuid>-container.json`. Attachments first, null-safe, de-duplicated.
2. The file names follow `FileSystemResultsWriter` (`<uuid>-result.json`, `<uuid>-container.json`).

### Create the listeners
1. Each method: `try { Uploader.shared().offer(ResultFiles.namesOf(x)); } catch (Throwable t) { /* ignore */ }`. Register both in `src/main/resources/META-INF/services/`.

### Create `Uploader`
1. `shared()`: lazy static holder, built from `UploaderConfig.fromEnvironment()`.
2. `offer(names)`: not disabled; keep only names that are regular files in `resultsDir`, not starting with `.`, not `executor.json`/`ci-executor.json`, not in the loaded state set with equal size and mtime; `queue.offer` (never block); start thread and shutdown hook once.
3. Worker loop: take the first name, collect more until `batchMillis` or `batchBytes`; a file above `bigFileBytes` goes alone by `PUT`; else build the zip in a temp file and `POST`. Ensure `runId` first (`openRun`). On 2xx: append state lines, delete the temp zip. On failure: put the names back at the head, backoff, circuit rules of Approach 4. Everything inside `catch (Throwable)`; the thread never dies.
4. `flush(Duration)`: wait until the queue and the in-flight batch are empty or the time ends; return true if empty. `close()`: flush with `flushTimeoutSeconds`, then stop the thread. Both never throw.
5. Timeouts: connect 5 s, zip request 60 s, single file 10 min.
6. Logging with `System.Logger`; one WARN per outage.

### Create `ServerApi` and `StateFile`
1. `ServerApi`: `openRun()` (body: `path`, `externalId`, `batch`, `expectedBatches` if set; header `X-API-Token`), `putFile`, `postArchive`; each returns the status and a short text; maps `IOException`/timeout to a failure result, no throw.
2. `StateFile`: append with flush after each accepted batch; `load()` reads all `.allure-server-uploaded-*` in the folder (bad lines ignored).

### Tests (only these two plus one real-server test; USER RULE)
1. Subproject `ServerDownTest` (JUnit 5): real `AllureLifecycle(new FileSystemResultsWriter(tmp))` is not reachable by SPI, so the test calls the listeners with a lifecycle whose notifier is the two listeners (`new AllureLifecycle(writer, ...)` with the listeners passed by the lifecycle constructor; if the public API does not allow it, set the service file on a test class loader). Properties: url `http://127.0.0.1:<closed port>`. Write results with attachments; assert no exception, calls return fast, local files exist, `close()` returns within the bound.
2. Subproject `StubServerTest` (acceptance "all files arrive", names from a real lifecycle): JDK `com.sun.net.httpserver.HttpServer` stub accepting `POST /api/run`, the archive and `PUT`; write results, a container and one attachment above `bigFileBytes` (set small); `flush`; assert every `*-result.json`, `*-container.json` and attachment name arrived and the state file lists them.
3. Root test `RunClientIntegrationTest` (`@SpringBootTest(RANDOM_PORT)`, extends `RunApiTestSupport`, real server, `tokenFor(UserRole)`): write result JSON, a container and a big attachment by hand into a temp folder, build an `Uploader` from a test config (no allure classes), `offer`, `flush`, assert the server run holds every name (via `GET /api/run/{id}` file count or the run store as W07 tests do). Root test class path has no `allure-java-commons`, so `ResultFiles`/listeners are not touched there.
4. Run `./gradlew build` (foreground, with the `-Porg.gradle.java.installations.paths=...` property of the task context). Golden and vendored-generator tests must pass unchanged.

## Norms

1. Java 11 source level (`release 11` on `compileJava` only, see Sync notes): no records, no `var` in lambdas, no text blocks. No Lombok, no Spring, no Jackson of our own.
2. Every hook method and the worker thread catch `Throwable`. No `System.out`; use `System.Logger`.
3. Names: package `io.github.alpapad.allure.server.junit` (decision Q11, group `io.github.alpapad`).
4. Document the properties and the state file format in a short `allure-server-junit/README.md`. STE English.
5. Only the tests named above.

## Safeguards

1. Functional: a test never fails or waits because of the client. `offer` never blocks; `close()` is bounded by `flushTimeoutSeconds`.
2. Performance: memory bounded by the queue (names only); zips and big files go through temp files and `ofFile`.
3. Security: token only in `X-API-Token`; never logged. A wrong token (401/403) is not retried.
4. Integration: never send names that start with `.`, `executor.json`, `ci-executor.json`, or fail the name rule `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`. The jar does not call `batches/{b}/done` or `complete`.
5. Class path: the root test runtime must keep `allure-model` 2.33.0 and have no `allure-java-commons`; the golden tests stay unchanged.
6. Technical: no native task, no native build. `allure-java-commons` is `compileOnly` (host project supplies it).
7. Data: a file changed after it was sent (new size or mtime) is sent again; the server is last-write-wins.
8. Exceptions: no business exception class; failures are statuses and log lines, never thrown to the host.

## Sync notes (code after generate and review fixes)

Deviations from the plan above:

1. `release 11` is set on `compileJava` only. JUnit 6 needs Java 17 to compile the tests, so the test source set uses the toolchain default.
2. The root build has `testImplementation project(':allure-server-junit')` in `gradle/dependencies.gradle`, for `RunClientIntegrationTest`. `allure-model` 2.33.0 stays on the root test class path. `allure-java-commons` 2.35.5 is `compileOnly` in the jar.
3. The jar tests use `new AllureLifecycle(writer)`; Allure finds the listeners by SPI on the class path. They use the package-private `Uploader.replaceShared(Uploader)` to set the uploader.
4. `UploaderConfig` has a public builder, so the root test builds a config without Allure classes.
5. A 400 or 413 answer skips the whole zip batch (not one file).
6. `allure.server.path` is split on `/` or `,`.
7. `flush` returns false at once when the circuit is open or the client is stopped.
8. The client does not check `externalId` or `path`; the server does.

Review fixes:

1. Queue full: when `queue.offer` fails, `offer()` writes one WARN for each JVM (first drop only, `AtomicBoolean`). The WARN says that the files stay in `allure-results` for the Gradle plugin sync. The jar does not rescan. The README has a "Limits" note: unsent files stay in `allure-results`, and the Gradle task `allureBatchDone` (W12) uploads every file that the state files do not list.
2. Duplicate names: a `ConcurrentHashMap` key set `inFlight` holds the names in flight. `offer()` skips a name that is in flight. The name leaves the set when the upload ends, when it is skipped or dropped, and at stop.
3. Shutdown delay: `close()` limits the flush wait to `min(flushTimeoutSeconds, 10 s)` when the uploader never got a `runId`. The limit is unchanged otherwise.
