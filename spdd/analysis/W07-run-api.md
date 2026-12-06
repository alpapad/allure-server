# SPDD Analysis: W07 Run API core (D7, D10)

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W07-run-api.md`. There is no GitHub issue: issues are disabled.)

# W07: Run API core (D7, D10)

**Depends on:** W00, W05  
**Design:** `../incremental-runs.md`, Section 10, 11, 13, 15, Q1, Q3, Q19  
**Estimate (agent time):** 20-30 min

## Scope

- Entity and table `app_run` (a Flyway migration after the baseline), status enum, unique (path, externalId) (no `attempt`: [P], pending Q19), optimistic locking.
- `POST /api/run` open or join (201 new, 200 join); `GET /api/run/{id}`, `GET /api/run?path=&externalId=&status=`.
- `PUT /api/run/{id}/files/{name}` (streamed) and `POST /api/run/{id}/files` (multipart or small zip); same name replaces.
- Results stored as zip segments and a manifest; last write wins for a name.
- Limits (409 run ABORTED or EXPIRED, 413 too large, 507 disk full), path traversal and zip-slip checks.
- Only an API token (`X-API-Token`, USER or ADMIN) is accepted for every run call, whatever `requireApiAuth` says; session, Basic auth and guests get 401 (Decided (user, 2026-12-06), Q3).
- `POST .../abort`.

## Out of scope

- Re-open of a COMPLETED run (W08). In this task a COMPLETED run does not exist yet.

## Acceptance criteria

- [ ] The status codes of section 10.2.
- [ ] Concurrency test: parallel open/join and pushes from several clients give one run and all files.
- [ ] A run call with a session login or Basic auth gets 401, also when `requireApiAuth` is false.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Domain Concept Identification

### Existing Concepts (from codebase)

- **Report path** (`model/ReportSpec`): up to 32 segments, joined with `/` by `ReportSpec.toPath`. A run uses the same joined string as its `path`. The `@NotEmpty`, `@Size(max = 32)` and non-blank-segment rules are the pattern to copy for the run request.
- **Report store** (`service/ReportStore`, `ZipReportOutput` in `allure-generator`): the one place that knows report zips. `ZipReportOutput` writes `<target>.tmp`, forces it to disk, then moves it with an atomic move. It checks each entry name with `ReportOutput.checkName`. It cannot replace an entry (`DuplicatePolicy` is `THROW` or `KEEP_FIRST`). A run segment is the same kind of file, so the writer is reused. The report store itself is not reused: it knows only `<uuid>.zip` in the reports folder.
- **Stale sweep** (`ReportStore.sweepStale`, W05): matches only `<uuid>.zip.tmp`, `<uuid>` and `<uuid>_tmp` in the reports folder. It does not look in a runs folder. W07 needs its own sweep for `*.zip.tmp` in the runs folder (see D-10).
- **API token filter** (`security/ApiTokenAuthenticationFilter`): header `X-API-Token`. A missing header passes through. A bad token gives 401 at once. A good token sets a `UsernamePasswordAuthenticationToken` with one authority `ROLE_<role>`. This is the same class that Basic auth and the session login produce, so today the code cannot tell the sources apart.
- **Security chain** (`security/SecurityConfiguration`): `/api/**` goes through `apiAuthorizationManager`, which is open when the runtime flag `requireApiAuth` is false (guest fallback) and refuses `ROLE_GUEST` when it is true. CSRF is off for `/api/**`. The token filter is added before `UsernamePasswordAuthenticationFilter`. There is a legacy branch (`basic.auth.enable`) with its own `/api/**` rule. A denied authenticated request gets 403 from the access-denied handler, and an anonymous one gets 401 from the Basic entry point.
- **Roles** (`entity/UserRole`): `GUEST`, `USER`, `ADMIN`.
- **Controllers and errors** (`controller/AllureReportController`, `AllureResultController`, `GlobalExceptionHandler`): REST controllers with `@Validated`, OpenAPI `@Operation`, and `ResponseStatusException`. The handler is `@RestControllerAdvice(basePackageClasses = {the two controllers})`, so it covers the whole package `ru.iopump.qa.allure.controller`. It answers `ProblemDetail` (RFC 7807) for 400, 413 (`MaxUploadSizeExceededException`, `ResponseStatusException`) and 5xx. There is no code for 507 or for a full disk.
- **Upload limits** (`AllureProperties.Upload`, `ResultService.checkAndUnzipTo`): cumulative uncompressed bytes (4 GiB) and entry count (100,000) while it reads a zip stream. The method extracts to a folder and is private, so only its limits and its logic are reused, not the call.
- **Multipart limits** (`application.yaml`): `max-file-size` and `max-request-size` are 100 MB. The multipart temp location is not set (it is the JVM temp folder).
- **JPA and Flyway** (W00, W03): `ddl-auto: validate`, H2 in PostgreSQL mode with `DATABASE_TO_LOWER=TRUE`, migrations `V<YYYYMMDD>_<HHmm>__<name>.sql` in `src/main/resources/db/migration` (latest `V20261206_1740__history.sql`). Entities use unquoted lower-case names, `UUID` keys and `Instant` for `timestamp(6) with time zone`. `SystemSettingsEntity` is the only entity with `@Version`. Repositories use `@Modifying` queries (`TestHistoryRepository`).
- **Race pattern** (`config/UserSeeder`): save, catch `DataIntegrityViolationException`, use the row that the winner wrote. This is the pattern for open/join.
- **Scheduling** (`CleanUpServiceConfiguration`): `@EnableScheduling` exists. W07 needs no job (the idle timeout and retention are W08).

### New Concepts Required

- **Run** (`app_run`): one CI build of one report path. It owns a status, counters, executor info, and a set of result files. It exists before its report. Identity is `(path, externalId)`.
- **Run status**: `OPEN, COMPLETING, COMPLETED, FAILED, ABORTED, EXPIRED` (design section 13). The enum is complete now. In W07 only OPEN (new), ABORTED (abort) and, by design, EXPIRED (no code makes it yet) can occur.
- **Run file store** (`RunFileStore`): the files of a run, as zip segments plus a manifest in memory (D10). Last write wins by name. It is behind an interface so tests can use a plain folder.
- **Segment**: one zip written by one push. **Manifest**: name -> (segment, size, CRC). **Compaction**: merge the newest entry of each name into one `base-<seq>.zip`.
- **Run API guard**: the rule "token only" for `/api/run/**` (Q3).
- **Run limits and settings** (`allure.run.*`): file, run and global limits, the runs folder.

### Key Business Rules

- Open/join is idempotent. The first batch creates the run, the others get the same `runId`. The first `expectedBatches` and `executorInfo` win; a different later value gives a warning. Open/join never re-opens a run (section 10.1).
- A file name is `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`. A zip entry follows the same pattern after one optional top-level `allure-results/` is stripped. Any other folder, absolute path or `..` rejects the entry (zip-slip). `ci-executor.json` and `executor.json` are not accepted (section 11.3).
- The same name replaces the earlier file, last write wins; a retry is safe.
- A push to ABORTED or EXPIRED gives 409. Counters change only through atomic SQL.
- Every `/api/run/**` call, also `GET`, needs a token of a USER or ADMIN. Session, Basic and guest give 401 (Q3).
- Limits: per file, per run (413), open runs (429), disk (507) (section 15).

## Strategic Approach

### Solution Direction

- One new vertical slice in the existing package layout: `entity/RunEntity` + `repo/RunRepository`, a `RunService` (open/join, status, push, abort, limits), a `RunFileStore` (interface) with a zip-segment implementation, a `RunController`, a `RunProperties` binding (`allure.run.*`), and a Flyway migration that creates `app_run`.
- Data flow of a push: controller (auth already checked) -> service checks the run and the status -> the request body goes to a temp file or a temp folder on the data disk, with the size counted while it streams -> one segment is written with `ZipReportOutput` (tmp, fsync, atomic move) -> an atomic SQL update raises the counters under the limits -> only then the manifest is updated. If the counter update refuses, the segment is deleted again.
- Security: a new filter/matcher pair for `/api/run/**`, placed before the `/api/**` rule, accepts only an authentication that the token filter made. See D-1.
- Errors: `ResponseStatusException` through the existing `GlobalExceptionHandler`. No second advice class.

### Key Design Decisions

- **D-1 Token-only guard (Q3).** The token filter makes the same `Authentication` class as Basic and the session login, so a class check is not enough. Proposal: the filter makes a small subclass (`ApiTokenAuthentication`) of `UsernamePasswordAuthenticationToken`; a new `RunApiAuthFilter` (after the token filter, only for `/api/run/**`) answers 401 with `WWW-Authenticate: X-API-Token realm="api"` unless the authentication is an `ApiTokenAuthentication` with `ROLE_USER` or `ROLE_ADMIN`. A matcher `/api/run/**` -> `authenticated()` stays before `/api/**` as a second layer, in both the normal and the legacy branch. Why a filter and not only an `AuthorizationManager`: a denial of an authenticated Basic or session principal gives 403, but Q3 and the acceptance criteria say 401. Existing subclass users (`ForcePasswordChangeFilter`, `CurrentUserProvider`) read the name and authorities only, so the subclass does not change them. Alternative: a request attribute set by the token filter. Rejected: an attribute is easy to forget and is not part of the security context. (orchestrator, unattended: recommended option chosen.)
- **D-2 Open/join.** Insert is the fast path; the unique `(path, external_id)` constraint is the guard. On `DataIntegrityViolationException` the service reads the row. The read must run in a new transaction (a failed statement can abort the transaction on PostgreSQL), so the method is not `@Transactional` as a whole. 201 when this call made the row, 200 otherwise. The `max-open-runs` check (429) applies to a new run only, and an existing run is always returned.
- **D-3 Status and counters (section 13).** Counters use `@Modifying` native `UPDATE ... SET x = x + :n ... WHERE id = :id AND status IN ('OPEN','COMPLETING') AND file_count + :f <= :maxFiles AND byte_count + :b <= :maxBytes`. 0 rows: read the run, then 404, 409 or 413. `@Version` stays on the entity (the task asks for optimistic locking) but atomic updates do not raise it. Status changes use a compare-and-set update. In W07 a push to a status other than OPEN, COMPLETING gets 409 for ABORTED and EXPIRED. COMPLETED and FAILED cannot occur; code that sees them throws one clear "not supported before W08" error, in one place (`RunService.ensureAcceptsFiles`) that W08 changes into the re-open.
- **D-4 What the counters mean.** `file_count` = number of distinct names (new names only, from the manifest). `result_count` = distinct names that end in `-result.json`. `byte_count` = bytes written to segments (the disk use, including replaced files until the next compaction; a compaction sets it to the new sum). Replacements do not raise `file_count`.
- **D-5 Segments (section 11.2) and `ZipReportOutput` reuse.** Each push is one segment file `runs/<runId>/segments/<seq>-<batch>.zip`. `ZipReportOutput` gives tmp + fsync + atomic move + name check at no new cost. Its duplicate policy is `KEEP_FIRST`, so the request code first reduces the push to one entry per name (the last one wins inside one request). Entries of an extension in its STORED list are STORED, the others are DEFLATED: fine for segments. A raw `PUT` body is first streamed to a temp file in `allure/tmp/` (byte count checked, 413 on the limit) and then put into the segment. One extra copy is the price for correct size checks and atomicity.
- **D-6 Manifest and seq.** In memory, per run, loaded when the run is first used after a start (the central directories of the segments, cheap) and not for all runs at start. `seq` is an atomic per-run counter that starts at the highest number in the file names. The manifest changes only after the counter update succeeded. Last write wins by `seq`.
- **D-7 Per-run locking (single instance, Q12).** A per-run `ReadWriteLock` in memory: pushes take the read lock (they run in parallel), abort and compaction take the write lock. This stops a push from writing into a folder that an abort deletes. The map of locks is bounded by the open runs.
- **D-8 Compaction.** Threshold `allure.run.compact-after-segments` (default 256). It runs on a small shared single-thread executor under the run write lock, not on the push thread, and never fails a push. W08 and W09 call the same method at complete and before a render. Fallback if the size of the task is a problem: move compaction to W08 (it is needed there at complete anyway) and keep W07 without it. Proposal: implement it in W07, because the inode limit of D10 is the reason for segments.
- **D-9 Disk full (507).** Two layers: (a) before a write, `Files.getFileStore(runsDir).getUsableSpace()` must be above `allure.run.min-free-bytes` (default 1 GiB) plus the declared `Content-Length`; (b) an `IOException` whose message holds "No space left" (or a `FileSystemException` with that reason) while writing is mapped to 507 and the partial segment and temp files are deleted. `HttpStatus.INSUFFICIENT_STORAGE` exists. The global `max-total-bytes` of `allure/runs` is checked from the sum of `byte_count` of the open runs (one SQL `sum`), not by walking the folder. The disk-full test uses a small fake limit (the min-free property), because a real full disk is not testable.
- **D-10 Temp files and sweep.** `allure/tmp/` is the temp folder for request bodies. The directory of multipart temp files is set with `spring.servlet.multipart.location` to the same data disk (task for the implementation: check that Spring creates the folder, else create it at start). A start-up sweep deletes every `*.zip.tmp` under the runs folder and everything in `allure/tmp/`: at start nothing writes (single instance), so no age rule is needed. This differs from `ReportStore.sweepStale`, which uses a one-day age and a uuid name; the runs sweep is a separate method of the run file store and logs each deletion with its full path.
- **D-11 Multipart and zip push.** `POST /api/run/{id}/files` takes parts `file` (many) and one part `archive` (zip). The `archive` zip is read as a stream with the cumulative limits of `AllureProperties.Upload` (bytes and entries, 413). A rejected entry is not an error of the request: it goes to `rejected` in the response and the other entries are stored (section 10.3). A name rejected in `PUT` is 400. If nothing at all is accepted and something was rejected, the status is 400. Directory entries are skipped without a message. A zip that is not a zip is 400.
- **D-12 Request size.** The raw `PUT` is not limited by the multipart settings, so `max-file-bytes` is checked on `Content-Length` first (early 413) and again on the counted stream. The multipart request limit stays 100 MB as today (a client sends more with several calls or the raw `PUT`).
- **D-13 Batch id.** `batch` in the open/join body and the header `X-Allure-Batch` are validated with `[A-Za-z0-9_-]{1,64}` (400 on an error) and used in the segment file name. The table `app_run_batch` and the counters per batch are W08 (batch done). W07 creates only `app_run`. (orchestrator, unattended: the task scope lists only `app_run`; the batch table is needed first by `batches/{b}/done`.) Open/join stores `expectedBatches` and returns `doneBatches = 0`.
- **D-14 Q19 (orchestrator, unattended).** Q19 is still open in the design. Recommended option chosen: the run identity is `(path, externalId)` with no `attempt`, and there is no `idleTimeoutMinutes` field in the request or the table (the idle timeout is the server setting `allure.run.idle-timeout-minutes`, W08). Reason: Q1 re-opens the same run, so nothing makes a second attempt; and the task text already says "no `attempt`". An unknown field in the body is ignored (the Jackson default of this project), so an old client that sends `idleTimeoutMinutes` still works.
- **D-15 Response fields that later tasks fill.** `liveUrl`, `liveVersion`, `liveRenderedAt`, `reportUuid`, `reportUrl`, `reportCount`, `latestUrl` are in the response of W07 with their start values (`liveVersion` 0, the others null or 0), so the contract does not change in W08/W09. `liveUrl` and `latestUrl` are built from the stored `base_url` (same rule as section 2.8). `live` in the request sets `live_enabled`.
- **D-16 Properties.** `allure.run.*` is a new `@ConfigurationProperties` class `RunProperties` (not a new part of the constructor of `AllureProperties`, which has several constructors for old callers). Names: `dir` (`allure/runs/`), `tmp-dir` (`allure/tmp/`), `max-file-bytes` (100 MB), `max-files` (500,000), `max-bytes` (20 GiB), `max-open-runs` (20), `max-total-bytes`, `min-free-bytes` (1 GiB, a proposal), `compact-after-segments` (256). The runs folder is outside `allure.reports.dir`, so it does not need a security matcher unless `allure.runs.dir` is changed to a served path (it is not served at all in W07). The yaml uses the `allure.run` prefix (the design sets `allure.runs.dir` in 11.1 and `allure.run.*` elsewhere: the implementation uses `allure.run.dir`, one prefix). (orchestrator, unattended: one prefix is less error-prone; the canvas notes it.)
- **D-17 Abort.** `POST .../abort`: compare-and-set OPEN (or COMPLETING/FAILED when they exist) to ABORTED under the run write lock, then delete the run folder and the manifest. A second abort on ABORTED returns 200 (idempotent). 409 on COMPLETED (cannot occur in W07, coded for W08). Counters stay as they are.
- **D-18 List and lookup.** `GET /api/run?path=&externalId=&status=` returns a list, newest first, with a hard cap (proposal 200). `status` is validated against the enum (400 on an unknown value). A path with `/` in the query is normal text. The response of one run and the entries of the list use one DTO.
- **D-19 `created_by`.** The principal name from the token authentication (`SecurityContextHolder`), as in `CurrentUserProvider`.
- **D-20 Native image.** The new entity, the new properties class and the DTOs are the same kinds that W03 added. The canvas follows what W03 did for the hints. The native check is W16, not here.

### Alternatives Considered

- **Plain files in a run folder:** about 40,000 inodes for a big run. Rejected by D10.
- **One append-only journal file per run:** own format and recovery code. Rejected by D10.
- **A Spring `AuthorizationManager` only for the token rule:** it gives 403 for a Basic or session user, which breaks the 401 rule. Rejected (D-1).
- **Spring Security `@Order`-ed second `SecurityFilterChain` for `/api/run/**`:** a clean split, but it copies the CSRF, header and filter set-up and the legacy branch. Rejected: a filter and a matcher in the existing chain is smaller.
- **Row lock (`SELECT ... FOR UPDATE`) for the counters:** serializes parallel batches. Rejected by the design: atomic `UPDATE`.
- **Write the raw `PUT` body straight into the zip entry without a temp file:** needs the size and the CRC before the header, or a data descriptor, and `ZipReportOutput` has no stream API. Rejected for now: a temp file is simple and safe; revisit only if a measurement shows a problem.

## Risk & Gap Analysis

### Requirement Ambiguities

- **Section 10.2 lists 429 for open/join and 403, but the task text lists only 409, 413, 507.** Resolved (assumption, source: design 10.2 and 15): implement 400, 401, 404, 409, 413, 429, 507. 403 is not produced by the guard (D-1 gives 401); a USER or ADMIN is always allowed.
- **Which statuses accept a push in W07.** Resolved (assumption, source: the task "a COMPLETED run does not exist yet"): only OPEN. See D-3.
- **`max-total-bytes` default.** Not in the design. Proposal for the implementation: 0 = no limit, set by the operator. The free-space check (D-9) is the default protection.
- **The 100 MB multipart request limit and "small zip".** Resolved (assumption, source: `application.yaml:7-8`, design 15): the multipart route keeps the existing limit. Big pushes use the raw `PUT` or several calls.
- **`allure.runs.dir` vs `allure.run.dir`.** The design uses both spellings. Resolved in D-16.
- **Entity timestamps and `updated_at`.** Resolved: `Instant` fields, set by the service. Hibernate is `validate`, so the migration and the entity must match exactly (the same care as in W03).

### Edge Cases

- **Two pushes with the same name at the same time.** Both are accepted; the one with the higher `seq` wins. `seq` is taken before the write, so the order of the final manifest update must follow `seq`, not the finish time (a manifest entry replaces an older one only if its `seq` is higher).
- **Abort during a push.** The write lock makes abort wait for running pushes. A push that starts after the abort sees ABORTED and gets 409. A push that passed the status check before abort but takes the read lock after it must check the status again inside the lock.
- **Crash between the segment move and the counter update.** The segment exists but the counters do not count it. At the next use the manifest is rebuilt from the segments, so the files are not lost; the counters can be low. Proposal: rebuild the counters from the manifest when the manifest is loaded after a start (cheap, once per run).
- **Counter refused after the segment was written.** The segment is deleted at once (D-5). If the delete fails, the next sweep or the compaction removes it; the manifest was not changed, so it is not visible.
- **A client sends `PUT` with `Transfer-Encoding: chunked` and no `Content-Length`.** The early check is skipped; the counted stream still gives 413.
- **A name with percent-encoding in the URL (`%2e%2e`, `%2F`, `%00`).** Spring decodes the path variable; the name pattern rejects every such name with 400. `%2F` is refused by the Tomcat defaults (400) before the controller. The tests assert 4xx, as in W05 C-16.
- **Names that differ only in case.** On a case-insensitive file system two names do not clash because names are keys inside zips, not file names. No problem.
- **A zip with many entries of the same name.** The last one wins inside the request (D-5).
- **A `GET` with a session login on `/api/run`.** 401 (Q3), also with `requireApiAuth` false. A request with a bad token already gets 401 from the token filter.
- **Token of a blocked or deleted user.** `ApiTokenService.authenticate` decides (existing behavior); the guard adds only the role check.
- **A temp password user with a valid token.** The token is exempt from `ApiTempPasswordGuardFilter` by design (existing behavior).
- **`path` with 33 segments, a blank segment, or a very long joined string.** 400. The joined `path` must fit `varchar(255)` and `external_id` must fit `varchar(128)`: 400 on a longer value (not a 500 from the database).
- **A run for the same `(path, externalId)` after abort.** The row stays ABORTED, so open/join returns 409 (section 10.2), not a new run. A new run needs a new `externalId` (or the row is deleted by retention, W08).

### Technical Risks

- **Security regression.** A wrong order of matchers can open `/api/run/**` to Basic or session. Mitigation: tests with a token, with Basic, with a session login (`@WithMockUser` and a real form login), and with no credentials, each with `requireApiAuth` true and false, in the normal and the legacy mode. Both layers of D-1 are tested alone.
- **H2 and PostgreSQL differences** for `UPDATE ... WHERE a + :n <= :max` and for the unique violation type. Mitigation: keep the SQL simple; `ON CONFLICT` is not needed (the unique constraint plus the catch is used). A Testcontainers PostgreSQL test is not required here (W00 decided how the project tests PostgreSQL); the SQL is the standard subset.
- **Memory of the manifest.** 500,000 names x about 100 bytes = about 50 MB for the largest run, and up to 20 open runs. Mitigation: open-run limit; manifest entries hold a segment number (int), not a path string; the manifest of a terminal run is dropped.
- **Many small pushes.** One segment per push; the 256-segment compaction bounds the inodes. A client that pushes one file per call with 40,000 files makes compaction run often. Mitigation: the compaction runs off the request thread; the Gradle client batches (W11/W12).
- **Temp copy of the raw body doubles the write.** Accepted (D-5). Disk use peak = one body per running push; `min-free-bytes` covers it.
- **Parallel test for concurrency.** The H2 file or memory database with a connection pool: the parallel open test needs a pool of at least the thread count. Use a latch to start the threads together and a fixed number (8 threads, several runs of the loop) to keep the test stable.
- **Hibernate `validate`.** A mismatch (for example `timestamp` vs `timestamp with time zone`, or an `int` vs `bigint`) stops the start. Mitigation: copy the column types of W03's migration and entity.
- **Time of the `./gradlew build`.** More integration tests with `@SpringBootTest` raise the build time. Prefer a `@SpringBootTest` with a random port or `MockMvc` once, and unit tests for the file store and the zip rules.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | The status codes of section 10.2 | Yes | Rows for open, get, list, push (PUT and POST), abort. Rows for batch done, complete and the live URLs are W08/W09. 403 is not produced (D-1). 429 and 507 need fake limits in the tests. |
| 2 | Concurrency test: parallel open/join and pushes from several clients give one run and all files | Yes | Parallel open/join with the same key gives one row (one 201, the rest 200) and one `runId`. Parallel pushes of distinct names give all names in the manifest, equal `file_count`, and a readable zip for each segment. Also check the replace case (same name from two clients: one entry, the higher `seq`). |
| 3 | A run call with a session login or Basic auth gets 401, also when `requireApiAuth` is false | Yes | D-1. The test covers `GET`, `POST`, `PUT`, abort; session, Basic, guest, no credentials; `requireApiAuth` true and false. A token of a USER and of an ADMIN is accepted. A token of a GUEST user (if one can exist) is refused. |

Other checks from the task: `./gradlew build` passes (JVM, all tests); no native build.

## Assumptions (with source)

- A1. Run API classes live in the existing packages (`controller`, `service`, `entity`, `repo`, `properties`, `security`). Source: the layout of W03 to W06.
- A2. The migration file name comes from `date -u +V%Y%m%d_%H%M` at the time of writing and must be later than `V20261206_1740`. Source: `db/migration/README.md`, task context.
- A3. The error body is `ProblemDetail` through `GlobalExceptionHandler`. Source: the code of that class.
- A4. Single instance, so in-memory locks and manifests are valid. Source: Q12.
- A5. No existing endpoint changes (`/api/result`, `/api/report`). Source: section 10.4.
- A6. Gradle runs with the `-Porg.gradle.java.installations.paths=...` option from the task context.

## Open questions

None. Every point that was not settled was decided with the recommended option and marked "(orchestrator, unattended)" above (D-1, D-13, D-14, D-16).
