# SPDD Analysis: W00 Flyway with one baseline migration (D6)

## Original Business Requirement

# W00: Flyway with one baseline migration (D6)

**Depends on:** nothing
**Design:** `../incremental-runs.md`, Section 9 (D6), Q14, Q15
**Estimate (agent time):** 5-10 min

New deployment (Decided (user, 2026-12-06)): Flyway always starts on an empty database. There is no
database made by `ddl-auto` to take over.

## Scope

- H2 URL `jdbc:h2:file:./allure/db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`
  (the flag set of the H2 2.5.252 documentation, Q14). Unquoted identifiers are lower case, as in PostgreSQL.
- Change the URL in `application.yaml`, the README property table and `docker-compose-h2.yml`.
- A start check: an H2 URL without `MODE=PostgreSQL` and `DATABASE_TO_LOWER=TRUE` stops the start with a
  clear message (no automatic change of the URL).
- Keep `H2Dialect`. `UserEntity.role` gets `@JdbcTypeCode(SqlTypes.VARCHAR)` (the baseline makes `varchar(16)`
  on both databases).
- Boot 4.2 Flyway starter, `flyway-database-postgresql`.
- `src/main/resources/db/migration/`, file names `V<YYYYMMDD>_<HHmm>__<description>.sql` from `date -u +V%Y%m%d_%H%M` (UTC).
- **One baseline migration** that creates the schema of the 4 current entities from scratch. Lower-case,
  unquoted names; descriptive constraint and index names.
- `out-of-order: true`; `validate-on-migrate` stays on. No `baseline-on-migrate`, no `baseline-version`.
- Statements safe to run again: `IF NOT EXISTS` / `IF EXISTS`; `DROP CONSTRAINT IF EXISTS` then `ADD CONSTRAINT`; inserts `ON CONFLICT DO NOTHING` without a conflict target or `INSERT ... SELECT ... WHERE NOT EXISTS` (Q15).
- `hibernate.ddl-auto: validate`.
- `db/migration/README.md` with the convention (design section 9.6).
- Delete `migration.sql`. None of its steps is imported (the baseline already has them).
- `db/migration/*` in `RESOURCE_PATTERNS` of `NativeImageHints` (no native build here).

## Out of scope

- No converge migration, no upgrade from a `ddl-auto` store, no fix of old H2 column types (new deployment).
- No hygiene unit test (decision of the user).
- No native build (done in W16).

## Acceptance criteria

- [ ] The full test suite passes with the new H2 URL.
- [ ] Empty H2 and empty PostgreSQL (Testcontainers, skipped without Docker): migrate, then Hibernate
      validate passes. This also proves that `H2Dialect` validates the lower-case names of the new URL.
- [ ] Running the migrations a second time changes nothing.
- [ ] `migration.sql` is deleted.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Domain Concept Identification

### Existing Concepts (from codebase)
- `ReportEntity`: one generated report. Table `report_entity` (no `@Table`). It has `@Column(columnDefinition=...)` defaults for `size`, `version` and `build_url`.
- `UserEntity`: table `app_user`. Role is an `@Enumerated(STRING)` column. It is the parent of the token table.
- `ApiTokenEntity`: table `app_api_token`. It has a foreign key to `app_user`, a unique `token_hash`, and index `idx_api_token_lookup`.
- `SystemSettingsEntity`: table `app_system_settings`. It is a singleton row with a fixed id.
- `migration.sql` (repository root): a manual reference script. It is replaced by the baseline and deleted.
- `NativeImageHints.RESOURCE_PATTERNS`: the list of class path resources for the native image.
- `spring.datasource.url` and `spring.jpa.hibernate.ddl-auto: update` in `application.yaml`. README and `docker-compose-h2.yml` show the old URL.

### New Concepts Required
- Flyway migration set (`db/migration/`) with one baseline file and a README of the convention.
- H2 URL start check: a guard that stops the start for an H2 URL without the two required flags.
- Migration tests: Flyway on empty H2 and on empty PostgreSQL (Testcontainers), then Hibernate `validate`, then a second run.

### Key Business Rules
- The server only runs on an empty database or on a database that the migrations made (no baseline-on-migrate).
- One SQL text runs unchanged on H2 (PostgreSQL mode) and PostgreSQL: no quoted identifiers, no `ON CONFLICT (cols)`, no `DO UPDATE`.
- Every statement is safe to run again.
- The `DATABASE_TO_LOWER` flag must not change after a database exists, so the check stops the start and does not change the URL.
- Hibernate only validates. It does not check indexes or constraints.

## Strategic Approach

### Solution Direction
- Flyway makes the schema. Hibernate validates it. The four tables are written by hand as PostgreSQL SQL, from a Hibernate schema export on both databases, with the common form kept (design 9.4).
- The H2 URL moves to PostgreSQL mode in the default setting, the README, and the compose file.
- The start check runs before Flyway and before the datasource is used.
- All decisions are agreed (design Section 9, Q14, Q15). No new design decision is open.

### Key Design Decisions
- Check for the URL: a Spring Boot component that reads `spring.datasource.url` early (an `EnvironmentPostProcessor` or an `ApplicationListener<ApplicationEnvironmentPreparedEvent>`, or a bean that the Flyway initializer depends on) → proposal: the earliest simple option that GraalVM supports. W16 re-checks it. The implementation decides the final choice.
- Test datasources: existing tests use `jdbc:h2:mem:...` without the flags and `ddl-auto=create-drop` (for example `LastLoginIntegrationTest`, `AlwaysOnAuthIntegrationTest`, `UserDeletionDataJpaTest`). → proposal: change the test URLs to the PostgreSQL mode flags, and keep `create-drop` with `spring.flyway.enabled=false` in those tests (they test security, not schema), or move them to Flyway + `validate`. The start check must pass for them (or must apply only to the real start). The AC "full test suite passes with the new H2 URL" is met this way.
- `UserEntity.role` as `varchar(16)` through `@JdbcTypeCode(SqlTypes.VARCHAR)` → agreed (design 9.2).
- Baseline source: a schema export on both databases, a diff, the common form → agreed (design 9.4). `columnDefinition` defaults such as `bigint not null default '0'` must give the same type in the baseline.

### Alternatives Considered
- Liquibase, or `ddl-auto: update` → rejected (design 9.1).
- `PostgreSQLDialect` on H2, a `{vendor}` migration folder, automatic URL change → rejected (design 9.2).

## Risk & Gap Analysis

### Requirement Ambiguities
- Start check and tests: the task says "an H2 URL without the flags stops the start". It does not say whether the check also applies to test contexts with an in-memory H2 URL. Assumption (source: AC 1, "full test suite passes with the new H2 URL"): the check applies to every `jdbc:h2:` URL, and the tests move to the new flags. The implementation proposes the final form.
- Which tests use Flyway: the task does not say if the existing integration tests keep `create-drop`. Assumption: yes, with Flyway disabled for them; the new migration tests cover Flyway + validate.
- Test dependencies for PostgreSQL (`testcontainers-postgresql`, `spring-boot-testcontainers`) are named in design 9.8, not in the task. Assumption (source: design 9.8): add them as test dependencies. The "skipped without Docker" rule uses `@Testcontainers(disabledWithoutDocker = true)`.
- Fresh file name time stamp: the implementation runs `date -u +V%Y%m%d_%H%M` and uses the result.

### Edge Cases
- H2 `columnDefinition` with `default '0'` on `size` and `version` (`report_entity`): the baseline must give a type that Hibernate `validate` accepts (`bigint`, `integer`). Types are what `validate` compares.
- `timestamp(6)` for `LocalDateTime` and `timestamp(6) with time zone` for `Instant` must match on both databases.
- `report_entity.url` and `path` are `varchar(255)`. `@NotEmpty` is not a database constraint.
- `SystemSettingsEntity` singleton row: is the seed row created by the application code or by the baseline? Assumption: the application seeds it as now (the task has no seed in scope). If the code needs a seed row in the baseline, use `INSERT ... WHERE NOT EXISTS`. The implementation checks the seeding code.
- A second run of the migrations: Flyway skips applied versions, so "changes nothing" is tested by running the SQL file twice by hand on the same database (the SQL is idempotent by itself) and by calling `migrate` twice.
- Operators with an existing `ddl-auto` store: Flyway stops with "non-empty schema" (wanted, design 9.1). Document this in the README of the migrations and the property table.

### Technical Risks
- `DATABASE_TO_LOWER=TRUE` with `H2Dialect` under `validate`: the metadata names must match. This is an acceptance item, and it is verified by the test, not assumed.
- Spring Boot 4.2 moved Flyway auto configuration to `spring-boot-starter-flyway`. Use that exact starter (design 9.4).
- The H2 file database that a test or developer made before with the old URL: delete `./allure/db*` locally (the old store has an upper case schema and is unreadable with the flag).
- GraalVM: the Flyway resources and service loader are checked in W16, not here.
- `ON CONFLICT` in regular mode H2 is rejected, which is why the start check is a hard stop.

### Acceptance Criteria Coverage
| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | Full test suite passes with the new H2 URL | Yes | Existing tests use `jdbc:h2:mem` URLs without flags; they must change (see ambiguities) |
| 2 | Empty H2 and empty PostgreSQL: migrate, then validate | Yes | PostgreSQL by Testcontainers, skipped without Docker; this run may not execute locally |
| 3 | Second run changes nothing | Yes | Test: migrate twice, and run the SQL again by hand |
| 4 | `migration.sql` is deleted | Yes | Also remove references in docs if any (`docs/design` mentions only) |

## Open questions

None. Every point above has an answer or a proposal from the task, design Section 9, Q14, Q15, or the code.
