# W00: Flyway with one baseline migration (D6)

## Requirements

Replace `ddl-auto: update` with Flyway. One baseline migration makes the schema of the four current entities on an empty database. The same SQL file runs unchanged on H2 (PostgreSQL mode) and on PostgreSQL. Hibernate only validates the schema.

Boundary: a new deployment only. Flyway starts on an empty database. There is no converge migration, no upgrade from a `ddl-auto` store, no `baseline-on-migrate`, no `baseline-version`, no hygiene unit test, no native build (W16).

## Entities

```mermaid
classDiagram
direction TB

class ReportEntity {
    +UUID uuid
    +LocalDateTime createdDateTime
    +String url
    +String path
    +boolean active
    +long level
    +long size
    +int version
    +String buildUrl
}
class UserEntity {
    +UUID id
    +long version
    +String username
    +String displayName
    +UserRole role
    +Instant createdAt
    +String passwordHash
    +boolean passwordTemporary
    +boolean blocked
    +boolean mainAdmin
    +Instant lastLoginAt
}
class ApiTokenEntity {
    +UUID id
    +long version
    +UserEntity user
    +String name
    +String tokenHash
    +String tokenLookup
    +Instant createdAt
    +Instant expiresAt
    +Instant lastUsedAt
    +Instant revokedAt
}
class SystemSettingsEntity {
    +UUID id
    +long version
    +boolean requireApiAuth
    +Instant updatedAt
    +String updatedByUsername
}
class H2UrlGuard {
    +postProcessEnvironment(env, app)
}
class V_baseline_sql {
    report_entity
    app_user
    app_api_token
    app_system_settings
}

UserEntity "1" -- "0..*" ApiTokenEntity : owns
V_baseline_sql --> ReportEntity : creates table
V_baseline_sql --> UserEntity : creates table
V_baseline_sql --> ApiTokenEntity : creates table
V_baseline_sql --> SystemSettingsEntity : creates table
H2UrlGuard --> V_baseline_sql : runs before Flyway
```

Only one entity changes: `UserEntity.role` gets `@JdbcTypeCode(SqlTypes.VARCHAR)`. No other entity change. The singleton settings row is not seeded by the baseline (see Approach).

## Approach

1. Schema management:
   - Flyway makes the schema (`classpath:db/migration`). `spring.jpa.hibernate.ddl-auto: validate`. Hibernate checks tables, columns and types, not indexes or constraints.
   - `spring.flyway.out-of-order: true`. `validate-on-migrate` stays at its default (`true`). Nothing else is set (no baseline options, no `schemas`).
   - On a non-empty schema without `flyway_schema_history`, Flyway stops the start. This is wanted (design 9.1). Document it.
2. One SQL dialect:
   - H2 URL: `jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`. Keep `spring.jpa.database: H2` (`H2Dialect`).
   - The baseline is PostgreSQL SQL: no quoted identifiers, no schema prefix, no `ON CONFLICT (cols)`, no `DO UPDATE`.
   - Types that `validate` compares: `uuid`, `timestamp(6)` for `LocalDateTime`, `timestamp(6) with time zone` for `Instant`, `boolean`, `varchar(n)`, `bigint`, `integer`.
   - `role` is `varchar(16)`. `@JdbcTypeCode(SqlTypes.VARCHAR)` stops `H2Dialect` from expecting an H2 `ENUM`.
3. Baseline source (design 9.4): the baseline is written by hand in the common PostgreSQL form of Operations step 4. No Hibernate schema export is made (decision of the implementation). The checks are: Flyway migrate and Hibernate `validate` on empty H2 (new URL) and on empty PostgreSQL (Testcontainers), and a re-run check of the baseline SQL with rows present (Step 8). The file name is `V20261206_1610__baseline.sql`.
4. `columnDefinition` defaults (read from the code): `ReportEntity.size` is `bigint not null default '0'`, `version` is `int not null default '0'`, `buildUrl` is `varchar(255) not null default ''`. `UserEntity` and `ApiTokenEntity` and `SystemSettingsEntity` `version` is `bigint default 0`. These only affect DDL that Hibernate makes. Under `validate` only the type counts. So the baseline writes `bigint NOT NULL DEFAULT 0`, `integer NOT NULL DEFAULT 0`, `varchar(255) NOT NULL DEFAULT ''`. Keep the entity `columnDefinition` text unchanged (no refactor).
5. Seeding (read from the code): `SystemSettingsService` seeds the row `SINGLETON_ID` at start (`ApplicationRunner`, `seedIfAbsent`, with a race guard on the primary key). `UserSeeder` seeds users. Both stay. The baseline has no `INSERT`. The assumption of the analysis is confirmed.
6. Start check (`H2UrlGuard`): an `EnvironmentPostProcessor` that reads `spring.datasource.url`. If the value starts with `jdbc:h2:` and does not contain both `MODE=PostgreSQL` and `DATABASE_TO_LOWER=TRUE` (case-insensitive compare of the flag names and values), it throws `IllegalStateException` with a clear message. It runs before any bean exists, so before Flyway and Hibernate. If the property is not set (for example `@DataJpaTest`, which replaces the data source with its own embedded H2), the check does nothing. No automatic change of the URL.
   - Register in `META-INF/spring.factories` (the key `org.springframework.boot.EnvironmentPostProcessor` in Boot 4; the implementation confirms the exact key of Boot 4.2 and the package of the interface, and checks `src/main/resources/META-INF` for the existing file). GraalVM re-check is W16.
7. Tests:
   - Existing tests with `jdbc:h2:mem:...;DB_CLOSE_DELAY=-1`, `create-drop` stay on `create-drop`. Their URL gets `;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`, and they get `spring.flyway.enabled=false`. They test security, not schema. The guard would fail them without the flags, so the URL change is required. With these flags `H2Dialect` + `create-drop` makes lower-case names, which is the production situation.
   - New tests cover Flyway + `validate` and the second run.

## Structure

### Inheritance Relationships
1. `H2UrlGuard` implements `org.springframework.boot.EnvironmentPostProcessor` (Boot 4.2 package; the implementation checks).
2. No new entity or repository class.

### Dependencies
1. `build.gradle`: `implementation 'org.springframework.boot:spring-boot-starter-flyway'`, `runtimeOnly 'org.flywaydb:flyway-database-postgresql'` (H2 support is in `flyway-core`). Test: `testImplementation 'org.testcontainers:testcontainers-postgresql'`, `testImplementation 'org.testcontainers:testcontainers-junit-jupiter'` (for `@Testcontainers` and `@Container`), `testImplementation 'org.springframework.boot:spring-boot-testcontainers'`. The PostgreSQL JDBC driver is already `runtimeOnly` in `gradle/dependencies.gradle` (the dependencies are in this file, not in `build.gradle`). All versions come from the BOM.
2. Flyway auto configuration (Boot) runs the migrations before the JPA `EntityManagerFactory`, so `validate` sees the migrated schema.
3. `H2UrlGuard` depends on nothing (reads `Environment` only).

### Layered Architecture
1. Configuration layer: `application.yaml`, `H2UrlGuard`, `NativeImageHints`.
2. Data access layer: SQL migrations in `src/main/resources/db/migration/`.
3. Exception handling: a start failure only (`IllegalStateException` at start). No REST path is affected, so no `GlobalExceptionHandler` change.

## Operations

### Step 1 - Update build.gradle
1. In `gradle/dependencies.gradle`, add the two main dependencies and the three test dependencies from Structure.
2. Constraint: no version numbers (BOM).

### Step 2 - Update application.yaml
1. `spring.datasource.url: "jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH"`.
2. `spring.jpa.hibernate.ddl-auto: validate` (keep the existing key form `hibernate.ddl-auto` under `jpa`).
3. Add `spring.flyway.out-of-order: true`.
4. Keep `spring.jpa.database: H2`.

### Step 3 - Update UserEntity
1. On `role` add `@JdbcTypeCode(SqlTypes.VARCHAR)` (`org.hibernate.annotations.JdbcTypeCode`, `org.hibernate.type.SqlTypes`). Keep `@Enumerated(EnumType.STRING)` and `@Column(nullable = false, length = 16)`.

### Step 4 - Create the baseline migration
1. Run `date -u +V%Y%m%d_%H%M`. File: `src/main/resources/db/migration/V20261206_1610__baseline.sql`.
2. Content (the code has exactly this content; `validate` on H2 and PostgreSQL proves it). Every statement is safe to run again. Names below are unique and descriptive:

```sql
CREATE TABLE IF NOT EXISTS report_entity (
    uuid uuid NOT NULL,
    created_date_time timestamp(6) NOT NULL,
    url varchar(255) NOT NULL,
    path varchar(255) NOT NULL,
    active boolean NOT NULL,
    level bigint NOT NULL,
    size bigint NOT NULL DEFAULT 0,
    version integer NOT NULL DEFAULT 0,
    build_url varchar(255) NOT NULL DEFAULT '',
    CONSTRAINT pk_report_entity PRIMARY KEY (uuid)
);

CREATE TABLE IF NOT EXISTS app_user (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    username varchar(128) NOT NULL,
    display_name varchar(128) NOT NULL,
    role varchar(16) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    password_hash varchar(128),
    password_temporary boolean NOT NULL DEFAULT false,
    blocked boolean NOT NULL DEFAULT false,
    main_admin boolean NOT NULL DEFAULT false,
    last_login_at timestamp(6) with time zone,
    CONSTRAINT pk_app_user PRIMARY KEY (id)
);
ALTER TABLE app_user DROP CONSTRAINT IF EXISTS uk_app_user_username;
ALTER TABLE app_user ADD CONSTRAINT uk_app_user_username UNIQUE (username);

CREATE TABLE IF NOT EXISTS app_api_token (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    user_id uuid NOT NULL,
    name varchar(128) NOT NULL,
    token_hash varchar(64) NOT NULL,
    token_lookup varchar(16) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    expires_at timestamp(6) with time zone,
    last_used_at timestamp(6) with time zone,
    revoked_at timestamp(6) with time zone,
    CONSTRAINT pk_app_api_token PRIMARY KEY (id)
);
ALTER TABLE app_api_token DROP CONSTRAINT IF EXISTS uk_app_api_token_token_hash;
ALTER TABLE app_api_token ADD CONSTRAINT uk_app_api_token_token_hash UNIQUE (token_hash);
ALTER TABLE app_api_token DROP CONSTRAINT IF EXISTS fk_app_api_token_user;
ALTER TABLE app_api_token ADD CONSTRAINT fk_app_api_token_user FOREIGN KEY (user_id) REFERENCES app_user (id);
CREATE INDEX IF NOT EXISTS idx_api_token_lookup ON app_api_token (token_lookup);

CREATE TABLE IF NOT EXISTS app_system_settings (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    require_api_auth boolean NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL,
    updated_by_username varchar(128),
    CONSTRAINT pk_app_system_settings PRIMARY KEY (id)
);
```

3. The `validate` tests on H2 and PostgreSQL check these points (all passed, no change of the SQL was needed): the column name `created_date_time` (Spring naming of `createdDateTime`), the `timestamp(6)` types on both databases, `level`/`size`/`version` as identifiers in PostgreSQL mode (they are not reserved; if H2 rejects one, record it and decide in the file, not by quoting), and that `H2Dialect` expects `uuid` (not `binary`) for `UUID`.
4. The index `idx_api_token_lookup` keeps the name of the entity `@Index`.
5. No `INSERT`. No quoted identifier. No schema prefix.

### Step 5 - Create db/migration/README.md
1. Copy the content of design section 9.6 (do not change the rules). Add one line to "Empty database only": an old `ddl-auto` store (including `./allure/db*` made with the old URL) is not supported; delete it.

### Step 6 - Create H2UrlGuard
1. Package `ru.iopump.qa.allure.config`. Method `postProcessEnvironment(ConfigurableEnvironment env, SpringApplication app)`.
2. Logic: `url = env.getProperty("spring.datasource.url")`; if `url == null` or not (lower case) starting with `jdbc:h2:` return. Upper-case the URL. If it lacks `MODE=POSTGRESQL` or `DATABASE_TO_LOWER=TRUE`, throw `IllegalStateException`. Message: names the URL, the two required flags, the full recommended URL, and says that the URL is not changed automatically and that `DATABASE_TO_LOWER` must not change on an existing database.
3. Register in `META-INF/spring.factories` (Approach 6).
4. Unit test `H2UrlGuardTest` (plain JUnit, `MockEnvironment`): no URL passes; PostgreSQL URL passes; H2 URL without flags throws; with only one flag throws; with both flags (any order, any case) passes.

### Step 7 - Update existing tests
1. In the 6 test classes that set `spring.datasource.url=jdbc:h2:mem:...;DB_CLOSE_DELAY=-1` append `;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH` and add `"spring.flyway.enabled=false"`.
2. `UserDeletionDataJpaTest` (`@DataJpaTest`, `create-drop`, no URL property): add `"spring.flyway.enabled=false"`. If `@DataJpaTest` on the embedded H2 breaks without the PostgreSQL mode flags, add `@AutoConfigureTestDatabase(replace = NONE)` with the URL with flags, and tell in the sync.
3. Tests that use the default URL (file `./allure/db`): they now use the new URL and Flyway + `validate` on a file database. Check that they pass (the full suite is AC 1). If the local `./allure/db*` files are old, delete them.

### Step 8 - Create the migration tests
1. `FlywayH2MigrationTest` (`@SpringBootTest`, package `ru.iopump.qa.allure.db`): an in-memory H2 with the three flags and a unique name, `spring.flyway.enabled=true`, `ddl-auto=validate`, JTE precompiled templates. The context starting proves migrate + validate (this also proves `H2Dialect` + lower-case names). Then the test runs the two common checks of `MigrationChecks` (point 3).
2. `FlywayPostgresMigrationTest`: `@Testcontainers(disabledWithoutDocker = true)`, `@Container @ServiceConnection static final PostgreSQLContainer` (`org.testcontainers.postgresql.PostgreSQLContainer`, image `postgres:17-alpine`); `spring.jpa.database=postgresql`, Flyway on, `validate`. Same two common checks as the H2 test.
3. `MigrationChecks` (package-private helper class in the same package, shared by both tests):
   - `assertSecondFlywayRunChangesNothing(Flyway)`: `flyway.migrate().migrationsExecuted` is zero.
   - `assertBaselineSqlRunsAgain(Connection)`: insert one `app_user` row and one `app_api_token` row; read the baseline SQL from the class path; run each statement (split at `;`) with `Statement.execute`; assert that it does not throw, that both rows still exist, that each of the four tables can be counted, and that a second `app_user` row with the same `username` still fails (the unique constraint is back).
4. The test for "start check stops the start" is the `H2UrlGuardTest` of Step 6.

### Step 9 - Update NativeImageHints
1. Add `"db/migration/*"` to `RESOURCE_PATTERNS`. No other change. No native build.

### Step 10 - Update documentation and compose
1. `README.md` property table (line near 574): the default of `spring.datasource.url` becomes the new URL. Add a sentence: for H2 the URL must have `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE`, else the start stops; Flyway starts on an empty database only; `ddl-auto` is `validate`. Also check the README for `ddl-auto` text.
2. `docker-compose-h2.yml` line 93: the commented override gets the new URL.
3. `docker-compose.yml` line 42: the comment says that `application.yaml` sets `ddl-auto: update`; change it to `validate` (and that Flyway makes the schema).

### Step 11 - Delete migration.sql
1. Delete `migration.sql` in the repository root. Search the repository (not `docs/design`) for references, and fix them.

### Step 12 - Run the checks
1. `./gradlew build` passes. No native build. PostgreSQL test is skipped without Docker; say so in the report if so.
2. Result of this task: the full `./gradlew build` passed (full suite, new H2 URL). `FlywayH2MigrationTest` and `FlywayPostgresMigrationTest` ran (Docker available, not skipped) and passed.

## Norms

1. Annotation standards: Lombok and JPA annotations as in the existing entities. `@JdbcTypeCode` is the only new annotation on an entity.
2. Dependency injection: none new; `H2UrlGuard` is not a bean (it runs before the context).
3. Exception handling: a wrong configuration stops the start with `IllegalStateException` and a message. No `GlobalExceptionHandler` change.
4. SQL: lower case unquoted names, upper case keywords, descriptive constraint names (`pk_`, `uk_`, `fk_`, `idx_`), safe to run again, PostgreSQL syntax only.
5. File names: `V<YYYYMMDD>_<HHmm>__<description>.sql` from `date -u +V%Y%m%d_%H%M`. Never edit a merged migration.
6. Logging: no new logging.
7. Documentation: README and `db/migration/README.md` in ASD-STE100 Simplified Technical English; code and identifiers as they are.
8. Tests: JUnit 5 and AssertJ as in the existing tests; Testcontainers test uses `disabledWithoutDocker = true`.

## Safeguards

1. Functional: the server starts only on an empty database or on one that the migrations made. No `baseline-on-migrate`, no `baseline-version`.
2. Functional: a second run of the migrations changes nothing (`migrationsExecuted == 0`, and the SQL file runs again without error, with rows present; the rows survive and a duplicate user name still fails).
3. Functional: `ddl-auto` is `validate`; no test or configuration of the production path uses `update` or `create-drop`. Only the security tests keep `create-drop`, with Flyway off.
4. Data: the baseline has no `INSERT`; the application seeds the settings row and the users.
5. Data: no quoted identifier; no `ON CONFLICT (cols)`; no `DO UPDATE`; no schema prefix; no vendor-specific type.
6. Data: do not change entity `columnDefinition` text, column names or table names. Only `UserEntity.role` changes.
7. Integration: the H2 flags are exactly `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`. `DATABASE_TO_LOWER` must not change on an existing database, so the guard stops the start and never edits the URL.
8. Integration: `H2Dialect` stays. `PostgreSQLDialect` on H2 and `{vendor}` folders are not used.
9. Security: the guard message shows the URL; strip a password if the URL has one in the query (`password=`), or print only the part before `;` and `?`.
10. Technical: no native build and no `nativeCompile`/`nativeTest` in this task (blocked until W16). Only the resource pattern is added.
11. Scope: no converge migration, no fix of old column types, no migration hygiene test, no run or history tables (W3, W7).
12. Exception handling: no business exception is added; the failure is a start failure only.
