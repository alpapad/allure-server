# W01: Vendor the Allure 2.39.0 generator unchanged (D1)

**Depends on:** W00  
**Design:** `../incremental-runs.md`, Section 4 (D1)  
**Estimate (agent time):** 20-30 min

## Scope

- Gradle subprojects `allure-plugin-api` and `allure-generator` from allure2 tag 2.39.0, with the plugin sources the server uses.
- The built web assets (app.js, styles, plugin static files) as resources; no Node build.
- `FORK.md`: origin, licence (Apache 2.0, keep LICENSE/NOTICE/headers), and the list of our changes.
- The server depends on the subprojects, not on `io.qameta.allure:allure-generator`.

## Out of scope

- No change of behaviour.

## Acceptance criteria

- [x] All existing tests pass. (`./gradlew build`: 281 tests, 0 failures, 0 skipped.)
- [x] Golden test: the fork and upstream 2.39.0 make the same report from our journey results (byte compare of data/ and widgets/, excluding random uids and times).

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

- 2026-12-06: Golden test data is a copy of `data/allure-results` under `src/test/resources/golden/allure-results`. The test never reads `data/`.
- 2026-12-06: The plugins are built from the 2.39.0 sources. `behaviors-plugin` and `packages-plugin` take their 2.39.0 static files. `custom-logo-plugin` and `shadow-html-plugin` keep our files. This is recorded in `FORK.md`. This is the one accepted change of behaviour.
- 2026-12-06: Retrofit moves to 3.0.0, as upstream 2.39.0 does. okhttp and kotlin-stdlib on the class path are accepted.
