# SPDD Analysis: W02 Clean up the fork

## Original Business Requirement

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

- [ ] The golden test passes, minus the dropped exports.
- [ ] No outbound GA call during a generation.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

(Context from the prompt: design doc Section 4 and Q7/Q8 in Section 19. Q7 (decided): keep jira/xray, final reports only. Q8 (decided, conditional): drop GA and mail now; drop InfluxDB/Prometheus only if no user reads `export/*.txt`. Build note: run Gradle with `-Porg.gradle.java.installations.paths=<JDK 25 jre of sts-5.4.0>`.)

## Domain Concept Identification

### Existing Concepts (from codebase)

- GA plugin: `allure-generator/src/main/java/io/qameta/allure/ga/` has `GaPlugin`, `GaEvent`, `GaParameters`, `GaRequest`. `GaPlugin` is an `Aggregator2` that sends an analytics request with Apache HttpClient 4 when the report is made. It is the only user of `httpclient` (`allure-generator/build.gradle:64`, version `httpClientVersion` in `gradle/dependencies.gradle:17`).
- Mail plugin: `.../mail/MailPlugin.java` writes `export/mail.html` from the template `allure-generator/src/main/resources/tpl/mail.html.ftl`.
- Dummy generator: `.../DummyReportGenerator.java`. Nothing in the server or in the tests uses it. It also lists `MailPlugin`, `InfluxDbExportPlugin`, `PrometheusExportPlugin`.
- Metric exports: `.../influxdb/` (`InfluxDbExportPlugin`, `InfluxDbMetricLine`) and `.../prometheus/` (`PrometheusExportPlugin`, `PrometheusMetricLine`). They write `export/influxDbData.txt` and `export/prometheusData.txt` (upstream names).
- Plugin list: `ConfigurationBuilder.java` has two copies of the plugin list: the `DEFAULT_*` list (lines ~85-113) and the list in `bundled()` (lines ~165-190). Both contain `MailPlugin`, `InfluxDbExportPlugin`, `PrometheusExportPlugin`, `GaPlugin`.
- `AllurePluginLoader` (`src/main/java/ru/iopump/qa/allure/helper/plugin/AllurePluginLoader.java`): W01 already compiled the plugin classes in and removed the plugin jars. The loader has a `BUNDLED_EXTENSIONS` map (8 constructors), then a class-path lookup, then a JVM-only fallback to Allure `DefaultPluginLoader` (jar folder). Test: `AllurePluginLoaderTest` (2 tests).
- Browser analytics: `allure-generator/src/main/resources/tpl/index.html.ftl` (lines 31-42) loads `https://www.googletagmanager.com/gtag/js?id=G-FVWC4GKEYS` in the report page, unless the server environment has `ALLURE_NO_ANALYTICS=true`. The model value comes from `ReportWebPlugin` (line ~85) and `ReportWebGenerator` (line ~146). This is not a call from the generator, but the report page of every viewer sends it.
- Native image metadata: `src/main/resources/META-INF/native-image/ru.iopump.qa/allure-server-agent/reachability-metadata.json` has entries for `io.qameta.allure.ga.GaEvent`, `GaParameters`, `GaRequest` (lines ~1581-1627) and the resource glob `tpl/mail.html.ftl` (line ~16726). It has no entry for the Influx/Prometheus classes.
- Golden test: `src/test/java/io/qameta/allure/golden/GoldenReportTest.java` and `GoldenReportNormalizer`. `COMPARED_FOLDERS` is only `data` and `widgets`. `export/` is not compared. The fork run uses `ConfigurationBuilder.bundled().withPlugins(loaded)`.

### New Concepts Required

- None. W02 only removes code and simplifies. One new test: a check that no GA class or HTTP call is in the generation (see Strategic Approach).

### Key Business Rules

- Q7 (decided): jira/xray stay, final reports only. W02 does not touch them.
- Q8 (decided, conditional): GA and mail go now. Influx/Prometheus go only if no user reads `export/*.txt`.
- "No change of behaviour" from W01 ends here. The report data stays equal to upstream, except the dropped outputs.
- Mark each changed vendored file with "Modified by allure-server" and list each change in `FORK.md` (design 4.1). Deleted files go in `FORK.md` too.

## Strategic Approach

### Facts that were checked

| Fact | Result | Source |
|---|---|---|
| Who reads `export/*.txt` in this repository | Nobody. No code in `src/main`, no document (`README.md`, `docs/*.md`), no test refers to `export/`, `influxDbData` or `prometheusData`. The only match for "export" is shell `export`. | grep in `src`, `README.md`, `docs` |
| Who reads them outside the repository | Cannot be known from the code. The server stores the whole report folder, so a user can open `/export/influxDbData.txt` by URL. | Design 4.3; needs the user (see Open questions) |
| `DummyReportGenerator` users | None. | grep in `src`, `allure-generator` |
| Golden test and dropped outputs | The golden test compares `data` and `widgets` only. GA writes no file. Mail, Influx and Prometheus write only `export/`. So **no change to the golden normalizer is needed** and no exclusion list is needed. | `GoldenReportNormalizer.COMPARED_FOLDERS`; plugin sources |
| Upstream side of the golden test | It is the upstream command line, which still runs GA. The golden test runs it as it is (it is test-only); the report comparison is not affected. It may make a GA call during the test run; this is the upstream, not our code. | `runUpstream` in `GoldenReportTest` |
| Other users of `httpclient` | None in `allure-generator`, plugins and `allure-plugin-api` (grep). Only `GaPlugin`. | grep `org.apache.http` |

### Solution Direction

1. Delete `ga/` (4 files), `mail/MailPlugin.java`, `tpl/mail.html.ftl`, `DummyReportGenerator.java`. Remove their entries from both lists in `ConfigurationBuilder` and the imports. Add the changes to `allure-generator/FORK.md` ("Source changes" row is now wrong: it says "None"), and add "Modified by allure-server" to `ConfigurationBuilder`.
2. Remove `org.apache.httpcomponents:httpclient` from `allure-generator/build.gradle` and `httpClientVersion` from `gradle/dependencies.gradle` (the implementation checks with `./gradlew dependencies` that no other module needs it, for example the jira and xray plugins use okhttp/retrofit, not HttpClient).
3. Remove the 3 `ga` entries and the `tpl/mail.html.ftl` glob from `reachability-metadata.json` (text edit only; no native build in this task).
4. Influx/Prometheus: keep, unless the user answers "drop" (Q8, Open question 1). If dropped: delete `influxdb/` and `prometheus/` and the metric-line base classes if nothing else uses them (`CommonMetricAggregator2` and `MetricLine` may be used only by these two; the implementation checks), and remove them from both lists.
5. `AllurePluginLoader`: the jars are gone already. Keep the `BUNDLED_EXTENSIONS` map (native image needs constructors, no reflection) and keep the JVM-only fallback for foreign plugins (design 4.4 item 5). The simplification that remains is small: fix the class comment (it still says the extensions come from "jars ... on the class path (see gradle/dependencies.gradle)"), and make the map the source of truth. If the user wants no fallback at all, see Open question 3. Proposal: no further code change in the loader.
6. Browser GA tag in `index.html.ftl`: see Open question 2.
7. Test for AC 2 "no outbound GA call": a unit test in the root project that (a) checks the class `io.qameta.allure.ga.GaPlugin` is not on the class path (`Class.forName` throws), and (b) checks that `ConfigurationBuilder.bundled()` has no extension from a package `ga`. A real network assertion is not needed: with the class and `httpclient` removed, no code path can send the request. The golden test keeps running as it is and is the proof for "golden passes minus the dropped exports".

### Key Design Decisions

- **Compile-in is already done by W01.** The task text "Compile all kept plugins in" is therefore a check, not work: the implementation verifies that `allure-generator/build.gradle` compiles the 8 plugins and that no `*.jar` is in `src/main/resources/plugins`. → No new work, record in `FORK.md` if wording needs a fix.
- **Golden test needs no change.** The task says "minus the dropped exports". Because `export/` is not in `COMPARED_FOLDERS`, the exports are already excluded. → Do not add an exclusion list. Add one assertion that `export/` is not compared (a comment in the normalizer is enough), and one that `export/mail.html` is absent in the fork report.
- **Influx/Prometheus.** Keep (cost: two small classes, a few bytes of output) vs drop (less code, no `export/*.txt`). → Keep until the user confirms nobody reads the files (Open question 1).
- **Browser GA tag.** Remove from the template vs keep behind `ALLURE_NO_ANALYTICS`. See Open question 2.

### Alternatives Considered

- Keep `GaPlugin` but disable it with `ALLURE_NO_ANALYTICS`: rejected by design 4.3 ("Drop"); it also keeps `httpclient` in the native image.
- Replace the generic exclusion in the golden test by a file filter: rejected, not needed (see above).
- Remove the JVM fallback in `AllurePluginLoader`: rejected by design 4.4 item 5, which keeps it for foreign plugins.

## Risk & Gap Analysis

### Requirement Ambiguities

- Q8 is conditional ("only if no user reads `export/*.txt`"). The repository has no reader, but it cannot answer for outside users. This is Open question 1.
- AC 2 says "No outbound GA call during a generation". It does not say whether the GA script in the report page counts. It is a call of the browser of the viewer, not of the generation. This is Open question 2.
- "Simplify `AllurePluginLoader` (no plugin jars)": W01 already removed the jars, so the remaining simplification is small. Assumption: comment fix only, fallback stays (design 4.4 item 5).

### Edge Cases

- `ConfigurationBuilder` has two plugin lists. If one list is not changed, the removed class does not compile, so the compiler finds it. The `DEFAULT_*` list is used by `bundled()` callers; both must change.
- `DummyReportGenerator` copies `tpl/` resources by name; removing `mail.html.ftl` must not break `ReportWebGenerator` (it uses `index.html.ftl` only).
- Old reports in the database or in storage may have `export/mail.html`. They stay as they are; nothing reads them.
- The upstream side of the golden test still runs GA from the upstream command line. Build machines without network access already work (W01 notes), but the upstream run may log a GA error. It does not change the comparison.
- `reachability-metadata.json` is edited by text only. A stale entry for a deleted class would make a native build fail or warn, so the entries must go in this task even if W16 checks later.

### Technical Risks

- Removing `httpclient`: other code (a transitive library) may expect it at run time. Mitigation: `./gradlew dependencies` and the full `./gradlew build` (the Spring Boot app test).
- `FORK.md` row "Source changes: None" becomes false. Mitigation: update it in the same commit.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | Golden test passes, minus the dropped exports | Yes | No normalizer change; `export/` is outside `data` and `widgets`. |
| 2 | No outbound GA call during a generation | Yes | `GaPlugin` and `httpclient` removed; class-absence test. The browser tag is Open question 2. |

## Answers recorded (user)

1. **Q8: drop both exports now.** `influxdb/` (2 files) and `prometheus/` (2 files) are deleted in W02, and both plugins leave the two lists in `ConfigurationBuilder`. `CommonMetricAggregator2`, `CommonMetricAggregator`, `MetricLine`, `Metric` and the metric classes stay: they are in `allure-plugin-api` and `CategoriesMetric` and `RetryMetric` use them. Add the deletions to `FORK.md`.
2. **Browser GA tag: remove.** Remove the `gtag` script lines (the async `googletagmanager.com` script and the inline `gtag(...)` block) and the `analyticsDisable` FTL variable from `index.html.ftl`. Remove the `NO_ANALYTICS` / `analyticsDisable` code from `ReportWebPlugin` (lines ~85-88) and `ReportWebGenerator` (lines ~146-149), and `Constants.NO_ANALYTICS` in `allure-plugin-api` (no user is left after `GaPlugin` goes). `ALLURE_NO_ANALYTICS` is mentioned only in design doc line 86 (history text); README and docs do not mention it. Mark each changed file "Modified by allure-server" and list them in `FORK.md`. `index.html` is outside the golden compare. Add a test: the generated `index.html` does not contain `googletagmanager`.
3. **`AllurePluginLoader` JVM fallback: keep** (design 4.4 item 5). Comment fix only.

These answers replace "Influx/Prometheus: keep" (Solution Direction step 4) and "Browser GA tag" (step 6): both are now "delete". The test of step 7 also checks that `InfluxDbExportPlugin` and `PrometheusExportPlugin` are absent and that the fork report has no `export/influxDbData.txt` and no `export/prometheusData.txt`. The golden test still needs no change.

## Open questions

None.
