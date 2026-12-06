# W07: Run API core (D7, D10)

## Requirements

Let a CI build open or join one "run" for one report path, push its result files into the run in many calls from many clients, and read or abort the run, so that later tasks can render live reports and one final report from the stored files. Only a holder of an API token (USER or ADMIN) can use this API.

Boundary: W07 stores runs and files. It does not render, complete, expire, re-open, count batches or serve live pages (W08, W09). A COMPLETED or FAILED run does not exist yet. No native build in this task.

### Decisions of this canvas

All decisions of the analysis (`spdd/analysis/W07-run-api.md`, D-1 to D-20) stay, except the change in C-1. Each decision below is "(orchestrator, unattended)".

- **C-1 No compaction in W07 (change of D-8).** Segments and the manifest stay. The manifest resolves a name by the highest `seq` (last write wins) on every read. There is no compaction code, no `compact-after-segments` property and no executor. W08 adds compaction (at complete, and before a render) under the per-run write lock, and the property with it. The per-run `ReadWriteLock` stays in W07: pushes take the read lock, abort takes the write lock. `RunFileStore` has no `compact` method in W07; W08 adds it.
- **C-2 Stop-gap for the inode growth.** Without compaction the number of segments of a run only grows. A new property `allure.run.max-segments` (default 20000) limits the segments of one run. A push over the limit gets 413 with the detail "too many pushes for this run; send more files in each call". W08 removes the limit when compaction exists. The number is read from the in-memory manifest (`segmentCount()`), not from the database.
- **C-3 Migration columns.** The migration `V20261206_1852__run.sql` creates the full `app_run` table of design section 13 (all columns, also those that W08 and W09 use), so no later task alters it. The entity maps all of them. W07 writes only the columns it needs; the others keep their defaults (`done_batches` 0, `live_version` 0, `report_count` 0, the rest null). `app_run_batch` is W08.
- **C-4 Column names (checked against H2).** `path`, `status`, `version`, `error` are not reserved words in H2 2.x or PostgreSQL (W03 uses `path`, W00 uses `version`). The words to avoid: `value`, `unknown`, `user`, `key`, `year`, `month`, `day`, `hour`. Not used. The boolean column is `live_enabled` (not `live`). Names: unquoted, lower-case.
- **C-5 Security chain (checked in `SecurityConfiguration`).** There is one `SecurityFilterChain`. `apiTokenFilter` is added with `addFilterBefore(.., UsernamePasswordAuthenticationFilter.class)`. The `/api/**` rule is `.authenticated()` in the legacy branch (`basic.auth.enable`) and `.access(apiAuthorizationManager)` in the normal branch; rules are first-match-wins. W07 adds (1) a `RunApiGuardFilter`, placed with `addFilterAfter(.., ApiTokenAuthenticationFilter.class)`, and (2) the matcher `.requestMatchers("/api/run/**").authenticated()` immediately before the `/api/**` matcher in BOTH branches. At the time of the guard the Basic filter has not run yet and a session context may exist. So the guard needs no Basic-specific code: it accepts only an `ApiTokenAuthentication`. Anything else gets 401. CSRF is already off for `/api/**`. `RunApiGuardFilter` is created with `new` in the chain and is NOT a `@Component` (a `@Component` filter would also be registered as a servlet filter outside the chain). Task for the implementation: check how the existing `@Component` `ApiTokenAuthenticationFilter` is kept out of the servlet container (a `FilterRegistrationBean` with `setEnabled(false)` is imported in `SecurityConfiguration`) and keep that as it is.
- **C-6 Spring Boot 4.2.0 (`build.gradle`: plugin `4.2.0`).** `spring.servlet.multipart.*` properties are unchanged (the repository already uses `max-file-size` and `max-request-size`). Servlet 6.1 (Tomcat 11): `Part#getInputStream` and `HttpServletRequest#getInputStream` are used as streams. `MultipartFile` is used for the `file` parts and `archive`. Jackson in Boot 4 is Jackson 3 (`tools.jackson`) for the web layer: the project already has DTOs for the existing controllers; copy their annotations (do not import `com.fasterxml` annotations that the existing DTOs do not use; `com.fasterxml.jackson.annotation.*` stays valid in Jackson 3, so annotations are safe). Unknown JSON fields: Boot sets `FAIL_ON_UNKNOWN_PROPERTIES` off, so an old `idleTimeoutMinutes` is ignored. A test asserts this (task for the implementation: if the test fails, add `@JsonIgnoreProperties(ignoreUnknown = true)` to the request DTO).
- **C-7 Hibernate `validate` types.** `UUID` -> `uuid`; `Instant` -> `timestamp(6) with time zone`; `long`/`Long` -> `bigint`; `int`/`Integer` -> `integer`; `boolean` -> `boolean`; `@Enumerated(EnumType.STRING)` -> `varchar(16)`; `@Version long` -> `bigint`. The entity must not declare a `columnDefinition` that differs. `FlywayH2MigrationTest` and `MigrationChecks` (W00) must still pass; add the table to the checks if they list tables.
- **C-8 Open/join `409`.** An existing run with status ABORTED or EXPIRED gives 409 on open/join (design 10.2). A run in any other status gives 200 with the run. W07 cannot make EXPIRED, but the code handles it.
- **C-9 Executor info.** `executor_info` stores the JSON text of the request `executorInfo` object (first one wins). It is serialized with the application `ObjectMapper` (the Jackson 3 `JsonMapper` bean of the web layer). W08 reads it.
- **C-10 `max-total-bytes`.** Default `0` = no limit (D-9 of the analysis). The free-space check (`min-free-bytes`, default 1 GiB) is the default protection.
- **C-11 Rate limit.** Not in W07 (design 15: optional, default off).
- **C-12 Native metadata for W16 (note, not done now).** W16 must check, one by one: reflection for the entity `RunEntity`; the binding of `RunProperties` (`allure.run.*`), which has `Path` fields (`dir`, `tmpDir`), so the `String` to `Path` conversion of the Boot binder must work in the native image; the request DTO `RunOpenRequest` and its nested class `RunOpenRequest.ExecutorInfo` (Lombok `@Data` classes, read by Jackson 3 and by bean validation); the response records `RunResponse` and `PushResponse` (with the nested record `RejectedEntry`); and the enum `RunStatus` (stored as a string by Hibernate, written by Jackson). These are the same kinds as the classes of W03. `NativeImageHints` scans only the Allure packages, so the project's own DTOs rely on Spring AOT: confirm in W16. The resource pattern `db/migration/*` already covers the new migration. `java.util.zip` and `FileChannel.force` need no hint. `ApiTokenAuthentication` and `RunApiGuardFilter` need none (no reflection). The Jackson 3 and Hibernate hints of W03 apply. W07 runs only JVM tests.
- **C-13 Carry-overs for W08 (not done in W07).** (1) Compaction runs under the per-run write lock (at complete, and before a render). (2) W08 removes the `max-segments` stop-gap (C-2) and its 413 when compaction exists. (3) W08 creates the table `app_run_batch` (C-3). (4) W08 sweeps the run folders of runs that are ABORTED or EXPIRED. In W07 the folder of an ABORTED run is deleted by the abort and, when a push races with the abort, by the dead-run cleanup (Operations, Service); a delete that fails stays on the disk until a second abort call or the W08 sweep.
- **C-14 `FormContentFilter` is disabled.** `spring.mvc.formcontent.filter.enabled: false` in `application.yaml`. The filter reads the body of a `PUT` with the type `application/x-www-form-urlencoded` as form parameters, so the raw body of `PUT /api/run/{id}/files/{name}` would arrive empty. No page of the UI sends a `PUT` or `PATCH` form body. As a second guard, `pushOne` answers 400 when it stores 0 bytes and `Content-Length` is greater than 0 (the body was consumed before the service).
- **C-15 Multipart location.** The multipart temp folder is NOT set with a relative `spring.servlet.multipart.location` (a relative value is resolved against the servlet temp folder). `RunMultipartConfiguration` (a `@Configuration` with a `MultipartConfigElement` bean) sets the location to the absolute, normalized path of `allure.run.tmp-dir`; all other multipart settings stay as in `spring.servlet.multipart.*`.
- **C-16 Archive entry over `max-file-bytes` gives 413 for the whole request.** An entry of the `archive` part that is bigger than `max-file-bytes` when unpacked is not put in `rejected`: the whole request gets 413 (zip-bomb safety, the same as the limits of bytes and entries). A `file` part over `max-file-bytes` goes to `rejected` with "too large".
- **C-17 Path segment rules.** `RunService.validatePath` rejects with 400 a path segment that is blank, is `.` or `..`, or contains `/`, `\` or a control character (`Character.isISOControl`). The rule for the file name (`RunFileNames`) is separate and unchanged.

## Entities

```mermaid
classDiagram
direction TB

class RunStatus {
    <<enumeration>>
    OPEN
    COMPLETING
    COMPLETED
    FAILED
    ABORTED
    EXPIRED
    +boolean acceptsFiles()
    +boolean isDeadForPush()
}

class RunEntity {
    +UUID id
    +long version
    +String path
    +String externalId
    +RunStatus status
    +int expectedBatches
    +int doneBatches
    +long fileCount
    +long resultCount
    +long byteCount
    +boolean liveEnabled
    +int liveVersion
    +Instant liveRenderedAt
    +Instant liveViewedAt
    +long liveRenderMs
    +String baseUrl
    +String executorInfo
    +UUID reportUuid
    +int reportCount
    +UUID pendingReportUuid
    +Instant filesDeletedAt
    +String createdBy
    +String error
    +Instant createdAt
    +Instant updatedAt
    +Instant lastFileAt
    +Instant completedAt
    +Instant reopenedAt
}

class RunOpenRequest {
    +List~String~ path
    +String externalId
    +String batch
    +Integer expectedBatches
    +Boolean live
    +ExecutorInfo executorInfo
}

class ExecutorInfo {
    +String name
    +String type
    +String buildName
    +String buildUrl
    +String reportName
}

class RunResponse {
    +UUID runId
    +String path
    +String externalId
    +RunStatus status
    +int expectedBatches
    +int doneBatches
    +long files
    +long results
    +long bytes
    +String liveUrl
    +int liveVersion
    +Instant liveRenderedAt
    +UUID reportUuid
    +String reportUrl
    +int reportCount
    +String latestUrl
    +Instant createdAt
    +Instant lastFileAt
    +List~String~ warnings
}

class PushResponse {
    +int accepted
    +int replaced
    +long bytes
    +List~RejectedEntry~ rejected
}

class RejectedEntry {
    +String name
    +String reason
}

class RunOpenResult {
    <<record>>
    +RunEntity run
    +boolean created
    +List~String~ warnings
}

class RunFileStore {
    <<interface>>
    +void ensureLoaded(UUID runId, Consumer~RunCounts~ onLoaded)
    +Staged stage(UUID runId, String batch, List~NamedSource~ entries, Runnable recheck)
    +void commit(Staged staged)
    +void discard(Staged staged)
    +Optional~StoredFile~ find(UUID runId, String name)
    +Set~String~ names(UUID runId)
    +int segmentCount(UUID runId)
    +void deleteRun(UUID runId)
    +void sweepStale()
}

class Staged {
    <<interface, AutoCloseable>>
    +int newNames()
    +int newResults()
    +int replaced()
    +long bytes()
    +void close()
}

class RunCounts {
    <<record>>
    +long files
    +long results
    +long bytes
    +int segments
}

class ZipSegmentRunFileStore {
    -Map~UUID,Manifest~ manifests
    -Map~UUID,ReadWriteLock~ locks
}

class Manifest {
    +Map~String,Entry~ entries
    +AtomicInteger seq
    +AtomicInteger segments
}

class RunService {
    +RunOpenResult openOrJoin(RunOpenRequest, String principal, String baseUrl)
    +RunEntity get(UUID id)
    +List~RunEntity~ list(String path, String externalId, RunStatus status)
    +PushResponse pushOne(UUID id, String name, long declaredLength, InputStream body, String batch)
    +PushResponse pushMany(UUID id, List~MultipartFile~ files, MultipartFile archive, String batch)
    +RunEntity abort(UUID id)
}

class RunRepository {
    <<interface>>
}

class RunApiGuardFilter
class ApiTokenAuthentication

RunOpenRequest --> RunEntity : creates
RunOpenRequest *-- ExecutorInfo
RunEntity --> RunResponse : maps to
RunEntity --> RunStatus
PushResponse *-- RejectedEntry
RunService --> RunRepository
RunService --> RunFileStore
ZipSegmentRunFileStore ..|> RunFileStore
ZipSegmentRunFileStore *-- Manifest
RunFileStore *-- Staged
RunFileStore *-- RunCounts
RunService --> RunOpenResult
ApiTokenAuthentication --|> UsernamePasswordAuthenticationToken
RunApiGuardFilter ..> ApiTokenAuthentication : requires
```

`RunOpenRequest` is a Lombok `@Data` class with the nested class `ExecutorInfo`. `RunResponse`, `PushResponse` (with `RejectedEntry`) and `RunOpenResult` are Java records. `NamedSource`, `RunCounts` and `StoredFile` are records inside `RunFileStore`.

Conservative rules: no existing class changes its contract. `ApiTokenAuthenticationFilter` changes one line (it builds `ApiTokenAuthentication`, a subclass of the class it built before). `AllureProperties` does not change.

## Approach

1. API and security:
   - New REST controller `RunController` in `ru.iopump.qa.allure.controller` (so the existing `GlobalExceptionHandler`, which covers the package, handles its errors as `ProblemDetail`). Base path `/api/run`.
   - Q3 (token only) in two layers (D-1): `RunApiGuardFilter` answers 401 with `WWW-Authenticate: X-API-Token realm="api"` unless the authentication is an `ApiTokenAuthentication` with `ROLE_USER` or `ROLE_ADMIN`. A matcher `/api/run/**` -> `authenticated()` before `/api/**` in both branches is the second layer. The filter gives 401 and not 403 for a Basic or session principal (the acceptance criterion).
   - `ApiTokenAuthenticationFilter` creates `ApiTokenAuthentication` (subclass; same principal, credentials, authorities). Other code reads only name and authorities, so nothing else changes.
2. Run identity and open/join (D-2):
   - Unique `(path, external_id)`. Insert first with `repository.saveAndFlush` (its own short transaction, so the unique key is checked at once); on `DataIntegrityViolationException` read the row with `findByPathAndExternalId` (the insert transaction is already rolled back; `RunService.openOrJoin` is not `@Transactional`, so no `TransactionTemplate` is used). 201 for the caller that inserted, 200 for the others. `max-open-runs` (429) applies to a new run only, and it counts runs with status OPEN or COMPLETING.
   - The first `expectedBatches` and `executorInfo` win. A different later value adds a warning to `warnings`; the stored value does not change. `live` sets `live_enabled` at creation only.
3. File storage (D10, C-1, C-2):
   - Each push is one zip segment `allure/runs/<runId>/segments/<seq>-<batch>.zip`, written with `ZipReportOutput` (tmp, fsync, atomic move, name check; reuse of W04). An in-memory manifest maps name -> (segment seq, size, CRC). Last write wins by `seq`: an entry replaces an older one only if its `seq` is higher.
   - The request is reduced to one entry per name before the write (the last wins, because `ZipReportOutput` has `KEEP_FIRST`).
   - Order of a push: check the run (status, limits) -> copy the body to a temp file in `allure/tmp/` while counting bytes -> `store.stage` (takes the read lock, checks the status again from the database through the `recheck` callback, writes the segment; the returned `Staged` handle is `AutoCloseable` and holds the read lock) -> atomic counter `UPDATE` under the limits -> `store.commit` (the manifest changes) or `store.discard` (the segment is deleted) -> `Staged.close()` releases the lock. If the counter update refuses, the segment is deleted.
   - The manifest of a run is loaded once per process, when the run is first used, from the central directories of its segments. `ensureLoaded(UUID, Consumer<RunCounts>)` counts the counters and calls the callback (which writes them to the database) under the write lock, BEFORE the manifest is visible to a push. So no push can add counters between the counting and the database update.
   - No compaction in W07 (C-1). `max-segments` is the stop-gap (C-2).
4. Counters and status (D-3, D-4): native `@Modifying` `UPDATE` statements only. `file_count` counts distinct names; `result_count` counts distinct names that end in `-result.json`; `byte_count` counts bytes written to segments. Status changes use compare-and-set updates. `@Version` stays but atomic updates do not raise it.
5. Errors (A3): `ResponseStatusException` through `GlobalExceptionHandler`: 400 name, body or batch; 404 run; 409 ABORTED, EXPIRED; 413 file, run, segment limit, zip bomb or an archive entry over `max-file-bytes` (C-16); 429 open runs; 507 disk. New handler methods in `GlobalExceptionHandler`: `RunStorageFullException` -> 507 `ProblemDetail`; `MethodArgumentTypeMismatchException` (for example a bad `runId`) and `MissingServletRequestPartException` / `MissingServletRequestParameterException` -> 400; `IllegalArgumentException` (a bad path) -> 400; and `handleServletException`, which keeps the status and headers of Spring MVC errors that are an `ErrorResponse` (415, 405, 404 from the handler mapping, 406, missing header): the status stays the Spring default and the body is not the run problem body from `ResponseStatusException`; a `ServletException` that is not an `ErrorResponse` gives 500.
6. Limits and disk (D-9, D-12): free space before a write (`usable >= min-free-bytes + declared length`); for an `archive` the check is repeated after the unpacking with the real unpacked size; `IOException` "No space left" is mapped to 507, and the partial files are deleted. The early 413 uses `Content-Length`, and the counted stream checks again. The multipart limit stays 100 MB.
7. Stale files (D-10): at start, `sweepStale()` deletes every `*.zip.tmp` below the runs folder and everything in `allure/tmp/`, and logs the full path of each deletion. It is a separate method from `ReportStore.sweepStale`.
8. Abort (D-17): compare-and-set OPEN (or COMPLETING, FAILED) to ABORTED, then `store.deleteRun` (takes the write lock, waits for running pushes, deletes the run folder, drops the manifest). A second abort of an ABORTED run gives 200 and calls `deleteRun` again, so a delete that failed is retried. COMPLETED gives 409 (code exists, state cannot occur). A push that gets 409 because the run died runs the dead-run cleanup: when the status is ABORTED, `deleteRun` removes the folder that the push may have made after the abort.
9. Q19 (D-14): no `attempt`, no `idle_timeout_minutes`. The idle timeout is the server setting of W08.

## Structure

### Inheritance Relationships
1. `RunFileStore` interface defines the file operations of a run (ensureLoaded, stage, commit, discard, find, names, segmentCount, deleteRun, sweepStale). `Staged` is a nested `AutoCloseable` interface.
2. `ZipSegmentRunFileStore` implements `RunFileStore` with zip segments. A plain-folder implementation for tests is a small test class `FolderRunFileStore` in `src/test` that implements the same interface.
3. `ApiTokenAuthentication` extends `UsernamePasswordAuthenticationToken`.
4. `RunApiGuardFilter` extends `OncePerRequestFilter`.
5. `RunStorageFullException` extends `RuntimeException`.
6. `RunRepository` extends `JpaRepository<RunEntity, UUID>`.
7. `RunProperties` is a `@ConfigurationProperties(prefix = "allure.run")` class.

### Dependencies
1. `RunController` injects `RunService` and `AllureProperties` (base URL and report paths for the response).
2. `RunService` depends on `RunRepository`, `RunFileStore`, `RunProperties`, `AllureProperties` (the upload limits for an archive) and `ObjectMapper` (Jackson 3; it uses `Instant.now()`; tests assert ranges). The `ObjectMapper` writes the executor info JSON. It has no `TransactionTemplate`: each repository call is its own transaction.
3. `ZipSegmentRunFileStore` depends on `RunProperties` and the `ZipReportOutput` class of `allure-generator`.
4. `SecurityConfiguration` creates `RunApiGuardFilter` and adds the matcher.
5. `RunController` reads the base URL with the same helper that `JpaReportService` uses for the report URL (task for the implementation: find it; design 2.8). `liveUrl` and `latestUrl` are built from the stored `base_url`.

### Layered Architecture
1. Security layer: token filter makes `ApiTokenAuthentication`; guard filter; matcher.
2. Controller layer: parse and validate input, read request streams, call the service, build DTOs. No business rule.
3. Service layer (`RunService`): open/join, status rules, limits, counters, abort, locking.
4. Storage layer (`RunFileStore`): segments, manifest, sweep.
5. Repository layer: `RunRepository` (JPA and atomic `@Modifying` queries).
6. Data layer: Flyway migration `app_run`.
7. Exception layer: existing `GlobalExceptionHandler` plus the methods of Approach 5.
8. Config layer: `RunMultipartConfiguration` (C-15).

## Operations

Execution order: 1 migration, 2 entity and repository, 3 properties, 4 file store, 5 service, 6 security, 7 controller and DTOs, 8 exception handler, 9 tests, 10 docs.

### Create Flyway migration - `src/main/resources/db/migration/V20261206_1852__run.sql`
1. Responsibility: create `app_run`. The file name comes from `date -u +V%Y%m%d_%H%M` and must sort after `V20261206_1740__history.sql`. W00 rules: idempotent (`CREATE TABLE IF NOT EXISTS`, `CREATE ... INDEX IF NOT EXISTS`), unquoted lower-case names, a header comment, PostgreSQL SQL that also runs on H2.
2. Columns (design section 13): `id uuid NOT NULL`; `version bigint NOT NULL DEFAULT 0`; `path varchar(255) NOT NULL`; `external_id varchar(128) NOT NULL`; `status varchar(16) NOT NULL`; `expected_batches integer NOT NULL DEFAULT 0`; `done_batches integer NOT NULL DEFAULT 0`; `file_count bigint NOT NULL DEFAULT 0`; `result_count bigint NOT NULL DEFAULT 0`; `byte_count bigint NOT NULL DEFAULT 0`; `live_enabled boolean NOT NULL DEFAULT false`; `live_version integer NOT NULL DEFAULT 0`; `live_rendered_at`, `live_viewed_at timestamp(6) with time zone`; `live_render_ms bigint NOT NULL DEFAULT 0`; `base_url varchar(512)`; `executor_info varchar(4000)`; `report_uuid uuid`; `report_count integer NOT NULL DEFAULT 0`; `pending_report_uuid uuid`; `files_deleted_at timestamp(6) with time zone`; `created_by varchar(128) NOT NULL`; `error varchar(1024)`; `created_at timestamp(6) with time zone NOT NULL`; `updated_at timestamp(6) with time zone NOT NULL`; `last_file_at`, `completed_at`, `reopened_at timestamp(6) with time zone`; `CONSTRAINT pk_app_run PRIMARY KEY (id)`.
3. Constraints and indexes: `CREATE UNIQUE INDEX IF NOT EXISTS ux_app_run_path_external ON app_run (path, external_id)`; `CREATE INDEX IF NOT EXISTS ix_app_run_status ON app_run (status)`; `CREATE INDEX IF NOT EXISTS ix_app_run_path_created ON app_run (path, created_at DESC)`. H2 in PostgreSQL mode accepts `DESC` in the index (checked by the migration tests).
4. No foreign keys. No data.
5. Verify: `FlywayH2MigrationTest` and `FlywayPostgresMigrationTest` (this one runs only if Docker is available, as today); `MigrationChecks` lists the migration file and the table `app_run`, and checks the unique key and the counter defaults.

### Create Enum - `entity/RunStatus`
1. Values `OPEN, COMPLETING, COMPLETED, FAILED, ABORTED, EXPIRED`.
2. `acceptsFiles()`: true for OPEN and COMPLETING (W08 changes it for the re-open).
3. `isDeadForPush()`: true for ABORTED and EXPIRED (409).

### Create Entity - `entity/RunEntity`
1. Responsibility: map `app_run`. Same annotation set as `SystemSettingsEntity` and `ReportBuildEntity` (`@Entity @Table(name = "app_run") @Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder @EqualsAndHashCode(of = "id")`; `@ToString(exclude = "executorInfo")`).
2. Attributes: all columns of the migration. `@Id UUID id` (set by the service with `UUID.randomUUID()`); `@Version long version`; `@Enumerated(EnumType.STRING) @Column(length = 16) RunStatus status`; `@Column(name = "executor_info", length = 4000)`; the counters are `long`; `Instant` for the timestamps. `@Builder.Default` for the defaults.
3. No `columnDefinition` that differs from the migration (C-7).
4. Constraints: `path` max 255, `externalId` max 128 (the service checks them before the insert).

### Create Repository - `repo/RunRepository`
1. Extends `JpaRepository<RunEntity, UUID>`.
2. Methods:
   - `Optional<RunEntity> findByPathAndExternalId(String path, String externalId)`.
   - `List<RunEntity> findTop200ByOrderByCreatedAtDesc()` is not enough for the filters. Use one native or JPQL query with optional filters: `@Query("select r from RunEntity r where (:path is null or r.path = :path) and (:externalId is null or r.externalId = :externalId) and (:status is null or r.status = :status) order by r.createdAt desc")` with `Pageable` (page 0, size 200). Task for the implementation: on PostgreSQL a `:param is null` with a typed parameter can need a cast; if the query fails on the PostgreSQL test, build the predicate with `Specification` instead.
   - `long countByStatusIn(Collection<RunStatus> statuses)`.
   - `@Modifying(clearAutomatically = true, flushAutomatically = true) @Query(nativeQuery = true) int addFiles(@Param("id") UUID id, @Param("files") long files, @Param("results") long results, @Param("bytes") long bytes, @Param("maxFiles") long maxFiles, @Param("maxBytes") long maxBytes, @Param("now") Instant now)`: `UPDATE app_run SET file_count = file_count + :files, result_count = result_count + :results, byte_count = byte_count + :bytes, last_file_at = :now, updated_at = :now WHERE id = :id AND status IN ('OPEN','COMPLETING') AND file_count + :files <= :maxFiles AND byte_count + :bytes <= :maxBytes`.
   - `int casStatus(@Param("id") UUID id, @Param("from") Collection<String> from, @Param("to") String to, @Param("now") Instant now)`: compare-and-set (`UPDATE app_run SET status = :to, updated_at = :now WHERE id = :id AND status IN (:from)`).
   - `Optional<RunStatus> findStatusById(UUID id)`: `select r.status from RunEntity r where r.id = :id`. It reads only the status from the database and never a cached entity, so a push sees an abort that another request committed. The recheck under the read lock and the refusal reason use it.
   - `int setCounters(id, files, results, bytes)`: plain `UPDATE` for the recount after a restart (OPEN and COMPLETING runs only).
   - `long sumBytes(Collection<RunStatus>)`: sum of `byte_count` for the `max-total-bytes` check.
3. All `@Modifying` methods need a transaction: the service calls them through `TransactionTemplate` (the repository methods are `@Transactional` by `SimpleJpaRepository` only for built-ins; mark the custom ones `@Transactional`).

### Create Properties - `properties/RunProperties`
1. `@ConfigurationProperties(prefix = "allure.run")`, a plain class with getters and setters (or a Lombok `@Getter @Setter`), registered in the `@EnableConfigurationProperties` list in `Application` (the list is at `Application.java:17`).
2. Fields and defaults (D-16, C-2, C-10): `Path dir = Path.of("allure/runs/")`; `Path tmpDir = Path.of("allure/tmp/")`; `long maxFileBytes = 100 MB`; `long maxFiles = 500_000`; `long maxBytes = 20 GiB`; `int maxOpenRuns = 20`; `long maxTotalBytes = 0`; `long minFreeBytes = 1 GiB`; `int maxSegments = 20_000`.
3. Add the keys with their defaults to `src/main/resources/application.yaml` under `allure.run`, with a comment for each key. Do not set `spring.servlet.multipart.location` there: `RunMultipartConfiguration` sets it (C-15). `ZipSegmentRunFileStore` creates the runs folder and the tmp folder at start (`@PostConstruct`, `Files.createDirectories`). Add `spring.mvc.formcontent.filter.enabled: false` (C-14). The defaults are relative paths, as `allure.reports.dir` is.

### Create Security classes - `security/ApiTokenAuthentication`, `security/RunApiGuardFilter`
0. `RunApiGuardFilter` is token-only because Spring answers 403 to a denied, authenticated user (a session or Basic user), and Q3 wants 401.
1. `ApiTokenAuthentication extends UsernamePasswordAuthenticationToken`; constructor `(Object principal, Object credentials, Collection<? extends GrantedAuthority> authorities)` calling `super(...)` (authenticated token). Change `ApiTokenAuthenticationFilter` to `new ApiTokenAuthentication(principal, "N/A", authorities)`. Existing tests of the filter keep passing; add one assert on the class.
2. `RunApiGuardFilter extends OncePerRequestFilter`:
   - `shouldNotFilter(request)`: true unless `request.getRequestURI()` (servlet path based: use `request.getServletPath()` plus path info, as `OncePerRequestFilter` subclasses of this package do) equals `/api/run` or starts with `/api/run/`. Do not match `/api/runs...` or `/api/running`.
   - `doFilterInternal`: read `SecurityContextHolder.getContext().getAuthentication()`. Pass on only if it is an `ApiTokenAuthentication`, `isAuthenticated()`, and one of its authorities is `ROLE_USER` or `ROLE_ADMIN`. Else set `WWW-Authenticate: X-API-Token realm="api"` (`ApiTokenAuthenticationFilter.WWW_AUTHENTICATE_VALUE`, made package-private for this) and `response.sendError(401, "API token required")`; do not continue the chain. Log at debug with the reason (no token value).
3. In `SecurityConfiguration.securityFilterChain`: add `.addFilterAfter(new RunApiGuardFilter(), ApiTokenAuthenticationFilter.class)` right after the `addFilterBefore(apiTokenFilter, ..)` line. In the legacy branch add `.requestMatchers("/api/run/**").authenticated()` before `.requestMatchers("/api/**").authenticated()`. In the normal branch add the same matcher before `.requestMatchers("/api/**").access(apiAuthorizationManager)`. The matcher is a second layer and is tested alone (see Tests).
4. Update the class javadoc of `SecurityConfiguration` with one line on the run API.

### Implement File Store - `service/RunFileStore` and `service/ZipSegmentRunFileStore`
1. Interface, with nested types: `record NamedSource(String name, Path file, long size)` (a temp file or an extracted entry), `record RunCounts(long files, long results, long bytes, int segments)`, `record StoredFile(name, size, crc, seq, segment)` with `open()`, and `interface Staged extends AutoCloseable` (`newNames()`, `newResults()`, `replaced()`, `bytes()`, `close()` without a checked exception; a second `close` does nothing). There is no `push` method. To keep the "counter before manifest" order the store has three methods: `Staged stage(runId, batch, entries, Runnable recheck)` takes the read lock, runs `recheck`, writes the segment and returns the handle that holds the lock; `void commit(Staged)` updates the manifest; `void discard(Staged)` deletes the segment. `RunService` calls stage -> counter update -> commit or discard, and closes the handle in `finally`. `ensureLoaded(UUID, Consumer<RunCounts>)` (and a default `ensureLoaded(UUID)` that returns the counts) loads the manifest once per process (see Approach 3).
2. `ZipSegmentRunFileStore`:
   - Folder `dir/<runId>/segments/`. Segment name `<seq 6+ digits>-<batch>.zip`; batch `-` when none. `seq` from `Manifest.seq.incrementAndGet()`, taken inside `stage`.
   - `stage`: take the read lock of the run (`ReentrantReadWriteLock`, from `ConcurrentHashMap.computeIfAbsent`), run `recheck`, check `segments <= maxSegments` (`RunLimitException`, which the service maps to 413), write the segment with `ZipReportOutput` (`DuplicatePolicy.THROW` is fine because names are unique after the reduce step), read its central directory, count the new names. The handle keeps the read lock until it is closed (in `finally` of the service method). When `stage` fails, the lock is released at once and the partial `.zip` and `.zip.tmp` are deleted.
   - `commit`: under the manifest monitor, for each name put `Entry(seq, size, crc)` only if `seq` is higher than the present entry; count `replaced` for names that existed and `newNames` for those that did not; `newResults` counts new names that end in `-result.json`. This is how the counters of D-4 are known before the SQL: the service calls `commit` only after the SQL, so `stage` computes `newNames` and `newResults` from the manifest BEFORE the SQL (a read of the names under the manifest monitor, then the SQL, then the commit). Two parallel pushes with the same new name can both count it as new. Accepted: the count can be too high by the number of such races (counters are limits, not accounts); `loadManifest` after a restart rebuilds the exact counters (analysis, edge case "crash"). Document this in the javadoc.
   - `loadManifest(runId)`: list `segments/*.zip`, read the central directory of each with `ZipFile` (not a stream), sort by `seq` from the file name, put entries by the rule above; set `seq` to the highest number found; also compute `file_count`, `result_count`, `byte_count` and the segment count (`RunCounts`). `ensureLoaded(runId, onLoaded)` does this under the write lock when this process has no manifest of the run; when the run has segments it calls `onLoaded` (the service writes the counters with `setCounters`), and only then it puts the manifest in the map. `RunService` calls `ensureLoaded` before every push. Ignore a segment that cannot be read (log a warning with the full path; a half-written file ends in `.tmp` and is never a `*.zip`).
   - `find(runId, name)`: used by W08/W09 and by tests: open the segment of the entry and return an `InputStream` supplier.
   - `deleteRun(runId)`: take the write lock, drop the manifest, delete the folder tree (`Files.walkFileTree`), remove the lock from the map. It can run again for the same run (an abort that is repeated, the dead-run cleanup). A failed delete is logged and does not throw.
   - `sweepStale()`: called once at start from `@PostConstruct` (`init`, which also creates the two folders). Delete every `*.zip.tmp` under `dir` and every entry in `tmpDir`; log each path at info. A folder that does not exist is not an error.
3. Zip entry rules, in a package-private helper `RunFileNames`: `validName(String)` = `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$` and not `ci-executor.json` and not `executor.json` (reserved names are rejected with the reason "reserved name"); `entryName(String zipEntryName)` strips one leading `allure-results/` and then calls `validName`; an entry with `/`, `\`, `..`, a leading `/` or a drive letter is rejected with "invalid name" (zip-slip). Directory entries are skipped silently. The `ZipReportOutput` name check stays as the second guard.
4. Disk-full: catch `IOException` (also `FileSystemException`) whose message or reason contains "No space left" and throw `RunStorageFullException`; delete the `.tmp` and the partial segment first.

### Implement Service - `service/RunService`
1. `RunOpenResult openOrJoin(RunOpenRequest req, String principal, String baseUrl)`:
   - Input validation (`validatePath`): `path` not empty, at most 32 segments, no blank segment (same rule as `ReportSpec`), and no segment that is `.` or `..` or has `/`, `\` or a control character (C-17); joined with `/`; the joined length <= 255; `externalId` not blank and <= 128; `batch` matches `[A-Za-z0-9_-]{1,64}` when set; `expectedBatches` >= 0 (null = 0). 400 with a clear detail on each error.
   - Look up `findByPathAndExternalId`. If it exists: ABORTED or EXPIRED -> 409; else compute warnings (`expectedBatches differs: kept N`, `executorInfo differs: kept first`) and return `(row, false, warnings)`.
   - If not: check `countByStatusIn(OPEN, COMPLETING) < maxOpenRuns` else 429. Build the entity (`id = UUID.randomUUID()`, status OPEN, `liveEnabled = Boolean.TRUE.equals(live)`, `baseUrl`, `executorInfo` JSON, `createdBy = principal`, timestamps now). `repository.saveAndFlush` (its own short transaction). On `DataIntegrityViolationException` read the row with `findByPathAndExternalId` and return it as `created = false` (apply the 409 rule again). A second exception type for "row still not found after the violation" is a 500 with a log line (should not happen).
2. `RunEntity get(UUID id)`: `findById` or 404.
3. `List<RunEntity> list(path, externalId, status)`: `path` as plain text; `status` parsing is done by the controller (400 on unknown). Max 200 rows.
4. `PushResponse pushOne(id, name, declaredLength, body, batch)`:
   - Validate `name` (400 with the reason), `batch` (400).
   - `RunEntity run = get(id)`; `ensureAcceptsFiles(run)`: OPEN or COMPLETING pass; ABORTED or EXPIRED -> 409; COMPLETED or FAILED -> `UnsupportedOperationException("re-open is added by W08")`, caught nowhere (a 500 with a log) because the state cannot occur. The check is in one method so that W08 replaces it with the re-open.
   - Before the check of the run's limits, `loadCounters(id)` calls `store.ensureLoaded(id, counts -> repository.setCounters(...))` (Approach 3).
   - Early checks: `declaredLength > maxFileBytes` -> 413; disk free check (D-9) -> 507.
   - Copy `body` to a temp file in `tmpDir` with a counting stream; more than `maxFileBytes` -> delete and 413. When 0 bytes were copied and `Content-Length` was greater than 0 -> 400 (C-14).
   - `stage` (with the `recheck` that reads the status through `findStatusById`), then the counter update `addFiles(id, newNames, newResults, bytesWritten, maxFiles, maxBytes, now)`. If it returns 0: `commit` is not called, `discard`, and the reason is found with `findStatusById`: not found 404; dead or not accepting 409; else 413 (a limit). If it returns 1: `commit`.
   - Dead-run cleanup: when the push ends with 409 (after the lock is released), and `findStatusById` says ABORTED, the service calls `store.deleteRun(id)`. An abort can finish before this push made its folder or manifest; the cleanup removes them.
   - `finally`: delete the temp file, close the `Staged` handle (releases the lock).
   - Response `PushResponse(accepted = 1, replaced = 0|1, bytes, rejected = [])`; the controller maps `replaced == 1` to 200 and a new name to 201.
5. `PushResponse pushMany(id, files, archive, batch)`:
   - Same run checks. Each `file` part: its name is `getOriginalFilename()` reduced to the last path segment (a client may send a path) and then validated; an invalid name goes to `rejected` (D-11). The `archive` part is read as a `ZipInputStream` with the cumulative limits of `AllureProperties.Upload` (uncompressed bytes and entry count; reuse the same property values; 413 when exceeded). Each entry is read to the end and counted, also when its name is refused (a zip bomb must stop at the limit); a valid entry is copied to a temp file in `tmpDir`. An entry over `maxFileBytes`, and the cumulative limit, give 413 for the whole request (C-16); only a `file` part over `maxFileBytes` goes to `rejected` with "too large". After the unpacking the disk check is repeated with the unpacked size. A part that is not a zip (`ZipException` or no entry at all) -> 400.
   - Reduce to one entry per name (the last wins; count the earlier duplicates in `rejected` is NOT done: they are silently replaced). Stage one segment with all accepted entries; counters as in `pushOne` with the sum.
   - If nothing was accepted and something was rejected -> 400 (D-11). If nothing at all was sent -> 400.
   - Response 200 with `accepted`, `replaced`, `bytes`, `rejected`.
6. `RunEntity abort(UUID id)`: `get`; if ABORTED call `store.deleteRun(id)` again (retry of a failed delete) and return the run; else `casStatus(id, {OPEN, COMPLETING, FAILED}, ABORTED)`; if 0 rows, read again (ABORTED -> `deleteRun` and 200 idempotent; COMPLETED -> 409; missing -> 404). After the CAS, `store.deleteRun(id)` (takes the write lock, waits for running pushes). A push that took the read lock before the CAS finishes first; a push after the CAS fails the second status check (inside the read lock, `stage` re-reads the status through `recheck`) and gets 409, then the dead-run cleanup of the push removes what it made.
7. Disk free helper `ensureDiskSpace(long needed)`: `Files.getFileStore(dir).getUsableSpace() >= minFreeBytes + needed`, else `RunStorageFullException`. When `maxTotalBytes > 0`: `sum(byte_count)` of OPEN/COMPLETING runs (`@Query`, one SQL) plus `needed` must not exceed it, else 507.
8. Transaction management: no method of this class is `@Transactional`; each DB step is its own short transaction (the repository's own). File I/O never runs inside a DB transaction.

### Create Controller, DTOs and config - `controller/RunController`, `model/RunOpenRequest`, `model/RunResponse`, `model/PushResponse`, `config/RunMultipartConfiguration`
1. `RunController`: `@RestController @RequestMapping("/api/run") @Validated @RequiredArgsConstructor`, OpenAPI `@Operation` and `@Tag(name = "Run")` as the existing controllers do. Security scheme documentation: header `X-API-Token` (same as the other controllers; copy their annotation if they have one).
2. Endpoints:
   - `POST /api/run` (`consumes` JSON): `@Valid @RequestBody RunOpenRequest`; the principal name from `SecurityContextHolder` (same source as `CurrentUserProvider`: use `Authentication#getName()`); the base URL from `Util.url(allureProperties)`. Returns `ResponseEntity<RunResponse>` with 201 and a `Location: /api/run/{id}` header when created, 200 otherwise.
   - `GET /api/run/{runId}`: 200 `RunResponse`, 404.
   - `GET /api/run`: `@RequestParam(required = false)` `path`, `externalId`, `status` (a `String`, parsed to `RunStatus` with a clear 400 `detail` on an error). Returns `List<RunResponse>`.
   - `PUT /api/run/{runId}/files/{name}`: `@PathVariable String name`; the raw body as `HttpServletRequest#getInputStream`; `@RequestHeader(value = "X-Allure-Batch", required = false) String batch`; `Content-Length` from `request.getContentLengthLong()` (-1 if chunked). 201 for a new name, 200 for a replaced one. No `@RequestBody` (so Spring does not buffer or convert it).
   - `POST /api/run/{runId}/files` (`consumes = MULTIPART_FORM_DATA`): `@RequestPart(value = "file", required = false) List<MultipartFile> files`, `@RequestPart(value = "archive", required = false) MultipartFile archive`, header `X-Allure-Batch`, optional query/header batch. 200.
   - `POST /api/run/{runId}/abort`: 200 `RunResponse`.
3. `RunResponse` and `PushResponse` are Java records. `RunResponse.from(RunEntity, List<String> warnings, String reportsDir, String reportsPath)`: fields as in design 10.3. `liveUrl = baseUrl + "/allure/runs/" + id + "/"` when `liveEnabled`, else null; `latestUrl` is `join(baseUrl, reportsPath, path)` with `Util.join`; `reportUrl` null when `reportUuid` is null; `warnings` omitted when empty (`@JsonInclude(NON_EMPTY)`).
4. `RunOpenRequest`: `@NotEmpty @Size(max = 32) List<@NotBlank String> path`; `@NotBlank @Size(max = 128) String externalId`; `@Pattern(regexp = "[A-Za-z0-9_-]{1,64}") String batch`; `@Min(0) Integer expectedBatches`; `Boolean live`; nested `ExecutorInfo` (all strings, each `@Size(max = 1024)`). Lombok `@Data` like `ReportGenerateRequest`; `@JsonIgnoreProperties(ignoreUnknown = true)` on the request and on `ExecutorInfo` (an old `idleTimeoutMinutes` is ignored).
5. Path variable `name` and `runId`: `runId` is a `UUID` (a bad value is a `MethodArgumentTypeMismatchException`, which `GlobalExceptionHandler` maps to 400; the test asserts 400).
6. `RunMultipartConfiguration`: a `MultipartConfigElement` bean that calls `multipartProperties.setLocation(<absolute normalized allure.run.tmp-dir>)` and returns `createMultipartConfig()` (C-15).

### Update Exception Handler - `controller/GlobalExceptionHandler`
1. `@ExceptionHandler(RunStorageFullException.class)` returns a `ProblemDetail` with status 507, title "Insufficient Storage", a generic detail (no path, no free-space number) and the log line with the details at warn level. It uses the existing `buildProblem` helper.
2. `MethodArgumentTypeMismatchException` -> 400 (detail names the parameter only). `MissingServletRequestPartException` and `MissingServletRequestParameterException` -> 400 ("A required request part or parameter is missing"). `IllegalArgumentException` -> 400 (bad path).
3. `handleServletException(ServletException)`: when the exception is an `ErrorResponse` (415, 405, 404 from the handler mapping, 406, missing header), it keeps the Spring status and the Spring headers (for example `Allow`) with a `ProblemDetail` body; the status is the Spring default for the error. When it is another `ServletException`, the answer is 500.
4. `ResponseStatusException` with 400/404/409/413/429 goes through the existing handler, which keeps the status of the exception and gives `ProblemDetail` (checked by `GlobalExceptionHandlerStatusTest` and `RunControllerTest`).

### Create Tests
1. `RunFileNamesTest` (unit): valid and invalid names (`..`, `a/b`, `.hidden`, 201 characters, `ci-executor.json`, `executor.json`, `%2e`, NUL, backslash); zip entry names with `allure-results/` prefix, other folders, absolute paths, `../x` (zip-slip), directory entries.
2. `ZipSegmentRunFileStoreTest` (unit, `@TempDir`): stage/commit/discard; last write wins by `seq` also when the commits happen in reverse order; reload of the manifest from the segments gives the same names, sizes and `seq`; a `.zip.tmp` is not read; `sweepStale` deletes `*.zip.tmp` under the runs folder and the tmp folder and logs; `deleteRun` removes the folder; `max-segments` gives the limit error; a corrupt segment is skipped.
3. `RunServiceTest` (`@SpringBootTest` + H2 with the real migration, as `HistoryServiceTest` does; `RunServicePostgresTest` runs the same rules on PostgreSQL when Docker is available): open creates and joins (warnings on a different `expectedBatches`); `max-open-runs` 429 (set the property to 1 in the test); ABORTED -> open gives 409; push limits 413 (`max-files`, `max-bytes`, `max-file-bytes` set small); disk 507 with `min-free-bytes` set to `Long.MAX_VALUE`; push to ABORTED 409; counters are exact for distinct names and do not rise for a replacement; abort is idempotent; a counter refusal leaves no segment on disk; zip bomb (entry count limit) 413; a zip with a bad entry returns `rejected` and stores the rest; non-zip `archive` 400; a push with only rejected entries 400; an archive entry over `max-file-bytes` 413 for the whole request; a path with `.`, `..`, `/`, `\` or a control character 400; the archive disk check is repeated with the unpacked size; a push with `Content-Length` > 0 and 0 stored bytes 400; a second abort retries `deleteRun`; the dead-run cleanup removes the folder that a push made after an abort.
4. `RunApiConcurrencyTest` (`@SpringBootTest(webEnvironment = RANDOM_PORT)` or MockMvc with real threads; 8 threads, `CountDownLatch` start; the datasource pool is at least 10): (a) 8 parallel open/join of one key -> exactly one 201, the others 200, one `runId`, one row; (b) several runs of the loop with different keys; (c) parallel pushes of distinct names from 4 clients with 25 names each -> manifest has 100 names, `file_count` is 100, every segment is a readable zip; (d) the same name from two clients at the same time -> one manifest entry, the entry of the higher `seq` wins, `file_count` counts it once (or at most +1 in the race, as C-3 of the store says: the test asserts `names().size()` and the reload gives the exact count).
5. `RunApiSecurityTestBase` with the three classes `RunApiSecurityOpenApiTest` (`requireApiAuth` false), `RunApiSecurityRequiredApiTest` (`requireApiAuth` true) and `RunApiSecurityLegacyTest` (`basic.auth.enable=true`) (`@SpringBootTest` + MockMvc, like `AlwaysOnAuthIntegrationTest`); the test `secondLayerAlone` tests the matcher with the guard filter removed (the second-layer security test): for `GET /api/run`, `POST /api/run`, `PUT /api/run/{id}/files/a.json`, `POST /api/run/{id}/files`, `POST /api/run/{id}/abort`: no credentials, Basic (a real user), session login (`@WithMockUser` and a form login), guest, a bad token, a token of a GUEST user -> 401 (never 403, never a 2xx). Token of a USER and of an ADMIN -> accepted. Run each case with `requireApiAuth` true and false, and in the legacy mode (`basic.auth.enable=true`, as `LegacyBasicAuthIntegrationTest` does). Test the guard alone (`RunApiGuardFilterTest`, plain unit test with a mock request: `/api/run`, `/api/run/x`, `/api/runs`, `/api/running` -> only the first two are guarded; a `UsernamePasswordAuthenticationToken` is refused; an `ApiTokenAuthentication` with `ROLE_GUEST` is refused) and the matcher alone (`secondLayerAlone`: the guard filter is removed; the test documents the actual status of each caller as the second layer; the first layer is what the criterion tests).
6. `RunControllerTest` and `GlobalExceptionHandlerStatusTest` (MockMvc, with a token; the second class tests that 415, 405 and 404 keep their Spring status and headers and that a plain `ServletException` gives 500): status codes of design 10.2 for open (201/200/400/409/429), get (200/404), list (filters, 400 on an unknown `status`, newest first, empty list), PUT (201 new, 200 replaced, 400 name, 404, 409, 413, 507), POST files (200, 400, 409, 413), abort (200, 200 again, 404). Percent-encoded names (`%2e%2e`, `%2F`, `%00`) give 4xx. Unknown field `idleTimeoutMinutes` in the open body is ignored (C-6).
7. `ApiTokenAuthenticationFilterTest` (existing): one more assert that the authentication is an `ApiTokenAuthentication`.
8. `FlywayH2MigrationTest` and `FlywayPostgresMigrationTest` still pass with the new migration; a Hibernate `validate` start (any `@SpringBootTest`) passes.
9. Run `./gradlew build -Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`. Never `-Pnative`, `nativeCompile`, or `nativeTest`. Result of the implementation: full build passed with 0 tests skipped (the golden tests and the PostgreSQL tests ran).

### Update Docs
1. `docs/design/incremental-tasks/W07-run-api.md`: tick the criteria when done (by the sync stage). A short section in the project docs on the run API is W13. In W07 only: a note in `db/migration/README.md` is not needed. Add the `allure.run.*` keys to the comment block of `application.yaml`.
2. The decision for Q19 is recorded in Section 19 of the design doc (done by the sync stage).

## Norms

1. Annotation Standards: Lombok `@Getter/@Setter/@RequiredArgsConstructor/@Slf4j` as in the existing classes; entities as `SystemSettingsEntity`; controllers `@RestController @Validated` with `@Operation` text; the new filter is not a `@Component`.
2. Dependency Injection: constructor injection through `@RequiredArgsConstructor`. The security chain creates the guard with `new`. `RunFileStore` is injected by interface; the zip implementation is the only `@Service` bean implementing it.
3. Exception Handling:
   - Use `ResponseStatusException` with a clear reason for 400, 404, 409, 413, 429. One new exception, `RunStorageFullException extends RuntimeException`, for 507.
   - All errors reach the client through `GlobalExceptionHandler` as `ProblemDetail`. Details do not show file system paths or free-space numbers.
   - Log at warn with the details (run id, name, reason), never the token or the body.
4. Data Validation: bean validation on `RunOpenRequest`; the name pattern in one helper (`RunFileNames`); the batch pattern in one place; limits from `RunProperties` only.
5. Logging: `@Slf4j`; info for open (new run), abort and sweep deletions (full path); debug for joins and pushes; warn for rejected entries summary, a refused counter and skipped corrupt segments.
6. Documentation Standards: Javadoc on the public classes and on every non-obvious order rule (stage, counter, commit). Tests have names that state the rule. Documents in ASD-STE100 style. Migration file has a header comment. The file store javadoc explains the counter race (C-3 of the store) and that compaction is W08.
7. Time and ids: `Instant.now()`; `UUID.randomUUID()`; no new dependency.
8. Migration rules (W00): one file, idempotent, unquoted lower-case names, no H2 keywords, no data changes.

## Safeguards

1. Functional Constraints: the status codes of design 10.2 for the endpoints of this task (400, 401, 404, 409, 413, 429, 507; 403 is never produced by the guard). Open/join never re-opens a run. The same name replaces the earlier file. A COMPLETED or FAILED run does not exist yet; the one method `ensureAcceptsFiles` is the place W08 changes. Abort is idempotent. ABORTED or EXPIRED runs refuse pushes and open/join with 409. No compaction in W07 (C-1).
2. Performance Constraints: pushes on one run run in parallel (read lock); the only serialization is the short manifest update and the atomic counter `UPDATE`. A push of one file copies the body once to a temp file and once to the segment. The manifest of a run uses about 100 bytes per name; the 500,000-name limit gives about 50 MB for the largest run. The manifest is loaded once per run per process. `max-segments` (default 20,000) bounds the inodes of a run until W08 adds compaction.
3. Security Constraints: only an `ApiTokenAuthentication` with `ROLE_USER` or `ROLE_ADMIN` passes, on every method including `GET`, whatever `requireApiAuth` and `basic.auth.enable` say. Session, Basic, guest and anonymous get 401 with `WWW-Authenticate: X-API-Token realm="api"`. The guard matches `/api/run` and `/api/run/**` only. The matcher before `/api/**` exists in both branches of the chain. Path traversal and zip-slip are blocked by the name pattern and the entry rules. File names are never used as file system names inside the run folder (they are keys inside zips), and the segment file name comes from a number and a validated batch id. The zip limits stop zip bombs (bytes, entries, and one entry over `max-file-bytes` gives 413 for the whole request). A path segment of a run path is not `.` or `..` and has no `/`, `\` or control character. `FormContentFilter` is off (C-14). Tokens and request bodies are never logged. The runs and tmp folders are not served by any route.
4. Integration Constraints: `/api/result` and `/api/report` do not change. `ZipReportOutput` and `ReportStore` do not change (the run store only uses the writer). `ApiTokenAuthenticationFilter` changes one line. `AllureProperties` does not change. The new migration comes after `V20261206_1740__history.sql` and is idempotent; H2 (PostgreSQL mode) and PostgreSQL both work. Boot 4.2.0 and Jackson 3 behavior is as in C-6. The multipart location is set by `RunMultipartConfiguration` (C-15).
5. Business Rule Constraints: identity is `(path, external_id)`; no `attempt`; no `idle_timeout_minutes` (Q19). The first `expectedBatches` and `executorInfo` win. `max-open-runs` applies only to a new run. `ci-executor.json` and `executor.json` are rejected. Counters change only by atomic SQL; a refused counter leaves nothing visible (segment deleted, manifest unchanged).
6. Exception Handling Constraints:
   - Every error has a clear status and detail.
   - Errors are classified: 400 input, 404 missing run, 409 state, 413 size, 429 open runs, 507 storage.
   - No file system path, stack trace or free-space number in a response.
   - All handled by `GlobalExceptionHandler`.
7. Technical Constraints: single instance only (in-memory locks and manifests, Q12). No DB transaction around file I/O. No compaction thread, no scheduler job. No native build in this task; native needs for W16 are in C-12. No new libraries. Segments are written only through `ZipReportOutput` (tmp, fsync, atomic move). A `.zip.tmp` is never read. Start-up sweep deletes `*.zip.tmp` under the runs folder and the tmp folder (nothing writes at start).
8. Data Constraints: `path` <= 255 characters joined, <= 32 segments, no blank segment; `external_id` <= 128; `batch` `[A-Za-z0-9_-]{1,64}`; file name `^[A-Za-z0-9][A-Za-z0-9._-]{0,199}$`; `status` values as the enum; counters >= 0; `executor_info` <= 4000 characters (over that: 400); `base_url` <= 512. Hibernate `validate` must pass with the entity and the migration as they are.
9. API Constraints: JSON with the field names of design 10.3 (`runId`, `files`, `results`, `bytes`, `liveUrl`, `liveVersion`, `reportCount`, `latestUrl`, `warnings`); `Location` header on 201 of open; `PUT` returns 201 for a new name and 200 for a replaced one; `GET /api/run` returns at most 200 entries, newest first; `status` filter is validated; `X-Allure-Batch` header optional; error bodies are `application/problem+json`; the endpoints of later tasks (`batches/{b}/done`, `complete`, `/allure/runs/**`) are not created in W07.
