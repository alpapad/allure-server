# SPDD Analysis: W04 Write reports directly into a zip (D1, D2)

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W04-zip-output.md`. There is no GitHub issue: issues are disabled.)

# W04: Write reports directly into a zip (D1, D2)

**Depends on:** W02
**Design:** `../incremental-runs.md`, Section 5 (D2), section 11, Q5
**Estimate (agent time):** 10-15 min

## Scope

- `ReportOutput` abstraction in the fork, with `ZipReportOutput` and `DirectoryReportOutput`.
- The zip is the **only** report storage of the server from day 1 (Q5, new deployment). No
  `allure.reports.storage` setting. `DirectoryReportOutput` is used only by the tests (golden test).
- Already-compressed entries STORED, text entries DEFLATED.
- Branding, title and logo applied inside the generation.

## Acceptance criteria

- [ ] The zip content equals the folder content (golden test).
- [ ] No duplicate entries.
- [ ] `POST /api/report` (generate) makes `<uuid>.zip` and no report folder.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

Notes from the main session: build with the Gradle Java installation path option of the task context. Fork rule: each
changed Java file in `allure-generator/` gets a "Modified by allure-server" marker and `allure-generator/FORK.md` gets an
entry. W05 (serve the zip) is a later task. W04 must keep the server able to serve reports, or state clearly what W05 must
add.

## Domain Concept Identification

### Existing Concepts (from codebase)

- `ReportGenerator` (fork, `allure-generator/src/main/java/io/qameta/allure/ReportGenerator.java`): reads results, runs the
  `Aggregator2` extensions with a `ReportStorage`, then `ReportWebGenerator` writes the web files. Its `generate(Path, ...)`
  makes a `FileSystemReportStorage` on the output folder. The overload that takes a storage is private. It also runs the old
  `Aggregator` extensions in a temp folder (none are bundled).
- `ReportStorage` (plugin API, three methods `addDataJson`, `addDataBinary`, `addDataFile`): all data files go through it. It has
  two implementations in the fork: `FileSystemReportStorage` (folder) and `InMemoryReportStorage` (single-file mode).
- `ReportWebGenerator` (fork): writes `app.js`, `styles.css`, `favicon.ico`, every plugin static file
  (`plugin/<id>/<file>`) and `index.html` directly into the output folder with `Files`. It bypasses `ReportStorage`.
  The decision "inline" is `reportStorage instanceof InMemoryReportStorage`.
- Data writers: `AttachmentsPlugin` (calls `addDataFile` from a `parallelStream`), all the JSON aggregators
  (`CommonJsonAggregator2`, `CompositeAggregator2`), `JiraExportPlugin`, `XrayTestRunExportPlugin`. All use `ReportStorage`.
  No bundled extension is an old `Aggregator` (confirmed in `ConfigurationBuilder`: only `Aggregator2`, `Reader`, contexts).
  `ReportWebPlugin` (old `Aggregator`, deprecated) is in the source but not bundled.
- `AllureReportGenerator` (server, `helper/`): builds one `Configuration` in its constructor (`ConfigurationBuilder.bundled()`
  with the plugins from `allure/plugins` and two extensions), then calls the fork generator for each report. It then runs
  every enabled `AllureServerPlugin.onGenerationFinish(Path reportDirectory, ...)`.
- `AllureServerPlugin` listeners today: `BrandingPlugin` (calls `BrandingService.applyBranding(reportFolder)`),
  `CustomReportMetaPlugin` (writes the custom logo into the `plugin/custom-logo` folder of the report and rewrites
  `widgets/summary.json` with `allure.title`), `YouTrackPlugin` (uses only `reportDirectory.getFileName()` as the uuid, no
  file access). All three are built-in (`SpringConfiguration.builtInPlugins()`).
- `BrandingService`: after generation it copies `favicon.svg`, `brew-brand.css` and `brew-brand.js` into the report root and
  injects three tags before `</head>` of `index.html` (marker file makes it idempotent). It is also used by
  `uploadReport` and by `BrandingSweepConfiguration` (a start-up sweep over report folders).
- `SummaryPlugin`: uses `configuration.getReportName()` for `summary.json` when it is not null (otherwise the executor
  `reportName`). The `index.html` template uses the same value for `<title>`. So `ConfigurationBuilder.withReportName(title)`
  has the same effect as the `CustomReportMetaPlugin` title rewrite, and the trend items keep the executor report name
  (the same as today).
- `custom-logo-plugin` (server resources): `allure-plugin.yml` with `cssFiles: styles.css`, static `custom-logo.svg` and
  `styles.css`. `DefaultPlugin.getPluginFiles()` lists every file of the `static` folder, and `ReportWebGenerator` writes the
  files that are not js/css as plain plugin files. So a logo file that is put in the plugin `static` folder before the plugin
  loads reaches the report with no post-processing.
- `JpaReportService.generateLocked` (W03): report folder `reportsDir/<uuid>`, generate, `history.readGenerated(folder)`,
  save in one transaction, delete the folder on a failed save, `redirection.mapRequestTo(path, folder)`, `handleMaxHistory`
  deletes old folders with `deleteQuietly`. The size is `ReportEntity.sizeKB(folder)` (`FileUtils.sizeOfDirectory`).
- `HistoryService.readGenerated(Path reportDir)` (W03): one small method that reads the five `history/*.json` files of the
  generated report. W03 prepared this method so that W04 changes only it.
- Report serving today (`RedirectConfiguration.addResourceHandlers`): a `PathResourceResolver` on `file:<allure.reports.dir>`
  with an index.html rule for folders. The "latest" URL `reports/<path>` is a redirect (`ServeRedirectHelper`) to the folder
  URL. Security matches `/allure/reports/**` (`SecurityConfiguration`). Delete and cleanup use `deleteQuietly(folder)` in
  `JpaReportService` (five places), `handleMaxHistory` and `CleanUpServiceConfiguration.delete`.
- `GoldenReportTest`, `GoldenSupport` (root `src/test/java/io/qameta/allure/golden/`): generate with the fork and with upstream
  2.39.0 from the same results and compare folders. W04 adds a second comparison: folder output vs zip output.

### New Concepts Required

- `ReportOutput` (fork): the one place where a report is written. Operations: put bytes, put a file, commit, abort. Writers do
  not know if the target is a folder or a zip.
- `DirectoryReportOutput`: upstream behavior (folder). Used only by tests and by `generateSingleFile`.
- `ZipReportOutput`: writes `<uuid>.zip.tmp` with one `ZipOutputStream`, then makes `<uuid>.zip` with an atomic move.
- `ReportStorage` over a `ReportOutput` (data files go to the output).
- A brand plugin of the server (resources only): the Brew.QA CSS, JS and icon as the static files of a normal Allure plugin.
- A small server helper for the zip file of a report (path from uuid, size, delete). W05 replaces it with `ReportStore`.

### Key Business Rules

- The server writes a report only as `<allure.reports.dir>/<uuid>.zip`. No report folder, no `allure.reports.storage` setting
  (Q5). The folder output is for tests only.
- A zip cannot replace an entry, so a name must be written once. Tests throw on a duplicate. Production keeps the first entry
  and logs an error (design 5.3).
- Entries of already-compressed types (png, jpg, jpeg, gif, webp, mp4, webm, zip, gz) are STORED. All others are DEFLATED.
  This is what makes cheap HTTP Range reads possible in W05.
- A zip is visible under its final name only when it is complete (write to `.tmp`, fsync, atomic move).
- Branding, title and logo are part of the generation. There is no change to the report after it is written.
- The zip content must equal the folder content of the same generation.
- Nothing in the fork uses `jdk.zipfs` (native image safety, design 5.1). Only `java.util.zip`.

## Strategic Approach

### Solution Direction

- Fork change, small and in three places: (1) `ReportGenerator` gets a public `generate(ReportOutput, resultsDirectories)`;
  the `Path` overloads stay and make a `DirectoryReportOutput`. (2) `ReportWebGenerator` writes through the `ReportOutput`
  instead of `Files`. (3) A `ReportStorage` implementation on top of `ReportOutput` replaces the use of
  `FileSystemReportStorage` in the generate path (`FileSystemReportStorage` and `InMemoryReportStorage` stay for
  `generateSingleFile`; the folder class may be deleted if nothing uses it).
- Server: `AllureReportGenerator.generate` creates a `ZipReportOutput` for `<uuid>.zip`, generates, commits, then runs the
  listeners. On any exception the output is aborted (the `.tmp` file is deleted).
- `JpaReportService.generateLocked` uses the zip path in place of the report folder: the destination, the size
  (zip file size), the delete after a failed save, `handleMaxHistory`, and the other delete calls. `HistoryService.readGenerated`
  reads the five entries from the zip with `java.util.zip.ZipFile`.
- Branding, title, logo:
  - Title: `ConfigurationBuilder.withReportName(allure.title)` in `AllureReportGenerator.configuration()`.
  - Logo: before the plugins load, write the logo file and its CSS into the `static` folder of `custom-logo-plugin` in the
    plugins folder (the same CSS text as `CustomReportMetaPlugin` today). The generation then writes them as normal plugin files.
  - Brand: a new plugin folder `brew-brand-plugin` in `src/main/resources/plugins` (`allure-plugin.yml` with `cssFiles` and
    `jsFiles`; static `brew-brand.css`, `brew-brand.js`, `favicon.svg`). The existing generation code puts the links into
    `index.html`. The brand JS resolves the icon next to the script (not at the report root), so it works from
    `plugin/brew-brand/`.
  - `BrandingPlugin` and `CustomReportMetaPlugin` leave `builtInPlugins()` and are deleted with their tests.
    `BrandingService` and `BrandingSweepConfiguration` stay in W04 (see "What breaks until W05").
- What breaks until W05 (state clearly, as the task asks): `ReportOutput` writes `<uuid>.zip`, but the resource handler serves
  folders. So after W04 the URL `/allure/reports/<uuid>/` and the "latest" redirect answer 404 for a generated report, and
  `GET /api/report` still lists it with the right URL. The server cannot show a new report until W05. To keep it working
  otherwise, W04 does the minimum that is needed for the zip to be a first-class file: size, delete, cleanup and failed-save
  cleanup work on the zip (they would leak files otherwise). `uploadReport` stays as it is (folder, `BrandingService`): upload
  packing is a W05 acceptance criterion, and the existing folder resolver still serves the uploaded folders until W05 removes it.
- W05 must add: `ReportStore` (zip only), the zip resolver with Range and ETag, the open-zip LRU, `GET /api/report/{uuid}/archive`,
  upload packing with branding (the folder branding of `BrandingService` then moves into the pack step or is replaced by the
  brand plugin files), removal of `BrandingSweepConfiguration`, `backfillReportSize`, folder serving and the `ReportEntity.sizeKB`
  folder walk. It also decides the "latest" redirect target (it still maps to a folder path today; `mapRequestTo` keeps its
  signature in W04).

### Key Design Decisions

- `ReportOutput` API: `put(String name, byte[] data)`, `put(String name, Path file)`, `commit()`, `abort()`; `close()` is
  `abort()` when not committed (safe in try-with-resources). The design lists a third `put(name, IOConsumer<OutputStream>)`;
  nobody in the fork needs it (all writers have bytes or a file) → not added now (add it when a later task needs a streaming
  writer).
- Thread safety: `ZipReportOutput.put` is `synchronized` (design 5.3; `AttachmentsPlugin` runs in parallel). `DirectoryReportOutput`
  needs no lock.
- STORED entries: a STORED entry needs size and CRC before the header. For a `Path`: read once for the CRC, then stream
  (design 5.3). For bytes: compute in memory. → as in the design.
- Duplicate names: `ZipReportOutput` takes a flag. Tests (golden) use "throw". The server uses "keep first, log error".
- Name check: the output rejects absolute names, `..`, backslashes and non-normalized names, the same rule as
  `FileSystemReportStorage.checkPath`, so a zip entry can never be a zip-slip path.
- Entry time: all entries get the time of the generation (one value for the zip). No directory entries are written.
- Atomic finish: `commit()` = close the `ZipOutputStream`, `force` on the file channel, `Files.move(tmp, target, ATOMIC_MOVE)`.
  `abort()` deletes the tmp file. The `.tmp` file and the zip are in the same folder (same file system).
- Listener path: `AllureServerPlugin.onGenerationFinish(Path reportDirectory, ...)` keeps its signature. It gets the logical
  path `reportsDir/<uuid>` (no folder there). Reason: `YouTrackPlugin` only reads the name, and the interface is a public
  extension point for external plugins. Limit: an external plugin that reads files from the report folder no longer works.
  Documented in `FORK.md`/the Javadoc, and in W13 docs.
- Golden test: new `GoldenZipTest` in the same package. It generates one report with `DirectoryReportOutput` and one with
  `ZipReportOutput` from the same results and the same `Configuration`, then compares **all** files (names and bytes, including
  `index.html`, with a standard results set that has an attachment of a STORED type and one of a DEFLATED type). It also checks
  entry methods, no duplicate name, no directory entries, and that no `.tmp` file stays.

### Decisions (orchestrator, unattended)

- D-1 (orchestrator, unattended): Brand as a **plugin with static files**, not a template change in `index.html.ftl`. Reason: the
  design offers both; the plugin route needs no extra fork code, is already supported by the generation (js/css files go into the
  page), and keeps the `index.html` template as upstream. Consequence: the brand CSS and JS load at the end of `<body>`
  (`<script src>`), not as `defer` in `<head>`. The JS is idempotent and has a marker, so this is accepted; the implementation
  checks the sidebar logo in the golden-style check or a manual run. The icon in the tab (`<link rel="icon">`) is set by the
  brand JS at run time instead of a second `<link>` in the head.
- D-2 (orchestrator, unattended): `uploadReport` and `BrandingService`/`BrandingSweepConfiguration` are **not changed** in W04.
  Reason: W05 owns the upload pack (its own acceptance criterion) and the removal of the sweep and folder code. W04 keeps the
  folder resolver, so uploaded folder reports still work until W05.
- D-3 (orchestrator, unattended): The delete, cleanup, size and failed-save paths for a **generated** report use the zip file in
  W04, through one small helper in `service/` (zip path from uuid, size in KB, delete). W05 replaces it with `ReportStore`.
  Reason: without it, every delete or retention step would leave the zip on disk. The delete of an uploaded folder report is
  also handled by the helper (delete the zip if present, and the folder if present), so mixed data deletes correctly until W05.
- D-4 (orchestrator, unattended): `ReportEntity.sizeKB(Path)` is made to handle a regular file (its size) as well as a folder.
  Reason: smallest change that gives `ReportEntity.size` for a zip and keeps the upload path working.
- D-5 (orchestrator, unattended): `HistoryService.readGenerated` takes the zip file path and reads `history/<name>.json` entries
  with `java.util.zip.ZipFile`. The existing messages and validity rules stay. Reason: W03 prepared exactly this change. The
  folder variant is not kept (tests that used it are updated to build a small zip).
- D-6 (orchestrator, unattended): The custom logo is written into the `custom-logo-plugin/static` folder of the loaded plugins
  folder when `allure.logo` is set and readable (at start-up, before plugin load; the folder `allure/plugins` is re-extracted at
  each start). If the logo property is not set, the plugin keeps its default files. Reason: no post-processing is allowed after the
  zip is closed. If `allure.plugins.directory` points to a user folder, the logo files are written there too (the plugin folder
  exists there only if the user keeps that plugin); this is logged.
- D-7 (orchestrator, unattended): A crash during generation can leave `<uuid>.zip.tmp`. W04 deletes the tmp file on every
  exception (`abort`). A tmp file left by a process kill is not cleaned in W04; the cleanup job of W05 or W07 may sweep
  `*.zip.tmp` older than one day (recorded as a follow-up in the canvas, no setting).
- D-8 (orchestrator, unattended): The old-`Aggregator` temp folder code in `ReportGenerator` is not changed (no bundled
  extension uses it, design 5.3), except that it adds its files through the `ReportStorage` as now. The existing
  `relativize` order in that code is an upstream quirk and stays untouched (not used).
- D-9 (orchestrator, unattended): The `redirection.mapRequestTo(path, reportsDir/<uuid>)` call keeps its argument in W04.
  The "latest" redirect points to `/allure/reports/<uuid>`, which is the right URL for W05 too. No change.

### Alternatives Considered

- Generate into a temp folder, then pack (design option B): rejected by the design (double I/O, transient inodes).
- `jdk.zipfs` output: rejected by the design (native image unverified, builds the zip on close).
- Brand through a template change in `tpl/index.html.ftl`: rejected here (D-1), more fork code and a template that differs from upstream.
- Wrap `ZipOutputStream` writes in many threads: rejected; the lock is cheap compared with the file copy, and a zip is one stream.
- Keep a folder output switch in production (`allure.reports.storage`): rejected by Q5.
- Remove the `AllureServerPlugin` path argument: rejected, it is an extension point (D-9 kept the signature).

## Risk & Gap Analysis

### Requirement Ambiguities

- "Branding, title and logo applied inside the generation": the task does not say how. Settled by D-1 and D-6 (plugin static files
  and `withReportName`).
- "Keep the server able to serve reports or state clearly what W05 must add": the only way to serve a generated zip without W05
  work is to add serving code, which would be thrown away. Settled by "What breaks until W05" and the W05 list above.
- Upload in W04: not in the task scope. Settled by D-2.
- The task says "makes `<uuid>.zip` and no report folder". The temp folders `allure/reports/history/<uuid>` (the W03 snapshot) are
  not report folders and are deleted in `finally` as now.

### Edge Cases

- A name written twice (a plugin file and a data file with the same key, or two attachments with the same source name from two
  results folders): production keeps the first and logs an error; tests throw. The golden test must show that the standard
  data set produces none.
- Attachment of a type that is not in the STORED list (for example `.txt`, `.json`, `.html`) is DEFLATED. A zero-length
  attachment: STORED or DEFLATED both valid; the writer handles size 0.
- An attachment path that is a directory or is unreadable: today `Files.copy` throws `UncheckedIOException`; the generation
  fails and the zip is aborted. The same after the change.
- More than 65,535 entries: Java `ZipOutputStream` writes ZIP64 automatically; a unit test with a few thousand small entries
  checks the count (not 65,536+ in unit time; the JDK behavior is documented).
- Very large attachment (hundreds of MB, STORED): two reads (CRC then copy); the second read comes from the page cache. Accepted.
- Generation failure or exception in a reader: `abort` deletes the tmp file and the exception propagates as today.
- Single-file mode (`generateSingleFile`): keeps `InMemoryReportStorage` and writes `index.html` to a folder; unchanged. It has no
  user in the server. Not changed except for the output type of `ReportWebGenerator`.
- Two generations of the same path run one at a time (per-path lock, W03); different paths write different zip files, so no
  shared state exists except the `AllureReportGenerator` `Configuration` (uuid is the same in all reports, as today).
- The `Configuration` is built once, so `withReportName` and the logo files are fixed at start-up. `allure.title` and
  `allure.logo` are static properties today, so there is no behavior change.
- Windows paths and `ATOMIC_MOVE` on some file systems: the zip and the tmp file are in the same folder, so the move is a rename.

### Technical Risks

- Fork drift: three fork classes change (`ReportGenerator`, `ReportWebGenerator`, new classes). Mitigation: marker line in each
  changed file and a `FORK.md` entry; the golden test against upstream keeps the `data`/`widgets` comparison.
- Brand JS loading order: from `<head>` `defer` to the end of `<body>`. Mitigation: the script is idempotent and waits for the
  sidebar; run once by hand or a test of the page text (D-1).
- `brew-brand.js` today uses `favicon.svg` at the report root. Uploaded reports (folder, W04) still use the old root files and
  the old JS from `BrandingService`. The brand plugin gets its own JS copy that resolves the icon next to the script. Two copies of
  the JS exist until W05 removes the folder branding. Mitigation: the canvas keeps the two files in step; W05 deletes the old one.
- Native image: only `java.util.zip` is used. New classes are plain; the brand plugin files are resources of the existing
  `plugins/**` index (`allurePluginIndex`) so they reach the native image the same way. W16 checks it. No native build here.
- Existing tests that read a generated report folder (`JpaReportServiceHistoryTest`, `HistoryServiceTest`, controller tests)
  or the removed listeners (`BrandingPluginTest`, plugin tests, `SpringConfiguration` list) need updates. Mitigation: list them in
  the canvas operations; `./gradlew build` is the check.
- External `AllureServerPlugin` implementations that read the report folder break (D-9). Mitigation: Javadoc and W13 docs.
- The generation runs `listeners.onGenerationFinish` after the zip is committed; a listener failure is logged only (as today), so
  it cannot damage the zip.
- Disk: the `.tmp` and final zip are in `allure.reports.dir`; the security matchers already cover that folder. A path outside
  `allure/` is a W05/W07 concern (the folder for the serving handler).

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | The zip content equals the folder content (golden test) | Yes | New `GoldenZipTest`: same results, same `Configuration`, folder vs zip, all files byte for byte. Also the existing golden test against upstream stays green. |
| 2 | No duplicate entries | Yes | Writer throws in tests; the golden test reads the zip entry list and asserts unique names; production keeps the first and logs. |
| 3 | `POST /api/report` (generate) makes `<uuid>.zip` and no report folder | Yes | Add a service/controller test (extend `JpaReportServiceHistoryTest` or `AllureReportControllerTest`): after generate, `<uuid>.zip` exists, `<uuid>` folder does not, `.tmp` does not, `ReportEntity.size` > 0. The report URL answers 404 until W05 (stated). |
| Scope: STORED/DEFLATED | Compressed types STORED, text DEFLATED | Yes | Unit test of `ZipReportOutput` checks entry methods by extension. |
| Scope: branding, title, logo in generation | Yes | Test: the zip has `plugin/brew-brand/...` files, `<title>` and `widgets/summary.json` have the configured title, and the logo plugin files have the logo when `allure.logo` is set. |
| Check: `./gradlew build` | Yes | All tests must pass; native build not run. |
