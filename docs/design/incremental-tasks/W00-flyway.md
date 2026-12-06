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

- [x] The full test suite passes with the new H2 URL.
- [x] Empty H2 and empty PostgreSQL (Testcontainers, skipped without Docker): migrate, then Hibernate
      validate passes. This also proves that `H2Dialect` validates the lower-case names of the new URL.
- [x] Running the migrations a second time changes nothing.
- [x] `migration.sql` is deleted.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.
