# W16: Native image verification (end of the chain)

**Depends on:** W13  
**Design:** `../incremental-runs.md`, Section 16  
**Estimate (agent time):** 20-30 min

## Scope

- One native build (`Dockerfile.native`) at the end, as the user decided: no native builds in the earlier tasks.
- Reachability metadata for the new code (Flyway, run API, zip serving, history tables), recorded with the tracing agent on H2 and PostgreSQL.
- The native smoke test of the spring-boot-4 branch, extended with runs, live reports and zip reports.

## Acceptance criteria

- [x] The native image builds. (Proof: `build/native-build-1.log` and `build/native-build-2.log`, EXIT 0, image 369 MB.)
- [x] The smoke test passes on H2 and on PostgreSQL, including a run with two batches, a live report and a final report from a zip. (Proof: `build/smoke-n2-h2.log` and `build/smoke-n2-pg.log`, checks 3 to 7, ALL CHECKS PASSED.)
- [x] Restart on the same store keeps reports, runs and history. (Proof: check 9 of both smoke n2 logs.)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- The native build and the native smoke test pass.

## Decisions during the work

- 2026-12-07 (orchestrator, unattended): The Dockerfile COPY defect is fixed in all three files (`Dockerfile`, `Dockerfile.aot`, `Dockerfile.native`). Only the native one is built.
- 2026-12-07 (orchestrator, unattended): Metadata strategy: AOT first, then the tracing agent, then hand hints. No hand hint was needed.
- 2026-12-07 (orchestrator, unattended): The smoke test is `scripts/native-smoke.sh`. It is not part of `./gradlew build`. PostgreSQL starts with `docker run`.
- 2026-12-07 (orchestrator, unattended): Order of steps: JVM build, disk check, native build, smoke H2, smoke PostgreSQL. Maximum 3 native builds. Used: 2.
- 2026-12-07 (orchestrator, unattended): Generate deviations: the CLI cannot open a run with `live=true`, so the script opens it with `curl`. The token comes only from `ALLURE_SERVER_TOKEN`. A fresh fixture copy is made for each run because of the CLI sync state file.
- 2026-12-07 (orchestrator, unattended): Review root cause: `ConfigurationBuilder.bundled()` has `ExecutorPlugin` and the server added `ExecutorCiPlugin` too, so `widgets/executors.json` was written twice. Fixes: `ExecutorCiPlugin.aggregate` is empty; the smoke script scans the whole server log with no filter; traps give exit 130 for INT and 143 for TERM.
- 2026-12-07 (orchestrator, unattended): Follow-ups: the CLI has no `live=true` open option. `native-release.yml` has no smoke step yet.
