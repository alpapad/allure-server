# W02: Clean up the fork (remove GA, mail, metric exports, dummy generator, browser analytics)

## Requirements

Remove from the vendored Allure generator (W01) all code that the server does not need and that sends data to a third party or writes outputs that nobody reads: the Google Analytics plugin, the mail export, the InfluxDB and Prometheus exports, the dummy generator, and the browser analytics tag. The report data stays equal to upstream 2.39.0, except these dropped outputs.

Boundary: only removal and small edits. No native build (W16): native metadata is edited as text only. jira/xray stay (Q7). The `AllurePluginLoader` JVM fallback stays (design 4.4 item 5). No change to the golden test.

Decisions that are agreed (analysis, "Answers recorded (user)"): drop both metric exports now (Q8); remove the browser `gtag` script, `analyticsDisable` and `NO_ANALYTICS`; keep the loader fallback and fix only its comment.

## Entities

```mermaid
classDiagram
direction TB

class ConfigurationBuilder {
    <<allure-generator, Modified by allure-server>>
    DEFAULT plugin list
    bundled() plugin list
}
class RemovedPlugins {
    <<deleted>>
    ga/ (GaPlugin, GaEvent, GaParameters, GaRequest)
    mail/MailPlugin + tpl/mail.html.ftl
    influxdb/ (2 files)
    prometheus/ (2 files)
    DummyReportGenerator
}
class ReportWebPlugin {
    <<Modified by allure-server>>
    no NO_ANALYTICS in data model
}
class ReportWebGenerator {
    <<Modified by allure-server>>
    no analyticsDisable in data model
    no Constants import, no Optional import
}
class IndexTemplate {
    <<tpl/index.html.ftl, no marker line>>
    no gtag script
}
class Constants {
    <<allure-plugin-api, Modified by allure-server>>
    NO_ANALYTICS removed
}
class NativeMetadata {
    <<reachability-metadata.json>>
    3 ga entries, mail glob and stale httpclient glob removed
}
class ForkMd {
    <<allure-generator/FORK.md>>
}
class NoAnalyticsTest {
    <<new test, root project>>
}

ConfigurationBuilder ..> RemovedPlugins : no longer lists
ReportWebPlugin --> IndexTemplate : fills
ReportWebGenerator --> IndexTemplate : fills
ForkMd --> RemovedPlugins : lists deletions
NoAnalyticsTest --> ConfigurationBuilder : checks bundled()
```

Metric base classes stay: `CommonMetricAggregator`, `CommonMetricAggregator2`, `MetricLine`, `Metric`, `StatusMetric`, `TimeMetric` (in `allure-plugin-api`) are used by `CategoriesMetric` and `RetryMetric` (verified by grep).

## Approach

1. Deletion:
   - Delete the listed files with `git rm`. Remove them from both plugin lists of `ConfigurationBuilder` (the `DEFAULT` list, lines ~103-105 and the `GaPlugin` entry, and the list in `bundled()`, lines ~179-181 and the `GaPlugin` entry) and delete their imports (lines 36, 40, 42, 44).
   - The compiler finds any list that was missed.
2. Browser analytics:
   - Remove the `<#if analyticsDisable == false>` block, the `googletagmanager.com` script and the inline `gtag(...)` script block from `index.html.ftl` (lines ~31-42), and the `@ftlvariable name="analyticsDisable"` comment (line 5). Keep the other `reportUuid` and `allureVersion` uses only if the template still uses them; do not remove them from the data model (the generator may still use them).
   - Remove the `noAnalytics` block in `ReportWebPlugin` (lines ~85-88) and the `analyticsDisable` block in `ReportWebGenerator` (lines ~146-149). Remove the `java.util.Optional` import in each file if it has no other use (verified: `ReportWebPlugin` has no other use; check `ReportWebGenerator`). `ReportWebPlugin` keeps its `Constants` import (other uses). `ReportWebGenerator` has no other use of `Constants`, so its import is removed too, and its `Optional` import is removed.
   - Remove `Constants.NO_ANALYTICS` (`allure-plugin-api`, line 60). After `GaPlugin` goes, no user is left.
3. Dependency: remove `org.apache.httpcomponents:httpclient` from `allure-generator/build.gradle` (line 64) and `httpClientVersion` from `gradle/dependencies.gradle` (line 17). Only `GaPlugin` imports `org.apache.http` (grep: no other Java file). The implementation checks with `./gradlew :allure-generator:dependencies` and the full build that no other module needs it. If a module still needs it, keep the dependency and say so in `FORK.md`. If `httpclient` still arrives as a transitive library, that is fine.
4. Native metadata (text edit only): delete the 3 `io.qameta.allure.ga.*` entries (lines ~1580-1639), the `"glob": "tpl/mail.html.ftl"` entry (line ~16725) and the stale `"glob": "org/apache/http/client/version.properties"` entry (checked: `runtimeClasspath` has no `httpclient`) from `src/main/resources/META-INF/native-image/ru.iopump.qa/allure-server-agent/reachability-metadata.json`. Keep the JSON valid (commas). There is no entry for the Influx/Prometheus classes.
5. `AllurePluginLoader`: fix the class comment only. It says the extension jars are "on the application class path (see gradle/dependencies.gradle)". The classes now come from the `allure-generator` project (W01). Do not change code.
6. `FORK.md`: change the row "Source changes: None" and add the changes (see Operations).
7. Tests: one new test class (see Operations). The golden test is not changed: `COMPARED_FOLDERS` is `data` and `widgets`, so `export/` and `index.html` are outside the compare.

## Structure

### Inheritance Relationships
1. `GaPlugin`, `MailPlugin`, `InfluxDbExportPlugin`, `PrometheusExportPlugin` are `Aggregator2` extensions. They are deleted, so no `Extension` in the default list comes from the packages `ga`, `mail`, `influxdb`, `prometheus`.

### Dependencies
1. `ConfigurationBuilder` lists plugins (no more removed plugins).
2. `ReportWebPlugin` and `ReportWebGenerator` fill the model of `tpl/index.html.ftl`. The template and both fillers change together: a template variable that is read but not set would make Freemarker fail, so the `analyticsDisable` reads leave the template in the same change.
3. `AllurePluginLoader.BUNDLED_EXTENSIONS` has 8 plugins, none of them removed.
4. `DummyReportGenerator` has no user (grep in `src` and `allure-generator`).

### Layered Architecture
1. `allure-plugin-api`: `Constants` (one constant removed).
2. `allure-generator`: plugins, templates, build file, `FORK.md`.
3. Root project: native metadata, loader comment, new test.

## Operations

Do these in order. Check `git status` before each commit.

### 1. Delete the code - allure-generator
1. `git rm -r allure-generator/src/main/java/io/qameta/allure/ga allure-generator/src/main/java/io/qameta/allure/mail allure-generator/src/main/java/io/qameta/allure/influxdb allure-generator/src/main/java/io/qameta/allure/prometheus allure-generator/src/main/java/io/qameta/allure/DummyReportGenerator.java allure-generator/src/main/resources/tpl/mail.html.ftl`.
2. `ConfigurationBuilder.java`: remove `GaPlugin`, `MailPlugin`, `InfluxDbExportPlugin`, `PrometheusExportPlugin` from both lists and their imports. Add the line "Modified by allure-server" under the licence header (same form as in `FORK.md`).
3. Check with grep that no source or test refers to `DummyReportGenerator`, `mail.html.ftl`, `MailPlugin`, `GaPlugin`, `InfluxDb` or `Prometheus` (main, test, resources, docs, `README.md`).

### 2. Remove the browser analytics
1. `index.html.ftl`: remove lines as in Approach 2. The file has no marker line (it has no header comment style); the `FORK.md` row `Edited code` is enough.
2. `ReportWebPlugin.java`, `ReportWebGenerator.java`: remove the blocks and unused imports (`Optional` in both, `Constants` in `ReportWebGenerator`). Add "Modified by allure-server" under the header of each.
3. `Constants.java` in `allure-plugin-api`: remove `NO_ANALYTICS`. Add "Modified by allure-server". Grep that nothing else uses it.
4. Check that `tpl/index.html.ftl` and `tpl/` have no other `googletagmanager`, `gtag` or `dataLayer` (grep).

### 3. Remove the `httpclient` dependency
1. Delete the line in `allure-generator/build.gradle` and `httpClientVersion` in `gradle/dependencies.gradle`.
2. Run `./gradlew :allure-generator:compileJava` with the JDK 25 option (see Norms). If it fails because of a missing class, find the user and keep the dependency (record this in `FORK.md`).

### 4. Native metadata (text only)
1. Edit `reachability-metadata.json` as in Approach 4. Validate the JSON (for example `python3 -m json.tool < file > /dev/null`). Do not run a native build.

### 5. Fix the `AllurePluginLoader` comment
1. Replace "their jars are on the application class path (see gradle/dependencies.gradle)" with a sentence that says that the classes of the bundled plugins are compiled into the `allure-generator` project. No other change.

### 6. Update `allure-generator/FORK.md`
1. Replace the row "Source changes | None. All Java files are equal to upstream." with the rows `Source changes` (each changed Java file has the line "Modified by allure-server"; `index.html.ftl` has none), `Deleted code`, `Edited code` and `Export files`, which list:
   - Deleted: `ga/` (`GaPlugin`, `GaEvent`, `GaParameters`, `GaRequest`), `mail/MailPlugin.java` and `tpl/mail.html.ftl`, `influxdb/` (`InfluxDbExportPlugin`, `InfluxDbMetricLine`), `prometheus/` (`PrometheusExportPlugin`, `PrometheusMetricLine`), `DummyReportGenerator.java`. Reason for each: GA sends data to a third party; mail, InfluxDB and Prometheus write `export/*` files that nobody in this project reads (Q8); the dummy generator has no user.
   - Edited: `ConfigurationBuilder` (plugin lists), `ReportWebPlugin` and `ReportWebGenerator` (no `NO_ANALYTICS`/`analyticsDisable`), `tpl/index.html.ftl` (no `gtag` script), and in `allure-plugin-api` `Constants` (no `NO_ANALYTICS`).
   - The `export/` files `mail.html`, `influxDbData.txt` and `prometheusData.txt` are not in new reports.
2. Row "Build": add that `httpclient` is removed (only the GA plugin used it).
3. Row "Plugin folders": fix the wording if needed. Check (no work): `allure-generator/build.gradle` compiles the 8 plugins, and `src/main/resources/plugins` has no `*.jar` (find). This is the "compile all kept plugins in" part of the task; W01 did it.
4. Section "Test": add that the golden compare excludes `export/` and `index.html`, so the dropped outputs do not fail it, and that `NoAnalyticsTest` checks the removed classes and outputs.

### 7. Add a test - root project, `src/test/java/io/qameta/allure/golden/NoAnalyticsTest.java`
1. `removedPluginClassesAreNotOnTheClassPath()`: for each of `io.qameta.allure.ga.GaPlugin`, `io.qameta.allure.mail.MailPlugin`, `io.qameta.allure.influxdb.InfluxDbExportPlugin`, `io.qameta.allure.prometheus.PrometheusExportPlugin`, assert that `Class.forName` throws `ClassNotFoundException`.
2. `bundledConfigurationHasNoRemovedExtension()`: assert that no extension of `ConfigurationBuilder.bundled()` is from a class in the packages `io.qameta.allure.ga`, `.mail`, `.influxdb`, `.prometheus`. Build `ConfigurationBuilder.bundled().build()` and read `getExtensions()` (the list must not be empty).
3. `generatedReportHasNoAnalytics()`: make a report with the fork from the golden input (run `new ReportGenerator(ConfigurationBuilder.bundled().build()).generate(report, results)` on the golden input; do not start the upstream run). Assert: `index.html` does not contain `googletagmanager` or `gtag(`; the folder `export/` has no `mail.html`, `influxDbData.txt` or `prometheusData.txt`.
4. AssertJ, JUnit 5, `@TempDir`, as in the existing tests. No network assertion: "no outbound GA call" is proven by the removal of all GA code and of the page tag.
5. Do not change `GoldenReportTest` or `GoldenReportNormalizer`, except an optional comment in the normalizer that `export/` is not compared.

### 8. Verify
1. `./gradlew build` with the JDK 25 option passes (all tests). `GoldenReportTest` passes without change. `AllurePluginLoaderTest` still passes.
2. Final greps over `src`, `allure-generator`, `allure-plugin-api`, `README.md`, `docs`: no `ga.`, `GaPlugin`, `googletagmanager`, `NO_ANALYTICS`, `analyticsDisable`, `MailPlugin`, `InfluxDb`, `Prometheus`, `DummyReportGenerator`, `mail.html` (design doc history text is allowed).

## Norms

1. Build: run Gradle with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`. No native build.
2. Each changed vendored Java file has the line "Modified by allure-server" under its licence header. Keep the licence header.
3. Every change and every deleted file is in `allure-generator/FORK.md` in the same commit (design 4.1).
4. Do not reformat vendored files. Make the smallest diff.
5. Test style: as in `GoldenReportTest` (JUnit 5, AssertJ, Lombok where the project uses it).
6. Document text in ASD-STE100 style; code and identifiers stay as they are.
7. Commit message style of the repository: `feat(W02): ...`.

## Safeguards

1. Functional: the `data` and `widgets` folders of a report stay equal to upstream (golden test). jira/xray plugins and the 8 bundled plugins are not changed.
2. Functional: the generator must not fail when `ALLURE_NO_ANALYTICS` is set or not set; the variable has no meaning now.
3. Security/privacy: no code in the repository sends a request to Google Analytics. The report page has no `googletagmanager` script.
4. Integration: the report page still loads its plugins and data. Check `index.html` is valid after the removal (the `<#if reportDataFiles?has_content>` script block stays).
5. Integration: the golden test upstream side still runs the upstream command line (with GA); this is test-only and does not change the compare. Do not try to stop it.
6. Technical: `reachability-metadata.json` stays valid JSON; no stale entry for a deleted class or resource (the `org/apache/http/client/version.properties` glob is removed with the `httpclient` dependency). W16 makes the real native check.
7. Technical: do not delete `CommonMetricAggregator*`, `MetricLine`, `Metric`, `StatusMetric`, `TimeMetric` (users: `CategoriesMetric`, `RetryMetric`).
8. Compatibility: old reports with `export/mail.html` or `export/*.txt` stay as they are; the server does not read them. Users who read `export/*.txt` by URL lose them (accepted, user answer to Q8).
9. Do not edit the design doc, the task files or other tasks' files.
