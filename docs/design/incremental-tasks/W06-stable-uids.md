# W06: Stable test uids

**Depends on:** W02  
**Design:** `../incremental-runs.md`, Q13  
**Estimate (agent time):** 5 min

## Scope

- A uid context that hashes the result uuid (attachments: hash of the file name), behind a flag (Q13).

## Acceptance criteria

- [x] The same result set gives the same uids in two generations.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): The flag is `allure.reports.stable-uids` (`withStableUids` in the builder). The default is off, because the golden tests compare with random upstream uids.
- 2026-12-06 (orchestrator, unattended): `StableUidContext` makes the uid from the SHA-256 hash of the key: the first 8 bytes, 16 hex characters.
- 2026-12-06 (orchestrator, unattended): Only Allure 2 results and attachments are stable. Allure 1, JUnit, xUnit and TRX results have no result uuid and keep random uids.
- 2026-12-06 (orchestrator, unattended): The attachment uid keeps Q13 (hash of the file name). A per-generation registry handles same-name files in several results directories. There is no content hash, to avoid a second read of each file.
- 2026-12-06 (orchestrator, unattended): Each attachment source is written once.
- 2026-12-06 (orchestrator, unattended): Results with the same uuid are not merged in W06. W15 does this.
