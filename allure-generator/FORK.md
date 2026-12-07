# Fork of the Allure report generator

## Origin

- Project: Allure 2 (`allure-generator`, the plugins that the server uses, and `allure-jira-commons`).
- Repository: https://github.com/allure-framework/allure2
- Tag: `2.39.0`
- Commit: `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`

## Licence

Apache License 2.0. The file `LICENSE` is the file from the upstream repository. Each copied source file
keeps its licence header. A file that we change has the line "Modified by allure-server" under its header.

## Our changes

| Change | Detail |
| --- | --- |
| Web app sources | The sources of the report web app are copied from the tag: `src/main/javascript`, `webpack/`, `package.json`, `package-lock.json`, `babel.config.js`, `.eslintrc.js`, `.eslintignore`, `.prettierrc` and `.gitignore`. The built files `app.js`, `app.js.LICENSE.txt`, `styles.css` and `favicon.ico` are committed in `src/main/resources`, so the normal build, the Docker builds and CI do not need Node. The task `./gradlew :allure-generator:buildWeb` runs `npm ci --ignore-scripts` and `npm run build` and copies the result into `src/main/resources`. The copy without changes gave files equal byte for byte to the files in `allure-generator-2.39.0.jar` (checked with Node 22.23.1 and npm 10). After a change of the web sources, run `buildWeb` and commit the sources and the built files together. A changed web source file gets the line "Modified by allure-server" in a comment at the top. |
| Monnett Reporting look | The web app has the look of the Monnett Reporting server. `theme.scss` has the colour tokens of the server (`static/css/app.css`): dark is the default, `[data-theme="light"]` is the light theme. `variables.scss` and the hard-coded colours of the components use the tokens. `monnett.scss` (imported last) has the cards, the pills, the menu, the tabs, the code colours, and the fixes for the HTML attachments and the live banner. `components/server-bar` is a top bar with the server logo, the links Reports, Results, Runs and About, and the theme button; a report that is opened from the disk (`file://`) has no bar. The theme is kept in localStorage `allure-server-theme`, as in the server. The left menu has no Allure brand (a hidden, empty brand slot stays for the brand plugin). `favicon.ico` is the icon of the server. The history trend uses the status tokens. Each changed file has the line "Modified by allure-server" or "Added by allure-server". |
| `allure-version.txt` | It has `2.39.0` in place of `#project.version#`. The upstream build replaces the token, and our build does not. The file is equal to the file in the 2.39.0 jar. |
| Build | Gradle Groovy DSL, the Java 25 toolchain of the root project and `io.freefair.lombok`. No `release 8`. No Checkstyle, Spotless, SpotBugs, PMD or `node` plugin. No publishing. The `httpclient` dependency is removed (only the GA plugin used it). Library versions are in `gradle/dependencies.gradle`. |
| Plugin sources | The Java sources of the plugins `behaviors`, `packages`, `junit-xml`, `xunit-xml`, `trx`, `xctest`, `jira` and `xray`, and of `allure-jira-commons`, are in `plugins/`. `build.gradle` compiles them into this project. The Java package names are as in upstream. There is no distribution zip. |
| Plugin folders | The folders in `src/main/resources/plugins` of the root project keep only `allure-plugin.yml` and `static/`. The plugin jars and the `lib/` folders are removed. |
| Plugin version | The plugins move from 2.29.0 to 2.39.0. The static files of `behaviors-plugin` and `packages-plugin` are the 2.39.0 files (a `hu` translation is added). `screen-diff-plugin` is the same as in 2.39.0. `custom-logo-plugin` keeps our static files. `shadow-html-plugin` is not an upstream plugin. |
| retrofit | `retrofit` and `converter-jackson` are 3.0.0 as in upstream 2.39.0 (in place of 2.11.0). The Spring Cloud BOM of the server sets `okhttp` to 4.12.1. Upstream uses `okhttp` 5.3.2. |
| xmlwise | `xmlwise:xmlwise:1.2.11` comes from Maven Central as a dependency. It is not a file dependency. |
| Source changes | Each changed Java file has the line "Modified by allure-server" under its licence header. The template file index.html.ftl has no such line. See the next three rows. |
| Deleted code | `ga/` (`GaPlugin`, `GaEvent`, `GaParameters`, `GaRequest`), `mail/MailPlugin.java` and `tpl/mail.html.ftl`, `influxdb/` (`InfluxDbExportPlugin`, `InfluxDbMetricLine`), `prometheus/` (`PrometheusExportPlugin`, `PrometheusMetricLine`), and `DummyReportGenerator.java`. GA sends data to a third party. Mail, InfluxDB and Prometheus write `export/*` files that nobody in this project reads. The dummy generator has no user. |
| Edited code | `ConfigurationBuilder` (plugin lists), `ReportWebPlugin` and `ReportWebGenerator` (no `NO_ANALYTICS` and no `analyticsDisable`), `tpl/index.html.ftl` (no `gtag` script; a script in `<head>` sets the theme before the first paint), and `Constants` in `allure-plugin-api` (no `NO_ANALYTICS`). |
| Report output | New package `io.qameta.allure.output`: `ReportOutput` (the place where the files of a report are written), `DirectoryReportOutput` (a folder, for tests and for the single-file mode), `ZipReportOutput` (one zip file) and `OutputReportStorage` (the `ReportStorage` of the `data/**` files). `ZipReportOutput` writes `<name>.zip.tmp` and moves it to the final name with an atomic move when the report is complete. Entries of an already-compressed type (png, jpg, jpeg, gif, webp, mp4, webm, zip, gz) are STORED, all other entries are DEFLATED. A duplicate name follows a `DuplicatePolicy` (`THROW` in tests, `KEEP_FIRST` in the server). Only `java.util.zip` is used, not `jdk.zipfs` (native image). |
| `ReportGenerator` | New method `generate(ReportOutput, List<Path>)`. The `Path` overloads keep the upstream behavior (they use a `DirectoryReportOutput`). `generateSingleFile` writes `index.html` through a `DirectoryReportOutput`. |
| `ReportWebGenerator` | Writes through a `ReportOutput`. `index.html` is rendered in memory and then written with `put`. The `Path` overload stays for the shape of upstream. |
| `FileSystemReportStorage` | Deleted. `OutputReportStorage` and `DirectoryReportOutput` replace it. |
| Stable uids | The flag `withStableUids(boolean)` of `ConfigurationBuilder` (default off). When it is on, `build()` replaces each `RandomUidContext` with one `StableUidContext` (in `allure-plugin-api`). `Allure2Plugin` makes the test uid with `uid(result uuid)`. `DefaultResultsVisitor` makes the attachment uid with `uid(file name)`. One registry (`DefaultResultsVisitor.StableAttachments`) is made for each `ReportGenerator` generation and all visitors of it share the registry. Two files with the same name in two results directories: the same content gives one uid and one shared attachment. `AttachmentsPlugin` writes each attachment source once. Different content gives a second uid from the name and the size, and a call of `error(...)`. Known limit: in the case of the same name, different content and different directories, which file gets the plain uid depends on the call order. Allure clients write `<uuid>-attachment.<ext>`, so this does not happen in practice. Allure 1, JUnit, xUnit and TRX results have no result uuid and keep random uids. Two results with the same uuid get the same uid; if their fields differ, the report holds two results with that uid (`KEEP_FIRST` drops the second test-case file). The changed files are `ConfigurationBuilder`, `Allure2Plugin`, `DefaultResultsVisitor`, `ReportGenerator` and `AttachmentsPlugin`. `DefaultResultsVisitor.error` still does nothing. |
| Configuration without a plugin | The method `withoutExtension(Class)` of `ConfigurationBuilder` removes each extension of a type. The live generator uses it to build a configuration without `AttachmentsPlugin` (W15). The final generator does not use it. |
| Export files | The `export/` files `mail.html`, `influxDbData.txt` and `prometheusData.txt` are not in new reports. |

## Not copied

Upstream tests, `allure-commandline`, the tests of `allure-jira-commons`, the E2E tests of the web app (`tests`,
`test-data`, `scripts`, `playwright.config.mts`, `tsconfig.e2e.json`), and the plugins that the server does not use.

## Test

`GoldenReportTest` (root project) makes a report with this generator and a report with upstream 2.39.0
(`allure-commandline`, test only) from the same results. It compares the folders `data` and `widgets` and
checks that the report has the web assets of the fork (they differ from upstream because of the Monnett Reporting look). The compare does not include `export/` and `index.html`, so the dropped outputs do not fail it.
`GoldenZipTest` compares the folder output and the zip output of the same generation (the folders `data` and `widgets` with the normalizer of the golden test, all other files byte for byte). `NoAnalyticsTest` checks that the removed classes and outputs are not present.

Each `test` run of the root project depends on the task `unpackUpstreamAllureCli`. The first time, this task
downloads `allure-commandline` 2.39.0 from Maven Central. A machine that is offline and has no Gradle cache
for this file cannot run the tests.
