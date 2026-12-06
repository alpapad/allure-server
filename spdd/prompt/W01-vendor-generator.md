# W01: Vendor the Allure 2.39.0 generator unchanged (D1)

## Requirements

Put the Allure 2.39.0 report generator, its plugin API and the plugins that the server uses into this repository as two Gradle subprojects, with no change of behaviour. The server then depends on its own copy, so later tasks (W02 to W04, W06) can change the generator code. A golden test shows that the copy makes the same report as upstream 2.39.0.

Boundary: copy only. No code change except what the build needs. No Node build. No removal of GaPlugin, MailPlugin or `DummyReportGenerator` (W02). No change of `AllurePluginLoader` logic. No native build (W16).

## Entities

```mermaid
classDiagram
direction TB

class AllurePluginApi {
    <<subproject allure-plugin-api>>
    io.qameta.allure interfaces and models
    88 files from tag 2.39.0
}
class AllureGenerator {
    <<subproject allure-generator>>
    io.qameta.allure.* generator code, 74 files
    resources tpl/*, allure-version.txt
    resources app.js, app.js.LICENSE.txt, styles.css, favicon.ico
    plugins/ Java sources of 8 plugins + allure-jira-commons
}
class PluginFolder {
    <<src/main/resources/plugins/*>>
    allure-plugin.yml
    static/*
}
class ServerApp {
    <<root project>>
    AllureReportGenerator
    AllurePluginLoader
}
class GoldenTest {
    GoldenReportTest
    GoldenReportNormalizer
}
class UpstreamCli {
    <<allure-commandline-2.39.0.zip>>
    upstream generator and plugin jars
}
class GoldenData {
    src/test/resources/golden/allure-results
}
class ForkMd {
    FORK.md (one in each subproject)
}

AllureGenerator --> AllurePluginApi : api project dependency
ServerApp --> AllureGenerator : implementation project
ServerApp --> AllurePluginApi : implementation project
ServerApp --> PluginFolder : reads static files
GoldenTest --> GoldenData : reads
GoldenTest --> AllureGenerator : fork side, in the test JVM
GoldenTest --> UpstreamCli : upstream side, separate process
ForkMd --> AllureGenerator : lists our changes
```

No server entity changes. `AllurePluginLoader.BUNDLED_EXTENSIONS` keeps the same class names; the classes now come from the `allure-generator` project.

## Approach

1. Source of the copy:
   - Clone `https://github.com/allure-framework/allure2` at tag `2.39.0` (commit `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`) into a temporary folder outside the repository. Copy from it. Do not add a submodule.
   - `allure-plugin-api/src/main` and `allure-generator/src/main/java` and `allure-generator/src/main/resources` (`tpl/`, `allure-version.txt`) come from the git tag.
   - The built web assets are not in git. Take `app.js`, `app.js.LICENSE.txt`, `styles.css`, `favicon.ico` from `allure-generator-2.39.0.jar` (Gradle cache or Maven Central). Do not copy `allure-generator/src/main/javascript`, `package.json` or `webpack`.
   - Plugin Java sources come from `plugins/<name>/src/main/java` of the tag (no plugin jar or sources jar is on Maven Central). `allure-jira-commons/src/main/java` comes from the tag too. The generator has no `META-INF/services` file in the tag; the jar entries in `META-INF` are only the manifest and Maven data.
2. Layout (design 4.2):
   - `settings.gradle`: `include 'allure-plugin-api', 'allure-generator'`.
   - Plugin sources go in `allure-generator/plugins/<name>-plugin/src/main/java` and `allure-generator/plugins/allure-jira-commons/src/main/java`. `allure-generator/build.gradle` adds them as extra `srcDir` entries of `sourceSets.main.java`. The Java package names stay as they are. No subproject for each plugin.
   - `screen-diff-plugin` and `custom-logo-plugin` have no Java (verified: only `src/dist`).
3. Plugin version move 2.29.0 to 2.39.0 (decided by the user):
   - The plugin classes now come from the 2.39.0 sources. `behaviors-plugin` and `packages-plugin` take the 2.39.0 `static/index.js` (verified differences: added `hu` translation). `screen-diff-plugin` static is the same already. `custom-logo-plugin` and `shadow-html-plugin` keep our static files.
   - All `allure-plugin.yml` files in `src/main/resources/plugins` are the same as in the 2.39.0 `src/dist` (verified with `diff`). Keep them.
   - The plugin jars and the `lib/` folders (jira, xray, xctest) are removed from `src/main/resources/plugins` with `git rm`. The dependencies come from Gradle.
4. Dependencies:
   - Versions in `gradle/dependencies.gradle`. Take the versions from the upstream root `build.gradle.kts` (jackson 2.21.2 BOM, commons-io 2.21.0, jaxb-api 2.3.1, allure1-model 1.0, httpclient 4.5.14, freemarker 2.3.34, jsoup 1.22.1, opencsv 5.12.0, flexmark 0.62.2, lombok 1.18.44, retrofit and converter-jackson 3.0.0). Where the Spring Boot BOM already manages a library, the Boot version wins and no version number is written. `allure-model` stays 2.33.0 (via `allureVersion`; the property is kept, and a comment in `gradle/dependencies.gradle` says that it is the version of `allure-model`, not of the generator).
   - The upstream 2.39.0 jira and xray plugins need retrofit 3. The old root runtime lines (retrofit 2.11.0, converter-jackson 2.11.0) move to the version that the 2.39.0 plugin sources compile with (3.0.0). Check with `./gradlew dependencies` that nothing is downgraded and that no kotlin stdlib comes in unexpectedly (okhttp 5 needs kotlin-stdlib; the old comment forbids it). If it comes in, accept it and update the comment, as the user decided "move to 2.39.0".
   - Result (sync): okhttp is not pinned to 5.3.2. It resolves to 4.12.1 (the Spring Cloud BOM raises it; retrofit 3.0.0 declares okhttp 4.12.0). `kotlin-stdlib` comes in through `allure-model` and okhttp. Both are accepted (user decision). The root keeps retrofit and converter-jackson as `runtimeOnly` lines; `allure-generator` has them as `implementation`. The comment in `gradle/dependencies.gradle` says this.
   - `xmlwise:xmlwise:1.2.11` is a Maven Central library: use it as `implementation` of `allure-generator` and remove the `files(...)` line.
5. Compile settings: use the root toolchain (Java 25) and the `io.freefair.lombok` plugin in the two subprojects. Do not use `options.release.set(8)`, Checkstyle, Spotless or SpotBugs. All of these go in `FORK.md`. If a Java 25 compile error comes from the 2019-era sources, fix it with the smallest change and record it in `FORK.md` and with the line "Modified by allure-server" in the file.
6. Golden test (cannot use upstream as a class path dependency: the fork has the same package names, so two copies cannot be in one JVM):
   - Fork side: the test builds the report in the test JVM with `ReportGenerator` and `ConfigurationBuilder` (as `AllureReportGenerator` does) with the plugins loaded by `AllurePluginLoader` from a temporary plugin folder.
   - Upstream side: a separate process. A Gradle configuration `upstreamAllureCli` resolves `io.qameta.allure:allure-commandline:2.39.0@zip` from Maven Central. A test-only Gradle task unpacks it to `build/upstream-allure` and passes the path as a system property. The test runs `bin/allure generate <results> -o <out> --clean` with `JAVA_HOME` set to the JVM of the test. The task checks the SHA-256 of the zip (value measured by the implementation from Maven Central `.sha256`, written in the build file).
   - The fork side uses the golden data copy and the nine plugin folders. The test never reads `data/`.
   - Same plugin set on both sides: the `allure.yml` of the zip lists junit-xml, xunit-xml, trx, behaviors, packages, screen-diff, xctest, jira, xray. The fork side copies the same nine plugin folders from `src/main/resources/plugins` into a temporary folder, and not `custom-logo` and `shadow-html` (they add only static files). The upstream plugin folders have jars and the fork ones have static files only, so the fork loads the classes from the class path.
   - Compare: the file sets and contents of `data/` and `widgets/`; `app.js`, `styles.css` and `favicon.ico` byte for byte. Rules for `data/` and `widgets/`: byte compare when the file has no uid or time; JSON compare after normalization for the rest (see Operations step 9). The test states in its failure message which files needed normalization.
   - Input: only `src/test/resources/golden/allure-results` (copy of `data/allure-results`, decided by the user). The test does not read `data/`.
7. No change of behaviour: the existing server tests are the second check (AC 1). `AllurePluginLoaderTest` and `BrandingPluginTest` must pass after the plugin version move.
8. Exception handling: none new. A build or test failure is the only failure mode. No `GlobalExceptionHandler` change.

## Structure

### Inheritance Relationships
1. All classes keep their upstream types (`ReportGenerator`, `Plugin`, `Extension`, `Aggregator`, `Reader`, ...). No new type in the two subprojects.
2. New test classes: `GoldenReportTest` and `GoldenReportNormalizer` (package `io.qameta.allure.golden`, in the root `src/test/java`).

### Dependencies
1. Root `implementation project(':allure-plugin-api')` and `implementation project(':allure-generator')` replace the two `io.qameta.allure:...:$allureVersion` lines.
2. `allure-generator` `api project(':allure-plugin-api')`. `allure-plugin-api` `api` jackson-databind, slf4j-api. Other libraries as in upstream `build.gradle.kts` (Approach 4).
3. The root keeps `io.qameta.allure:allure-model` and `org.allurefw:allure1-model` through the `api`/`implementation` of the generator (not an own line, unless the root code uses them directly; check with a compile).
4. The `allure-generator` project also has `jackson-dataformat-xml`, `jackson-dataformat-yaml`, `jackson-module-jaxb-annotations`, `allure-model` (`$allureVersion`), retrofit, converter-jackson and xmlwise as `implementation`; the Spring Boot BOM comes with `platform(SpringBootPlugin.BOM_COORDINATES)` in each subproject.
5. The root test uses the zip configuration `upstreamAllureCli` (test-only; not in `runtimeClasspath`).

### Layered Architecture
1. Build layer: `settings.gradle`, `gradle/dependencies.gradle`, `build.gradle` of the root and of the two subprojects.
2. Library layer: `allure-plugin-api`, `allure-generator` (vendored).
3. Application layer: unchanged server code.
4. Test layer: golden test and its data.
5. Exception handling layer: no change.

## Operations

### Step 1 - Get the sources
1. Clone allure2 at tag 2.39.0 into a folder outside the repository (shallow clone). Check `git rev-parse HEAD` is `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`.
2. Unpack `allure-generator-2.39.0.jar` (from `~/.gradle/caches/modules-2/files-2.1/io.qameta.allure/allure-generator/2.39.0/`) to a second temporary folder, only to read the four web assets.
3. Do not run any script from these folders.
4. Result (sync): no vendored source file needed a change, so `FORK.md` lists no "Modified by allure-server" file.

### Step 2 - Create allure-plugin-api
1. Copy `allure-plugin-api/src/main` (88 Java files) to `allure-plugin-api/src/main` in the repository. Copy `LICENSE` of the repository root of allure2 to `allure-plugin-api/LICENSE`. The tag has no `NOTICE` file; if one exists at the tag, copy it too. Keep all file headers.
2. Create `allure-plugin-api/build.gradle`: plugin `java-library`; `io.freefair.lombok` (same version as in the root); dependencies as in Approach 4 (`api` jackson-databind and slf4j-api; `implementation` jaxb-annotations, opencsv, flexmark, flexmark-ext-tables, jaxb-api, freemarker). No tests are copied.
3. Create `allure-plugin-api/FORK.md` (Step 8).

### Step 3 - Create allure-generator
1. Copy `allure-generator/src/main/java` (74 files, includes `DummyReportGenerator`, `GaPlugin`, `MailPlugin`) and `allure-generator/src/main/resources/tpl` and `allure-version.txt` into `allure-generator/src/main/...`.
2. Set the content of `allure-version.txt` to the value `2.39.0` in place of `#project.version#` (the upstream `processResources` replaces the token; our build does not). Check the file format of the 2.39.0 jar (`allure-version.txt` inside the jar) and make the same bytes. Write this in `FORK.md`.
3. Copy `app.js`, `app.js.LICENSE.txt`, `styles.css`, `favicon.ico` from the jar into `allure-generator/src/main/resources/` at the same relative path as in the jar. Check that the paths are the same as in the jar listing.
4. Copy plugin Java sources: for each of `behaviors`, `packages`, `junit-xml`, `xunit-xml`, `trx`, `xctest`, `jira`, `xray`, copy `plugins/<name>-plugin/src/main/java` to `allure-generator/plugins/<name>-plugin/src/main/java`; copy `allure-jira-commons/src/main/java` to `allure-generator/plugins/allure-jira-commons/src/main/java`. Copy `LICENSE`.
5. Create `allure-generator/build.gradle`: `java-library`, lombok plugin, `api project(':allure-plugin-api')`, `sourceSets.main.java.srcDirs` with the nine plugin source folders, dependencies as in Approach 4. No `node` plugin, no `buildWeb`.
6. Create `allure-generator/FORK.md` (Step 8).
7. Check that the web asset files are not changed by Gradle `processResources` (no `filter`). They must stay byte-equal to the jar.

### Step 4 - Update settings and dependencies
1. `settings.gradle`: add `include 'allure-plugin-api', 'allure-generator'` after `rootProject.name`.
2. `gradle/dependencies.gradle`: replace the two `io.qameta.allure` lines with the two `project(...)` lines; delete the `fileTree` line and the `files(...)` line and the old comment block; keep a short new comment; update the retrofit lines (Approach 4); add the `allure-model` and `allure1-model` lines only if the root needs them.
3. Add the `upstreamAllureCli` configuration (resolvable, not consumable) and its dependency `io.qameta.allure:allure-commandline:2.39.0@zip`. Put it in `gradle/testing.gradle` or `build.gradle` (follow the existing style).
4. The subprojects share the toolchain: add `subprojects { }` (or `allprojects`) configuration for the Java 25 toolchain, `compileJava.options.encoding = 'UTF-8'`, and the Maven Central repository, in the root `build.gradle` or in each subproject. Prefer the subproject files. The Spring Boot BOM (dependency management plugin of the root) does not reach the subprojects; apply `platform(SpringBootPlugin.BOM_COORDINATES)` or the same BOM import in each subproject (the implementation picks one way and checks `./gradlew :allure-generator:dependencies`).

### Step 5 - Plugin folders in src/main/resources/plugins
1. `git rm` all `*.jar` in `src/main/resources/plugins` (plugin jars and the jars in `lib/`). The empty `lib/` folders go away.
2. Overwrite `behaviors-plugin/static/index.js` and `packages-plugin/static/index.js` with the 2.39.0 `src/dist/static/index.js`. Do not change `custom-logo-plugin`, `shadow-html-plugin`, `screen-diff-plugin` (same as 2.39.0).
3. Update `src/main/resources/plugins/README.txt` only if it names jars (it says only "unpack the plugin to this folder"; no change expected).
4. `build.gradle`: the `processResources` exclude of `plugins/**/*.jar` and `allurePluginIndex` (`exclude '**/*.jar'`) can stay, because there are no jars left. Leave them (W02 cleans up). Check that `plugins.idx` lists the same files minus the removed jars.
5. `AllurePluginLoader`: no edit. Run `AllurePluginLoaderTest`. If it fails because a jar or a `lib` path is gone, make the smallest change in the test or loader and record it in the commit text and in the sync file (`AllurePluginLoader` is server code, not part of the fork).

### Step 6 - Golden data
1. (Decided by the user, 2026-12-06.) Copy `data/allure-results` (52 files, 268K) to `src/test/resources/golden/allure-results/`. Copy as it is, including attachments. If `.gitignore` hides any file (the `*.zip`, `*.log` patterns), tell it in the sync file (check with `git status` and `git check-ignore -v`). `.gitignore` also gets two lines for the build folders of the subprojects (`/allure-plugin-api/build`, `/allure-generator/build`).
2. Do not commit `data/` itself.

### Step 7 - Golden test
1. `GoldenReportNormalizer` (test helper, package `io.qameta.allure.golden`):
   - Input: two report folders. Output: list of differences (empty if the same).
   - Compare the file sets of `data/` and `widgets/` (relative paths). File names in `data/test-cases`, `data/attachments` and `data/*-container` come from random uids: map each to a key. Key of a test-case file: the `fullName` + `historyId` + `start` of its JSON; key of an attachment file: the key of the test case that links it + the attachment `name` + the position in the test case. Key of a container file: the sorted keys of its `children`. Replace every uid string that is a value of `uid`, `testCaseId`'s link targets and `source` fields in all JSON by its key before the compare. If the implementation finds another random field, add it and list it in the test and in the failure message.
   - Ignore: `reportUuid`, `reportName`-independent time fields that the generator writes at generation time (`data/*.json` fields measured by running the generator twice on upstream: the fields that differ between two upstream runs are the ignore list; the implementation measures it).
   - A file without uid or time must be equal byte for byte. Check this first, and normalize only the files that differ.
   - Compare `app.js`, `styles.css`, `favicon.ico` byte for byte (`MessageDigest` SHA-256 equality is enough).
2. `GoldenReportTest` (JUnit 5, AssertJ, no Spring context):
   - Needs the system properties `allure.golden.upstream.home` (set by the Gradle test task to `build/upstream-allure/allure-2.39.0`) and the results folder (class path resource).
   - `@BeforeAll`: copy nine plugin folders to a `@TempDir`; run upstream: `ProcessBuilder(<home>/bin/allure, "generate", <results copy>, "-o", <upstream out>, "--clean")` with `JAVA_HOME` = `System.getProperty("java.home")`, 120 s timeout, fail with the process output when the exit code is not zero. Do not use `-Dallure.plugins.directory` for the fork side in a way that changes the global state of other tests; build the fork `Configuration` with `ConfigurationBuilder.bundled().withPlugins(...)` directly. Use `ReportGenerator.generate(Path output, Path... resultsDirectories)`.
   - Tests: (a) same file sets and normalized contents for `data/`; (b) same for `widgets/`; (c) web assets equal; (d) the report has the expected size (at least 1 test case in `data/test-cases`), so an empty report cannot pass; (e) the upstream tool really ran (the upstream `index.html` exists). Implemented extra tests (8 tests in all): (f) `twoRunsOfUpstreamAreTheSame`: two upstream runs are the same after normalization (stability); (g) `aChangedValueIsFound` and (h) `anAddedFileIsFound`: negative tests that show the comparison fails when a value changes or a file is added.
   - Measure the random fields once, by hand, during the implementation (run upstream twice and compare). Write the ignore list in the code. Measured result: the ignore list is empty (`GoldenReportNormalizer.IGNORED_FIELDS`); only uids and the order of lists need normalization.
3. Gradle (implemented in `gradle/testing.gradle`): the task `unpackUpstreamAllureCli` (type `Sync`, checks the SHA-256 `af685fdd1655abcfbe1f2e48c6fe133b4842fbded3f1cc29f9232009d351ce1a` in `doFirst`) unpacks the zip to `build/upstream-allure`. In `test { }` add `dependsOn` the task that unpacks the zip, and `systemProperty 'allure.golden.upstream.home', ...`. The test must work offline after the first download (Gradle cache).
4. The test must pass on the vendored fork before any change (design 4.5). If it fails, the cause is a copy error or a Java 25 difference. Fix the copy; do not weaken the test.

### Step 8 - FORK.md (in both subprojects)
1. Text in ASD-STE100. Content: origin (`https://github.com/allure-framework/allure2`, tag `2.39.0`, commit `224d3dd5d6f6df30e8f9cbace62696d2c24d688f`), licence (Apache License 2.0; `LICENSE` and headers kept), and a table of our changes: 
   - no Node build; the four web assets are copied from `allure-generator-2.39.0.jar`;
   - `allure-version.txt` has `2.39.0` in place of `#project.version#`;
   - build: Gradle Groovy DSL, root Java 25 toolchain, `io.freefair.lombok`, no `release 8`, no Checkstyle, Spotless, SpotBugs, no upstream tests, no `node` plugin;
   - plugin sources are compiled into `allure-generator` (`plugins/`); no distribution zip; the plugin folders in `src/main/resources/plugins` keep only `allure-plugin.yml` and `static/`;
   - plugin version move from 2.29.0 to 2.39.0; the static files of `behaviors-plugin` and `packages-plugin` are the 2.39.0 files (`hu` translation added); `custom-logo-plugin` and `shadow-html-plugin` keep our files (`shadow-html-plugin` is not an upstream plugin);
   - retrofit and converter-jackson 3.0.0 (as upstream 2.39.0) in place of 2.11.0;
   - each source file that is changed (for a Java 25 compile error) and the line "Modified by allure-server" under its header.
   - the first run downloads `allure-commandline` 2.39.0 (Gradle cache; offline after that); `FORK.md` has a "Test" section for this;
   - Not copied: upstream tests, `allure-commandline`, `allure-jira-commons` tests, E2E tests, `javascript` sources, other plugins.
2. The root `README.md` gets no change in W01. Add a one-line link to the two `FORK.md` files in the "Development" or "Build" part if the README has one (optional).

### Step 9 - Run the checks
1. `./gradlew build -Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre` passes (JVM, all tests, including the golden test, `FlywayH2MigrationTest`, and the PostgreSQL test if Docker is available).
2. `./gradlew dependencies --configuration runtimeClasspath` shows no unwanted downgrade (jackson 2.21.x, commons-io 2.21.0) and no `io.qameta.allure:allure-generator` or `allure-plugin-api` binary.
3. Check the resulting `bootJar` has no `plugins/**/*.jar` and still has the static files of the plugins and `META-INF/allure-server/plugins.idx`.
4. No `nativeCompile`, no `nativeTest`, no `-Pnative`.
5. Write in the report: result of the build, which files the normalizer had to normalize, and the ignore list of random fields.

## Norms

1. Annotation standards: none new in the vendored code. Lombok as upstream.
2. File headers: keep the upstream licence header on every copied file. Add the line "Modified by allure-server" under the header only to a file that is changed.
3. Commits: one commit for the pure copy (sources, assets, `FORK.md`) before any edit, then separate commits for the build wiring and the golden test. This keeps the diff to upstream readable.
4. Dependencies: versions in `gradle/dependencies.gradle`; no version number for a library that the Spring Boot BOM manages.
5. Build files: Groovy DSL as the root build.
6. Tests: JUnit 5 and AssertJ as in the existing tests; no Spring context in the golden test; no network access except the first resolve of the zip by Gradle.
7. Documentation: `FORK.md` in ASD-STE100 Simplified Technical English; code and identifiers as they are.
8. Logging: no change.

## Safeguards

1. Functional: no behaviour change. All existing tests pass (AC 1). The golden test passes on the copy before any other change (AC 2).
2. Functional: the golden test compares `data/` and `widgets/` of the fork and of upstream 2.39.0 on the same results, with the same plugin set. It must fail if one file differs after the allowed normalization.
3. Legal: `LICENSE` and all headers kept. `FORK.md` lists every change.
4. Data: the golden input is the copy under `src/test/resources/golden/allure-results`. The test never reads `data/`.
5. Integration: package names stay `io.qameta.allure`. `NativeImageHints` and `reachability-metadata.json` need no change. `AllurePluginLoader.BUNDLED_EXTENSIONS` keeps working with the project classes.
6. Technical: the plugin jars are removed from the class path and from the plugin folders in the same commit as the new subprojects. Otherwise the same class loads twice (2.29.0 jar and 2.39.0 source).
7. Technical: no Node, npm or webpack in the Gradle build. The four web assets are byte-equal to the 2.39.0 jar.
8. Technical: no native build in this task (the native image check is W16). Do not edit native-image metadata.
9. Technical: the upstream tool is downloaded only by Gradle as a dependency (Maven Central) and only for tests. Its SHA-256 is checked. The unpacked files are data: the test runs only `bin/allure` of that tool and does not run any other script from it.
10. Scope: do not remove GaPlugin, MailPlugin, `DummyReportGenerator` or the Influx and Prometheus plugins (W02). Do not add stable uids, zip output or history changes (W03, W04, W06).
11. Scope: do not copy the upstream tests, `allure-commandline`, or plugins that the server does not use.
12. Exception handling: no business exception, no `GlobalExceptionHandler` change.
