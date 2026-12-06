# Database migrations (Flyway)

All schema changes are Flyway migrations in this folder. Hibernate only validates (`ddl-auto: validate`).
The first file is the baseline: it makes the whole schema on an empty database.

## One file = one change, PostgreSQL SQL that also runs on H2
- H2 runs with `MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH`. Write PostgreSQL SQL.
  It must run unchanged on both.
- Never quote identifiers. Unquoted names are lower case on both databases; a quoted name is case-sensitive.
- No `ON CONFLICT (cols) ...` (H2 rejects a conflict target) and no `ON CONFLICT ... DO UPDATE`.
  Use `ON CONFLICT DO NOTHING` or `INSERT ... SELECT ... WHERE NOT EXISTS (...)`.
- Default schema only. No schema prefix.

## File names
- `V<YYYYMMDD>_<HHmm>__<description>.sql`, UTC. Make the prefix with: `date -u +V%Y%m%d_%H%M`
- Never use "highest number + 1". Flyway reads `_` as `.`: `V20261206_1530` is version `20261206.1530`.
- `out-of-order` is on: a later merge with an older timestamp still runs. Never edit a file that was merged
  (validate-on-migrate fails at start).

## Safe to run again
- `IF NOT EXISTS` / `IF EXISTS` on CREATE TABLE, CREATE INDEX, ADD COLUMN, DROP ...
- Constraints: `DROP CONSTRAINT IF EXISTS x;` then `ADD CONSTRAINT x ...;`
- Inserts do not duplicate; updates have a WHERE that skips rows already updated.
- These forms hide an unexpected database state. Give each index and constraint a unique, descriptive name,
  and review each migration.

## Empty database only
- There is no baseline-on-migrate. The server starts only on an empty database or on a database that these
  migrations made. Flyway stops the start on a non-empty schema without its history table.
- An old `ddl-auto` store (including `./allure/db*` made with the old URL) is not supported. Delete it.
