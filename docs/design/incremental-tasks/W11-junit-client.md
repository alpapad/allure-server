# W11: allure-server-junit client jar (D4)

**Depends on:** W07  
**Design:** `../incremental-runs.md`, Section 7 (D4)  
**Estimate (agent time):** 15-20 min

## Scope

- A jar that hooks into Allure's own lifecycle listeners (`afterTestWrite`, `afterContainerWrite`); a JUnit LauncherSessionListener starts too late (design section 7).
- A composite writer: the normal allure-results files stay; each file is also pushed through an async queue (batching, retry with backoff, bounded memory, spill to disk, streaming for big attachments).
- State files for each JVM, so several forks of one batch push into the same run.
- Never blocks or fails a test; flush on close.

## Acceptance criteria

- [x] Tests never fail when the server is down. (Proof: `ServerDownTest`.)
- [x] All result files arrive at the server when it is up. (Proof: `StubServerTest` and `RunClientIntegrationTest` with the real server.)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): `release 11` is set on `compileJava` only, because JUnit 6 needs Java 17 to compile the tests.
- 2026-12-06 (orchestrator, unattended): the root build has `testImplementation project(':allure-server-junit')` in `gradle/dependencies.gradle`.
- 2026-12-06 (orchestrator, unattended): the jar tests use `new AllureLifecycle(writer)` with the listeners from SPI on the class path, and the package-private `Uploader.replaceShared`.
- 2026-12-06 (orchestrator, unattended): `UploaderConfig` has a public builder.
- 2026-12-06 (orchestrator, unattended): a 400 or 413 answer skips the whole zip batch.
- 2026-12-06 (orchestrator, unattended): the path property is split on `/` or `,`.
- 2026-12-06 (orchestrator, unattended): `flush` returns false at once when the circuit is open or the client is stopped.
- 2026-12-06 (orchestrator, unattended): the client does not check `externalId` or `path`.
- 2026-12-06 (orchestrator, unattended): review finding 1 partly accepted: no rescan in the jar; one WARN when the queue is full; the W12 sync recovers the unsent files.
- 2026-12-06 (orchestrator, unattended): review finding 2 accepted (names in flight are not queued again).
- 2026-12-06 (orchestrator, unattended): review finding 3 (a big attachment can arrive after its result) is not changed. The gap in the live render is short.
- 2026-12-06 (orchestrator, unattended): review finding 4 accepted: the flush at close is limited to 10 s when the uploader never connected.
- 2026-12-06 (orchestrator, unattended): `allure-model` 2.33.0 stays on the root test class path; `allure-java-commons` 2.35.5 is `compileOnly` in the jar.
