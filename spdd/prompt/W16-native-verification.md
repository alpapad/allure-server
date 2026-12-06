# W16 Native image verification: one native build, metadata for the new code, native smoke script

Based on `spdd/analysis/W16-native-verification.md` (its decisions are accepted) and design `docs/design/incremental-runs.md` section 16, section 17 (native smoke row), section 9.7, section 19. Earlier artifacts: `spdd/prompt/W00-flyway.md`, `W02-fork-cleanup.md`, `W03-history-in-db.md`, `W04-zip-output.md`, `W05-serve-zip.md`, `W06-stable-uids.md`, `W07-run-api.md`, `W08-completion.md`, `W09-live-render.md`, `W10-ui-banner.md`, `W13-watcher-docs.md` (CLI commands and flags). All decisions below are "(orchestrator, unattended)".

## Requirements

Prove that the whole run feature works in the GraalVM native image, on H2 and on PostgreSQL. Fix what blocks the native build, add the reachability metadata that the new code needs, and write the smoke script that is the proof. One native build is the plan, three are the maximum.

Out of scope: any native build before this task, the CI smoke step in `.github/workflows/native-release.yml` (follow-up), arm64 (amd64 only), the `oauth` profile in the native image, aborts, retention, 409 and auth tests, a change of `build.gradle` (unless a step below shows a need), the W13 docs and `README.md` (W13 worker holds them), a change of `allure-server-junit` or the Gradle plugin.

## Entities

```mermaid
classDiagram
direction TB
class DockerfileNative { COPY of all subprojects }
class DockerIgnore { build/ and .gradle/ entries }
class NativeSmokeScript { scripts/native-smoke.sh image|--url mode }
class AllureServerCli { watch sync batch-done complete }
class ReachabilityMetadata { reachability-metadata.json new entries only }
class NativeImageHints { RuntimeHints, only if needed }
class NativeServer { container allure-server:native }
class Postgres { container postgres:17-alpine }
NativeSmokeScript --> AllureServerCli : java -jar, host JVM
NativeSmokeScript --> NativeServer : HTTP
NativeSmokeScript --> Postgres : docker run, mode postgres
NativeServer --> Postgres : JDBC
DockerfileNative --> NativeServer : builds
ReachabilityMetadata --> DockerfileNative : read by native-image
NativeImageHints --> DockerfileNative : read by processAot
```

## Approach

1. Find everything on the JVM first. A native build costs 10-15 minutes and 10 GB of heap, so the JVM build, `processAot` on the host, and the tracing-agent run come before it.
2. Metadata order: Spring AOT first, the tracing agent second, hand-written `RuntimeHints` last. Commit only new and needed entries (analysis decision 2).
3. The smoke test is the bash script `scripts/native-smoke.sh` (bash, curl, docker, one host JVM for the CLI). It is not a JUnit test and it does not run in `./gradlew build`. The same script tests the JVM server (script check), drives the tracing-agent run (`--url`), and tests the native image.
4. The script is deterministic: no fixed sleeps, only polls with a time limit; ports come from Docker, not from a guess; a `trap` removes everything on every exit.
5. No new JUnit test: no acceptance criterion needs one (the criteria are native and need the image). The script is the proof of AC 2 and AC 3, the native build is the proof of AC 1.

## Structure

### Inheritance
none (no new Java class is planned).

### Dependencies
1. Host: Docker, `curl`, `zip`, a JVM 11+ (Java 21 is on the PATH) for the W13 jar, `python3` is not needed.
2. Images: `ghcr.io/graalvm/native-image-community:25` (builder and agent), `postgres:17-alpine`, the image under test `allure-server:native`.
3. Jar of the CLI: `allure-server-junit/build/libs/allure-server-junit.jar` (`./gradlew :allure-server-junit:jar`). The script gets its path from `--cli-jar` or the environment `ALLURE_CLI_JAR`, with this path as default.

### Layers
1. Build layer (Dockerfiles, `.dockerignore`), metadata layer (`reachability-metadata.json`, `NativeImageHints`), proof layer (`scripts/native-smoke.sh`).

## Operations

### Step 0: fix the Docker builds (defect, found at canvas time, verified)
`Dockerfile`, `Dockerfile.aot` and `Dockerfile.native` have the same defect. Each copies only `gradle/`, `gradlew build.gradle settings.gradle gradle.properties`, `src/` and `tailwind.config.js`. `settings.gradle` includes four subprojects and the root build has `implementation project(':allure-plugin-api')`, `project(':allure-generator')` and `testImplementation project(':allure-server-junit')`. The Gradle build in the container fails at configuration (missing project directories).
1. In all three files, after `COPY gradle/ gradle/` and the build files line, add: `COPY allure-plugin-api/ allure-plugin-api/`, `COPY allure-generator/ allure-generator/`, `COPY allure-server-junit/ allure-server-junit/`, `COPY allure-server-gradle-plugin/ allure-server-gradle-plugin/`. Keep the existing comment style (one comment line: all four are in `settings.gradle`; the last two only need to exist).
2. `.dockerignore`: add `build/`, `**/build/`, `**/.gradle/`, `.settings/`, `.classpath`, `.project`, `data/`. Keep the old entries. (`data/` is a local data folder in the working tree; it must not go into the build context.) Do not ignore `src/main/resources`.
3. No separate Docker build is run to check these edits (a full Gradle build in a container takes minutes). The three COPY edits are checked by `git diff`, and the real proof is native build 1 (step 6 below) for `Dockerfile.native`. `Dockerfile` and `Dockerfile.aot` are out of the AC: their fix is the same one-line pattern and is not built in W16 (say so in the sync).

### Create `scripts/native-smoke.sh`
**Generate-stage step, first: verify the CLI commands and flags against the code before writing the script.** Read `allure-server-junit/src/main/java/io/github/alpapad/allure/server/junit/AllureServerCli.java` (written by the W13 worker; it did not exist when this canvas was written). The canvas `spdd/prompt/W13-watcher-docs.md` says: commands `watch [--dir D] [--stop-file F]`, `sync [--dir D]`, `batch-done [--dir D]`, `complete [--wait N]`; options `--url`, `--token`, `--path` (slash-joined), `--external-id`, `--batch`, `--expected-batches`, `--dir`, `--fail-on-error`; exit codes 0, 1, 2; jar `allure-server-junit.jar`. If the code differs from the canvas, the code wins: use the code names, and record the verified commands, flags and exit codes in the sync of this canvas. If the class still does not exist or does not compile when the script is written, use the canvas names, say so in the sync, and run the script check (Step 4) again once the class exists. Use `--fail-on-error` in the script so that a server problem gives a non-zero exit code.

Script interface:
1. `scripts/native-smoke.sh [--cli-jar PATH] <image> h2|postgres` starts its own containers. `scripts/native-smoke.sh [--cli-jar PATH] --url http://host:port` tests a running server (JVM or agent run); it starts and stops nothing, so the restart check is skipped in this form unless `--restart-cmd "<command>"` is given (the agent run gives the command that restarts its container). `--help` prints this text.
2. `set -euo pipefail`. Name prefix `allure-smoke-$$`. Work folder `mktemp -d` (small fixtures only; the default under `$TMPDIR` is fine because Docker data does not go there). Docker volumes are named volumes (`allure-smoke-$$-data`, `-pg`): they live in the Docker root on `/`, never in `/tmp`.
3. **Cleanup:** `trap cleanup EXIT INT TERM`. `cleanup` runs `docker rm -f` on both containers and `docker volume rm` on both volumes (errors ignored), removes the work folder, and, when the exit code is not 0 and the container still exists, prints `docker logs --tail 80` of the server before the removal. A `--keep` flag skips the removal for debugging.
4. **Ports:** `docker run -p 127.0.0.1::8080`, then `docker port <name> 8080` gives the host port. No fixed port, so two smoke runs cannot clash. PostgreSQL is reached only on a Docker network (`docker network create allure-smoke-$$`, removed in `cleanup`), by the name `allure-smoke-$$-pg`, port 5432. The server gets `SPRING_DATASOURCE_URL=jdbc:postgresql://<pgname>:5432/allure`, `SPRING_DATASOURCE_USERNAME=postgres`, `SPRING_DATASOURCE_PASSWORD=postgres`, `SPRING_JPA_DATABASE=postgresql` (as `docker-compose.yml`). PostgreSQL ready: poll `docker exec <pg> pg_isready -U postgres` (limit 60 s).
5. **Waits:** one function `wait_for <description> <limit-seconds> <command...>` polls every 1 s and fails with the description and the last output when the limit is reached. Limits: server health 90 s (native starts in seconds, the JVM server in the agent run is slower), live page 30 s, `complete` 120 s (the CLI `--wait 120`), restart health 90 s. No `sleep` without a poll.
6. **Auth and token:** the run API needs an API token (`RunApiGuardFilter`: only a token, role USER or ADMIN). The script gets a token in this way: log in as the bootstrap admin (`admin` / `admin`, the defaults of `basic.auth.*`) with a form login in a curl cookie jar, take the `XSRF-TOKEN` cookie for the CSRF header or field, `POST /app/profile/tokens` (form `name`, `ttl` as `CreateTokenForm` needs; read the record), follow the redirect with the same jar, and read the plain token from the flash block of `/app/profile`. This is **a task for the implementation**: read `SecurityConfiguration`, `ProfileWebController` and `profile/index.jte` to get the exact login path, field names and the place of the plain token in the HTML. If the first login forces a password change (`passwordTemporary`) or the token page is not usable by the main admin, use the smallest working alternative (for example `BASIC_AUTH_USERNAME`/`BASIC_AUTH_PASSWORD` env of the container plus the same flow) and note it in the sync. Do not add a server endpoint or a server change for the smoke.
7. **Fixture:** the script writes two folders `b0` and `b1` with `printf` (no tool but bash): each has 2 result files `<uuid>-result.json` (fields as `PipelineEndToEndTest`: `uuid`, `historyId`, `fullName`, `name`, `status`, `stage`, `start`, `stop`; fixed `historyId` values, so the second run has history), one attachment file (about 64 KB, known bytes, referenced by a step of one result), `environment.properties` in `b0`. Fixed `externalId` per run (`smoke-1-$$`, `smoke-2-$$`, `smoke-3-$$`), path `smoke/native`. The upload-API zip is built with `zip` from the same files.
8. **Checks** (each prints `OK <name>` or fails with the response; the first failure exits 1):
   1. Start (own-container form): container up, health `UP`; the log has `Started` and none of `ERROR`, `MissingReflection`, `MissingRegistration`, `Flyway ... failed`, `Exception in thread`.
   2. Token (item 6).
   3. Live run, batch 0: CLI `sync` then `batch-done` of `b0` (`--batch 0 --expected-batches 2`, open with `live=true` by the CLI or by `curl POST /api/run` if the CLI has no live option: record which in the sync). The run id comes from `GET /api/run?externalId=...`. Poll the live entry `GET /allure/runs/<id>/` until `index.html` 200 and the page does not say "rendering" (limit 30 s); `version.json` has `version` of 1 or more; `widgets/summary.json` of the live version is served; the banner data `data/live-run.json` (W10) is served; the run status is `OPEN`.
   4. Live run, batch 1: CLI `sync`, `batch-done` of `b1`, then `complete --wait 120`; the run status is `COMPLETED` (200).
   5. Final report from the run: `GET /allure/runs/<id>/index.html` 200, `widgets/summary.json` total equals 4, a Range request (`curl -r 0-99`) on the attachment answers 206 with exactly 100 bytes equal to the first 100 bytes of the fixture file, `GET /api/run/<id>` status `COMPLETED`.
   6. Final report from a zip: `POST /api/report` with the multipart zip (the upload API of the server; read `AllureReportController` for the exact path and field names, the Dockerfile.aot training run uses `/api/result` and `/api/report` in the form that works), then `GET` the returned report `index.html` 200 and its `widgets/summary.json` total equals 4.
   7. History: a second run (`smoke-2`) with the same fixture and the same CLI steps; its `history/history.json` (or `widgets/history-trend.json`, the implementation picks the one that the live generator writes) has at least one entry of the first run. This runs the native `ROW_NUMBER()` snapshot query.
   8. Pages: `GET /app/runs` is 200 and contains the run id, `GET /app/reports` is 200, `GET /api/run?path=smoke/native` lists the runs.
   9. Restart on the same store (own-container form): remember the summary bodies of checks 5 and 6 and the run list; `docker stop` then `docker start` of the **same** server container (same volume, the PostgreSQL container keeps running); wait for health `UP`; check that both report URLs answer 200 with the same `summary.json`, both runs are `COMPLETED`, the run list is unchanged, a third short run (`smoke-3`, batch 0 only, `complete`) still finds the history of the first two, and the log after the restart has no `ERROR` and no failed migration (do not assert exact Flyway text).
9. The script does not test aborts, retention, 409, auth rules, expiry or the `oauth` profile.
10. Exit codes: 0 all checks OK; 1 first failed check; 2 usage or missing tool (docker, curl, zip, java, image, CLI jar).

### Operation steps in order (the stop rule and the disk checks)
Foreground for every Gradle call, with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`. Record the start and end time of every step (`date +%s`).
1. **Disk check before anything:** `df -h / /tmp`, `docker info --format '{{.DockerRootDir}}'` (must be on `/`, not under `/tmp`), `docker system df`. Rule: at least 40 GB free on `/` and 5 GB free in `/tmp`. If `/` has less than 40 GB, run `docker builder prune --filter until=24h -f` (not `docker system prune -a`: it deletes other images of the user) and say so in the sync. If `/tmp` has less than 5 GB, stop and report; do not clean `/tmp` of other processes. Docker data and the agent output never go to `/tmp` (agent output: `build/native-agent/` in the repository folder, not committed).
2. `./gradlew build` (JVM, all tests, root and subprojects). Must pass. This is the Check, and it proves the code and the W13 jar (`:allure-server-junit:jar` is built by `build`; if the jar is not in `build/libs`, run `./gradlew :allure-server-junit:jar`).
3. Step 0 edits. Then `./gradlew -Pnative processAot` on the host (1-2 minutes, no native-image). It must pass. Read `build/generated/aotResources/META-INF/native-image/**/reflect-config.json` (or `reachability-metadata.json`, as the AOT output of Boot 4.2 has it): confirm that the new entities (`RunEntity`, `RunBatchEntity`, `RunBatchEntity.Key`, `ReportBuildEntity`, `ReportBuildCategoryEntity`, `ReportBuildCategoryId`, `TestHistoryEntity`, `TestHistoryStatEntity`, `TestHistoryStatId`), `RunProperties` and `RunProperties.Live`, the new repositories and the DTOs of the controller signatures are in it, and count the `io.qameta.allure` types of the module jars (`allure-generator`, `allure-plugin-api`) that `NativeImageHints` registered. Write the counts in the sync.
4. Write the script and check it against the **JVM** server on both databases: `./gradlew bootJar`, start `java -jar build/libs/allure-server-*.jar` (H2: `--allure.run.dir` and data folder under the repository `build/` folder; PostgreSQL: a `postgres:17-alpine` container) and run `scripts/native-smoke.sh --url http://127.0.0.1:<port>`. Fix the script until it passes on both. No native build is used for this step.
5. **Tracing-agent run** in the GraalVM image (`ghcr.io/graalvm/native-image-community:25`, already pulled by earlier native work; mount the AOT bootJar and an output folder under `build/native-agent/`): `java -Dspring.aot.enabled=true -agentlib:native-image-agent=config-merge-dir=/out/h2 -jar allure-server.jar` driven by `scripts/native-smoke.sh --url ... --restart-cmd ...` on H2, then the same on PostgreSQL into `/out/pg`; stop the JVM with `SIGTERM` so the agent writes its files. Merge both folders with `native-image-configure generate --input-dir=/out/h2 --input-dir=/out/pg --output-dir=/out/merged` (tool name and flags: check in the image, they depend on the GraalVM version). Exact agent flags follow the header of `NativeImageHints` and are a task for the implementation. Diff `/out/merged` against `src/main/resources/META-INF/native-image/ru.iopump.qa/allure-server-agent/reachability-metadata.json`. Apply the two mandatory filters to the new entries (delete ByteBuddy entries and `META-INF/services/*` resources), delete entries of classes that no longer exist (compare with the compiled classes), and commit **only new and needed entries**: the new entities and their Hibernate helper classes, Jackson types of our DTOs that Spring AOT does not register, and anything the smoke run needs. Do not commit a re-recorded whole file. Prefer `@RegisterReflectionForBinding` on the owning class for DTOs that only a service passes to `ObjectMapper` (analysis decision 2), and a hand hint in `NativeImageHints` only for what the agent and AOT both miss.
6. **Native build 1** (plain): disk check as in item 1, then `docker build -f Dockerfile.native -t allure-server:native .` in the foreground (limit 40 minutes; a longer build is a failure to report, not to wait for). Record: wall time, `docker images allure-server:native` size, `docker system df` after.
7. Native smoke: `scripts/native-smoke.sh allure-server:native h2`, then `... postgres`. Record the time of each. If both pass: done, **one native build in total**.
8. **Stop rule.** The planned maximum is **3 native builds** (build 1, a diagnostic build 2, a final build 3). After a failed smoke: read the exception first (native throws `MissingReflectionRegistrationError` with the class name); a certain single-class fix may go straight to build 2 without diagnostics. For several unknown gaps, build 2 uses `--build-arg GRADLE_OPTS_EXTRA=-PnativeDiagnostics`, one smoke run collects all `MissingRegistration` warnings, the metadata is extended, and build 3 is plain and final, followed by a last smoke on both databases. If build 3 or its smoke fails, **stop**: do not start a fourth build. Write the failure, the log tail and the list of open gaps in the sync and hand back as not done. Every build also repeats the disk check of item 1, and a build that dies with `No space left on device` counts as a build and is reported with `df -h` output.
9. Clean up: no container, network or volume with the prefix `allure-smoke-` is left (`docker ps -a`, `docker volume ls`, `docker network ls`). Leave `allure-server:native` (the user's image, replaced by the new build). Do not commit `build/`.

### Update `reachability-metadata.json` and `NativeImageHints`
Only as Step 5 and 8 show. The result of the generate stage is a small diff: new entries only, none of the two filtered kinds, none for deleted classes. `NativeImageHints` changes only when a hand hint is needed (one place, with a comment that names the class that needs it).

### Tests
1. No new JUnit test. The checks of the task are `./gradlew build` (JVM, all tests, unchanged tests must pass) and the native build and smoke. The script is the proof of AC 2 and AC 3.
2. Evidence per AC: AC 1 the build log and image size; AC 2 the script output `OK` lines for H2 and PostgreSQL; AC 3 check 9 of the script output (restart) for both.

## Norms

1. Bash: `set -euo pipefail`, quote variables, no `eval`, no `sudo`, no `docker system prune`. The script never prints the token and never writes it into a file that is kept.
2. Docker data and fixtures never in `/tmp` except the small work folder of the script; the agent output is under `build/native-agent/`.
3. Comments and output in STE English. Code, identifiers and commands stay as they are.
4. Only the files named in Structure change: `Dockerfile`, `Dockerfile.aot`, `Dockerfile.native`, `.dockerignore`, `scripts/native-smoke.sh`, `reachability-metadata.json` (new entries only), `NativeImageHints` (only if needed), this canvas and the task file. Not `README.md` and not `allure-server-junit` (W13 worker). A README line about the native limits is a follow-up.

## Safeguards

1. Functional: the run feature works the same in the native image as on the JVM: open, live render, two batches, complete, final report from the run, report from a zip, history, restart. The JVM build (`./gradlew build`) stays green and unchanged.
2. Security: no secret in the repository; the PostgreSQL password `postgres` is a throw-away value of a local container on a private Docker network, not published to a host port. The token is created at run time and never printed.
3. Integration: single server instance only (design Q12): the restart check stops the server before it starts it again and never runs two servers on one store. The script uses only the public CLI of W13 and the public API.
4. Performance: the live render and `complete` have time limits (30 s, 120 s); a slower result is a failure to investigate, not a limit to raise without a reason. Measured times go in the sync.
5. Technical: the metadata filters of the `NativeImageHints` header are mandatory (ByteBuddy entries and `META-INF/services/*` resources break the start). amd64 only. `-march=compatibility` stays. Do not run `docker system prune -a`. Do not start a fourth native build.
6. Data: the script removes only objects with its own prefix `allure-smoke-<pid>`. The old image `allure-server:native` is replaced on purpose.
7. Exceptions: no business exception. A failed check prints the check name, the URL and the response body (short) and exits 1.

## Sync of the generate stage (to be filled by the generate stage)

The generate stage writes here, with measured values (a number with a unit, or "not measured" and why):
1. Verified CLI contract: commands, flags, exit codes of `AllureServerCli` as found in the code, and any difference from the W13 canvas.
2. How the smoke script gets the token (the exact flow), and whether the run is opened live by the CLI or by `curl`.
3. The three Dockerfile COPY fixes and the `.dockerignore` entries as they are.
4. Counts from `processAot` (new entities and DTO types found, `io.qameta.allure` types registered).
5. Metadata diff: how many entries were added to `reachability-metadata.json`, which kinds, any hand hint.
6. Times: `./gradlew build`, `processAot`, agent run (H2, PostgreSQL), **native build** (each build, wall time and peak memory if seen), **image size** of `allure-server:native`, **smoke per database** (H2, PostgreSQL), the restart step time, JVM smoke time.
7. Disk: `df -h /` and `docker system df` before and after each native build, and any prune that was run.
8. Number of native builds used (planned: 1, maximum: 3) and why each extra one was needed.
9. Result per acceptance criterion, with the evidence.

### Filled by the generate, fix and sync stages (2026-12-07)

1. Verified CLI contract (`AllureServerCli`). The token comes only from the environment variable `ALLURE_SERVER_TOKEN`. The CLI keeps a sync state file, so the script copies the fixture again for each run. The CLI has no option to open a run with `live=true`. The script therefore opens the live run with `curl` and uses the CLI for the other steps (sync, batch-done, complete). Gap for a later task: a CLI option for `live=true`.
2. Token flow of the script: `httpBasic` login with `BASIC_AUTH_PASSWORD` (default `smoke-admin-secret`), read the masked `_csrf` value from the HTML page, then `POST /app/profile/tokens`, then use the token as `ALLURE_SERVER_TOKEN`.
3. Docker files. The COPY defect is fixed in `Dockerfile`, `Dockerfile.aot` and `Dockerfile.native`. Only `Dockerfile.native` was built. `Dockerfile` and `Dockerfile.aot` are fixed but not built. `.dockerignore` has the changed entries as they are in the working tree.
4. `processAot` took 9 s. No hand hint was needed for the new entities and DTO types.
5. Metadata diff in `reachability-metadata.json`: 117 reflection entries and 2 resources added. The change is additive. The `NativeImageHints` filters stay (ByteBuddy and `META-INF/services/*` are filtered). No hand hint was needed.
6. Generate deviations: the script reads `FORBIDDEN_LOG` on the full server log, and the CLI cannot open a live run (see 1).
7. Review finding and fixes. Root cause: `ConfigurationBuilder.bundled()` already has `ExecutorPlugin`. The server added `ExecutorCiPlugin` (a subclass) in `AllureReportGenerator` and `LiveReportGenerator`, so two aggregators wrote `widgets/executors.json` and `ZipReportOutput` logged "Duplicate report entry" at ERROR for each report. Fix 1: `ExecutorCiPlugin` overrides `aggregate` with an empty body and keeps `readResults`; the bundled plugin stays. Fix 2: the smoke script scans the server log for the whole run (a call of `check_log_clean` before the restart, the scan after the restart stays) and the filter for "Duplicate report entry" is removed, so the check is strict. Fix 3: traps `INT` gives exit 130, `TERM` gives exit 143, `EXIT` runs `cleanup`.
8. Times. `./gradlew build` about 120 s (second run after the fix: 2 m 8 s, BUILD SUCCESSFUL). Agent run: H2 45 s, PostgreSQL 53 s. Native build 1: 166 s (native-image 1 m 57 s, peak RSS 11.44 GB), image 369 MB, smoke H2 12 s, PostgreSQL 22 s. Native build 2 (after the fixes): 163 s (native-image 2 m 1 s, peak RSS 11.83 GB), image 369 MB, smoke n2 H2 13 s (restart step 4 s), PostgreSQL 22 s (restart step 4 s). The JVM smoke was not run.
9. Tests of the JVM build: root project 600 tests, `allure-server-junit` 2, `allure-server-gradle-plugin` 2, no failure, no skip. The only "Duplicate report entry" text in test XML is in `ZipReportOutputTest` and is for the entry `a.json`, which the test makes on purpose. There is none for `executors.json`. `LiveRenderPublishTest` passes.
10. Disk. Before and after the native builds `/` had 685 GB free (29% used) and `/tmp` 28 GB free. `docker system df` before build 2: images 25.91 GB, build cache 69.24 GB. After the smoke: images 26.19 GB, build cache 70.14 GB. No prune was run (more than 40 GB free). No `allure-smoke-*` container, network or volume is left.
11. Native builds used: 2 of 3. Build 2 was needed to prove the strict log check after the `ExecutorCiPlugin` fix.
12. Result per acceptance criterion. AC1: `build/native-build-1.log` and `build/native-build-2.log` (EXIT 0). AC2: `build/smoke-n2-h2.log` and `build/smoke-n2-pg.log`, checks 3 to 7 (live run, complete, final report from the run, final report from a zip, history) pass with ALL CHECKS PASSED. AC3: check 9 (restart) passes on both databases: reports, runs and history kept, trend 3 entries.
13. Follow-ups: the CLI has no `live=true` open option. `native-release.yml` has no smoke step yet.
