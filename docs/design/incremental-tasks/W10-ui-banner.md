# W10: Runs UI and live banner

**Depends on:** W09  
**Design:** `../incremental-runs.md`, Section 14  
**Estimate (agent time):** 10-15 min

## Scope

- `/app/runs` page and navigation entry (JTE).
- A static Allure plugin that shows "Run in progress: N results, updated hh:mm" and a reload button when `version.json` changes.
- Abort and complete buttons: `/app/runs/**` actions with the session login and CSRF, for non-guest users. They are not run API calls, so the token-only rule (Q3) does not apply to them.

## Acceptance criteria

- [x] The banner shows the counts and offers a reload when a new version exists.
- [x] The buttons need the right role.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06 (orchestrator, unattended): The banner plugin `live-run` is only in live reports (`loadPlugins` filter).
- 2026-12-06 (orchestrator, unattended): `data/live-run.json` is added as a zip entry by `LiveReportGenerator`.
- 2026-12-06 (orchestrator, unattended): The banner polls `../version.json` every 10 s while the page is visible, and stops on 404.
- 2026-12-06 (orchestrator, unattended): The `/app/runs` list has at most 200 rows, with htmx refresh every 5 s.
- 2026-12-06 (orchestrator, unattended): Abort and complete buttons show for non-guest users, with CSRF through `mutationAuthorizationManager`.
- 2026-12-06 (orchestrator, unattended): Anonymous users may view the runs list (same as `/app/reports`).
