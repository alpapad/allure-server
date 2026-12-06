# W13: Fallback watcher and documentation

**Depends on:** W12  
**Design:** `../incremental-runs.md`, Section 7, section 10  
**Estimate (agent time):** 10 min

## Scope

- The watcher mode as a stand-alone jar (CLI).
- An example `bitbucket-pipelines.yml` with parallel batches and a final complete step.
- README section for runs.

## Acceptance criteria

- [x] The example pipeline runs end to end against a test server. Proof: `PipelineEndToEndTest` (two parallel batches through the CLI, one with CI env defaults, a late file caught by batch-done, complete, status COMPLETED, report served). A real Bitbucket run was not possible.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-07 (orchestrator, unattended): The CLI is in `allure-server-junit` with a `Main-Class` entry. No new subproject.
- 2026-12-07 (orchestrator, unattended): `run(args, env, out, err)` has no static state, so two batches can run in one JVM.
- 2026-12-07 (orchestrator, unattended): Commands are `watch`, `sync`, `batch-done` and `complete`. Exit codes are 0, 1 and 2.
- 2026-12-07 (orchestrator, unattended): The example is `docs/examples/bitbucket-pipelines.yml`, not in the repository root.
- 2026-12-07 (orchestrator, unattended): The README has a section for runs. `CustomReportMetaPlugin` is replaced by `LogoPlugin`. The README says that uploaded ready reports write no history rows.
- 2026-12-07 (orchestrator, unattended): The AC is proven locally by one `@SpringBootTest` (`PipelineEndToEndTest`).
- 2026-12-07 (orchestrator, unattended): Deviations: exit 1 comes from `flush()` false and non-2xx calls, with no unsent-file scan; the watch hook is removed after a normal end; the README `mode` comment uses the full enum name; the after-script polls with `kill -0`; `ServerApi.send` has a max-text parameter; the README lists `allure.run.keep-files-after-complete-days`.
- 2026-12-07 (orchestrator, unattended): Review fix 1: the watch shutdown hook waits on a `CountDownLatch` and does not join the main thread; `main` does not call `System.exit` during a JVM shutdown.
- 2026-12-07 (orchestrator, unattended): Review fix 2: the example uses `complete --wait 120`; the README states the server cut of the wait.
- 2026-12-07 (orchestrator, unattended): Review fix 3: an unexpected `RuntimeException` returns 1 with `--fail-on-error`, else 0.
- 2026-12-07 (orchestrator, unattended): Review fix 4: one batch of `PipelineEndToEndTest` takes its ids from the env function.
