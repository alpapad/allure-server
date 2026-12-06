# W02: Clean up the fork

**Depends on:** W01  
**Design:** `../incremental-runs.md`, Section 4, Q7, Q8  
**Estimate (agent time):** 10-15 min

## Scope

- Drop the Google Analytics plugin, mail, and the dummy generator.
- Compile all kept plugins in; simplify `AllurePluginLoader` (no plugin jars).
- Drop InfluxDB/Prometheus export only if nobody reads `export/*.txt` (Q8).

## Out of scope

- No native build (W16).

## Acceptance criteria

- [x] The golden test passes, minus the dropped exports. (`GoldenReportTest`, 8 tests, not skipped, passed: `data/` and `widgets/` equal to upstream; the dropped exports are only in `export/`, which is not compared. `NoAnalyticsTest`, 3 tests, passed.)
- [x] No outbound GA call during a generation. (Proven by the removal of all GA code and of the page tag; `NoAnalyticsTest` checks that the GA classes are absent and that `index.html` has no `gtag` or `googletagmanager`. No network-level assertion.)

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06: Q8: drop the InfluxDB and Prometheus export plugins now (nobody reads `export/*.txt`).
- 2026-12-06: Remove the browser Google tag (`gtag` script, `analyticsDisable`, `Constants.NO_ANALYTICS` / `ALLURE_NO_ANALYTICS`) from the report page, in addition to the server `GaPlugin`.
