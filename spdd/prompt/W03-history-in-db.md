# W03: History in the database (D3)

## Requirements

Make the database the only source of the trend and test history. Before a generation the server writes the `history/*.json` input files from the database. After a successful generation the server stores the history that the generator computed. The history then survives the deletion of any report, and the server no longer copies or moves a `history/` folder between reports.

Boundary: a new deployment only. There is no import of existing `history/` folders. The fork (`allure-generator`) does not change (no `HistoryStore`). Live generations do not exist yet (W09), so every `generate` call is a FINAL generation and writes history. The report zip (W04), the run API (W07) and the configurable display depth (after the fork change) are later tasks. No native build in this task.

Decisions of this canvas (all from the analysis, with the user decision below):
- **User decision (confirmed): `uploadReport` writes no history rows.** An uploaded report is shown as it is. Only server generations make history. (The analysis calls this D-6; the user message calls it D-5.) A path that has only uploads has no history in the database. The upload API docs get a note (W13 collects docs).
- File synthesis (design 6.4 "without the fork"), not a `HistoryStore` in the fork.
- The display depth is fixed at 20 by the generator. W03 adds only `allure.history.keep-builds` (default 50). It adds no `allure.history.depth`.
- `clearAllHistory` deletes the history rows. It keeps the deletion of inactive report entities and their folders.
- Limit (single instance, best effort): `clearAllHistory` takes no path lock. A generation that runs at the same time can commit history rows just after the delete. Those rows stay until the next call.
- The save runs before the request mapping and before `handleMaxHistory`. When the save fails, the new report folder is deleted and the old reports stay. `HistoryService.saveFinalBuild` cuts the client text values (executor name and type, build name and URL, report name, category names) to the column lengths.
- `pathLocks` entries are not removed (one small entry for each path, accepted).
- Open items for later tasks: W13 docs must say that uploaded reports write no history (upload API); W16 must check the native metadata for the six new entities; the snapshot time for 500 tests x 50 builds (design 6.6) was not measured in W03.

## Entities

```mermaid
classDiagram
direction TB

class ReportBuildEntity {
    +UUID reportUuid  (id, no FK)
    +String path
    +long buildOrder  (server sequence, per path)
    +Long executorBuildOrder  (nullable, from executor.json)
    +String reportName
    +String executorName
    +String executorType
    +String buildName
    +String buildUrl
    +Instant createdAt  (column timestamptz)
    +int statFailed
    +int statBroken
    +int statSkipped
    +int statPassed
    +int statUnknown
    +int statTotal
    +long durationMs
    +int retryRun
    +int retryRetry
}
class ReportBuildCategoryEntity {
    +ReportBuildCategoryId id  (reportUuid, name)
    +int count
}
class TestHistoryEntity {
    +Long id  (identity)
    +String path
    +String historyId
    +UUID reportUuid
    +long buildOrder
    +String testUid
    +String status
    +String statusDetails  (max 4000)
    +Long startMs
    +Long stopMs
    +Long durationMs
}
class TestHistoryStatEntity {
    +TestHistoryStatId id  (path, historyId)
    +int failed
    +int broken
    +int skipped
    +int passed
    +int unknown  (column unknown_count)
    +int total
}
class HistoryService {
    +Optional~Path~ writeSnapshot(path, Function reportIndexUrl, Path tmpDir)
    +GeneratedHistory readGenerated(Path reportDir)
    +void saveFinalBuild(ReportEntity, GeneratedHistory, ExecutorInfo)
    +void deleteAll()
}
class GeneratedHistory {
    +JsonNode historyJson
    +JsonNode historyTrend
    +JsonNode durationTrend
    +JsonNode retryTrend
    +JsonNode categoriesTrend
    +Long executorBuildOrder
}
class JpaReportService {
    +generate(...)  (NOT_SUPPORTED, per-path lock)
    +clearAllHistory()
}
class ReportEntity

ReportBuildEntity "1" -- "0..*" ReportBuildCategoryEntity : report_uuid (no FK)
ReportBuildEntity "1" -- "0..*" TestHistoryEntity : report_uuid (no FK)
JpaReportService --> HistoryService : snapshot before, save after
HistoryService --> ReportBuildEntity
HistoryService --> TestHistoryEntity
HistoryService --> TestHistoryStatEntity
JpaReportService --> ReportEntity : saved in the same TransactionTemplate block
```

No foreign keys between the history tables and `report_entity`, and none between the history tables themselves (the rows of a build are deleted together by `report_uuid`). `ReportEntity`, the repository `JpaReportRepository` and all other existing entities do not change. The new classes use plain JPA and Lombok, in the style of `ReportEntity`.

## Approach

1. Where history lives:
   - Three tables from the design (6.3) plus `report_build_category`. No FK to `report_entity`, so a deleted report keeps its trend point and its test items.
   - Stored text is never a link. The server stores `report_uuid` and `test_uid` and builds the link at snapshot time from the current base URL. A report that is gone gives `reportUrl = null`.

2. Data flow of one generation (design 6.4 steps 1, 2 and 4):
   - `generate` is `@Transactional(propagation = NOT_SUPPORTED)`: it does not run in a transaction. It takes a per-path lock (in-memory, one instance, design 2.12), then calls `generateLocked`:
   - **Snapshot**: read the database for the path and write `<reportsDir>/history/<uuid>/history/{history.json,history-trend.json,duration-trend.json,retry-trend.json,categories-trend.json}`. This is the same temp folder name that `copyHistory` used. When the path has no build row, write nothing and pass no extra folder (the same as upstream with no `history/` folder).
   - **Generate** with the snapshot folder as an extra results folder (the same slot as before). The generator stays unchanged.
   - **Read back**: read the five files that the generator wrote in `<reportsDir>/<uuid>/history/` with the server `tools.jackson.databind.ObjectMapper` as `JsonNode` trees (no fork classes, so no Jackson 2/3 mix and no new reflection hints). The read is one small method that takes the report directory. W04 changes only this method (to a zip entry read).
   - **Save**: one `TransactionTemplate` block that commits before the lock is released: `saveAndFlush(ReportEntity)`, then `saveFinalBuild` (insert `report_build` + `report_build_category` + `test_history`, replace `test_history_stat` rows, run retention), then the "disable prev report" step (reloaded by `findOneByUuid`, so the entity is managed). When the block fails, the new report folder is deleted and the exception propagates.
   - **After the commit**: `redirection.mapRequestTo`, then `handleMaxHistory`. If `handleMaxHistory` changed the level of the new entity, the level is saved on the reloaded entity. Fidelity comes by construction: the server stores what the generator computed (retry behavior, the limit of 20, the cumulative statistic).
   - **Clean up**: delete the snapshot folder in `finally` (as now). A failed generation or a failed save writes nothing to the database, so the previous history stays, and the new report folder is deleted when the save fails. (Before W03 the history was lost by the move.)

3. Business rules:
   - `build_order` = `max(build_order of the path) + 1` (0-based start at 1), inside the transaction, under the per-path lock. It is the sort key. Unique `(path, build_order)` makes a lost race fail loudly.
   - `executor_build_order` is the `buildOrder` value of item 0 of `history-trend.json` (it comes from the client `executor.json`, can be null). The snapshot writes it back as `buildOrder` of the trend items, with `reportName`. So the generator sees the same values as in the upstream folder chain (needed for the golden test).
   - A test row exists for each `history_id` of `history.json` whose item 0 belongs to this report. Rule: item 0 `reportUrl` starts with the executor `reportUrl` of this generation. The server writes this URL itself into `executor.json` (`addExecutionInfo`), so it is never null.
   - `test_history_stat` is replaced (not incremented) from the generated `history.json`: for each `history_id` of this build, set the six counts to `statistic` of the new file. A test that left the code stays in the table (the same as upstream, where the entry stays in `history.json`).
   - Retention (only when `buildOrder - keepBuilds >= 1`): after the insert, for the path delete `test_history`, `report_build_category` and `report_build` rows with `build_order <= newBuildOrder - keepBuilds`. `test_history_stat` is not trimmed. Consequence to accept: a test that runs rarely can lose items older than `keepBuilds` builds. Upstream would keep them (limit 20 items). With keep 50 and display 20 this only matters for tests that run in less than 20 of the last 50 builds.
   - Snapshot items for a `history_id`: the 20 newest `test_history` rows by `build_order` desc, with `ROW_NUMBER() OVER (PARTITION BY history_id ORDER BY build_order DESC)` in plain SQL (native query, H2 PostgreSQL mode and PostgreSQL). Trend files: the 20 newest `report_build` rows of the path, newest first.
   - Text values from the client are cut to the column length (executor name, type, build name and report name: 255; build URL: 1024; category name: 255; `statusDetails`: 4000).
   - Idempotent: `saveFinalBuild` does nothing when a `report_build` row with this `report_uuid` exists. Use "exists then insert" in JPA, no `ON CONFLICT`.
   - `uploadReport` is not changed, except that it no longer reads history. Retention of report folders (`handleMaxHistory`) is not changed and never touches the history tables.

4. Concurrency and errors:
   - Final generations of one path are serialized by the per-path lock around "snapshot -> generate -> save". The lock is a `ConcurrentHashMap<String, ReentrantLock>` in `JpaReportService`. A lock for a path stays in the map (small, one entry for each path; decision: entries are not removed). `clearAllHistory` takes no lock (single instance, best effort).
   - Errors are the existing ones: `IOException` and the generator exceptions propagate to `GlobalExceptionHandler` / the controller as today. A failed read-back of the generated history files fails the generation (the report folder stays as it is for the existing failure path; nothing is written to the database).

5. Test strategy (golden test, reuse of W01 infrastructure):
   - New `GoldenHistoryTest` in `src/test/java/io/qameta/allure/golden/`. It compares **DB-synthesised history files** with the **upstream 2.39.0 folder chain** for the same sequence of result sets.
   - Sequence: 6 result sets built by the test in code (small Allure result JSON files, fixed `historyId` and `uuid`). The sets include: a test that passes then fails then passes (status change, `newFailed`, `newPassed`, flaky), a test with a retry (two results with the same `historyId` in one set), a test that is absent in one set, a test with `statusDetails` message, and a new test in a late set.
   - Chain U (upstream): for set k, a copy of the results plus `history/` copied from the generated upstream report k-1 (the standard upstream chain). Run `bin/allure generate` as in `GoldenReportTest.runUpstream` (extracted to the public helper class `GoldenSupport`, with `copyPlugins`, `runUpstream`, `copyDirectory`, `writeResult` and `writeExecutor`; `GoldenReportTest` uses it and keeps its behavior).
   - Chain D (database): for set k, the fork in the test JVM (the same `ConfigurationBuilder.bundled().withPlugins(...)` as `GoldenReportTest`), with the snapshot folder from `HistoryService.writeSnapshot` as extra results folder, then `HistoryService.saveFinalBuild` with the five generated files.
   - Both chains use the same fixed `executor.json` for set k: `reportUrl = http://golden/reports/<k>/index.html`, `buildOrder = k`, `reportName = "Build <k>"`, `name`, `type`. Chain D gives `writeSnapshot` a resolver that maps each report uuid to the same URL. So the compared files hold equal URLs and no normalization is needed for them.
   - The test uid is random in each chain. The test maps each uid to the key `<set>:<historyId>` (read from `data/test-cases` of each report) and replaces it in the `uid` fields and in the `#testresult/<uid>` anchor of `reportUrl`, before it compares.
   - Compare, for every k: the five files `history/*.json` of the reports k as parsed JSON trees (exact equality, ignoring object key order). Random test-result uids are replaced by `<set>:<historyId>` (taken from `data/test-cases` of the same chain) before the exact compare. The final report 6 is compared per test case (flags `flaky`, `newFailed`, `newBroken`, `newPassed` and `extra.history`) and on the four trend widgets; `GoldenReportNormalizer.compare` is not used, because history item uids from earlier reports would show as noise.
   - DB for this test: `@DataJpaTest` with `@AutoConfigureTestDatabase(replace = NONE)`, `@Import({HistoryService.class, HistoryTestConfiguration.class})`, H2 `jdbc:h2:mem:golden-history;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`, Flyway on, `ddl-auto=validate`. This also proves that entities and migration agree. (`HistoryTestConfiguration` is a test configuration in `ru.iopump.qa.allure.service` that gives the slice test the `tools.jackson` `ObjectMapper` bean; a JPA slice has no Jackson auto configuration. The class is in the `golden` package but is a Spring slice test; the existing golden tests stay Spring-free.)
   - Depth and retention are tested with the fork only (no upstream process, so it is fast): 25 builds give at most 20 items for each test and 20 trend points in the snapshot; 60 builds with `keepBuilds = 50` leave 50 `report_build` rows and no `test_history` row of the 10 oldest builds.

## Structure

### Inheritance Relationships
1. `ReportBuildEntity`, `ReportBuildCategoryEntity`, `TestHistoryEntity`, `TestHistoryStatEntity` are JPA `@Entity` classes (no base class, like `ReportEntity`). `ReportBuildCategoryId` and `TestHistoryStatId` are `@Embeddable` `Serializable` classes.
2. `ReportBuildRepository`, `ReportBuildCategoryRepository`, `TestHistoryRepository`, `TestHistoryStatRepository` extend `JpaRepository<Entity, Id>`.
3. `HistoryService` is a Spring `@Service`. `GeneratedHistory` is a plain value record.
4. `HistoryTestConfiguration` (test) is a `@TestConfiguration` with one `ObjectMapper` bean.

### Dependencies
1. `JpaReportService` depends on `HistoryService` and `PlatformTransactionManager` (new constructor arguments; it builds a `TransactionTemplate`) and on `JpaReportRepository` (as now).
2. `HistoryService` depends on the four history repositories, `EntityManager` (native snapshot query), `tools.jackson.databind.ObjectMapper` and the value `allure.history.keep-builds`.
3. `HistoryService` does not depend on `ReportEntity` internals other than `uuid`, `path` and `createdDateTime`. It uses `ExecutorInfo` (name, type, build name, build URL, report URL) for the build row. It does not depend on `AllureReportGenerator` and does not use the fork classes.
4. `GoldenHistoryTest` depends on `HistoryService`, the fork `ReportGenerator`, the upstream command line through `GoldenSupport` (shared with `GoldenReportTest`).

### Layered Architecture
1. Controller layer: `AllureReportController.deleteAllHistory` is unchanged; it calls `clearAllHistory` and gets the same result type.
2. Service layer: `JpaReportService` (orchestration, lock, executor info, report folders) and `HistoryService` (snapshot, save, retention, delete). History rules are only in `HistoryService`.
3. Repository layer: four Spring Data repositories; the snapshot query is a native SQL string in `HistoryService` (or `TestHistoryRepository`).
4. Data access layer: Flyway migration `V<YYYYMMDD>_<HHmm>__history.sql` (prefix from `date -u +V%Y%m%d_%H%M` at implementation time) and Hibernate `validate`.
5. Exception handling layer: unchanged (`GlobalExceptionHandler` of the project handles the same exceptions as before).

## Operations

### Create Migration - `src/main/resources/db/migration/V20261206_1740__history.sql`
1. Responsibility: the history tables. Follow `src/main/resources/db/migration/README.md` (PostgreSQL SQL that also runs on H2, no quoted names, no `ON CONFLICT`, safe to run again).
2. Statements (all `IF NOT EXISTS`):
   - `report_build`: `report_uuid uuid primary key`, `path varchar(255) not null`, `build_order bigint not null`, `executor_build_order bigint`, `report_name varchar(255)`, `executor_name varchar(255)`, `executor_type varchar(255)`, `build_name varchar(255)`, `build_url varchar(1024)`, `created_at timestamp(6) with time zone not null` (an `Instant` in the entity), `stat_failed`, `stat_broken`, `stat_skipped`, `stat_passed`, `stat_unknown`, `stat_total` as `integer not null default 0`, `duration_ms bigint not null default 0`, `retry_run`, `retry_retry` as `int not null default 0`.
   - `CREATE UNIQUE INDEX IF NOT EXISTS ux_report_build_path_order ON report_build (path, build_order)`. (Plain ascending index with the unique key; this is also the lookup index.)
   - Primary keys are named constraints (`pk_report_build`, `pk_report_build_category`, `pk_test_history`, `pk_test_history_stat`). The file has a comment that explains `unknown_count` and the missing foreign keys.
   - `report_build_category`: `report_uuid uuid not null`, `name varchar(255) not null`, `count int not null`, `primary key (report_uuid, name)`.
   - `test_history`: `id bigint generated by default as identity primary key`, `path varchar(255) not null`, `history_id varchar(255) not null`, `report_uuid uuid not null`, `build_order bigint not null`, `test_uid varchar(64) not null`, `status varchar(16)`, `status_details varchar(4000)`, `start_ms bigint`, `stop_ms bigint`, `duration_ms bigint`.
   - `CREATE UNIQUE INDEX IF NOT EXISTS ux_test_history_report_hid ON test_history (report_uuid, history_id)` and `CREATE INDEX IF NOT EXISTS ix_test_history_path_hid_order ON test_history (path, history_id, build_order)`.
   - `test_history_stat`: `path varchar(255) not null`, `history_id varchar(255) not null`, `failed`, `broken`, `skipped`, `passed`, `unknown_count`, `total` as `integer not null default 0`, `primary key (path, history_id)`. The column is `unknown_count`, not `unknown`, because UNKNOWN is a keyword in H2. The entity field stays `unknown` (`@Column(name = "unknown_count")`).
3. Check: `FlywayH2MigrationTest` still passes with the new file. `MigrationChecks` has a list of both migration files and eight tables; the "SQL runs again" check runs both files and checks that the unique key of `report_build` still rejects a duplicate.

### Create Entities - `ru.iopump.qa.allure.entity`
1. `ReportBuildEntity` (`@Entity @Table(name = "report_build")`): fields as in the diagram. `@Id UUID reportUuid` with `@Column(name = "report_uuid")`. Explicit `@Column(name = ...)` for all snake-case names that Spring's naming strategy would map differently. `createdAt` is `Instant`.
2. `ReportBuildCategoryEntity` (`report_build_category`) with `@EmbeddedId ReportBuildCategoryId(reportUuid, name)` and `count`.
3. `TestHistoryEntity` (`test_history`): `@Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id`. `statusDetails` is truncated to 4000 characters by a static factory (`TestHistoryEntity.of(...)`), not by the setter.
4. `TestHistoryStatEntity` (`test_history_stat`) with `@EmbeddedId TestHistoryStatId(path, historyId)`.
5. Constraints: Hibernate `validate` must pass; column lengths match the migration.

### Create Repositories - `ru.iopump.qa.allure.repo`
1. `ReportBuildRepository`: `existsById` (inherited), `Optional<Long> maxBuildOrder(path)` (`@Query("select max(b.buildOrder) from ReportBuildEntity b where b.path = :path")`), `List<ReportBuildEntity> findTop20ByPathOrderByBuildOrderDesc(path)`, bulk `int deleteByPathAndBuildOrderLessThanEqual(path, order)` as `@Modifying(flushAutomatically = true, clearAutomatically = true) @Query`, `deleteAllInBatch()` (inherited).
2. `ReportBuildCategoryRepository`: `findByIdReportUuidIn(Collection<UUID>)`, bulk delete `deleteByBuildPathAndBuildOrderLessThanEqual(path, order)` (JPQL with a sub-select of `ReportBuildEntity`; it must run before the build delete), `deleteAllInBatch()`.
3. `TestHistoryRepository`: native query "last 20 rows per `history_id` of a path" with `ROW_NUMBER() OVER (PARTITION BY history_id ORDER BY build_order DESC)` and `WHERE rn <= :depth`, as `findNewestPerHistoryId(path, depth)`, returning the entity columns ordered by `history_id`, then `build_order` desc; bulk delete `deleteByPathAndBuildOrderLessThanEqual(path, order)`; `deleteAllInBatch()`.
4. `TestHistoryStatRepository`: `findByIdPath(path)`; save by `saveAll`.

### Implement Service - `ru.iopump.qa.allure.service.HistoryService`
1. Dependencies: the four repositories, `ObjectMapper`, `@Value("${allure.history.keep-builds:50}") long keepBuilds` (constructor injection; reject `< 1` at start with `IllegalArgumentException`).
2. `Optional<Path> writeSnapshot(String path, Function<UUID, String> reportIndexUrl, Path targetRoot)`:
   - Read the newest 20 builds of the path. If none: return `Optional.empty()` and write nothing.
   - Create `targetRoot/history/`. Write `history-trend.json`, `duration-trend.json`, `retry-trend.json`, `categories-trend.json`: arrays, newest first. Item shape as the generator writes it (checked in the code): history trend `{"data": {failed, broken, skipped, passed, unknown, total}, "buildOrder", "reportUrl", "reportName"}`; duration trend `{"buildOrder","reportUrl","reportName","data":{"duration": n}}`; retry trend `data: {"run": n, "retry": n}`; categories trend `data: {<category name>: count}`. `buildOrder` = `executor_build_order` (may be null). `reportUrl` = `reportIndexUrl.apply(uuid)` (null when the report is gone).
   - Write `history.json`: a map `history_id -> {"statistic": {...6 counts...}, "items": [ {"uid","reportUrl","status","statusDetails","time":{"start","stop","duration"}} ... ]}`. Items newest first (by `build_order` desc, so by the native query order). `reportUrl` = `reportIndexUrl.apply(uuid)` + `#testresult/` + uid when the URL is not null (use the same rule as `HistoryPlugin.createReportUrl`: `index.html` suffix gives `...index.html#testresult/<uid>`, else `.../#testresult/<uid>`), else null. Status is the lower-case Allure status string (`failed`, `passed`, ...).
   - Return the path `targetRoot` (the folder that holds `history/`).
3. `GeneratedHistory readGenerated(Path reportDir)`: reads the five files of `reportDir/history/`. A missing file, a file that is not valid JSON, or a file of the wrong kind (not an object for `history.json`, not a non-empty array for the trends) is an `IllegalStateException` with the file name (the generator always writes them). Keep this as the only place that reads the report folder.
4. `@Transactional void saveFinalBuild(ReportEntity entity, GeneratedHistory generated, ExecutorInfo executor)` (the prefix is `executor.getReportUrl()`; a blank value gives `IllegalArgumentException`):
   - If `ReportBuildRepository.existsById(entity.getUuid())`: return.
   - `buildOrder = maxBuildOrder(path).orElse(0) + 1`.
   - Insert `ReportBuildEntity` from item 0 of the four trend files (statistic, `duration`, `run`/`retry`, `buildOrder` as `executorBuildOrder`, `reportName`) and from the `ExecutorInfo` argument (`executor_name`, `executor_type`, `build_name`, `build_url`, each cut to its column length). `created_at` is `entity.getCreatedDateTime()` as a UTC `Instant`.
   - Insert one `ReportBuildCategoryEntity` for each entry of `data` of item 0 of `categories-trend.json`.
   - For each `history_id` in `history.json` whose item 0 `reportUrl` starts with `executorReportUrlPrefix`: insert one `TestHistoryEntity` (uid, status, truncated details, time fields) and replace the `TestHistoryStatEntity` with the six counts of the new `statistic`. Use `saveAll`. `hibernate.jdbc.batch_size: 50` is set in `application.yaml`; it helps the category and statistic rows. The `test_history` inserts use an identity key, and Hibernate cannot batch them.
   - Retention (when `buildOrder - keepBuilds >= 1`): delete `test_history`, then `report_build_category` (by the uuids of the builds to delete), then `report_build` of the path with `build_order <= buildOrder - keepBuilds`.
   - The caller saves `ReportEntity` in the same transaction (see `generate`): `saveFinalBuild` is called from a `TransactionTemplate` or from a new `@Transactional` method of a bean, because a call inside the same bean does not open a transaction. Decision: the `TransactionTemplate` in `JpaReportService`.
5. `@Transactional void deleteAll()`: delete rows of `report_build_category`, `test_history`, `report_build`, `test_history_stat` (bulk).
6. Constraints: no vendor SQL functions; no `ON CONFLICT`; no `Instant`/text conversion that differs between H2 and PostgreSQL (use JPA types). Read-only methods are `@Transactional(readOnly = true)`.

### Update Service - `ru.iopump.qa.allure.service.JpaReportService`
1. Constructor: add `HistoryService history` and `PlatformTransactionManager transactionManager` (the constructor builds the `TransactionTemplate`). Update the places that create the service (tests that build it by hand, if any; `ApiTokenServiceTest` and `ResultsWebControllerTest` use mocks).
2. `generate(...)`:
   - `@Transactional(propagation = Propagation.NOT_SUPPORTED)` on `generate`, so no transaction of the caller holds the history save. `generate` takes the per-path lock (`ReentrantLock.lock()`, release in `finally`) and calls the private `generateLocked`. The lock covers the snapshot, the generation, the save transaction and the steps after the commit.
   - Remove `copyHistory` and its call (`:262-264`) and the method (`:359-375`). Remove the `historyO` list handling.
   - Before the generation: `Optional<Path> snapshot = history.writeSnapshot(reportPath, uuid -> alive.contains(uuid) ? indexUrl(baseUrl, uuid) : null, reportsDir.resolve("history").resolve(uuid.toString()))`, where `alive` = the uuids of `repository.findByPath(reportPath)` and `indexUrl(baseUrl, uuid)` = `baseUrl + str(reportsDir.resolve(uuid.toString())) + "/index.html"` (the same string that `addExecutionInfo` writes; extract it to one private method and use it in both places).
   - Pass `resultDirs` + the snapshot folder to `reportGenerator.generate` as before. Delete the snapshot folder in `finally` (as now).
   - After a successful generation: `GeneratedHistory g = history.readGenerated(destination)` (inside the same `try` as the generation, so the `finally` clean-up still runs). Then, in one `TransactionTemplate.executeWithoutResult` block: `repository.saveAndFlush(newEntity)`, `history.saveFinalBuild(newEntity, g, safeExecutorInfo)` and the "disable prev report" step (`repository.findOneByUuid(prev uuid)`, then `setActive(false)`; this replaces the change of a detached entity). If the block throws a `RuntimeException`, delete the new report folder (`deleteQuietly(destination)`) and rethrow. After the commit: `redirection.mapRequestTo(...)`, then `handleMaxHistory(newEntity)`; if it changed the level of the new entity, save the level on the reloaded entity. `handleMaxHistory` now skips the new report when it lists the reports of the path.
   - A comment says: "FINAL generation: always writes history. W09 adds the live flag that skips the save."
3. `clearAllHistory()`: call `history.deleteAll()`. It takes no path lock (known limit). Delete the loop that removes the `history` folder of active reports. Keep `repository.deleteByActiveFalse()` and the folder deletion of the inactive entities. Update the Javadoc/comments.
4. `uploadReport`: no change in behavior. Add a comment: "An uploaded report writes no history rows (decision of the user, W03)."
5. `deleteByUuid`, `internalDeleteByUUID`, `deleteAll`, `deleteAllOlderThanDate`: unchanged. `handleMaxHistory`: unchanged, except that it ignores the new report in the list of the path (it now runs after the commit). They must not touch the history tables (a test checks it).
6. `deleteAll()` (the "delete everything" method) does not delete history rows (unchanged); `clearAllHistory` is the only API that does.

### Update Configuration
1. `src/main/resources/application.yaml`: under `allure:` add `history: keep-builds: 50` with a comment (builds kept for each path; the display depth is fixed at 20 by the generator, configurable after the fork change). Under `spring.jpa.properties` add `hibernate.jdbc.batch_size: 50` with a comment. Do not remove `allure.reports.history-level` (report folders). `AllureReportController.deleteAllHistory` gets an `@Operation` description text.
2. Docs: add the property to `README.md` and `docs/DOCKERHUB.md` only where `history-level` is already listed (a short line). A note on the upload API that uploaded reports write no history goes to the W13 docs. `W13-watcher-docs.md` has no list for it, so the note is only recorded here: **W13 docs must say "uploaded reports write no history"**.

### Create Tests
1. `HistoryServiceTest` (`@DataJpaTest`, Flyway on, as in the golden test setup):
   - `writeSnapshot` with no build returns empty and writes nothing.
   - 25 builds: max 20 items for each test, 20 trend points, newest first.
   - A deleted report (resolver returns null) gives `reportUrl = null` in items and trend points.
   - `saveFinalBuild` is idempotent for the same `report_uuid` (second call changes nothing).
   - Retention: 60 builds with `keepBuilds = 50`: 50 `report_build` rows, no `test_history` row of `build_order <= 10`, `test_history_stat` not trimmed.
   - A long `statusDetails` (5000 characters) is cut to 4000.
   - The same `history_id` in two paths does not mix.
   - `deleteAll` empties all four tables.
2. `GoldenHistoryTest` as in Approach step 5 (it has `sameAsUpstreamChain` and `depthIsTwenty`). `HistoryServiceTest` also has tests for the cut of long executor, build and category strings (`longNames`), for `keep-builds < 1`, and for a missing generated file.
3. `HistoryServicePostgresTest` (`@DataJpaTest`, `@Testcontainers(disabledWithoutDocker = true)`, PostgreSQL 17, Flyway on, `validate`, `keep-builds=5`): save, snapshot and retention on a real PostgreSQL (the native query uses `row_number()`). It is skipped when Docker is not available.
4. `JpaReportServiceSaveFailureTest` (Spring Boot test, `@MockitoSpyBean` on `HistoryService` and `ServeRedirectHelper`): when `saveFinalBuild` throws, the new folder is gone, `mapRequestTo` is never called, the old reports stay in the database, and no history row is added.
5. `JpaReportServiceHistoryTest` (Spring Boot test with H2 and a temp reports dir, with the real generator): three generations of one path, delete the newest `ReportEntity` with `deleteByUuid`, a fourth generation. The trend of the fourth report has 4 points; items of the deleted report have `reportUrl = null`. (This is acceptance criterion 1.) A second test: a failing generation (a results folder that makes the generator throw) leaves the history rows unchanged. A third test: `uploadReport` writes no history rows. A fourth: `clearAllHistory` empties the history tables.
6. Existing tests: adjust only what the constructor change or the removed `copyHistory` breaks. No test of `copyHistory` may stay.

## Norms
1. Annotation standards: entities with `@Entity`, `@Table(name = ...)`, `@Data` and `@NoArgsConstructor`/`@Builder` as `ReportEntity`; services with `@Service`, `@Slf4j`, constructor injection. Transactions with `@Transactional` or `TransactionTemplate`; read-only queries `readOnly = true`.
2. Dependency injection: constructor injection only, no field injection in main code. The `keep-builds` value is injected with `@Value` and checked in the constructor.
3. Exception handling: use the existing exceptions (`IllegalStateException`, `IllegalArgumentException`, `IOException`, `ResponseStatusException`). No new exception class is needed. Messages name the file or the path, never the SQL.
4. Data validation: `Preconditions` or `IllegalArgumentException` for arguments; the migration holds the lengths. Status details are cut by the factory, not by the database.
5. Logging: `log.info` once for each snapshot (path, builds, tests) and each saved build (uuid, build order, tests, deleted builds); `log.debug` for details. Do not log result text.
6. Migration: follow the README of `db/migration`. The file name comes from `date -u +V%Y%m%d_%H%M` at implementation time. Idempotent statements only. Never edit a file after it is merged.
7. SQL: plain SQL, unquoted lower-case names, no vendor functions, no `ON CONFLICT`. The native snapshot query must run on H2 (PostgreSQL mode) in the build and on PostgreSQL (not run in the JVM build).
8. Documentation: Javadoc on `HistoryService` public methods; comments explain the FINAL/live rule and the "no history for uploads" decision. Write docs in simple English.

## Safeguards
1. Functional constraints:
   - The database is the only history input. No code copies or moves a `history/` folder between reports. `copyHistory` and its move do not exist after this task (search the code for `copyHistory` and `moveDirectoryToDirectory`).
   - The trend survives the deletion of the newest report (acceptance criterion 1).
   - History files that the database gives equal the files of the upstream folder chain for the same result sets (acceptance criterion 2, the golden test).
   - Only `generate` writes history. `uploadReport` writes none (user decision).
2. Performance constraints:
   - The snapshot is one native query for the items plus one for the builds and one for the categories of the path. The save uses batch inserts in one transaction.
   - Measure with 500 tests and 50 builds in the implementation; if the snapshot takes more than 1 s, report it in the canvas sync (design 6.6). No fix is required in W03. **Status: not measured in W03.** A later task or the native check (W16) can measure it.
3. Security constraints:
   - No user input goes into SQL text: all values are bound parameters. `path` is a bound parameter.
   - The snapshot folder is under `reportsDir/history/<random uuid>`; no user-chosen name in the path.
4. Integration constraints:
   - The fork (`allure-generator`) and `FORK.md` do not change. The five history file names and shapes are the interface.
   - `AllureProperties`, `ReportEntity` and the REST API types do not change. `DELETE /api/report/history` keeps its response type.
   - The native image is not built here (W16). The new code uses plain JPA and `JsonNode`, so no new reflection hints are expected. W16 must check the native metadata for the six new entities (`ReportBuildEntity`, `ReportBuildCategoryEntity`, `ReportBuildCategoryId`, `TestHistoryEntity`, `TestHistoryStatEntity`, `TestHistoryStatId`) and the native query.
5. Business rule constraints:
   - A report that is deleted keeps its history rows. Only `clearAllHistory` and the retention delete history rows. No code path of report deletion (`deleteByUuid`, `internalDeleteByUUID`, `deleteAll`, `deleteAllOlderThanDate`, `handleMaxHistory`, the cleanup job) touches the history tables.
   - Retention keeps `allure.history.keep-builds` builds for each path (default 50). The display depth is 20 and is fixed by the generator (Q9).
   - A failed generation leaves the database unchanged. The save is in one transaction with `ReportEntity`. When the save fails, the new report folder is deleted, the request mapping is not made, and the old reports stay as they were.
   - `clearAllHistory` and a running generation of the same path can race (single instance, best effort): history rows that are committed just after the delete stay until the next call.
   - Links are computed at snapshot time from the current base URL. A deleted report gives `reportUrl = null`.
6. Exception handling constraints:
   - A missing or unreadable generated history file fails the generation with a clear message (file name). Nothing is written to the database in that case.
   - The messages do not show database internals.
7. Technical constraints:
   - No `ON CONFLICT`, no vendor SQL, no quoted names (Q15 and the W00 README). Upserts are done in JPA in one transaction.
   - One SQL file for the schema; Hibernate `validate` must pass on start. The H2 URL flags stay as they are.
   - `./gradlew build` (JVM, all tests) passes. No native build (blocked by the work configuration until W16). Build note: run Gradle with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`.
8. Data constraints:
   - `path` and `history_id` are `varchar(255)`; `test_uid` is `varchar(64)`; `status_details` is `varchar(4000)`, cut by the factory. Executor name and type, build name, report name and category name are `varchar(255)`, build URL is `varchar(1024)`; `saveFinalBuild` cuts them. `created_at` is `timestamptz`. The column `unknown_count` replaces `unknown` (H2 keyword).
   - Unique `(report_uuid, history_id)` in `test_history` and unique `(path, build_order)` in `report_build`. All keys include `path` where they can mix paths.
   - A result without `historyId` has no row (the generator skips it).
9. API constraints:
   - No new endpoint. `DELETE /api/report/history` now clears history rows (and inactive reports, as before); its description text is updated to say so. The upload API writes no history: W13 docs must say it.
   - Known quirks that stay unchanged and are not in scope: the second `isBlank(getReportName())` check in `addExecutionInfo` sets `setName`; `prevEntity.ifPresent(e -> e.setActive(false))` changes a detached entity.
