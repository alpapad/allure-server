# W12 allure-server-gradle-plugin: open the run, pass the settings to the test JVMs, send batch done

Based on `spdd/analysis/W12-gradle-plugin.md` (its decisions are accepted) and design `docs/design/incremental-runs.md` section 7 (D4), Q11, section 10, section 19. Earlier artifacts: `spdd/prompt/W07-run-api.md` (API, name rules), `spdd/prompt/W08-completion.md` (batch done, complete), `spdd/prompt/W11-junit-client.md` (property names, state file). All decisions below are "(orchestrator, unattended)".

## Requirements

Create a Gradle plugin that connects a CI build to a server run. It passes the settings to the test JVMs (the W11 jar then pushes the files). It sends `batches/{b}/done` after the tests, also after a failed test task, and first uploads the files that the server does not have. The plugin never hides a test failure and, by default, never fails a build because of the server.

Out of scope: the W11 jar (it exists as subproject `allure-server-junit`), publishing the plugin, docs (W13), any native build, a server change.

## Entities

```mermaid
classDiagram
direction TB
class AllureServerPlugin { +apply(Project) }
class AllureServerExtension { Property serverUrl; Property token; ListProperty reportPath; Property externalId; Property batch; Property expectedBatches; DirectoryProperty resultsDir; Property mode; Property failOnError; Property addClient; Property clientNotation; Property completeWaitSeconds; +boolean enabled() }
class AllureArgs { +asArguments() List~String~ }
class AllureRunOpenTask
class AllureBatchDoneTask
class AllureRunCompleteTask
class RunClient { +String openRun() +Result postArchive(runId,zip,batch) +Result putFile(runId,name,Path,batch) +Result batchDone(runId,batch) +Result complete(runId,waitSeconds) }
class ResultsSync { +int syncMissing(runId) }
class ResultsWatcher { +start() +stop() }
AllureServerPlugin --> AllureServerExtension
AllureServerPlugin --> AllureArgs : jvmArgumentProviders
AllureServerPlugin --> AllureRunOpenTask
AllureServerPlugin --> AllureBatchDoneTask
AllureServerPlugin --> AllureRunCompleteTask
AllureBatchDoneTask --> ResultsSync
AllureBatchDoneTask --> RunClient
AllureRunOpenTask --> RunClient
AllureRunCompleteTask --> RunClient
ResultsSync --> RunClient
ResultsWatcher --> ResultsSync
```

## Approach

1. New subproject `allure-server-gradle-plugin` with `java-gradle-plugin`. No Lombok, no Spring, no server dependency, no dependency on `allure-server-junit` at compile time. Gradle API and JDK (`java.net.http`) only.
2. The plugin does its own small HTTP code (open/join, zip push, `PUT`, batch done, complete). No JSON library: the open body is built by hand with an escape helper, `runId` and `liveUrl` are read by regex (same as W11). The duplication of W11 is accepted.
3. The plugin is inert unless `serverUrl`, `token` and `externalId` are all set. Inert: no system properties, and the tasks log "skipped: ..." and return.
4. Settings to the test JVMs by one `CommandLineArgumentProvider` on every `Test` task. The token is `@Internal` (not an up-to-date input, not a cache key, not in a build scan). In `LISTENER` mode the token goes to the test JVM by `test.environment("ALLURE_SERVER_TOKEN", ...)` in a `doFirst`, not by `-Dallure.server.token` (`UploaderConfig.read` falls back to the env name `ALLURE_SERVER_TOKEN`; verified in the code). No `allure.server.runId` is passed: each test JVM joins the run itself (idempotent), so the tests need no task before them.
5. `allureBatchDone` is registered once and is a finalizer of every `Test` task. Gradle runs a finalizer also when the finalized task fails. The task logs warnings and does not throw (unless `failOnError`), so the test failure stays the build failure.
6. The sync finds the missing files with the W11 state files. The server has no endpoint that lists the files of a run, and none is added (analysis decision 8).
7. Watcher mode (for tests that do not use JUnit) is a minimal thread in the test task. No TestKit test for it.

## Structure

### Inheritance
1. `AllureServerPlugin implements Plugin<Project>`. The three tasks extend `DefaultTask` and are `@UntrackedTask(because = "...")`. `AllureArgs implements CommandLineArgumentProvider`. `AllureServerExtension` is an abstract class that Gradle instantiates (`project.getExtensions().create("allureServer", ...)`), with `abstract` `Property` getters.

### Dependencies
1. Package `io.github.alpapad.allure.gradle` (decision Q11, group `io.github.alpapad`). Classes: `AllureServerPlugin`, `AllureServerExtension`, `AllureArgs`, `AllureRunOpenTask`, `AllureBatchDoneTask`, `AllureRunCompleteTask`, `RunClient`, `ResultsSync`, `ResultsWatcher`.
2. Plugin id `io.github.alpapad.allure-server`. `gradlePlugin { plugins { allureServer { id; implementationClass; displayName; description } } }`. No publishing.
3. The tasks are in the group `allure server`.

### Layers
1. Wiring layer (`AllureServerPlugin`, extension, `AllureArgs`), task layer (three tasks), wire layer (`RunClient`, `ResultsSync`, `ResultsWatcher`). Only the task layer reads Gradle `Property` values; the wire layer gets plain values (url, token, path list, batch...), so it has no Gradle API in it.

## Operations

### Update settings and build files
1. `settings.gradle`: add `'allure-server-gradle-plugin'` to the `include` line (now `'allure-plugin-api', 'allure-generator', 'allure-server-junit', 'allure-server-gradle-plugin'`).
2. `allure-server-gradle-plugin/build.gradle`:
   - `plugins { id 'java-gradle-plugin' }`, `repositories { mavenCentral() }`, toolchain 25 and `options.encoding = 'UTF-8'` as the other subprojects, `options.release = 17`, `description`.
   - `gradlePlugin { ... }` as in Dependencies 2.
   - Test dependencies as `allure-server-junit/build.gradle` does: `testImplementation platform(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES)`, `testImplementation 'org.junit.jupiter:junit-jupiter'`, `testRuntimeOnly 'org.junit.platform:junit-platform-launcher'`. `java-gradle-plugin` adds `gradleTestKit()` to `testImplementation`. No version is hard-coded.
   - `test { useJUnitPlatform() }`. The two TestKit tests are plain tests of this subproject, so root `./gradlew build` runs them (`build` depends on `test` of every subproject in `settings.gradle`). The task must not exclude them.
   - `processResources`: expand `src/main/resources/allure-server-plugin.properties` (`version=${version}`) with `project.version`, so the plugin reads the version of its default client notation.
   - Test system property for the TestKit projects: `test { systemProperty 'junit.classpath', <paths of the jars below, File.pathSeparator joined> }` (see Tests 3).
3. Root `build.gradle` is not changed. The plugin needs no dependency from or to the root project.

### Create `AllureServerExtension` (`allureServer`)
1. Properties and defaults (all lazy, env read with `providers.environmentVariable`):

   | Property | Type | Default |
   |---|---|---|
   | `serverUrl` | `Property<String>` | env `ALLURE_SERVER_URL` |
   | `token` | `Property<String>` | env `ALLURE_SERVER_TOKEN` |
   | `reportPath` | `ListProperty<String>` | none (a missing path while enabled fails the open with a clear message) |
   | `externalId` | `Property<String>` | first set of env `BITBUCKET_BUILD_NUMBER`, `GITHUB_RUN_ID`, `CI_PIPELINE_ID`; else none |
   | `batch` | `Property<String>` | env `BITBUCKET_PARALLEL_STEP`, else `0` |
   | `expectedBatches` | `Property<Integer>` | env `BITBUCKET_PARALLEL_STEP_COUNT` when it is a number, else none |
   | `resultsDir` | `DirectoryProperty` | `layout.buildDirectory.dir("allure-results")` |
   | `mode` | `Property<Mode>` (`LISTENER`, `WATCHER`) | `LISTENER` |
   | `failOnError` | `Property<Boolean>` | `false` |
   | `addClient` | `Property<Boolean>` | `true` |
   | `clientNotation` | `Property<Object>` | `io.github.alpapad:allure-server-junit:<version of allure-server-plugin.properties>` |
   | `completeWaitSeconds` | `Property<Integer>` | `120` |

2. `enabled()` = `serverUrl`, `token` and `externalId` all present and not blank. The "run id" of the task file is `externalId` here (the server makes the `runId`).

### Create `AllureArgs` (verify the contract first)
1. **Generate-stage step, do it before this class: verify the property names and the path format against `allure-server-junit` `UploaderConfig` (`allure-server-junit/src/main/java/io/github/alpapad/allure/server/junit/UploaderConfig.java`) before writing the provider.** At canvas time the class did not exist. Expected from the W11 canvas: `allure.server.url`, `allure.server.token`, `allure.server.batch`, `allure.server.enabled`, `allure.server.path`, `allure.server.externalId`, `allure.server.expectedBatches`, `allure.results.directory`. Expected format of `allure.server.path`: **one string, segments joined with `/`** (for example `e2e/main`). The W11 analysis says "comma/slash list", so the code decides. If `UploaderConfig` splits on a different separator, or on more than one, use the one it splits on and adjust this canvas in the sync step. If a name differs, use the code name. Note the verified names in the sync of this canvas.
2. `@Input` getters for the non-secret values (url, path, externalId, batch, expectedBatches, results dir path, mode), `@Internal` getter for the token. `asArguments()` returns `-Dallure.server.url=...`, `-Dallure.server.token=...`, `-Dallure.server.path=<joined>`, `-Dallure.server.externalId=...`, `-Dallure.server.batch=...`, `-Dallure.server.expectedBatches=...` (only when set), `-Dallure.results.directory=<absolute path>` (system property wins over `allure.properties` in allure-java). `allure.server.runId` is not passed. In `WATCHER` mode: `-Dallure.server.enabled=false` and no client jar.
3. Inert plugin: `asArguments()` returns an empty list.

### Create `AllureServerPlugin`
1. `apply`: create the extension. Register `allureRunOpen`, `allureBatchDone`, `allureRunComplete` with `tasks.register`.
2. `project.getPlugins().withType(JavaPlugin.class, ...)`: when `addClient` is true and the mode is `LISTENER`, `dependencies.add("testRuntimeOnly", clientNotation)`. Only the default `test` source set gets the jar; other `Test` tasks get the system properties only (documented limit).
3. `tasks.withType(Test.class).configureEach`: `getJvmArgumentProviders().add(new AllureArgs(...))`; `finalizedBy(allureBatchDone)`; in `WATCHER` mode `doFirst` starts `ResultsWatcher` through the shared build service `WatcherService` (see Review fixes). The lambdas capture only `Property`/`Provider` values, no `Project` at execution time.
4. Use only API that exists in Gradle 8.x (a consumer on Gradle 8 with Java 17 must load the plugin).

### Create `RunClient`
1. Plain Java, `java.net.http.HttpClient`, connect timeout 5 s. Constructor: url, token. Methods: `openRun(path, externalId, batch, expectedBatches)` (`POST /api/run`, JSON, header `X-API-Token`, returns `runId`, `liveUrl`, status), `postArchive(runId, zip, batch)` (multipart, part `archive`, header `X-Allure-Batch`), `putFile(runId, name, path, batch)` (`BodyPublishers.ofFile`), `batchDone(runId, batch)` (`POST /api/run/{id}/batches/{b}/done`), `complete(runId, waitSeconds)` (`POST /api/run/{id}/complete?waitSeconds=N`; request timeout `waitSeconds + 30` s).
2. Each method returns a small result (status, short text, `rejected[]` names when present). It maps `IOException` and timeouts to a failure result and never throws. It never logs the token or the header.
3. Status rules: 400/401/403/404/409/413 are final (no retry); 5xx and I/O errors are retried by `ResultsSync` only (decision 8).

### Create `ResultsSync`
1. `syncMissing(runId)`: read all `<resultsDir>/.allure-server-uploaded-*`; each line `<name>\t<size>\t<lastModified>` (contract with W11, bad lines ignored) goes in a set. Upload every regular file of the results folder that is not in the set with equal size and mtime.
2. Skip names that start with `.`, `executor.json`, `ci-executor.json`, and names that fail `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$` (log once at info). `environment.properties` and `categories.json` are sent.
3. Send in zips (flat entry names, `POST /api/run/{id}/files`, part `archive`, header `X-Allure-Batch`) of at most 5 MB or 500 files. A file above 5 MB goes alone by `PUT`. The zip is a temp file under the task `temporaryDir`, deleted after the call.
4. `rejected[]` is logged, not retried. 401/403/404/409 stop the sync with one warning. 5xx and I/O errors: 3 tries, backoff 1 s and 2 s, then one warning. No state file is written after the sync.

### Create the three tasks
1. All tasks: `@Internal` token, `@Input` other values, `@UntrackedTask`. Each network step is in `try/catch`; on an error: log a warning with the cause; throw `GradleException` only when `failOnError` is true. Never log the token.
2. `allureRunOpen`: open/join; log `runId`, status and `liveUrl` at lifecycle level.
3. `allureBatchDone`: open/join for the `runId` (if it fails: one warning, skip sync and done); `ResultsSync.syncMissing`; `batchDone(runId, batch)`. Inert: log "skipped" and return.
4. `allureRunComplete`: open/join; `complete(runId, completeWaitSeconds)`; log the status (200 COMPLETED, 202 COMPLETING) and the report URL when the response has one. No sync.
5. The tasks do not depend on `Test` and `check` does not run them. `allureBatchDone` runs once per build after the last `Test` task (Gradle runs a finalizer once), which gives one batch-done per batch. It does not run when the build fails before a `Test` task starts (CI `after-script` can run it by hand).

### Create `ResultsWatcher` (minimal)
1. A daemon thread with `java.nio.file.WatchService` on `resultsDir` (created first) plus a poll of the folder every 2 s. A file is pushed when size and `lastModified` are equal on two reads 500 ms apart. One zip per round, files not yet seen only, through `ResultsSync` code (same rules). It opens/joins the run itself. In-memory set, no state file.
2. `stop()` ends the thread and runs one last scan. A failure of the thread is logged once and ends the thread; it never fails the test task.
3. No tuning properties, no TestKit test. Manual check only (see Safeguards, Technical).

### Tests (only these two, USER RULE: no other test)
Both are JUnit 5 + Gradle TestKit (`GradleRunner`, `withPluginClasspath()`) in the subproject. Both use a fake server: `com.sun.net.httpserver.HttpServer` on a random port (test code only; not a dependency of the plugin). It answers `POST /api/run` (200, `{"runId":"r1","liveUrl":"http://x/r1","status":"OPEN"}`), `POST /api/run/r1/files` (200, `{"accepted":N,"rejected":[]}`; it reads the multipart body and records the zip entry names), `PUT /api/run/r1/files/{name}` and `POST /api/run/r1/batches/{b}/done` (200). It records all requests in order. Put the fake server in one small test helper class (not a test).
1. `batchDoneRunsAfterFailedTest`: TestKit project with `java`, `allureServer { serverUrl; token; reportPath = ['e2e']; externalId = '1'; addClient = false }` and one failing JUnit 5 test. `runner.withArguments("test").buildAndFail()`. Assert: `:test` outcome FAILED; `:allureBatchDone` outcome SUCCESS and later than `:test` in `result.getTasks()`; the fake server got `POST /api/run/r1/batches/0/done`.
2. `syncUploadsMissingFiles`: TestKit project (`allureServer` as above, `resultsDir` default or set), a results folder with `a-result.json`, `b-result.json`, `x-attachment.txt`, `environment.properties`, `executor.json` and `.allure-server-uploaded-1` that lists `a-result.json` with its real size and mtime. Run `allureBatchDone` (no test task). Assert: the zip entries that the fake server got are exactly `b-result.json`, `x-attachment.txt`, `environment.properties`; the batch-done request came after the file request.
3. Offline TestKit (task for the implementation, measure and choose): the TestKit build of test 1 needs JUnit jars. First choice: the `test` task of the subproject passes the jar paths of its own test runtime class path (`junit-jupiter-api`, `junit-jupiter-engine`, `junit-jupiter-params` if present, `junit-platform-commons`, `junit-platform-engine`, `opentest4j`, `apiguardian-api`) in the system property `junit.classpath`, and the test project writes `testImplementation files(...)` and `testRuntimeOnly files(<launcher jars>)` with those paths, so no network is needed. The project must not declare `repositories`. Fallback only if the first choice does not run (for example the launcher is not found): `repositories { mavenCentral() }` and Maven coordinates in the test project (needs network and the Gradle cache). Record the choice in the sync.
4. Run `./gradlew build` (foreground, with the `-Porg.gradle.java.installations.paths=...` property of the task context). Check in the output that `:allure-server-gradle-plugin:test` ran both tests. The golden and other tests must pass unchanged. TestKit uses the Gradle distribution of the wrapper; use `withGradleDistribution` only if the default fails offline.

## Norms

1. Java 17 source level for the plugin (`release 17`): no preview features. No Lombok, no Spring, no JSON library. No `System.out`; use the Gradle logger in tasks and `System.Logger` in the wire layer.
2. Names: package `io.github.alpapad.allure.gradle`, plugin id `io.github.alpapad.allure-server`.
3. Lazy API only: `Property`, `Provider`, `tasks.register`. No `Project` access at execution time. Do not claim configuration-cache support (W13).
4. Short Javadoc on the extension properties. STE English. User docs are W13.
5. Only the two tests named above.

## Safeguards

1. Functional: a test failure stays the build failure; `allureBatchDone` runs after it and does not hide it. By default no server problem fails a build.
2. Security: the token is `@Internal`, never logged, only sent in `X-API-Token`. The system property is visible in the process list of the test JVM (accepted, W13 notes it).
3. Integration: never send names that start with `.`, `executor.json`, `ci-executor.json`, or fail the name rule. Property names and the path format match `UploaderConfig` of W11 (verified in the generate stage, see AllureArgs 1). The plugin sends `batches/{b}/done` and `complete`; the jar does not.
4. Performance: zips and big files go through temp files and `ofFile`; no whole file in memory.
5. Technical: no native task, no native build. The plugin has no dependency on the server or on `allure-server-junit` at compile time. Manual check for `WATCHER` mode (not a test): apply the plugin in a small build with `mode = WATCHER` and a non-JUnit task that writes files into the results folder; the files arrive at the server.
6. Data: the plugin does not delete the results folder. Old files in a local folder are sent again (idempotent by name; the plugin is inert without a CI id).
7. Exceptions: no business exception class. Failures are log lines; `GradleException` only when `failOnError` is true.

## Sync of the generate stage (2026-12-06)

Verified contract: `UploaderConfig` reads `allure.server.url|token|runId|batch|path|externalId|expectedBatches|enabled` from system properties and then from the env name (upper case, dots to underscores); the path is one string, segments joined with `/`; the results folder is `allure.results.directory`. The names in `AllureArgs` match.

### Deviations of the generate stage

1. `AbstractAllureTask` is a common base class of the three tasks (settings and helpers: `active()`, `client()`, `openRun()`, `problem()`). The tasks extend it, not `DefaultTask`.
2. The extension getters, `AllureArgs`, the task classes and their actions are `public`, because Gradle needs it for the decorated classes and the task actions. `RunClient`, `ResultsSync`, `ResultsWatcher` stay package-private.
3. `junit.classpath` is filtered by jar name (`junit-`, `opentest4j`, `apiguardian`) from the test runtime class path of the subproject.
4. The default client notation takes its version from `rootProject.version` (resource `allure-server-plugin.properties`, expanded in `processResources`).
5. `ResultsSync` has no Gradle API: it logs through two `Consumer<String>` callbacks (info, warn).
6. TestKit is offline: the test project declares `testImplementation files(...)` and has no `repositories`. The JUnit launcher comes from the Gradle distribution.

### Review fixes (2026-12-06)

1. Watcher thread leak: the `doLast` stop is gone. `WatcherService` is a shared build service (`BuildService`, `AutoCloseable`), registered with `gradle.sharedServices.registerIfAbsent`; the `Test` tasks and `allureBatchDone` declare `usesService`. It holds the started watchers. `close()` stops all of them with a final scan, at the end of the build, also after a failure. `allureBatchDone` calls `stopAll()` before its sync. A watcher still never fails the build. Limit: `stopAll()` stops all watchers, so a second `Test` task that still runs when the finalizer runs loses its live watcher (it is covered by the closing scan only).
2. The client dependency is added only when `enabled() && addClient && mode == LISTENER`. `addClient` stays `true` by default.
3. `RunClient.openRun` catches `RuntimeException` and returns a failure result. `AbstractAllureTask.client()` and `openRun()` treat a `RuntimeException` as a network/config problem (warning, or `GradleException` with `failOnError`).
4. `ResultsSync.send` appends the key of each sent file (`name\tsize\tlastModifiedMillis`, the line format of the W11 `StateFile`) to `.allure-server-uploaded-plugin` in the results folder. `syncMissing` reads `.allure-server-uploaded-*`, so the watcher and the sync share it. This replaces the old statement "No state file is written after the sync".
5. `RunClient.Result.isFinal` includes 400 and 413. In `ResultsSync`, 400/413 on a zip group (or a `PUT`) logs a warning and goes on with the next group. 401/403/404/409 still stop the sync.
6. The token goes to the test JVM by `test.environment("ALLURE_SERVER_TOKEN", ...)`. `-Dallure.server.token` is removed from `AllureArgs`.

### Manual check of `WATCHER` mode (2026-12-06/07, not committed)

Scratch build under the scratchpad (`mode = WATCHER`, a JUnit test that writes two result files with 3.5 s between them) against a standalone fake HTTP server, run once with a failing test and once with a passing one. Result in both runs: both files reached the server (zip posts), `allureBatchDone` ran and sent `batches/0/done`, the token arrived in `X-API-Token`, and `jstack` of the Gradle daemon after the build showed no `allure-server-watcher` thread. The daemons that the check started were stopped. With the server down, the watcher logged one warning and the build was not failed by it.
