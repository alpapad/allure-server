# SPDD Analysis: W01 Vendor the Allure 2.39.0 generator unchanged (D1)

## Original Business Requirement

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

- [ ] All existing tests pass.
- [ ] Golden test: the fork and upstream 2.39.0 make the same report from our journey results (byte compare of data/ and widgets/, excluding random uids and times).

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

(Context from the prompt: design doc Section 4 (D1) and Section 19 decisions. Build note: the host Gradle cannot provision JDK 25; run Gradle with `-Porg.gradle.java.installations.paths=<JDK 25 jre of sts-5.4.0>`.)

## Domain Concept Identification

### Existing Concepts (from codebase)

- Allure generator dependency: `gradle/dependencies.gradle` line 9 sets `allureVersion = '2.39.0'`. Lines 15-16 declare `implementation "io.qameta.allure:allure-plugin-api:$allureVersion"` and `implementation "io.qameta.allure:allure-generator:$allureVersion"`. These are the two lines that W01 replaces with `project(...)` dependencies.
- Bundled plugin jars: `src/main/resources/plugins/*` has 10 plugin folders. Eight have a jar at version **2.29.0** (behaviors, packages, junit-xml, xunit-xml, trx, xctest, jira, xray). They are file dependencies (`gradle/dependencies.gradle` lines 22-24, `fileTree(... '*/*.jar')`, plus `allure-jira-commons-2.29.0.jar` and `xmlwise-1.2.11.jar`). `custom-logo-plugin` and `screen-diff-plugin` have a 2.29.0 jar and static files. `shadow-html-plugin` has static files only and is **not** an upstream plugin (it is ours).
- Plugin index: `build.gradle` lines 351-376 exclude `plugins/**/*.jar` from resources and write `META-INF/allure-server/plugins.idx`. `AllureReportGenerator` copies plugin folders with this index.
- Server code that uses the Allure API: `AllureReportGenerator`, `AllurePluginLoader`, `BrandingPlugin`, `CustomReportMetaPlugin`, `ExecutorCiPlugin`, `YouTrackPlugin`, `AllureServerPlugin`, `ReportSpec`, `JpaReportService`, `NativeImageHints` and controllers. All import `io.qameta.allure.*`. Package names stay the same, so they do not change.
- Tests: the server tests (`AllurePluginLoaderTest`, `BrandingPluginTest`, `YouTrackPluginTest`, controller tests) and the test resources `src/test/resources/cb5193c3-bd9f-4e1f-9d0b-c4d667bc3dd8` (Allure 2 JSON result set with attachments), `allure-results*.zip`, `old/`, `new/`.
- Build tooling: single project (`settings.gradle` has only `rootProject.name` and the foojay resolver). Java 25 toolchain (`build.gradle` line 77-78). Lombok through `io.freefair.lombok` 9.2.0. Both upstream subprojects use Lombok.

### New Concepts Required

- `allure-plugin-api` subproject: the plugin interfaces and model classes of allure2 2.39.0 (88 files).
- `allure-generator` subproject: the generator code (about 74 files), Freemarker templates (`tpl/*`), `allure-version.txt`, and the built web assets (`app.js`, `app.js.LICENSE.txt`, `styles.css`, `favicon.ico`).
- Vendored plugin sources: the Java sources of the plugins the server uses, from `plugins/` of the tag, with `allure-jira-commons` (13 files) for jira and xray.
- `FORK.md` in each subproject, and `LICENSE`/`NOTICE`/headers kept.
- Golden test: a test that compares the fork with upstream 2.39.0.

### Key Business Rules

- Apache 2.0 terms: keep `LICENSE`, `NOTICE` and all file headers (design 4.1).
- Package names stay `io.qameta.allure` (design 4.2). Then `NativeImageHints` keeps working.
- "Unchanged": no source change in W01 other than what the build needs. Each needed change goes in `FORK.md`, and a changed file gets the line "Modified by allure-server" (design 4.1).
- No Node build in our Gradle (design 4.1, task scope).
- `allure-model` (2.33.0) and `allure1-model` (1.0) stay binary dependencies (design 4.2).
- The golden test passes on the vendored fork before any change (design 4.5).

## Strategic Approach

### Facts that were checked

| Fact | Result | Source |
|---|---|---|
| allure2 tag 2.39.0 can be cloned | Yes. Commit `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`. | `git clone --depth 1 --branch 2.39.0 https://github.com/allure-framework/allure2` (done in the scratchpad) |
| Java sources of the two subprojects | In the git tag (`allure-plugin-api/`, `allure-generator/src/main`), and in the sources jars in the Gradle cache (`~/.gradle/caches/modules-2/files-2.1/io.qameta.allure/...-2.39.0-sources.jar`; the generator jar has 109 entries, the plugin-api jar 103 entries) | tag tree; cache listing |
| Built web assets | **Not in git.** `allure-generator/src/main/javascript` is the source and `build.gradle.kts` runs `npm ci` and webpack into `build/www`. The built `app.js`, `app.js.LICENSE.txt`, `styles.css`, `favicon.ico` are in `allure-generator-2.39.0.jar` (Gradle cache; Maven Central). Vendor them from this jar. | `allure-generator/build.gradle.kts`; jar listing |
| Plugin sources and plugin jars | The plugin Java sources are in the git tag under `plugins/*/src/main/java`. **No individual plugin jar or sources jar is on Maven Central** (HTTP 404 for all 10 plugins). The plugin jars and their static files come only in `allure-commandline-2.39.0.zip` (Maven Central, HTTP 200). | `curl` to repo1.maven.org |
| Plugin static files | In the git tag under `plugins/*/src/dist/` (`allure-plugin.yml`, `static/*`). `behaviors-plugin/src/dist/static/index.js` is in git (not built). | tag tree |
| Java release of upstream | `options.release.set(8)`; Checkstyle 12.2.0, Spotless with a license header. Our build has none of these. | upstream `build.gradle.kts` |
| Upstream tests | 108 files in `allure-generator/src/test`, 12 in `allure-plugin-api/src/test`; plugin tests 2-15 files each. They are in git, not in the sources jar. | tag tree |
| Which plugins differ from the bundled copy | The server bundles **2.29.0** plugin jars. Static files of `behaviors-plugin`, `packages-plugin` and `custom-logo-plugin` differ from 2.39.0 (`diff -rq` against the commandline zip). `screen-diff-plugin` static is the same. | diff on the commandline zip |
| Plugin dependencies | jira/xray need retrofit, `converter-jackson`, okhttp, jackson-databind, `allure-jira-commons`. The generator needs jackson-dataformat-xml/yaml, jaxb-annotations, commons-io, `allure-model`, jaxb-api, `allure1-model`, httpclient 4, freemarker, jsoup. The plugin-api needs opencsv, flexmark (+tables), freemarker, jaxb-api. | upstream `build.gradle.kts`; generator POM |

### Solution Direction

- Add two subprojects (`allure-plugin-api`, `allure-generator`) with a Gradle `include` in `settings.gradle`. Copy the Java sources, templates and `allure-version.txt` from the git tag at 2.39.0 without a source change. Copy the four built web assets from `allure-generator-2.39.0.jar` into `src/main/resources` of `allure-generator`.
- Put the plugin Java sources the server uses into the `allure-generator` module (design 4.2 shows `allure-generator/plugins/`), with `allure-jira-commons`. They compile with the generator. Keep the Java package names.
- The root project uses `implementation project(':allure-plugin-api')` and `implementation project(':allure-generator')`. The jars of the bundled plugins leave the `fileTree`, and the root plugin folders keep `allure-plugin.yml` and `static/` (the jar exclusion in `build.gradle` already does the first part). The classes of the plugins are then in the `allure-generator` jar, as in W02 ("compile plugins in") will make complete. See the decision below on W01 vs W02.
- Keep the version in one place: `allureVersion` stays for the `allure-model` BOM and the golden test; the generator dependency lines go away.
- Golden test (test only): run upstream `io.qameta.allure:allure-generator:2.39.0` and the fork on the same results, and compare outputs after the normalization of design 4.5.

### Key Design Decisions

- **Where the plugin sources live.** Option 1: inside `allure-generator` as an extra source folder (design 4.2). Option 2: one Gradle subproject for each plugin. The task names only two subprojects, so → Option 1. It keeps the build small and matches W02 ("compile all kept plugins in").
- **Plugin version: 2.39.0 for the sources.** The bundled jars are 2.29.0. Design 4.2 says the plugin sources come from allure2 at 2.39.0, and Section 4.3 says "keep" for each. So W01 moves the plugin code from 2.29.0 to 2.39.0. This is the one place where "no change of behaviour" does not fully hold: the static files of behaviors, packages and custom-logo differ. → Decided by the user: take the 2.39.0 sources; 2.39.0 static files for `behaviors-plugin` and `packages-plugin`; keep our files for `custom-logo-plugin` and `shadow-html-plugin`. Write each difference in `FORK.md`.
- **Golden test needs the 2.39.0 plugins on the upstream side.** Plugin jars exist only in the commandline zip. → Option A (recommended): the golden test compares only what the upstream generator jar has by itself (core plugins and Allure 2 results) plus the fork with plugins; the plugin classes under test (behaviors, packages) on the upstream side come from `allure-commandline-2.39.0.zip`, which a test-only Gradle task downloads from Maven Central and checks against a SHA-256 in the build. Option B: skip plugin classes in the golden test. Option A keeps the AC "byte compare of data/ and widgets/" honest, because `behaviors.json` and `packages.json` are widgets.
- **Compile settings.** Upstream uses `release 8`, Lombok 1.18.44, no Checkstyle in our build. → Compile the two subprojects with the same Lombok as the root (`io.freefair.lombok`), not with `release 8` (the root toolchain is Java 25). Do not bring Checkstyle or Spotless. Both are changes for `FORK.md`. Release level is a value the implementation measures; the proposal is the toolchain default.
- **Upstream tests.** The design says: bring the tests of the modules we change; do not port all (design 4.5). In W01 nothing changes, so port **no** upstream test, except the data the golden test needs. → The golden test is the proof. `allure-generator` upstream tests that need the web build (`testWeb`) are not ported.
- **Dependencies.** Put versions in `gradle/dependencies.gradle`. Take the versions from the upstream generator POM (jackson 2.21.2, commons-io 2.21.0) and from the Spring Boot BOM where the root already manages them. Run `./gradlew dependencies` and check that nothing is downgraded, because a file dependency bypassed version resolution before (comment in `gradle/dependencies.gradle` lines 17-21). Jackson 2 stays (design 4.4 item 7).

### Alternatives Considered

- Keep the binary dependency and patch with a copy of `ReportGenerator`: rejected by D1 (decided).
- Build `app.js` with Node from `allure-generator/src/main/javascript`: rejected by the task ("no Node build"). It also adds a Node download and a locked npm tree to our build.
- One subproject for each plugin: rejected, see above.
- Git submodule or a Gradle source dependency on the allure2 repository: rejected. The fork needs to change the code in W02 to W04 and W06, and the web assets are not in git.

## Risk & Gap Analysis

### Requirement Ambiguities

- "Our journey results": settled by the user. The golden set is a copy of `data/allure-results` under `src/test/resources` (see "Answers recorded").
- "Plugin sources the server uses": the list is not in the task. **Assumption (design 4.3):** behaviors, packages, junit-xml, xunit-xml, trx, xctest, jira, xray (Java), and custom-logo, screen-diff (static only). GaPlugin and MailPlugin are inside the generator module and stay in W01; W02 drops them.
- "Byte compare of data/ and widgets/": the design says "identical content" (section 4.5). **Assumption:** compare file sets and parsed JSON after the normalization of design 4.5, and byte compare the files that have no uid or time. Use bytes where possible and state which files needed normalization.
- W01 vs W02 on the plugin jars: the task says "plugin sources the server uses" (W01) and W02 says "compile all kept plugins in; simplify `AllurePluginLoader`". **Assumption:** W01 compiles the plugin classes into `allure-generator` and removes the plugin jar `fileTree`; W01 does not change `AllurePluginLoader` logic beyond what the removal of jars needs. The implementation checks `AllurePluginLoader` and `plugins.idx` against the removed jars; if a jar-based path breaks, keep the loader change minimal and list it in `FORK.md`.

### Edge Cases

- Duplicate classes: until the plugin jars leave the classpath, the same plugin class would load twice (jar 2.29.0 and source 2.39.0). The `fileTree` and the two `files(...)` lines must go in the same commit as the new subprojects.
- `allure-version.txt` carries `#project.version#`, which upstream replaces at build time. The fork must set a version (2.39.0) so the report footer is the same as upstream.
- Plugin discovery: the plugin classes found by `ServiceLoader`/`META-INF/services` (generator `META-INF` has 2 entries). The vendored module must keep those service files, or the reader plugins are not found.
- Native image: `NativeImageHints` and `reachability-metadata.json` list `io.qameta.allure` classes. Package names do not change, so no edit, but the plugin classes now come from the project jar. No native build here (W16).
- Report `app.js` hash: the web assets come from the jar, so they are byte-equal to upstream. The golden test also covers this.
- Large size: about 13.5k lines of Java plus plugins and a roughly 2 MB `app.js` enter git (design 4.5). Mark vendored folders as generated/vendored in `.gitattributes` if the repository has one (implementation proposal).
- `.gitignore` entries such as `build/` or `plugins/` patterns may hide the vendored folders. Check before the commit.

### Technical Risks

- Version drift from 2.29.0 to 2.39.0 in plugin code and static files: could change the report in small ways. Mitigation: the golden test uses 2.39.0 upstream, so it does not detect a difference to the old 2.29.0. Write the difference in `FORK.md` and run the existing server tests that read report files.
- Dependency downgrades or conflicts (jackson, commons-io, httpclient 4, jaxb-api, retrofit 2.11.0 vs `converter-jackson` 3.0.0 used by upstream jira 2.39.0). Mitigation: check `./gradlew dependencies`; upstream 2.39.0 jira plugin may need retrofit 3. Decide the retrofit version by running the jira plugin tests that exist in the tag (jira: 7 test files). This is a task for the implementation. Jira export is final-only (Q7), so the risk to live runs is low.
- Build time and size: two more subprojects and the tests of the golden test add time. Mitigation: run the golden test in the normal `test` task but keep the data small.
- Lombok and Java 25 with 2019-era sources: possible warnings, not errors (Lombok 1.18.44 supports 25). Measure at the first compile.
- JDK 25 on the host: Gradle cannot provision it. Use `-Porg.gradle.java.installations.paths=...` (task build note).
- No upstream test run in our build: a vendored change in later tasks could break upstream behaviour without a test. Mitigation: W02+ add tests for each change; the golden test stays.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | All existing tests pass | Yes | Needs the plugin version move (2.29.0 to 2.39.0) to not break `AllurePluginLoaderTest`, `BrandingPluginTest`. Check at the first build. |
| 2 | Golden test: fork == upstream 2.39.0 on journey results | Partial | Data: copy of `data/allure-results` in `src/test/resources`. Upstream plugin jars need the commandline zip (decided above). Normalization of uids and times follows design 4.5. |
| Scope: web assets vendored, no Node build | Yes | Take `app.js`, `app.js.LICENSE.txt`, `styles.css`, `favicon.ico` from the 2.39.0 generator jar; plugin static files from the git tag. |
| Scope: `FORK.md`, licence | Yes | Origin tag 2.39.0, commit `224d3dd`, licence, the list of changes (plugin version move, Lombok/compile settings, no Checkstyle/Spotless, web assets from the jar). |
| Scope: server depends on the subprojects | Yes | Two lines in `gradle/dependencies.gradle`. |

## Open questions

None.

## Answers recorded (user)

1. **Golden data (answer).** The golden test uses the set `data/allure-results` (52 files, 268K; untracked, not git-ignored). The test must be reproducible in CI, so the implementation copies this set into `src/test/resources` (for example `src/test/resources/golden/allure-results/`) and the test reads only the copy. The test does not read `data/`. The repository sets and upstream test data (Allure 1 XML, JUnit XML) may be added as extra inputs, but they are not required.
2. **Plugins (answer).** Move to the 2.39.0 plugins. Build all kept plugins from the 2.39.0 sources. `behaviors-plugin` and `packages-plugin` take their 2.39.0 static files. `custom-logo-plugin` and `shadow-html-plugin` keep our static files. Record this change in `FORK.md`.
