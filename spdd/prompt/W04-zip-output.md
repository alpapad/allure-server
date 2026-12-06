# W04: Write reports directly into a zip (D1, D2)

## Requirements

Make the report generation write the finished report straight into one zip file `<allure.reports.dir>/<uuid>.zip`. The server does not make a report folder any more. The branding, the title and the custom logo are part of the generation, so the zip is complete when it is closed and nothing changes it afterwards.

Boundary: a new deployment only (Q5). The zip is the only report storage of the server from day 1. There is no `allure.reports.storage` setting. The folder output (`DirectoryReportOutput`) is for tests and for the single-file mode of the fork only. The serving of the zip (resolver, Range, ETag, archive endpoint), the upload packing, the `ReportStore` and the removal of the folder branding are W05. No native build in this task.

State of the server after W04 (stated, as the task asks): a new report is in `<uuid>.zip` and is in the database with the right URL, but the resource handler still serves folders. So `/allure/reports/<uuid>/` and the "latest" redirect answer 404 for a report that W04 generated, until W05. W04 does the minimum so that the zip is a normal file: the size, the delete, the clean up and the clean up after a failed save work on the zip.

### Decisions of this canvas

All decisions of the analysis (D-1 to D-9) stay. This canvas adds or changes the following.

- **Logo place (changes D-6) (orchestrator, unattended).** The analysis wrote the logo into the `static` folder of `custom-logo-plugin` in the loaded plugins folder. Verified in the code, and rejected:
  - The loaded folder is `allure/plugins` relative to the working directory, or `allure.plugins.directory` when that is set (`AllureReportGenerator.loadPlugins`, `extractDefaultPlugin`). The default folder is a writable copy. It is not inside the jar and not in the source tree.
  - But `DefaultPlugin.getPluginFiles()` reads the `static` folder at **generation** time, so every generation of every `Configuration` that uses this folder reads the same files. The folder is shared (several Spring contexts in one JVM in tests, several generations at the same time in production). A write at start-up is safe for one context, but a second context with another logo changes the files that the first one reads.
  - The extraction only overwrites the files in the index. A logo file with another name (for example `logo.png`) stays in `static` after a restart without `allure.logo`, and the next report would include it.
  - With `allure.plugins.directory` the write would change the files of the user.
  - Chosen: do not write into the plugins folder. A small decorator `LogoPlugin implements Plugin` wraps the loaded `custom-logo` plugin. It returns the config and the extensions of the wrapped plugin, and its `getPluginFiles()` returns the files of the wrapped plugin, plus `styles.css` (replaced) and the logo file. These two files are in a private folder `Files.createTempDirectory("allure-logo-")` that the `AllureReportGenerator` constructor makes once (deleted at JVM exit). The files are written once, before the first generation, and are then only read. So several generations at once are safe, and the plugins folder is not changed. When no plugin with id `custom-logo` is loaded, the logo is skipped and a warning is logged.
- **Brand plugin folder name (orchestrator, unattended).** The folder is `src/main/resources/plugins/zz-brew-brand-plugin` (plugin id `brew-brand`). The plugin loader sorts the folders by name, and the CSS files go to the page in plugin order. `brew-brand.css` must come after the `custom-logo` CSS (its comment says that it wins the cascade by order, and both use `!important`). A folder name that sorts before `custom-logo-plugin` would show two marks.
- **`generate` return value and listener path (orchestrator, unattended).** `AllureReportGenerator.generate(Path zipFile, List<Path> resultsDirectories, String reportUrl)` takes the zip file and returns it. The listeners get the logical path `<zip path without ".zip">` (that is `reportsDir/<uuid>`), as D-9 of the analysis says. The arity of the method does not change, so existing spies and mocks in tests still match.
- **Duplicate policy (orchestrator, unattended).** `ZipReportOutput` has `DuplicatePolicy.THROW` (tests) and `KEEP_FIRST` (server: keep the first entry, log an error). `DirectoryReportOutput` keeps the upstream behavior (replace the file) and has no policy. The "no duplicate" test is made on the zip. The folder-vs-zip compare then also shows that the zip lost no file.
- **`readGenerated` takes the zip file (orchestrator, unattended).** The signature stays `readGenerated(Path)`, but the argument is a zip file now (D-5). `GoldenHistoryTest` generates its D-chain reports into a zip with `ZipReportOutput`, so this reader is also tested in the golden test.
- **Static helper for the files of a report (orchestrator, unattended).** D-3 asks for one small helper. It is a final class `ReportFiles` with static methods that take `reportsDir`. A static class needs no new bean, and `CleanUpServiceConfiguration` can use it without a constructor change.
- **Retention of `.tmp` files (D-7 of the analysis, recorded).** A `<uuid>.zip.tmp` that stays after a process kill is not cleaned in W04. The cleanup job of W05 or W07 should sweep `*.zip.tmp` older than one day. No setting.
- **Native metadata (orchestrator, unattended).** `NativeImageHints` registers reflection for the package `io.qameta.allure` by prefix, so the new classes in `io.qameta.allure.output` are covered. The plugin folder `zz-brew-brand-plugin` is in `plugins/**` and in the generated `plugins.idx`. Nothing changes in the metadata. W16 must check: the new `output` classes (plain Java, `java.util.zip` only) and the brand plugin files in the native image.

## Entities

```mermaid
classDiagram
direction TB

class ReportOutput {
    <<interface>>
    +put(String name, byte[] data)
    +put(String name, Path file)
    +commit()
    +abort()
    +close()
}
class DirectoryReportOutput {
    -Path root
    +put(...)  (replace, upstream behavior)
}
class ZipReportOutput {
    -Path target
    -Path tmp
    -DuplicatePolicy policy
    -Set~String~ names
    +put(...)  (synchronized)
    +commit()  (finish, fsync, close, atomic move)
    +abort()   (delete tmp)
}
class DuplicatePolicy {
    <<enum>>
    THROW
    KEEP_FIRST
}
class OutputReportStorage {
    +addDataJson(String, Object)
    +addDataBinary(String, byte[])
    +addDataFile(String, Path)
}
class ReportStorage {
    <<interface, plugin API>>
}
class ReportGenerator {
    +generate(ReportOutput, List~Path~)
    +generate(Path, List~Path~)
}
class ReportWebGenerator {
    +generate(Configuration, ReportStorage, ReportOutput)
}
class LogoPlugin {
    +getPluginFiles()  (wrapped files + logo + styles.css)
}
class AllureReportGenerator {
    +Path generate(Path zipFile, List~Path~, String reportUrl)
}
class ReportFiles {
    +Path zip(Path reportsDir, UUID)
    +long sizeKB(Path reportsDir, UUID)
    +void delete(Path reportsDir, UUID)
    +void deleteQuietly(Path reportsDir, UUID)
}
class HistoryService {
    +GeneratedHistory readGenerated(Path zipFile)
}
class JpaReportService

ReportOutput <|.. DirectoryReportOutput
ReportOutput <|.. ZipReportOutput
ReportStorage <|.. OutputReportStorage
OutputReportStorage --> ReportOutput : writes data/**
ReportGenerator --> OutputReportStorage
ReportGenerator --> ReportWebGenerator
ReportWebGenerator --> ReportOutput : writes web files
ZipReportOutput --> DuplicatePolicy
AllureReportGenerator --> ZipReportOutput : one zip for each report
AllureReportGenerator --> LogoPlugin : custom logo
JpaReportService --> AllureReportGenerator
JpaReportService --> ReportFiles
JpaReportService --> HistoryService : readGenerated(zip)
```

`ReportStorage` (plugin API) and `InMemoryReportStorage` do not change in behavior. `FileSystemReportStorage` is deleted: a search found no user after this task (`OutputReportStorage` and `DirectoryReportOutput` replace it). `ReportEntity` gets one changed static method (`sizeKB` accepts a file). `AllureServerPlugin` does not change.

## Approach

1. Where a report is written:
   - One abstraction `ReportOutput` in the fork. All writers (`ReportStorage` users and `ReportWebGenerator`) write through it. The writers do not know if the target is a folder or a zip.
   - `ZipReportOutput` writes `<uuid>.zip.tmp` with one `java.util.zip.ZipOutputStream`, then `commit()` moves it to `<uuid>.zip` with an atomic move. `abort()` deletes the tmp file. A zip is visible under its final name only when it is complete.
   - Only `java.util.zip` is used. `jdk.zipfs` is not used (native image, design 5.1).

2. Entry rules:
   - STORED for already-compressed types (png, jpg, jpeg, gif, webp, mp4, webm, zip, gz, compare the lower-case extension). DEFLATED for all other entries. This allows cheap HTTP Range reads in W05.
   - A STORED entry needs size and CRC before its header. For bytes: compute in memory. For a `Path`: one read for the CRC, then a second read to stream (the second read comes from the page cache). A size 0 entry is valid in both methods.
   - No directory entries. All entries get one time value (the generation time).
   - The name check is the rule of the deleted `FileSystemReportStorage.checkPath`: not empty, not absolute, no `..`, no backslash, equal to its normalized form. It also rejects `a//b`, a trailing `/` (the name must equal `Path.toString()` of its path) and a NUL character (`InvalidPathException` becomes `ReportGenerationException`). A bad name throws `ReportGenerationException`, so a zip-slip name cannot be written.
   - A zip cannot replace an entry. A duplicate name follows `DuplicatePolicy`.
   - `put` is `synchronized`, because `AttachmentsPlugin` writes from a `parallelStream`. `ZipOutputStream` writes one entry at a time. The lock is cheap against the file copy.

3. Generation flow:
   - `ReportGenerator.generate(ReportOutput, List<Path>)` is the new public method. It reads the results, runs the aggregators with `OutputReportStorage`, then calls `ReportWebGenerator`. The `Path` overloads stay for tests and for upstream compatibility: they make a `DirectoryReportOutput`, call the new method and commit.
   - `generateSingleFile` keeps `InMemoryReportStorage` and writes only `index.html` through a `DirectoryReportOutput`.
   - `AllureReportGenerator.generate` opens a `ZipReportOutput` in try-with-resources, generates, commits, then runs the listeners. On any exception the output is aborted (the tmp file is deleted) and the exception propagates as before. The listeners run after the commit, so a listener cannot damage the zip.

4. Branding, title and logo inside the generation:
   - Title: `ConfigurationBuilder.withReportName(allure.title)` when the title is not null. `SummaryPlugin` and the `<title>` of `index.html` both use this value, so it has the same effect as the old rewrite of `widgets/summary.json`. The trend items keep the executor report name, as today.
   - Brand: the new plugin `zz-brew-brand-plugin` with `cssFiles: brew-brand.css`, `jsFiles: brew-brand.js` and a static `favicon.svg`. The generation puts the links in `index.html` and the files in `plugin/brew-brand/` with no extra fork code. The `index.html` template stays as upstream. The script loads at the end of `<body>`, not as `defer` in `<head>` (D-1). The brand JS is idempotent and waits for the sidebar brand node, so the order does not matter. It resolves the icon next to the script (`document.currentScript.src`), and it sets the tab icon (`<link rel="icon">`) at run time.
   - Logo: `LogoPlugin` as in the decision above. The CSS text is the same as `CustomReportMetaPlugin` had.
   - `BrandingPlugin` and `CustomReportMetaPlugin` leave `builtInPlugins()` and are deleted with their tests. `YouTrackPlugin` stays.
   - `BrandingService`, `BrandingSweepConfiguration`, `src/main/resources/brew-brand/*` and the upload path do not change (D-2). Two copies of the brand JS exist until W05 (the folder copy in `brew-brand/`, the plugin copy). The only difference is the icon URL. The canvas keeps them in step. W05 deletes the folder copy.

5. Server changes for the zip as the report file:
   - `JpaReportService.generateLocked`: `destination = ReportFiles.zip(reportsDir, uuid)`. The size is `ReportEntity.sizeKB(destination)`, which accepts a file now (D-4). After a failed save the zip is deleted. `readGenerated(destination)` reads the zip.
   - `redirection.mapRequestTo(path, reportsDir/<uuid>)` is not changed (D-9).
   - Delete paths (`deleteByUuid`, `internalDeleteByUUID`, `deleteAllOlderThanDate`, `clearAllHistory`, `handleMaxHistory`, `CleanUpServiceConfiguration.delete`) use `ReportFiles`. `ReportFiles.delete` removes the zip and, if it exists, the folder (an uploaded report is still a folder until W05). `deleteAll` removes the whole `reportsDir` as before.
   - `backfillReportSize` uses `ReportFiles.sizeKB` (zip if it exists, else the folder).

6. What W05 must add (stated): `ReportStore` (zip only), the zip resolver with Range and ETag, the open-zip LRU, `GET /api/report/{uuid}/archive`, the upload packing with branding (the folder branding moves into the pack step or is replaced by the brand plugin files), removal of `BrandingSweepConfiguration`, `backfillReportSize`, the folder serving and the folder walk in `ReportEntity.sizeKB`, deletion of `ReportFiles`, the folder copy of the brand JS, and the decision on the target of the "latest" redirect. The sweep of `*.zip.tmp` goes to W05 or W07. W13 docs must say that an external `AllureServerPlugin` that reads files from the report folder no longer works (the listener gets a logical path, not a folder).

7. Errors:
   - `IOException` while writing is wrapped as `UncheckedIOException` or `ReportGenerationException` (as upstream), the output is aborted and the exception goes to `GlobalExceptionHandler` as today.
   - A failed read of the generated history from the zip is an `IllegalStateException` that names the entry (W03 behavior). It fails the generation. The `finally` in `generateLocked` still cleans up. The zip of that generation is deleted (new step, because no folder exists to leave behind: delete it when `readGenerated` throws).

8. Tests:
   - `GoldenZipTest` (package `io.qameta.allure.golden`, same infrastructure as `GoldenReportTest`): one set of results with an attachment of a STORED type (png) and one of a DEFLATED type (txt). Generate with `DirectoryReportOutput` and with `ZipReportOutput` (policy `THROW`) with the same `Configuration`. Compare **all** files: the set of names for all files; the content with `GoldenReportNormalizer` for `data/` and `widgets/` (the uids are random in each generation); the bytes for all other files, including `index.html`; for `history/` the names only (the content is covered by `GoldenHistoryTest`). Check: the entry methods by extension, no duplicate name, no directory entry, no `.tmp` file left.
   - The existing `GoldenReportTest` against upstream stays green (the `Path` overloads keep upstream behavior).

## Structure

### Inheritance Relationships
1. `ReportOutput` (interface, `extends AutoCloseable`) defines where report files are written. `close()` is `abort()` when the output is not committed.
2. `DirectoryReportOutput` and `ZipReportOutput` implement `ReportOutput`.
3. `OutputReportStorage implements ReportStorage` (plugin API).
4. `LogoPlugin implements Plugin` (plugin API, decorator of the wrapped `Plugin`).
5. `ReportFiles` is a final utility class with a private constructor.
6. No new exception class: `ReportGenerationException` (fork), `UncheckedIOException`, `IllegalStateException`.

### Dependencies
1. `ReportGenerator` depends on `ReportOutput`, `OutputReportStorage`, `ReportWebGenerator`, `InMemoryReportStorage`.
2. `ReportWebGenerator` depends on `ReportOutput` and on `Configuration` (plugins, `FreemarkerContext`). It does not use `Files` to write.
3. `OutputReportStorage` depends on `ReportOutput` and on a Jackson `JsonMapper` with `NON_NULL` (the same mapper settings as the deleted `FileSystemReportStorage`).
4. `AllureReportGenerator` depends on `ZipReportOutput`, `LogoPlugin`, `AllureProperties` (title, logo), `AllurePluginLoader`.
5. `JpaReportService` depends on `ReportFiles`, `HistoryService`, `AllureReportGenerator` (as now).
6. `HistoryService` depends on `java.util.zip.ZipFile` only for the read.
7. `CleanUpServiceConfiguration` calls `ReportFiles.deleteQuietly`.

### Layered Architecture
1. Fork layer (`allure-generator`): output abstraction, generator, web generator. No Spring, no server class.
2. Helper layer (`helper/`): `AllureReportGenerator` (configuration, plugins, logo, one zip for each report, listeners), `LogoPlugin`.
3. Service layer: `JpaReportService` (orchestration, size, delete), `HistoryService` (history read), `ReportFiles` (file names and delete).
4. Resource layer: plugin folder `zz-brew-brand-plugin` in `src/main/resources/plugins`.
5. Controller layer: unchanged. Exception handling: unchanged (`GlobalExceptionHandler`).

## Operations

### Create Fork Package - `io.qameta.allure.output` (in `allure-generator/src/main/java/io/qameta/allure/output/`)
All files get the Apache licence header of the other fork files. They are new files, so no "Modified by allure-server" marker is needed, but each has a short comment "added by allure-server".

1. `ReportOutput` (interface, `extends AutoCloseable`):
   - `void put(String name, byte[] data)`: write one file. `name` uses `/` and is relative.
   - `void put(String name, Path file)`: copy a file. It throws `UncheckedIOException` when the file is a folder or cannot be read.
   - `void commit()`: make the output final.
   - `void abort()`: remove everything that was written and not committed. Safe to call twice and after `commit()` (no effect then).
   - `default void close()`: calls `abort()` (does nothing after `commit()`). Declared without a checked exception.
   - A static `ReportOutput.checkName(String name)`: the name check of the deleted `checkPath` (not absolute, normalized, no `..`, no backslash, not empty), and also no `a//b`, no trailing `/`, no NUL (`InvalidPathException` becomes `ReportGenerationException`). Returns the name. Throws `ReportGenerationException`.
   - No `put(name, IOConsumer<OutputStream>)` now (analysis decision): add it when a later task needs a streaming writer.
2. `DirectoryReportOutput(Path root)`: `put` creates the parent folders and writes with `Files.write` or `Files.copy(..., REPLACE_EXISTING)` (upstream behavior). `commit()` and `abort()` do nothing (`abort()` does not delete a folder that the caller owns).
3. `ZipReportOutput(Path target, DuplicatePolicy policy)`:
   - Constructor: `tmp = target.resolveSibling(target.getFileName() + ".tmp")`. Create the parent folder. Open `FileChannel` (CREATE, TRUNCATE_EXISTING, WRITE) and a `ZipOutputStream` over `Channels.newOutputStream(channel)` wrapped in a `BufferedOutputStream` of 64 KB. One `FileTime` value `now`.
   - `synchronized void put(String name, byte[] data)`: `checkName`; duplicate check with a `HashSet<String>` (`THROW`: `ReportGenerationException("duplicate report entry: " + name)`; `KEEP_FIRST`: `log.error` and return). If STORED (by extension): set `method = STORED`, `size`, `compressedSize`, `crc` (CRC32 of the bytes). Else `DEFLATED`. `setLastModifiedTime(now)`. `putNextEntry`, `write`, `closeEntry`. An `IOException` is wrapped as `UncheckedIOException`.
   - `synchronized void put(String name, Path file)`: same checks. For STORED: `Files.size`, one pass with `CRC32` (`CheckedInputStream` to a null sink), then stream the file with an 8 KB to 64 KB buffer. If the size changes between the two reads, the JDK throws `ZipException` for a wrong size; it becomes an `UncheckedIOException` (no own size check). For DEFLATED: stream directly (`Files.copy(file, zipStream)`).
   - `commit()`: `zip.finish()`, `flush()`, `channel.force(true)`, close the `ZipOutputStream` (this closes the channel), `Files.move(tmp, target, ATOMIC_MOVE)` (catch `AtomicMoveNotSupportedException` and fall back to `REPLACE_EXISTING`; log a warning). Set a `committed` flag. A second `commit()` or a `put` after `commit()`/`abort()` throws `IllegalStateException`.
   - `abort()`: if not committed: close the stream quietly, delete the tmp file (`Files.deleteIfExists`, quiet), set `closed`.
   - A private static `isStored(String name)`: lower-case extension in `{png, jpg, jpeg, gif, webp, mp4, webm, zip, gz}`.
   - Logger: slf4j (the fork already uses slf4j).
4. `DuplicatePolicy` (enum): `THROW`, `KEEP_FIRST`.
5. `OutputReportStorage(ReportOutput output) implements ReportStorage`:
   - `addDataJson(name, data)`: serialize to bytes with the `NON_NULL` `JsonMapper`, then `output.put(name, bytes)`. (Same bytes as the deleted `FileSystemReportStorage`.)
   - `addDataBinary(name, data)`: `output.put(name, data)`.
   - `addDataFile(name, file)`: `output.put(name, file)`.
   - Every `IOException` becomes `UncheckedIOException` (as the deleted `FileSystemReportStorage`).

### Update Fork - `io.qameta.allure.ReportGenerator`
1. Add the marker "Modified by allure-server" under the licence header (it is already there if W01/W02 added it; check).
2. Add `public void generate(ReportOutput output, List<Path> resultsDirectories)`: filter valid results directories, read results, `aggregate(results, new OutputReportStorage(output))`, `new ReportWebGenerator().generate(configuration, storage, output)`. It does **not** commit: the caller owns the output.
3. `generate(Path, List<Path>)`: `try (DirectoryReportOutput out = new DirectoryReportOutput(outputDirectory)) { generate(out, dirs); out.commit(); }` (upstream result).
4. `generateSingleFile(Path, List<Path>)`: `InMemoryReportStorage` as now and a `DirectoryReportOutput` for `index.html`.
5. The private `generate(ReportStorage, Path, List<Path>)` is replaced by a private method that takes `(ReportStorage, ReportOutput, List<Path>)`.
6. Do not change `processOldAggregators` (D-8): its files still go through the `ReportStorage`.

### Update Fork - `io.qameta.allure.core.ReportWebGenerator`
1. Change `generate(Configuration, ReportStorage, Path)` to `generate(Configuration, ReportStorage, ReportOutput)`. Keep the old `Path` overload as a wrapper that makes a `DirectoryReportOutput` (no caller in the project after this task except the old `ReportWebPlugin` doc reference; keep it for upstream shape).
2. Replace the private `write(Path, String, byte[])` and `write(Path, String, Path)` by `output.put(name, ...)` with the same names: `app.js`, `styles.css`, `favicon.ico`, `plugin/<id>/<file>`, `index.html`. The private `write` methods catch `UncheckedIOException` and throw `ReportGenerationException` ("Can't write bytes", "Can't write file"). The old `Path` overload makes a `DirectoryReportOutput` and calls the new method.
3. `index.html`: render the template into a `StringWriter`, then `output.put("index.html", bytes UTF-8)`. The `inline` rule stays: `reportStorage instanceof InMemoryReportStorage`.
4. Keep the logic for `jsFiles`, `cssFiles`, `pluginFiles.remove(...)` as it is (the order of plugins gives the order of the links).
5. Add the "Modified by allure-server" marker (present already) and keep the imports clean.

### Update Fork Docs - `allure-generator/FORK.md`
1. Add rows to "Our changes": `ReportOutput` package `io.qameta.allure.output` (directory and zip output, `OutputReportStorage`); `ReportGenerator` (`generate(ReportOutput, ...)`); `ReportWebGenerator` (writes through `ReportOutput`). One sentence on the STORED/DEFLATED rule, the duplicate policy, and that `jdk.zipfs` is not used.
2. Add to the "Test" section: `GoldenZipTest` compares the folder output and the zip output of the same generation.

### Create Plugin Resources - `src/main/resources/plugins/zz-brew-brand-plugin/`
1. `allure-plugin.yml`: `id: brew-brand`, `name: Brew.QA brand`, `description: Brew.QA sidebar brand and tab icon`, `cssFiles: [brew-brand.css]`, `jsFiles: [brew-brand.js]`.
2. `static/brew-brand.css`: a copy of `src/main/resources/brew-brand/brew-brand.css` (no change of content).
3. `static/brew-brand.js`: a copy of `src/main/resources/brew-brand/brew-brand.js` with two changes: the icon URL is `iconUrl()` = `new URL('favicon.svg', document.currentScript && document.currentScript.src || document.baseURI).href` evaluated once at the top (before any callback, because `currentScript` is `null` later); the badge `src` uses it. In `start()` also set the tab icon: find or create `<link rel="icon">` and set its `href` and `type="image/svg+xml"` to the same URL (idempotent). Update the comment (the icon is next to the script).
4. `static/favicon.svg`: a copy of `src/main/resources/static/icon.svg` (the same file `BrandingService` uses as `CLASSPATH_ICON`).
5. The Gradle task `allurePluginIndex` picks the files up (it lists the folder tree). Check that `META-INF/allure-server/plugins.idx` has the four paths after `./gradlew processResources`.
6. Add a test that the two JS copies differ only in the icon lines (see tests), so they stay in step until W05.

### Create Helper - `ru.iopump.qa.allure.helper.plugin.LogoPlugin`
1. Responsibility: show the custom logo in a report without a change in the plugins folder.
2. `LogoPlugin(Plugin wrapped, Path logoFile, String logoName, Path stylesFile)`:
   - `getConfig()` and `getExtensions()` delegate. `unpackReportStatic(Path)` delegates (deprecated method, kept for the interface).
   - `getPluginFiles()`: copy of `wrapped.getPluginFiles()`, with `"styles.css" -> stylesFile` and `logoName -> logoFile` put in. Return an unmodifiable map.
3. Static factory `Plugin LogoPlugin.wrap(Plugin wrapped, Resource logo)` and `boolean LogoPlugin.isLogoPlugin(Plugin)` (the logic is in `LogoPlugin`, so a unit test needs no Spring context). The constructor is package-private:
   - Only when `wrapped.getConfig().getId()` is `custom-logo`, and the logo is not null and readable.
   - `logoName`: the file name of the resource. When it is null, blank, equal to `styles.css`, or has a path separator, use `logo.png`. The name goes into a CSS `url()`, so a name with a character outside `[A-Za-z0-9._-]` gets a safe name: `logo.<ext>` when the extension matches `\.[A-Za-z0-9]{1,10}`, else `logo.png`.
   - Make `Files.createTempDirectory("allure-logo-")` and `deleteOnExit` for the folder and the two files. Write the logo bytes and the CSS (same text as the old `CustomReportMetaPlugin`):

     ```
     .side-nav__brand {
           background: url('<logoName>') no-repeat left center !important;
           padding-left: 200px !important;
           margin-left: 10px;
     }
     ```
   - Log `info`: `Custom logo {} is used`. A read error is logged as `warn` and the plugin is returned unchanged (the report still builds with the default logo).

### Update Helper - `ru.iopump.qa.allure.helper.AllureReportGenerator`
1. `configuration()`: `ConfigurationBuilder.bundled().withPlugins(loadPlugins(logo)).withExtensions(...)`, and `.withReportName(title)` when `allureProperties.title()` is not null and not blank. The static `loadPlugins(Resource logo)` maps each loaded plugin through `LogoPlugin.wrap`. If a logo is set and no plugin has id `custom-logo`, it logs a `warn`. `allureProperties` may be null in a hand-made test: treat it as "no logo, no title".
2. `generate(Path zipFile, List<Path> resultsDirectories, String reportUrl)`: returns `Path` (the zip file).
   - Build the `PluginContext` and the effective listeners as now. Run `onGenerationStart` as now.
   - In the `synchronized (aggregatorGrabber)` block: `try (ZipReportOutput out = new ZipReportOutput(zipFile, DuplicatePolicy.KEEP_FIRST)) { delegate.generate(out, resultsDirectories); out.commit(); }` and read `launchesResults`. An exception aborts the output (try-with-resources `close()` = `abort()`).
   - `logical = Paths.get(StringUtils.removeEnd(zipFile.toString(), ".zip"))`. Run `onGenerationFinish(logical, launchesResults, ctx)`. Return `zipFile`.
   - Javadoc: the listener path is a logical name. There is no folder. A listener must not read files from it.
3. Remove `import` and use of nothing else; `Util`, `CustomReportMetaPlugin` have no link here.

### Update Configuration - `SpringConfiguration`
1. `builtInPlugins()` returns `List.of(new YouTrackPlugin())`. Remove the imports of `BrandingPlugin` and `CustomReportMetaPlugin`. Update the Javadoc if it lists them.

### Delete
1. `src/main/java/ru/iopump/qa/allure/helper/plugin/BrandingPlugin.java`, `CustomReportMetaPlugin.java`, and `src/test/java/ru/iopump/qa/allure/helper/plugin/BrandingPluginTest.java`. Search the tests for a test of `CustomReportMetaPlugin` and delete it (the search found none in `src/test` now). Update the Javadoc of `BrandingService` and `BrandingSweepConfiguration` that links to `BrandingPlugin` (the link would break the Javadoc build): say that the service is used by the sweep and the upload.
2. `allure-generator/src/main/java/io/qameta/allure/core/FileSystemReportStorage.java`: deleted, a search showed no user.

### Create Service Helper - `ru.iopump.qa.allure.service.ReportFiles`
1. Responsibility: the files of one report on disk, until W05 replaces it with `ReportStore`. A comment says so.
2. Methods (all static, `reportsDir` is the first argument):
   - `Path zip(Path reportsDir, UUID uuid)`: `reportsDir.resolve(uuid + ".zip")`.
   - `Path folder(Path reportsDir, UUID uuid)`: `reportsDir.resolve(uuid.toString())` (uploaded reports).
   - `long sizeKB(Path reportsDir, UUID uuid)`: `ReportEntity.sizeKB(zip)` when the zip exists, else `ReportEntity.sizeKB(folder)`.
   - `void delete(Path reportsDir, UUID uuid) throws IOException`: `Files.deleteIfExists(zip)`, `Files.deleteIfExists(<zip>.tmp)`, `FileUtils.deleteDirectory(folder)` (no error if it does not exist).
   - `boolean deleteQuietly(Path reportsDir, UUID uuid)`: the same, no exception; true when no file is left.

### Update Entity - `ReportEntity.sizeKB(Path)`
1. When the path is a regular file: `Files.size(path) / 1024` (an `IOException` gives 0). When it is a folder: as now. Missing or null: 0. A comment: a generated report is a zip file (W04), an uploaded report is still a folder (until W05).

### Update Service - `JpaReportService`
1. `generateLocked`: `destination = ReportFiles.zip(reportsDir, uuid)`. The `indexUrl` and `reportUrl` strings do not change.
2. After `reportGenerator.generate(...)` call `history.readGenerated(destination)` in the same `try`. Add a `catch (RuntimeException e)` (`readGenerated` throws no checked exception): when generation or `readGenerated` throws, call `ReportFiles.deleteQuietly(reportsDir, uuid)` and rethrow (no zip is left; the generator already removed the tmp file when it failed).
3. `.size(ReportEntity.sizeKB(destination))` is kept (it now measures the zip).
4. After a failed save: `ReportFiles.deleteQuietly(reportsDir, uuid)` in place of `deleteQuietly(destination.toFile())`.
5. Replace the other delete calls (`clearAllHistory`, `internalDeleteByUUID`, `deleteByUuid`, `deleteAllOlderThanDate`, `handleMaxHistory`) by `ReportFiles.deleteQuietly` or `ReportFiles.delete` (the methods that throw `IOException` keep their signature). `backfillReportSize` uses `ReportFiles.sizeKB`. `deleteAll` is unchanged.
6. `uploadReport`: no change (D-2).
7. `redirection.mapRequestTo(...)` and `initRedirection`: no change (D-9). A comment at `mapRequestTo`: "W05 serves the zip of this uuid".

### Update Service - `HistoryService.readGenerated(Path zipFile)`
1. Open `new ZipFile(zipFile.toFile())` in try-with-resources. For each of the five names read `history/<name>` with `getEntry`/`getInputStream` and parse with the server `ObjectMapper` (same validation as now). A missing entry, an invalid JSON or a wrong kind: `IllegalStateException` with the entry name. An `IOException` on opening: `IllegalStateException("Cannot read the generated report " + zipFile.getFileName(), e)`.
2. Update the Javadoc ("the zip of the generated report"). The method stays the only place that reads the report.

### Update Service - `CleanUpServiceConfiguration.delete`
1. Replace the `reportPath` file and `deleteQuietly(reportPath)` with `ReportFiles.deleteQuietly(allureProperties.reports().dirPath(), report.getUuid())`. Keep the dry-run branch.

### Update Tests
1. `HistoryServiceTest`: the helper that wrote a folder with `history/*.json` now writes a small zip (a test helper `zipOf(Map<String, String>)` in the test class), and the missing-file test builds a zip that lacks `history/history.json`. Add: a file that is not a zip gives `IllegalStateException`.
2. `GoldenHistoryTest` and the depth test: generate the D-chain report into a zip with `ZipReportOutput` and unzip it into a folder, so the existing compare helpers work (`GoldenSupport.generateZipAndUnpack`, `readZipEntry`, `unzip`). `readGenerated(zip)` reads the zip. Upstream chain stays a folder.
3. `JpaReportServiceHistoryTest`, `JpaReportServiceSaveFailureTest`: the assertions on the report folder become assertions on `<uuid>.zip` (`ReportFiles.zip`). The failed-save test: the zip is gone after the failure. Any `generator.generate` spy or stub keeps working (same arity). `JpaReportServiceHistoryTest.generateMakesOneZip` is the test of AC 3 (zip exists with `index.html`, no folder, no `*.tmp`, size greater than 0; the attachment is 8 KB).
4. `AllureReportControllerTest`: run it and fix only what breaks. Add (here or in `JpaReportServiceHistoryTest`) the test for AC 3: after `generate`, `<uuid>.zip` exists and is a valid zip with `index.html`, the folder `<uuid>` does not exist, no `*.tmp` file is in the reports folder, and `ReportEntity.size` is greater than 0 (use a result set with some content; if the zip is under 1 KB the size is 0, so the test uses an attachment of a few KB).
5. New `ZipReportOutputTest` (fork unit test; it lives in the root `src/test/java/io/qameta/allure/output/`, because `allure-generator` has no test setup; `DirectoryReportOutputTest` is in the same folder): STORED for png/jpg/zip, DEFLATED for json/txt/html, case-insensitive extension; entry data equals input for bytes and for files; `THROW` on a duplicate; `KEEP_FIRST` keeps the first content; a bad name (`../x`, `/x`, `a\\b`, `a/../b`, `a//b`, a trailing `/`) throws; a name with NUL throws `ReportGenerationException`; `abort` leaves no tmp and no target; `commit` leaves the target and no tmp; a put after `commit` throws; 5000 small entries give 5000 entries; 8 threads put 200 entries each with no loss; a zero-length file in both methods.
6. New `DirectoryReportOutputTest` (small): writes nested names, replaces an existing file, `abort` does not delete the root.
7. New `GoldenZipTest` as in Approach step 8.
8. New `LogoPluginTest`: `wrap` returns the same plugin for a plugin with another id or a null logo; for `custom-logo` with a logo resource, `getPluginFiles()` has the wrapped files, the logo file and a `styles.css` that contains the logo name; the plugins folder (a temp copy of `custom-logo-plugin`) is not changed; two generations at once read the same files with no error; a logo named `styles.css` is stored as `logo.png`.
9. New `AllureReportGeneratorZipTest` (plain JUnit with a real `AllureReportGenerator`, `AllureProperties` with a title and a logo, a temp zip file, minimal results): the zip has `plugin/brew-brand/brew-brand.css`, `.js`, `favicon.svg`; `index.html` has the `<title>` of `allure.title` and `<link ... plugin/brew-brand/brew-brand.css>` after the `custom-logo` link; `widgets/summary.json` has the title as `reportName`; the logo file and the CSS are in `plugin/custom-logo/`; the listener got the logical path (a recording `AllureServerPlugin` bean is not needed: use the `YouTrackPlugin`-style test double passed in the constructor list); a failing generation (an unreadable attachment; the test skips when it runs as root) leaves neither the zip nor the tmp file. The test uses the default `allure/plugins` folder (no `allure.plugins.directory`). If building the generator by hand is hard (it needs a `BeanFactory`), use `@SpringBootTest` like `JpaReportServiceHistoryTest` and set `allure.title` and `allure.logo` by `@TestPropertySource`.
10. A small test `BrandJsCopiesTest`: the plugin `brew-brand.js` and the folder `brew-brand/brew-brand.js` are equal after the lines of the icon URL are removed from both (a simple filter on lines that contain `favicon.svg` or `iconUrl`), and the two CSS files are byte equal.
11. Existing tests: run `./gradlew build`; fix only what the changes break (the plugin list in `SpringConfiguration` tests if any, `plugins.idx`, `AllurePluginLoaderTest` if it counts the plugin folders).
12. Check at the end: `./gradlew build` with the Java installation option from the task context (passed: 332+ tests, golden and PostgreSQL tests ran). No native build. Run the app once if possible and open a report page from the zip by hand is not possible before W05; the brand is checked with the tests of step 9 and with the JS copy test.

## Norms
1. Annotation standards: the fork has no Spring annotations. Server classes keep `@Slf4j`, `@Component`, `@Service` as now. Lombok is allowed in the fork (the project applies it) but the new fork classes are plain Java.
2. Dependency injection: constructor injection. `ReportFiles` and `LogoPlugin` are static or plain classes, not beans.
3. Exception handling: no new exception class. Fork code throws `ReportGenerationException` for a bad name or a duplicate (tests), `UncheckedIOException` for I/O errors, `IllegalStateException` for use after commit. Server code lets them propagate to `GlobalExceptionHandler`. A listener failure is only logged (as today).
4. Data validation: entry names are checked by one function (`ReportOutput.checkName`). Extension compare is lower-case.
5. Logging: `info` once for each committed zip (name, entries, bytes), `warn` for a skipped logo and for a failed atomic move fallback, `error` for a duplicate entry with `KEEP_FIRST`, `debug` for each entry. Do not log file content.
6. Fork rule: each changed Java file in `allure-generator/` has the line "Modified by allure-server" under its licence header (`ReportGenerator`, `ReportWebGenerator`), and `FORK.md` has the entries above. New files have the licence header and a comment "added by allure-server".
7. Documentation: Javadoc on `ReportOutput` and its two implementations (the rules for names, duplicates and STORED), on `AllureReportGenerator.generate` (logical listener path) and on `ReportFiles` (replaced by `ReportStore` in W05). Write docs in simple English.
8. Resources: the brand plugin files are copies. The test of step 10 keeps them in step. W05 deletes the folder copy.

## Safeguards
1. Functional constraints:
   - `POST /api/report` (generate) makes `<allure.reports.dir>/<uuid>.zip` and no report folder and no `.tmp` file (acceptance criterion 3). The only folder that a generation makes is the temporary history snapshot `reportsDir/history/<uuid>`, which is deleted in `finally` (as now).
   - The zip content equals the folder content of the same generation, byte for byte, for every file (criterion 1).
   - A zip has no duplicate entry names (criterion 2). Tests throw on a duplicate. The server keeps the first and logs an error.
   - STORED: png, jpg, jpeg, gif, webp, mp4, webm, zip, gz. All other entries DEFLATED.
   - No change to a report after the zip is closed. No post-processing of a zip in W04.
2. Performance constraints:
   - The generation writes each file once (a STORED file from a `Path` is read twice: CRC, then copy). No temp folder with a full copy of the report.
   - The lock in `ZipReportOutput.put` is held for one entry only. The memory for a `Path` entry is the stream buffer, not the file size.
   - Measure in the implementation: generation time for a report with 1000 tests, folder output against zip output. If the zip is more than 20% slower, report it in the canvas sync. No fix is required in W04. **Not measured in W04** (no 1000-test run was made); a later task must do it.
3. Security constraints:
   - A zip entry name can never leave the report: absolute names, `..`, backslashes and non-normalized names are rejected by `checkName` (zip-slip).
   - The tmp file and the zip are in `allure.reports.dir` and have a server-made name (`<random uuid>.zip`). No user input is in a file name.
   - The logo is read from `allure.logo` (set by the operator). It is written only to a private temp folder.
   - The listener path is a logical name, so no listener gets a real path that does not exist.
4. Integration constraints:
   - The fork changes in three places only: `ReportGenerator`, `ReportWebGenerator`, the new package `io.qameta.allure.output`. `ReportStorage` (plugin API) and `AllureServerPlugin` do not change. The `index.html` template does not change.
   - The existing `GoldenReportTest` against upstream 2.39.0 stays green.
   - Limit: an external `AllureServerPlugin` that reads files from the report folder no longer works (stated in the Javadoc, `FORK.md`, and W13 docs).
   - Limit until W05: the report URL answers 404 for a generated report (the resource handler serves folders), and so does the "latest" redirect (`redirection.mapRequestTo` still maps to the folder path). W05 must serve the zip and fix the redirect mapping. The database, the history and the list API work.
   - Uploaded reports stay folders and are served as before.
5. Business rule constraints:
   - The zip is the only report storage. No `allure.reports.storage` setting. `DirectoryReportOutput` is used only by tests and by the single-file mode.
   - The title and the logo are fixed at start-up (`allure.title` and `allure.logo` are static properties). No behavior change.
   - A report that is deleted, cleaned up or removed by retention loses its zip. A failed save leaves no zip. A failed generation leaves no zip and no tmp file.
6. Exception handling constraints:
   - A failure in the generation aborts the output (the tmp file is deleted) and the exception propagates as before.
   - A failed read of the history from the zip fails the generation with the entry name, and the zip is deleted.
   - A failure in a listener is logged and does not change the zip (it is already committed).
   - Messages do not show the absolute path of the server where a relative name is enough.
7. Technical constraints:
   - Only `java.util.zip` and `java.nio.file`. No `jdk.zipfs`, no reflection, no new dependency (native image).
   - `ATOMIC_MOVE` in the same folder; the fallback for a file system without it is logged.
   - `./gradlew build` (JVM, all tests) passes. No native build (blocked until W16). Build note: run Gradle with `-Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre`.
   - W16 checks: the new `output` classes and the brand plugin files in the native image (the reflection hints cover `io.qameta.allure` by prefix, the plugin files by `plugins/**`).
8. Data constraints:
   - Entry names use `/`, are relative and normalized. Files over 4 GB or more than 65,535 entries use ZIP64 (the JDK does it automatically; a unit test checks 5000 entries only).
   - Entry time is the generation time for every entry.
   - `ReportEntity.size` is in KB of the zip file (a file under 1 KB gives 0).
9. API constraints:
   - No new endpoint and no change of an API type. `GET /api/report` lists the report with its URL as before.
   - The `AllureServerPlugin.onGenerationFinish(Path, ...)` signature does not change. The path is logical (`reportsDir/<uuid>`).
   - Follow-ups outside this task: W05 (serve, upload pack, `ReportStore`, remove the sweep and the folder code), W05 or W07 (sweep of `*.zip.tmp` older than one day), W13 (docs on the listener path; the README mentions `CustomReportMetaPlugin` near lines 478 and 485, W13 updates them), W16 (native check).
