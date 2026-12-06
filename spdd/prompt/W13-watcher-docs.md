# W13 Fallback watcher CLI, example pipeline and README for runs

Based on `spdd/analysis/W13-watcher-docs.md` (its decisions are accepted) and design `docs/design/incremental-runs.md` section 7 (7.4 WATCHER mode, 7.6), section 10, section 19. Earlier artifacts: `spdd/prompt/W07-run-api.md` (API, name rules), `spdd/prompt/W08-completion.md` (batch done, complete), `spdd/prompt/W11-junit-client.md` (core classes, state file), `spdd/prompt/W12-gradle-plugin.md` (plugin id, extension properties). All decisions below are "(orchestrator, unattended)".

## Requirements

Give CI jobs that cannot use JUnit or Gradle a way to push results to a run: a stand-alone jar with a `watch` command, and `sync`, `batch-done` and `complete` commands for the pipeline steps. Add an example `bitbucket-pipelines.yml` with parallel batches and a final complete step. Add a README section for runs. Prove locally that the pipeline steps work end to end against a real server.

Out of scope: a new subproject or fat jar, any change to the Gradle plugin, publishing the jar, a server change, a native build.

## Entities

```mermaid
classDiagram
direction TB
class AllureServerCli { +static void main(String[]) +static int run(String[] args, Function~String,String~ env, PrintStream out, PrintStream err) }
class UploaderConfig { +static Builder builder() +boolean enabled() }
class Uploader { +Uploader(UploaderConfig) +void offer(List~String~) +boolean flush(Duration) +void close() }
class ServerApi { +String openRun() +Result batchDone(runId,batch) +Result complete(runId,waitSeconds) }
class StateFile { +Set~String~ load() }
AllureServerCli --> UploaderConfig : builder, explicit values
AllureServerCli --> Uploader : new instance per command
AllureServerCli --> ServerApi : new instance per command
Uploader --> StateFile
```

`ServerApi.batchDone` and `ServerApi.complete` are the two new methods (W11 file). `AllureServerCli` is the one new class.

## Approach

1. The CLI is one class in `allure-server-junit` (same package, so it can use package-private `ServerApi` and `StateFile`). `java -jar allure-server-junit-<version>.jar <command>` works on any image with Java 11+. No new subproject, no fat jar.
2. `sync` is `Uploader.offer(all names in the folder)` then `flush`. The `Uploader` already filters names, skips files in the state files, and opens or joins the run. No new upload code.
3. `watch` polls the folder every 2 s. A file is "stable" when size and `lastModified` are equal on two reads (2 s apart). Stable files go to one `Uploader`. At the end (stop file or SIGTERM/SIGINT) a last scan offers all files, then `flush` and `close`. No `WatchService`.
4. `batch-done` is `sync`, then `openRun()` for the run id, then `batchDone`. `complete` is `openRun()`, then `complete(runId, N)`. No sync.
5. The test runs the pipeline steps through `AllureServerCli.run(...)` in process, against a `@SpringBootTest` server, with two batches in two threads.

## Structure

### Inheritance
1. None. `AllureServerCli` is a `public final class` with a private constructor and static methods.

### Dependencies
1. `AllureServerCli` uses the JDK, `UploaderConfig` (public builder), `Uploader` (public constructor), `ServerApi`, `StateFile` (package-private, same package).
2. **Java level and imports.** `allure-server-junit` compiles `compileJava` with `release 11` (W11 sync note 1). `AllureServerCli` is main code: it must compile at Java 11. No record, no text block, no `var` in lambda parameters, no `String.isBlank`-only-after-11 problem (`isBlank`, `strip`, `Path.of`, `Files.readString` all exist in 11; `switch` expressions, `instanceof` patterns and `Stream.toList()` do not). It imports **no `io.qameta.allure` class**, and no class that imports one (`ResultFiles` and the two listeners are not used). The `release 11` flag enforces the language level. The Allure rule is enforced by the test class path: the root test has no `allure-java-commons`, so an Allure import fails the test. Also check by hand: `grep -n "io.qameta" allure-server-junit/src/main/java/io/github/alpapad/allure/server/junit/AllureServerCli.java` returns nothing.
3. Root project: no change. It has `testImplementation project(':allure-server-junit')` (W11). `allure-model` 2.33.0 stays alone on the root test class path (check once with the W11 `dependencies` command).

### Layers
1. Command layer (`AllureServerCli`: parse, run command, map exit code), core layer (`Uploader`, `StateFile`, `UploaderConfig`), wire layer (`ServerApi`). `run` is the only place that maps a result to an exit code and prints.

## Operations

### Static state: how the CLI keeps two batches in one JVM (checked in the current code)

Facts from `Uploader.java`, `StateFile.java`, `UploaderConfig.java`, `ServerApi.java` as committed in W11:

- `Uploader` has `private static volatile Uploader replaced`, `shared()` (lazy `Holder.INSTANCE` built by `UploaderConfig.fromEnvironment()`, which reads system properties and `System.getenv`) and `replaceShared`. **These are the only shared state.** The other statics are constants (`LOG`, `NAME` pattern, limits).
- All queue, `inFlight`, `sent`, `snapshots`, circuit, `runId`, `worker` fields are instance fields. `ServerApi` has only constants and static helpers. `StateFile` has only `PREFIX` and static helpers; its file is `<dir>/.allure-server-uploaded-<pid>`.
- Each started `Uploader` adds one shutdown hook (`Runtime.addShutdownHook`) that calls `close()`. After `close()` the instance is `stopped` and cannot be used again.

Rules for `AllureServerCli` (exact):

1. It never calls `Uploader.shared()`, `Uploader.replaceShared` or `UploaderConfig.fromEnvironment()`. It never reads `System.getProperty` or `System.getenv` for the server settings. The only environment source is the `Function<String,String> env` argument of `run`.
2. Each command builds its own `UploaderConfig` with `UploaderConfig.builder()` and explicit values (`url`, `token`, `path`, `externalId`, `batch`, `expectedBatches`, `resultsDir`), then `new Uploader(config)` and, for the run id, `new ServerApi(config)`. No field of `AllureServerCli` holds an `Uploader`, a `ServerApi` or a config. The instances are local variables of one command call.
3. `watch` uses **one** `Uploader` for its whole life. `sync` and `batch-done` each use a new `Uploader` (the old one of a `watch` is closed). Never reuse a closed `Uploader`.
4. Two batches in one JVM have different results folders (and different `batch` values). Their state files are `<folderA>/.allure-server-uploaded-<pid>` and `<folderB>/...`: no clash. In the same folder, a `watch` and a later `batch-done` use the same file name when they run in the same JVM (same pid). The second `Uploader` calls `StateFile.load()` on its start, so it skips what the first sent, and it only appends. This is the intended behaviour. In separate CI processes the pids differ and `load()` reads all `.allure-server-uploaded-*` files.
5. Shutdown hooks of closed `Uploader` instances remain until the JVM ends. They call `close()` again, which is safe (idempotent, bounded). This is a small leak per command in a test JVM and is accepted. The CLI `main` adds its own shutdown hook only for `watch` (SIGTERM/SIGINT) and removes nothing.
6. If a hidden static is found while the test runs (the implementation checked `grep -n "static" ` of the four classes; none is expected), fix it in `Uploader`, not in the test. The test also catches it.

### Update build file
1. `allure-server-junit/build.gradle`: add after the `compileJava` block:
   ```
   tasks.named('jar') {
       manifest {
           attributes 'Main-Class': 'io.github.alpapad.allure.server.junit.AllureServerCli'
       }
   }
   ```
2. Check by hand (not a test): `./gradlew :allure-server-junit:jar`, then `java -jar allure-server-junit/build/libs/allure-server-junit-*.jar --help` prints the usage and exits `0`. The `META-INF/services` listeners are not loaded (no allure-java-commons on the class path); no warning is expected.
3. `settings.gradle`, root `build.gradle` and `gradle/dependencies.gradle`: no change.

### Update `ServerApi`
1. `Result batchDone(String runId, String batch)`: `POST /api/run/{runId}/batches/{batch}/done`, empty body, header `X-API-Token`. Path segments are URL-encoded. Same style as `putFile`: no exception, status and short text, `IOException` and timeouts map to a failure result.
2. `Result complete(String runId, int waitSeconds)`: `POST /api/run/{runId}/complete?waitSeconds=N`, empty body. Request timeout `waitSeconds + 30` s. Keep the response body in the result text (short form) so the CLI can print `status` and `reportUrl` (regex, as for `runId`). 200 and 202 are success.
3. The listeners and the `Uploader` do not call the two methods (W11 rule stays).

### Create `AllureServerCli`
1. `public static void main(String[] args)`: `System.exit(run(args, System::getenv, System.out, System.err))`. The `watch` shutdown hook is added inside `run` for the `watch` command only (a flag in a local variable, so a test with the stop file does not need it; the hook sets the same local stop flag).
2. `public static int run(String[] args, Function<String,String> env, PrintStream out, PrintStream err)`: parse, build config, run the command, return the exit code. Never calls `System.exit`. Catches `RuntimeException` and maps it to the rule of the exit codes below.
3. Commands:

   | Command | What it does |
   |---|---|
   | `watch [--dir D] [--stop-file F]` | Every 2 s list the folder. A regular file with equal size and `lastModified` on two reads (the first one 2 s older) is stable and is `offer`ed to the one `Uploader`. Runs until the stop file exists or SIGTERM/SIGINT. Then a last scan with all files, `flush`, `close`, return. |
   | `sync [--dir D]` | `offer` every regular file of the folder, `flush`, `close`. Idempotent. |
   | `batch-done [--dir D]` | `sync`, then `new ServerApi(config).openRun()` for the run id, then `batchDone(runId, batch)`. |
   | `complete [--wait N]` | `openRun()`, then `complete(runId, N)`. `N` default 120. Prints `status` and `reportUrl` when the answer has them. No sync. |

   Options for all commands (default in brackets): `--url` (env `ALLURE_SERVER_URL`), `--token` (env `ALLURE_SERVER_TOKEN`), `--path` (slash-joined, required), `--external-id` (first set of env `BITBUCKET_BUILD_NUMBER`, `GITHUB_RUN_ID`, `CI_PIPELINE_ID`), `--batch` (env `BITBUCKET_PARALLEL_STEP`, else `0`), `--expected-batches` (env `BITBUCKET_PARALLEL_STEP_COUNT`), `--dir` (`allure-results`), `--fail-on-error`. An explicit option wins over the env. The `--path` value goes to `UploaderConfig.Builder.path(String)` as it is (W11 sync note 6: split on `/` or `,`).
4. Names that `offer` receives: the names of the regular files of the folder (`Files.list`, no recursion). `offer` drops the rest (dot files, `executor.json`, `ci-executor.json`, bad names). The CLI does not repeat that filter.
5. Exit codes:
   - `0`: success, and also a network or server error when `--fail-on-error` is not set (one warning line on `err`; W11 rule "never fail the CI step"). `complete` with 202 is success. `--help` prints the usage and returns `0`.
   - `1`: only with `--fail-on-error`, when the open, the done call or the complete call has a non-2xx result, or when after the `flush` the folder still has files that are neither in the state files nor dropped by the name rules.
   - `2`: always for a usage or configuration error (unknown command, missing URL, token, path or external id, bad number). A message goes to `err`.
6. The token is never printed. A `--token` argument is allowed. The usage text and README recommend `ALLURE_SERVER_TOKEN`.
7. Output: short lines on `out` (`runId`, status, `reportUrl`) and warnings on `err`. No `System.out` or `System.err` directly inside the methods (use the two streams of `run`). Use `System.Logger` only if the core already does; do not add a log framework.

### Create `docs/examples/bitbucket-pipelines.yml`
1. Folder `docs/examples/` (new). Not the repository root: a root file would run on this repository.
2. Content: the design 7.6 pipeline adapted to the CLI. A parallel group with `fail-fast: false` and a YAML anchor step `&e2e-batch`. Each step: get the jar (from the variable `ALLURE_SERVER_CLI_URL`, or from an artifact of an earlier step; a comment says the jar is not published), start `java -jar allure-server-junit.jar watch --stop-file /tmp/allure-stop &` and keep the PID, run the tests, then in `after-script`: `touch /tmp/allure-stop`, `wait` for the watcher PID, `java -jar ... batch-done`. The last step runs `complete --wait 600`. Variables: `ALLURE_SERVER_URL`, `ALLURE_SERVER_TOKEN` (secured), `ALLURE_REPORT_PATH`. Comments: a failed parallel step stops the pipeline unless `on-fail: strategy: ignore`; `after-script` can be skipped by Bitbucket, then the run completes by the final `complete` step or by the idle timeout; a short block for the Gradle variant (plugin, no watcher).
3. The same commands and options as the test uses. The YAML is checked by hand against the commands of the test (a review item, not a test; no YAML parser test).

### Update README (`README.md`) and `allure-server-junit/README.md`
1. **Generate-stage step, first: verify the Gradle plugin id and the extension property names against the code of `allure-server-gradle-plugin` before writing the README** (`allure-server-gradle-plugin/build.gradle` `gradlePlugin { plugins { ... id } }`, `AllureServerExtension.java`, the task names in `AllureServerPlugin.java`). The canvas `spdd/prompt/W12-gradle-plugin.md` says: plugin id `io.github.alpapad.allure-server`, extension `allureServer`, properties `serverUrl`, `token`, `reportPath`, `externalId`, `batch`, `expectedBatches`, `resultsDir`, `mode` (`LISTENER`, `WATCHER`), `failOnError` (default `false`), `addClient` (default `true`), `clientNotation`, `completeWaitSeconds` (default `120`); tasks `allureRunOpen`, `allureBatchDone`, `allureRunComplete` (group `allure server`). If the code differs from the canvas, the code wins; record the verified names in the sync of this canvas. If the plugin code does not exist yet when the README is written, use the canvas names and say so in the sync. Verify the system property names against `UploaderConfig` the same way for `allure-server-junit/README.md` (it already has them from W11; link, do not copy).
2. Root `README.md`: new section "Incremental runs (live report)" after "Generate report" and before "Access to generated reports" (line about 220 to 260). If the README has a table of contents, add a line. Subsections:
   - What a run is: `(path, externalId)`, batches, live report, final report, completion rules (all expected batches done, explicit `complete`, idle timeout 1 hour), a file push re-opens a COMPLETED or FAILED run.
   - API summary: the table of design 10.2, header `X-API-Token` on every `/api/run/**` call, file name rule `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`, batch id rule (from `spdd/prompt/W07-run-api.md`), one `curl` example each for open, push, batch done, complete.
   - Client jar `allure-server-junit`: not published yet; build with `./gradlew :allure-server-junit:jar`; link to `allure-server-junit/README.md` for the properties.
   - Gradle plugin: the verified plugin id, the extension block, the three tasks, `failOnError` default `false`; the plugin is not published yet; no claim of configuration-cache support.
   - Watcher CLI: four commands, options, exit codes, link to `docs/examples/bitbucket-pipelines.yml`.
   - Live report: `/allure/runs/{runId}/`, the banner, the settings `allure.run.live.min-interval-seconds` (30) and `allure.run.live.viewer-window-seconds` (120). Names come from `RunProperties` (prefix `allure.run`); verify each name in the class before writing (`allure.run.keep-failed-days` 7, `allure.run.row-retention-days` 90, `allure.run.idle-timeout-minutes` 60, as the class has them today). Add the run settings that the README needs to the settings reference table, using only names that exist in `RunProperties`.
   - Notes: the token is a system property in the test JVM and in the process list of the CLI; use a secured variable.
3. Carried-over items:
   - Remove both mentions of `CustomReportMetaPlugin` in "Plugin System for Java Developers" (the link at line about 478 and the log example at line about 485). Name `LogoPlugin` (exists in `src/main/java/ru/iopump/qa/allure/helper/plugin/`) and keep `YouTrackPlugin`. Check with `grep -n CustomReportMeta README.md` and `grep -rn CustomReportMeta docs --include=*.md` (outside `docs/design`) that nothing is left.
   - In "Generate report" (the `POST /api/report` upload part) and in "Upgrading from 2.x" add one sentence: a ready report that is uploaded writes no history rows, so it adds no point to the trend; only reports that the server generates from results write history. Check the wording against `spdd/prompt/W03-history-in-db.md`; do not make a wider claim.
4. `allure-server-junit/README.md`: add a short "Command line" section (commands, options, exit codes, link to the example YAML). Change the "Limits" note only if the meaning changes (it does not).
5. STE English, short sentences. No claim of a published coordinate.

### Create the test `PipelineEndToEndTest` (the only test; USER RULE)
File `src/test/java/ru/iopump/qa/allure/client/PipelineEndToEndTest.java`. `@SpringBootTest(webEnvironment = RANDOM_PORT)`, the same `@TestPropertySource` as `RunClientIntegrationTest` but another H2 name (`run-pipeline-it`), extends `RunApiTestSupport`, `@Value("${local.server.port}") int port`. It imports `io.github.alpapad.allure.server.junit.AllureServerCli` only (no Allure class).

1. Setup: `tokenFor(UserRole.USER)`, `externalId = UUID.randomUUID()`, URL `http://127.0.0.1:` + port, two `@TempDir`-style folders (use `Files.createTempDirectory` or two `@TempDir` fields), batch ids `0` and `1`, `--expected-batches 2`, `--path e2e/main`. The env function returns `null` for every key (settings come from explicit options, so no environment is read). The token goes in `--token` (test only).
2. Two batch steps in two threads (`ExecutorService` of 2, `CountDownLatch` start). Each step: start `AllureServerCli.run({"watch", "--dir", d, "--stop-file", stop, ...})` in its own thread; write 3 valid result files (minimal JSON as in `RunCompletionApiTest`: `uuid`, `historyId`, `fullName`, `name`, `status`, `stage`, `start`, `stop`) and one attachment, with short pauses; create the stop file; join the watch thread and assert exit `0`; write **one more result file after** the watcher stopped; then `AllureServerCli.run({"batch-done", ...})` and assert exit `0`. The last file proves that the `batch-done` sync sends what the watcher missed.
3. After both steps: `AllureServerCli.run({"complete", "--wait", "60", ...})` and assert exit `0`.
4. Assert, with the HTTP call of `RunClientIntegrationTest` (`GET /api/run?externalId=...`, regex): `status` is `COMPLETED`, `files` equals the number of files written by both batches, `results` (or the field name that the response has) equals the number of result files, and a report URL or `reportCount` is present (read the exact field names from the response and from `RunCompletionApiTest`). One more assert: `GET <report url>` answers 200. No `Awaitility` unless the project has it: the `complete --wait 60` call already returns the final state.
5. The test does not check `--fail-on-error`, usage errors, server-down behaviour, the parser, or the YAML.
6. Run `./gradlew build` in the foreground with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`. Check that `PipelineEndToEndTest` ran. The golden and vendored-generator tests must pass unchanged. No native build, no `-Pnative`.

## Norms

1. Java 11 in `AllureServerCli` and `ServerApi` (release 11). No Lombok, no Spring, no Jackson, no Allure import. Regex for the few response fields, as in W11.
2. No static state in `AllureServerCli`: no static field except constants. No `System.exit` outside `main`. No system property read for the server settings.
3. Names: package `io.github.alpapad.allure.server.junit`; plugin id and extension names as verified in the code of W12.
4. Docs in STE English. Code, identifiers and commands stay as they are.
5. Only the test `PipelineEndToEndTest`. No other test.

## Safeguards

1. Functional: with a server problem, every command returns `0` unless `--fail-on-error`; a usage error returns `2`. `watch` ends after the stop file and after the last scan, so no file is lost at the end of a step.
2. Performance: the poll lists one folder every 2 s; uploads go through the `Uploader` (zip and `ofFile` rules of W11). No file is read into memory by the CLI.
3. Security: the token is in the environment or in `--token`, never printed or logged. Docs say that a command line is visible in the process list.
4. Integration: the CLI and the jar send no name that starts with `.`, is `executor.json` or `ci-executor.json`, or fails the name rule (the `Uploader` filter). The CLI sends `batches/{b}/done` and `complete`; the listeners do not. The Gradle plugin is not edited.
5. Technical: no native task, no native build. No new subproject. The jar still has no dependency except the JDK. `java -jar` runs the jar.
6. Data: the CLI never deletes files. A repeated `sync` or `batch-done` is idempotent (state files; the server is last-write-wins by name).
7. Exceptions: no business exception class; failures are warning lines and exit codes.
8. Docs: the README names the plugin id and property names exactly as the code of W12; no claim that the jar or the plugin is published; an uploaded ready report writes no history rows; `CustomReportMetaPlugin` is not in the README.

## Sync notes (2026-12-07, from the code)

Verified Gradle plugin names (code of W12 wins; they match the canvas of W12): plugin id `io.github.alpapad.allure-server` (`implementationClass io.github.alpapad.allure.gradle.AllureServerPlugin`), extension `allureServer`, properties `serverUrl`, `token`, `reportPath` (a list of strings), `externalId`, `batch`, `expectedBatches`, `resultsDir`, `mode` (enum `AllureServerExtension.Mode`: `LISTENER`, `WATCHER`), `failOnError`, `addClient`, `clientNotation`, `completeWaitSeconds`; tasks `allureRunOpen`, `allureBatchDone`, `allureRunComplete` (group `allure server`).

Deviations from the generate step (the code is the truth):
1. Exit code 1 (with `--fail-on-error`) comes from `Uploader.flush()` returning false and from a non-2xx open, done or complete call. The CLI does not scan the folder for unsent files (the rule in "Operations", exit codes, is replaced).
2. `watch` removes its shutdown hook after a normal end. The hook stays only for a signal.
3. The README `mode` comment uses the full enum name (`io.github.alpapad.allure.gradle.AllureServerExtension.Mode.WATCHER`). A plain String is not coerced by Gradle.
4. The after-script of the example pipeline polls the watcher PID with `kill -0`, because `wait` does not work in another shell.
5. `ServerApi.send` has a `maxText` parameter, so `complete` keeps a longer body for `status` and `reportUrl`.
6. The README lists `allure.run.keep-files-after-complete-days`.
7. The example pipeline and the README use `complete --wait 120`. The server cuts the wait to `allure.run.max-wait-seconds` (default 120). The client HTTP timeout is `waitSeconds + 30` s.

Review fixes applied:
1. `watch` and SIGTERM: the shutdown hook does not join the main thread. A `CountDownLatch done` is counted down in the `finally` of `watch`. The hook sets the stop flag and waits for `done` at most 70 s. `main` does not call `System.exit` when the JVM is already shutting down (probe with a temporary hook); otherwise the exit code is kept.
2. `docs/examples/bitbucket-pipelines.yml` uses `complete --wait 120`. The README row of `complete` states the server cut (202 after `allure.run.max-wait-seconds`).
3. The catch of `RuntimeException` in `run` returns `failOnError ? 1 : 0`.
4. In `PipelineEndToEndTest` batch 1 takes external id, batch and expected batches from the env function (`BITBUCKET_BUILD_NUMBER`, `BITBUCKET_PARALLEL_STEP`, `BITBUCKET_PARALLEL_STEP_COUNT`), not from flags. No new test.
