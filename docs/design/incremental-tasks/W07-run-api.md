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

- [x] The status codes of section 10.2.
- [x] Concurrency test: parallel open/join and pushes from several clients give one run and all files.
- [x] A run call with a session login or Basic auth gets 401, also when `requireApiAuth` is false.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): Q19 decided: no `attempt` column and no per-run `idleTimeoutMinutes`; run identity is `(path, externalId)`.
- 2026-12-06 (orchestrator, unattended): token-only guard filter (`RunApiGuardFilter` and the `ApiTokenAuthentication` marker), because Spring answers 403 to a denied authenticated user and Q3 wants 401. A matcher `/api/run/**` -> `authenticated()` is the second layer.
- 2026-12-06 (orchestrator, unattended): the properties have the prefix `allure.run.*` in a new class `RunProperties`.
- 2026-12-06 (orchestrator, unattended): the full `app_run` table is created now; `app_run_batch` comes in W08.
- 2026-12-06 (orchestrator, unattended): no compaction in W07 (W08). A stop-gap `max-segments` of 20000 gives 413.
- 2026-12-06 (orchestrator, unattended): 429 for the maximum of open runs (section 10.2).
- 2026-12-06 (orchestrator, unattended): an archive entry over `max-file-bytes` gives 413 for the whole request (zip-bomb safety).
- 2026-12-06 (orchestrator, unattended): `FormContentFilter` is disabled (`spring.mvc.formcontent.filter.enabled: false`), so the raw body of a PUT is not read as form parameters.
- 2026-12-06 (orchestrator, unattended): path segment rules: a segment is not blank, not `.` or `..`, and has no `/`, `\` or control character.
