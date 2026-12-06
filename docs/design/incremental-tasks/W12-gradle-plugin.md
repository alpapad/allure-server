# W12: Gradle plugin (D4)

**Depends on:** W11  
**Design:** `../incremental-runs.md`, Section 7 (D4), Q11  
**Estimate (agent time):** 15-20 min

## Scope

- Extension: server URL, token, report path, run id (from BITBUCKET_BUILD_NUMBER / GITHUB_RUN_ID / CI env), batch, expectedBatches.
- Adds the client jar to the test runtime and passes the settings to the test JVMs.
- Tasks `allureRunOpen`, `allureBatchDone` (finalizer, also after a failed test task, after a sync of missing files), `allureRunComplete`.
- Watcher mode for tests that do not use JUnit.

## Acceptance criteria

- [x] TestKit: `allureBatchDone` runs after a failed test task. (proof: `AllureServerPluginTest.batchDoneRunsAfterFailedTest`)
- [x] The sync uploads the files that the server does not have. (proof: `AllureServerPluginTest.syncUploadsMissingFiles`)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): The plugin is a new subproject `allure-server-gradle-plugin` with `java-gradle-plugin`.
- 2026-12-06 (orchestrator, unattended): Plugin id `io.github.alpapad.allure-server`, package `io.github.alpapad.allure.gradle`. The plugin compiles with `release 17`.
- 2026-12-06 (orchestrator, unattended): The plugin has its own small HTTP code (JDK HTTP client, no JSON library). The duplication of W11 is accepted.
- 2026-12-06 (orchestrator, unattended): Defaults from the CI environment: `externalId` from `BITBUCKET_BUILD_NUMBER`, `GITHUB_RUN_ID`, `CI_PIPELINE_ID`; `batch` from `BITBUCKET_PARALLEL_STEP`; `expectedBatches` from `BITBUCKET_PARALLEL_STEP_COUNT`.
- 2026-12-06 (orchestrator, unattended): The server has no endpoint that lists the files of a run, and none is added. The sync finds the missing files from the state files `.allure-server-uploaded-*` in the results folder.
- 2026-12-06 (orchestrator, unattended): The watcher mode is minimal (daemon thread, no tuning properties, no TestKit test; manual check only).
- 2026-12-06 (orchestrator, unattended): The plugin is inert (no properties, tasks skip) unless `serverUrl`, `token` and `externalId` are set.
- 2026-12-06 (orchestrator, unattended): Deviations of the generate stage: `AbstractAllureTask` base class; public getters and actions; `junit.classpath` filtered by jar name; the client notation takes its version from `rootProject.version`; `ResultsSync` logs through callbacks; TestKit is offline with `files(...)` and no repositories.
- 2026-12-06 (orchestrator, unattended): Six review fixes: (1) a shared build service `WatcherService` stops the watchers at build end, also after a failure, and `allureBatchDone` stops them before its sync; (2) the client dependency is added only when enabled, `addClient` and `LISTENER`; (3) `RunClient.openRun` and the task helpers turn a `RuntimeException` into a failure (warning unless `failOnError`); (4) `ResultsSync.send` writes `.allure-server-uploaded-plugin` so the watcher and the sync share the state; (5) 400 and 413 are final answers, and on a zip group they only log a warning and the sync goes on; (6) the token goes to the test JVM by the env variable `ALLURE_SERVER_TOKEN`, not by `-Dallure.server.token`.
- 2026-12-06 (orchestrator, unattended): The client jar coordinate `io.github.alpapad:allure-server-junit` is not published yet. A consumer build needs `addClient = false` or its own `clientNotation` until it is.
