# SPDD Analysis: W06 Stable test uids

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W06-stable-uids.md`. There is no GitHub issue: issues are disabled.)

# W06: Stable test uids

**Depends on:** W02  
**Design:** `../incremental-runs.md`, Q13  
**Estimate (agent time):** 5 min

## Scope

- A uid context that hashes the result uuid (attachments: hash of the file name), behind a flag (Q13).

## Acceptance criteria

- [ ] The same result set gives the same uids in two generations.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

Task context notes (verbatim): Golden tests (GoldenReportTest, GoldenHistoryTest, GoldenZipTest) normalize random uids today; with stable uids enabled they may simplify, but the default flag value decides. Fork rule: changed Java files in allure-generator/ get a "Modified by allure-server" marker and a FORK.md entry.

Design decision used (not opened again): Q13 (Section 19), "Decided (user, 2026-12-06): hash of the result uuid (attachments: hash of the file name)". Design 4.4 item 2: "Stable uids: replace `RandomUidContext` with a uid from a hash of the result uuid (and of the attachment file name). Links in an open live page stay valid between versions. Retries keep separate uids because each retry has its own result uuid."

## Domain Concept Identification

### Existing Concepts (from codebase, checked)

- **`RandomUidContext`** (`allure-plugin-api`, `io.qameta.allure.context`): a `Context<Supplier<String>>`. The supplier takes no argument. It returns 8 random bytes as lower-case hex (up to 16 characters). Its only knowledge is the random source, so it cannot hash a key.
- **How a plugin finds it**: `Configuration.requireContext(RandomUidContext.class)`. The lookup is `getExtensions(type).stream().findFirst()`, so a subclass of `RandomUidContext` is found by the same call, if it is the first one in the extension list.
- **Where the context is registered**: `ConfigurationBuilder.empty()` (line about 204) and the deprecated `useDefault()` (line about 153) add `new RandomUidContext()`. `bundled()` is `empty()` plus the bundled plugins. The server (`AllureReportGenerator.configuration()`) and all golden tests use `ConfigurationBuilder.bundled()`.
- **Where a uid is made** (all call `context.getValue().get()`):
  - `DefaultResultsVisitor.visitAttachmentFile`: attachment `uid`. The `source` is `uid + extension`. `setName` keeps the real file name. The map is keyed by `Path`.
  - `Allure2Plugin.convert` (`dest.setUid(uidGenerator.get())`): test case uid. The input `result.getUuid()` is available in this method. This is the format of the live runs (`*-result.json`).
  - `Allure1Plugin` (`randomUid.get()`, line about 220): the Allure 1 test case has no uuid.
  - `JunitXmlPlugin`, `XunitXmlPlugin`, `TrxPlugin` (two places): no result uuid in those formats. `TrxPlugin` also uses the uid for attachments.
- **Uid users that only read it**: `HistoryPlugin` copies `result.getUid()` into each history item and builds `reportUrl` with `#testresult/<uid>`. `TestsResultsPlugin` writes `data/test-cases/<uid>.json`. `AttachmentsPlugin` copies the attachment to `data/attachments/<source>`.
- **Retries**: each retry is its own result with its own `uuid`, so its uid differs. `historyId` is not part of the uid.
- **Golden tests** (root project, `src/test/java/io/qameta/allure/golden`): `GoldenReportTest`, `GoldenHistoryTest` and `GoldenZipTest` compare the fork with upstream 2.39.0 (a real upstream run). Upstream uids are random, so `GoldenReportNormalizer` and the key mapping in `GoldenHistoryTest` replace uids by keys from the content. All build the generator with `ConfigurationBuilder.bundled()`, with no flag.
- **Server properties**: `AllureProperties` (`@ConfigurationProperties("allure")`, `@ConstructorBinding`) with nested `Reports` (`dir`, `path`, `historyLevel`). Both classes have a second, older constructor that tests still call.

### New Concepts Required

- **Keyed uid** (extension of the uid context): "give me the uid for this key". The key is the result `uuid` (test case) or the attachment file name. Random context ignores the key. Stable context hashes it.
- **Stable uid flag**: one switch that selects the stable context. It is a builder option (generator level) and a server property.

### Key Business Rules

- **Same result set, same uids**: the uid is a pure function of the key. Two generations of the same input give the same `data/test-cases/<uid>.json` names, the same attachment `source` names and the same history `uid`.
- **Different result uuid, different uid**: a retry keeps its own uid. The uid must not depend on `historyId`.
- **Default is off**: with the flag off the output is the same as today (random uids, equal to upstream after normalization). So the golden tests keep their meaning.
- **Format of the uid**: lower-case hex of a fixed length, safe in a file name and in a URL `#hash`. The attachment `source` stays `uid + extension`.

## Strategic Approach

### Solution Direction

- Add the keyed method to the context in a way that the existing plugin code keeps working: `RandomUidContext` gets a method `uid(String key)` (default: random, key ignored). A new `StableUidContext extends RandomUidContext` overrides it with a hash of the key (a null key gives a random uid). `getValue()` stays for source compatibility.
- Change the two call sites that have a key: `Allure2Plugin.convert` uses `uid(result.getUuid())` (a result with no uuid gets a random uid, as today). `DefaultResultsVisitor.visitAttachmentFile` uses `uid(file.getFileName().toString())`. The other readers (Allure 1, JUnit, xUnit, TRX) keep random uids in W06.
- `ConfigurationBuilder` gets `withStableUids(boolean)`. At `build()` it puts the right context first and removes the other one, so only one uid context exists in the extension list.
- The server reads the flag from a new property and calls `withStableUids(...)` in `AllureReportGenerator.configuration()`.
- Add a test that generates one result set twice with the flag on and compares the uids and the file names. Add a test of the context (hash is stable, differs by key, length and charset).

### Key Design Decisions

- **Hash function**: SHA-256 of the UTF-8 bytes of the key, take the first 8 bytes, write as lower-case hex (16 characters, the same shape as the random uid). The task has no need for a secret, so a plain hash is enough. 64 bits: a collision is very unlikely for the size of one report (below 10^6 results). The `MessageDigest` SHA-256 is in the JDK and needs no native-image reflection → recommended. Alternative: a UUID name-based v3 (MD5) or a v5 type, or the full 32 bytes. Rejected: longer names with no gain, and MD5 is a bad signal in reviews. (orchestrator, unattended: SHA-256, first 8 bytes, hex, because it keeps the same shape as today and is native-safe.)
- **Flag name and default**: generator: `ConfigurationBuilder.withStableUids(boolean)`, default `false`. Server property: `allure.reports.stable-uids` (nested in `AllureProperties.Reports`), default `false` in W06. The Q13 decision says "behind a flag"; it does not give the name or the default, and the task context says the default decides what happens to the golden tests. A default of `false` keeps all existing behavior and the golden equality with upstream. The later live tasks (W09, W15) switch it on where they need it. (orchestrator, unattended: name `allure.reports.stable-uids`, default off, reason: no behavior change for existing reports and the golden tests stay valid.)
- **Which readers**: only Allure 2 results (uuid) and attachments (file name) are stable. Allure 1, JUnit, xUnit and TRX results have no result uuid. Q13 names only the uuid and the file name, and the live runs send Allure 2 JSON. These readers keep random uids and the limit goes into `FORK.md`. (orchestrator, unattended: out of scope for Q13; a later task can add a key such as file name plus test name.)
- **Attachment collision**: two different paths with the same file name (two results folders) would get the same uid and the same `source`. Then `data/attachments/<source>` is written twice (the zip output throws on a duplicate in tests, and keeps the first in the server). Attachment names written by Allure clients are `<uuid>-attachment.<ext>`, so a collision needs the same attachment in two results folders, which is the same file in practice. Proposal for the implementation: `DefaultResultsVisitor` keeps a set of used uids; on a collision for a different path it hashes `name + "\0" + n` with the next free `n`. The result is deterministic for a fixed processing order only. Alternative: ignore the collision. Recommended: handle it, with a unit test, because a silent overwrite of an attachment is a data error. (orchestrator, unattended.)
- **Where the hash code lives**: in `allure-plugin-api` next to `RandomUidContext` (the plugin jar API keeps the same package). The change to `RandomUidContext` is a fork edit: add the "Modified by allure-server" line. Files in `allure-plugin-api` are part of the fork, so the same rule applies (to be checked: `FORK.md` says "Each changed Java file").

### Alternatives Considered

- **A new `Context<Function<String,String>>` and a change of all plugins**: cleaner type, but it edits every reader and breaks `requireContext(RandomUidContext.class)` in the plugin sources. Rejected: more changes for the same result.
- **A hash of the full result JSON**: gives a different uid when a result changes, which breaks the goal that links stay valid between versions. Rejected by Q13.
- **Post-process the uids after generation**: rewrite the files. Rejected: slow and fragile.

## Risk & Gap Analysis

### Requirement Ambiguities

- The task says "a uid context" and "behind a flag" but gives no name and no default. Settled above (builder method, property `allure.reports.stable-uids`, default off).
- The task does not say whether the flag is global or per report. It is global (one server property), as a generation does not need a per-report choice.
- The task covers only Allure 2 results and attachments in practice (see the decision above).

### Edge Cases

- **Result without `uuid`**: the key is null → random uid. The report is still valid, but not stable. Allure clients always write a uuid.
- **Same `uuid` twice in the same set** (a result file copied): two test cases with the same uid. `GoldenReportNormalizer` already reports two test cases with the same uid as a problem. The implementation must say what happens: proposal, document it in `FORK.md`; same uuid means the same test result.
- **Same attachment file name in two results folders**: see the collision decision.
- **Container files** (`*-container.json`): they have their own name from the uuid. They are not changed.
- **History**: the history item holds `uid` and `reportUrl` (`#testresult/<uid>`). With stable uids, the same result uuid in two reports gives the same uid in both, but each `reportUrl` has its own report path, so the link stays correct. The `GoldenHistoryTest` mapping (uid to `<set>:<history id>`) still works, as it only maps whatever uid it finds. No history code changes.
- **Retries in one result set**: different uuid → different uid. Correct.
- **Parallel streams**: `Allure2Plugin` and the attachment visitor run in parallel streams. The hash is pure and thread-safe. The collision set in `DefaultResultsVisitor` must be concurrent, and a different order of processing can change which file gets the suffix.

### Technical Risks

- **Golden tests**: they use the default (off), so they are not changed. Risk: a new default of `true` would break the upstream comparison. Mitigation: default off. The task context says they "may simplify" with the flag on, but the upstream side stays random, so the normalizer is still needed. No simplification in W06.
- **Two uid contexts in the list**: if the builder keeps `RandomUidContext` and adds the stable one, `findFirst` returns the random one. Mitigation: the builder removes the other one at `build()`, and a test checks the generated uids.
- **`useDefault()`** (deprecated) also adds `RandomUidContext`. It must go through the same selection at `build()`.
- **Native image (W16)**: `MessageDigest.getInstance("SHA-256")` is supported by the native image without extra metadata. No reflection is added.
- **Server constructor compatibility**: `AllureProperties` and `Reports` have constructors that tests call. Add the new field with an extra constructor and keep the old ones, to avoid a change in many tests.
- **FORK.md**: the change must be written in the `Our changes` table (`RandomUidContext`, `StableUidContext`, `ConfigurationBuilder`, `Allure2Plugin`, `DefaultResultsVisitor`).

### Tasks for the implementation (not open questions)

- Choose the exact hash helper location and the `n` suffix rule for collisions (proposal above).
- Add `allure.reports.stable-uids` to the default configuration file with the value `false`, and to the documentation of properties if a list exists.
- Tests: context unit test (stable, key-dependent, hex length 16); generator test with the flag on, two generations of one result set (the golden results), compare the names and the content of `data/test-cases`, `data/attachments` and `history` after both runs; test with the flag off (two generations differ in uids, as today); retry test (two results, same `historyId`, different uids).
- Run `./gradlew build` with the Java installation path from the task context.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | The same result set gives the same uids in two generations | Yes | Covered for Allure 2 results and attachments. The other readers (Allure 1, JUnit, xUnit, TRX) stay random, with a note in `FORK.md`. The test runs with the flag on. |
| Scope | Uid context that hashes the result uuid (attachments: file name), behind a flag | Yes | Flag: `ConfigurationBuilder.withStableUids` and `allure.reports.stable-uids`, default off. |
| Checks | `./gradlew build` passes, no native build | Yes | Golden tests are not changed because the default is off. |

## Open questions

None. Each point that was not settled is recorded above with the choice "(orchestrator, unattended)".
