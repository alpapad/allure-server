# W09: Live render (D5, D9)

**Depends on:** W08, W06  
**Design:** `../incremental-runs.md`, Section 8 (D5), section 11, Q10  
**Estimate (agent time):** 15-20 min

## Scope

- A separate live generator: no GA, no Jira/Xray/YouTrack export, never writes history.
- A bounded executor (`max-concurrent` 1), single-flight for each run.
- Dirty + lazy policy: render only when a viewer asks and the last render is older than `min-interval` (30 s, adaptive); optional keep-warm (off).
- Versioned live outputs `/allure/runs/{id}/v{n}/` with a pointer, and `/allure/runs/{id}/version.json`.
- A "rendering, N results so far" page before the first render.

## Acceptance criteria

- [x] No render when nobody looks.
- [x] At most one render at a time for each run.
- [x] The final render is never blocked by a live render.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): Live outputs are zips `live/v<n>.zip` with their own handle cache and their own resolver (`LiveVersionStore`, `LiveArchiveResolver`).
- 2026-12-06 (orchestrator, unattended): Live always uses stable uids.
- 2026-12-06 (orchestrator, unattended): The live generator excludes the plugins `jira` and `xray`, has no listeners, and never writes history.
- 2026-12-06 (orchestrator, unattended): Dirty and interval rules use `live_attempted_at`: a run is dirty when `last_file_at >= live_rendered_at`, or when no version is published and it has a result. The interval counts from the later of `live_rendered_at` and `live_attempted_at`, so a failed render is retried after the interval.
- 2026-12-06 (orchestrator, unattended): Viewer signals are kept in memory only. A poll writes nothing to the database.
- 2026-12-06 (orchestrator, unattended): The pointer moves by one conditional native update (OPEN only, higher version only). It never changes `updated_at`.
- 2026-12-06 (orchestrator, unattended): The entry of a COMPLETED run redirects to the final report, and the live zips are deleted after the COMPLETED commit (best effort).
- 2026-12-06 (orchestrator, unattended): Keep-warm is off by default.
- 2026-12-06 (orchestrator, unattended): `data/live-run.json` and the banner are left to W10.
