# W10: Runs UI and live banner (Section 14)

Analysis: `spdd/analysis/W10-ui-banner.md`. All its decisions D-1 to D-9 stay ("orchestrator, unattended"). Checked in the code of HEAD `16b958d`. No native build (notes for W16 in D-9 of the analysis). User rule: write only the tests that the ACs and the Checks need.

## Requirements

A `/app/runs` page with Abort and Complete buttons, a "Runs" navigation link, and a banner plugin in the live report only. The banner shows "Run in progress: N results, updated hh:mm:ss" and offers a reload when `version.json` shows a newer version.

## Decisions of this canvas

- **C-1 RunEntity columns (verified).** Fields `expectedBatches` (column `expected_batches`, int, not null) and `doneBatches` (`done_batches`). Also `resultCount`, `fileCount`, `byteCount`, `liveEnabled`, `liveVersion`, `liveRenderedAt`, `reportUuid`, `status`, `path`, `externalId`, `updatedAt` (check the exact name of the last one in `RunEntity`/its base class). `RunRow` shows expected as "?" when `expectedBatches <= 0`.
- **C-2 How `data/live-run.json` gets into the live zip (decided, verified in the fork).** `ReportOutput` has `put(String name, byte[] data)`, `commit()`, `abort()`. `ZipReportOutput.put` is synchronized, and the zip is made with `DuplicatePolicy.KEEP_FIRST`. So the simplest robust way is a zip entry, not an aggregator: `LiveReportGenerator` gets the overload `generate(Path zipFile, List<Path> dirs, Map<String, byte[]> extraEntries)`. In the zip, the plugin files are under `plugin/live-run/` (not `plugins/`). It calls `generator.generate(out, dirs)`, then `out.put(name, bytes)` for each entry, then `out.commit()`. The old `generate(zip, dirs)` calls the new one with `Map.of()` (the W09 tests and the seam stay; the W09 test stubs now use `generate(any(), anyList(), anyMap())`). `LiveRenderService` (line 272) builds the map with the key `data/live-run.json` and the JSON `{"runId":..., "version":n, "results":results, "renderedAt":"<t0 ISO>", "status":"OPEN"}` (Jackson `ObjectMapper`, already in the service; `results` is the `countResults` value, `n` and `t0` are the local values of the render). No `LiveRunDataPlugin`, no temp file, no change to the aggregator list (the W09 guard test T-9 stays green). The status in the file is informational; the banner reads the status from `version.json`.
- **C-3 Banner plugin and final report guard.** Folder `src/main/resources/plugins/live-run-plugin/` with `allure-plugin.yml` (id `live-run`, copy the shape of `shadow-html-plugin`), `static/index.js`, `static/styles.css`. The index task `allurePluginIndex` picks it up. `AllureReportGenerator.loadPlugins(Resource logo)` stays and gets the sibling `loadPlugins(Resource logo, boolean live)`: it drops the plugin id `live-run` when `live` is false. The one-argument method calls it with `false` (final generator unchanged). `LiveReportGenerator` calls it with `true` and keeps its drop of `jira` and `xray`.
- **C-4 Banner JS (ES5, D-3 of the analysis).** `index.js` fetches `data/live-run.json`, then polls `../version.json` every 10 s while `document.visibilityState === 'visible'`. Text uses `textContent` only. Newer `version` shows "M new results. Reload" (or "New version. Reload" when M <= 0) with a link to `../`. `rendering` shows "updating...". `status` COMPLETED with `reportUrl` shows "Run complete. Open the final report" and stops polling. A failed fetch keeps the last text, but a 404 from `version.json` (run aborted or expired) shows "Run aborted or expired" and stops the polling. CSS classes start with `live-run-`.
- **C-5 Controller and pages (D-4, D-5, D-7).** `ru.iopump.qa.allure.web.RunsWebController` (`/app/runs`): `GET` (`runs/index.jte`), `GET /grid` (`runs/grid.jte`, htmx every 5 s), `POST /{id}/abort`, `POST /{id}/complete` (`UUID` path variable); both return the `runs/grid` fragment for htmx. `RunsWebController` is in the `basePackageClasses` of `GlobalModelAdvice`. Follow `ReportsWebController` for the model, `activeNav = "runs"`, flash and toast. The record `RunRow` prepares the display text. Data: `RunService.list(null, null, status)`, newest first, sliced to 200 in the controller. Buttons show only for `currentUser != null && currentUser.authenticated()`: Abort for OPEN, COMPLETING, FAILED; Complete for OPEN, FAILED. A `ResponseStatusException` from the service shows as a toast and the grid is re-rendered. `layout/main.jte` gets the nav link after Results.
- **C-6 Security (D-6).** In `SecurityConfiguration`, non-legacy branch, add `POST` `/app/runs/**` with `mutationAuthorizationManager` next to the `/app/reports/**` matchers. GET stays open. No CSRF exemption.

## Entities

- Add: `RunsWebController`, `RunRow` (package `web`), `runs/index.jte`, `runs/grid.jte`, `plugins/live-run-plugin/*`.
- Change: `GlobalModelAdvice` (`basePackageClasses`), `LiveReportGenerator` (overload), `AllureReportGenerator` (`loadPlugins` overload), `LiveRenderService` (the map), `SecurityConfiguration` (one matcher), `layout/main.jte` (one link).
- No migration, no new property.

## Operations

1. Plugin folder (C-3, C-4) and the `loadPlugins(logo, live)` overload.
2. `LiveReportGenerator.generate` overload and the call in `LiveRenderService` (C-2).
3. Controller, `RunRow`, two JTE files, nav link, security matcher (C-5, C-6).
4. Tests (below), then `./gradlew build` in the foreground with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`.

## Tests (only what the ACs need)

- **AC 1:** one test in `LiveGeneratorConfigurationTest` style: a live zip made with the overload contains `data/live-run.json` with the expected `version` and `results` and the file `plugin/live-run/index.js`; a final report from `AllureReportGenerator` has no `plugin/live-run` (test `LiveGeneratorConfigurationTest.bannerOnlyInLive`). The banner JS is not unit-tested (no JS runner in the repo); it is checked by reading and by the data above.
- **AC 2:** one `RunsWebControllerTest` (pattern of `ReportsWebControllerTest`): `GET /app/runs` is 200; `POST abort` and `POST complete` give a denial for anonymous and for guest, a denial without CSRF, and success for a user with CSRF (real run, status ABORTED after abort).
- No other tests.

## Norms

ASD-STE100 comments, Lombok and JTE style as in the reports page, no new dependency, plain ES5 in the plugin.

## Safeguards

- The final report never has the banner (C-3 test).
- The banner never uses `innerHTML`.
- `/app/runs/**` mutations never use the API token path; no change to `/api/run/**`.
- No change to final-render code paths beyond the plugin-id filter.
- No native build; W16 note: the plugin folder is covered by `plugins.idx`; new classes `RunsWebController`, `RunRow` and `runs/*.jte`; `RunsWebController`, `RunRow` and the JTE templates need the same hints as the reports page.
