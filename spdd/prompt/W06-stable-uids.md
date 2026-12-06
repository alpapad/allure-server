# W06: Stable test uids (Q13)

## Requirements

Make the uid of a test result and of an attachment a pure function of the result uuid (attachments: the file name), behind a flag, so that two generations of the same result set give the same uids and links to a live page stay valid between versions.

Boundary: only Allure 2 results (they have a uuid) and attachments are stable. Allure 1, JUnit, xUnit and TRX readers have no result uuid and keep random uids (Q13 names only the uuid and the file name). The flag is off by default, so existing output and the golden tests do not change. The later live tasks (W09, W15) switch it on. No native build in this task.

### Decisions of this canvas

All decisions of the analysis (`spdd/analysis/W06-stable-uids.md`) stay: SHA-256 of the UTF-8 key, first 8 bytes, lower-case hex (16 characters); builder method `withStableUids(boolean)`; server property `allure.reports.stable-uids`, default `false`; `StableUidContext extends RandomUidContext`; the builder keeps exactly one uid context. This canvas adds the following. Each one is "(orchestrator, unattended)".

- **C-1 Concurrency of `visitAttachmentFile` (checked in the code).** `DefaultResultsVisitor.attachments` is a `ConcurrentHashMap<Path, Attachment>`. `Allure2Plugin` converts results in a parallel stream, and `Allure2Plugin.convert(...)` calls `visitor.visitAttachmentFile` from inside it. Several results directories can exist. So the call order is NOT fixed. A counter suffix (`name + n`) is therefore not deterministic and is rejected. The visitor receives only the absolute `Path` (no results-directory index; the `ResultsVisitor` API has no such argument and it must not change in W06, because the absolute path differs between runs). So the uid is `uid(fileName)`, a pure function of the name. Order cannot change it. (Synced with the code: the visitor still receives only the absolute `Path`; the `ResultsVisitor` API is unchanged.)
- **C-2 Attachment collision (synced with the code).** Two different paths with the same file name get the same plain uid. One registry decides this for the whole generation: `DefaultResultsVisitor.StableAttachments` (public static final nested class, two plain `HashMap`s: `pathsByUid` and `byPath`). `ReportGenerator.generate(...)` creates one registry for each generation and gives it to every visitor (`new DefaultResultsVisitor(configuration, stable)`). The old constructor `DefaultResultsVisitor(Configuration)` stays and makes its own registry. The registry is not thread-safe; the visitor locks it with `synchronized (stable)`. When the flag is on, `visitAttachmentFile` works like this: return the known Attachment of the path (own map, then registry); else `uid = context.uid(fileName)`. If the uid is free, register it. If the uid is used by a different path, compare the two files with `Files.mismatch` (a read error means "different"). Same content: the new path shares the Attachment of the first path (one uid, one Attachment, no data lost, order does not matter). Different content: `error("Attachments with the same file name and different content: ...")` is called, and the new path gets `uid(name + "\0" + size)` (and, if that is used too, `uid(name + "\0" + size + "\0" + n)` with the smallest free `n`, from 1). There is no content hash: it would need a second read of each file. The comparison reads files only in the collision case. Known limit, written in `FORK.md`: in the case of same name, different content and different directories, which file gets the plain uid depends on the call order. Allure clients write `<uuid>-attachment.<ext>`, so it does not happen in practice. `DefaultResultsVisitor.error(...)` is still a no-op (as upstream), so the error message is not stored or shown today; a test visitor that overrides `error` can see it. With the flag off, the uids are random, a collision cannot happen, and the code path is not entered (`context.isStable()` is false: the visitor uses `computeIfAbsent` with `context.uid(null)` as before).
- **C-3 Where the key logic sits.** `RandomUidContext` gets `public String uid(String key)` (key ignored, returns `getValue().get()`) and `public boolean isStable()` (returns `false`). `StableUidContext` overrides both. Plugins that have a key call `uid(key)`. Plugins that have no key keep `getValue().get()`.
- **C-4 Same uuid twice in one set.** Two test cases with the same uid. Same uuid means the same test result by the Allure model. Documented in `FORK.md`; no code to merge them in W06. The same uuid gives the same uid. If the fields of the two results differ, the report holds two results with that uid (`KEEP_FIRST` drops the second test-case file). The merge is left to W15.
- **C-5 `useDefault()` and `empty()`.** Both keep adding `new RandomUidContext()`. `build()` does the selection (see Operations), so both paths are covered and a caller that adds its own `RandomUidContext` through `withExtensions` is also covered when the flag is on.
- **C-6 Golden tests.** They use `ConfigurationBuilder.bundled()` with the default, so they run unchanged. The golden normalizer is unchanged in W06 (the upstream side stays random).
- **C-7 `FORK.md` and tests (synced with the code).** The fork documentation is `allure-generator/FORK.md` (one row, `Stable uids`, with the changed files) and `allure-plugin-api/FORK.md` (the row `Source changes` for `RandomUidContext` and a row `Stable uids` for `StableUidContext`). There is no file at the repository root. The marker rule: each changed Java file has the line `// Modified by allure-server` (the same form as `allure-plugin-api/src/main/java/io/qameta/allure/Constants.java`). The tests are in the root project (`src/test/java/...`), not in the modules: `allure-plugin-api` and `allure-generator` have no test source set (see the W01/W02 rows of `FORK.md`).
- **C-8 `AttachmentsPlugin` writes each source once.** Two paths can map to one Attachment (C-2), so `AttachmentsPlugin.aggregate` writes each attachment `source` once, in both modes (flag on and off). It collects the entries with a first-seen `source` (a `HashSet`) and then writes them in a parallel stream. This is a change of a file that C-3 listed as unchanged; the reason is the shared Attachment of C-2.
- **C-9 Flag and key choices.** The flag is `allure.reports.stable-uids` / `withStableUids`, default off (the golden tests compare with random upstream uids). Only Allure 2 results and attachments are stable. The attachment uid keeps Q13 (hash of the file name).

## Entities

```mermaid
classDiagram
direction TB

class Context~T~ {
    <<interface>>
    +T getValue()
}

class RandomUidContext {
    +Supplier~String~ getValue()
    +String uid(String key)
    +boolean isStable()
}

class StableUidContext {
    +String uid(String key)
    +boolean isStable()
    -String hash(String key)
}

class ConfigurationBuilder {
    -boolean stableUids
    +ConfigurationBuilder withStableUids(boolean)
    +Configuration build()
}

class DefaultResultsVisitor {
    -Map~Path,Attachment~ attachments
    -StableAttachments stable
    +DefaultResultsVisitor(Configuration)
    +DefaultResultsVisitor(Configuration, StableAttachments)
    +Attachment visitAttachmentFile(Path)
}

class StableAttachments {
    <<static nested>>
    -Map~String,Path~ pathsByUid
    -Map~Path,Attachment~ byPath
}

class ReportGenerator {
    -generate(ReportStorage, ReportOutput, List~Path~)
}

class AttachmentsPlugin {
    +aggregate(Configuration, List~LaunchResults~, ReportStorage)
}

class Allure2Plugin {
    -convert(UnaryOperator~String~, Path, ResultsVisitor, TestResult, ...)
    -uidKey(String) String
}

class AllureProperties_Reports {
    +boolean stableUids
}

class AllureReportGenerator {
    +Configuration configuration()
}

Context <|.. RandomUidContext
RandomUidContext <|-- StableUidContext
ConfigurationBuilder --> RandomUidContext : puts one first at build()
Allure2Plugin --> RandomUidContext : uid(result uuid)
DefaultResultsVisitor --> RandomUidContext : uid(file name)
DefaultResultsVisitor *-- StableAttachments
ReportGenerator --> StableAttachments : one for each generation
ReportGenerator --> DefaultResultsVisitor : shares the registry
AttachmentsPlugin --> DefaultResultsVisitor : reads attachments once for each source
AllureReportGenerator --> ConfigurationBuilder : withStableUids(flag)
AllureReportGenerator --> AllureProperties_Reports : reads stableUids
```

Existing structures stay as they are: `Context<Supplier<String>>` is not replaced, `getValue()` stays, and no plugin that reads uids (`HistoryPlugin`, `TestsResultsPlugin`) changes. `AttachmentsPlugin` changes only to write each source once (C-8).

## Approach

1. Uid design:
   - A keyed method on the existing context class, so `requireContext(RandomUidContext.class)` in every plugin still works and a subclass is found by the same call.
   - `StableUidContext` computes `SHA-256(UTF-8 key)`, takes the first 8 bytes, writes them as 16 lower-case hex characters (always 16, with leading zeros; `String.format("%016x", ...)` on the `long`, or a hex loop). Same shape as the random uid (the random one has up to 16 characters), safe in file names and in a URL hash. A null key gives a random uid.
   - `MessageDigest.getInstance("SHA-256")` per call (it is not thread-safe; a new instance per call is cheap and safe in parallel streams). It is in the JDK and needs no native-image metadata.
2. Selection:
   - `ConfigurationBuilder.build()` looks at the flag. Flag on: remove every `RandomUidContext` (and subclass) from the list and add one `StableUidContext` at index 0. Flag off: leave the list unchanged (the flag-off output is the same as today).
   - The server reads `allure.reports.stable-uids` (nested in `AllureProperties.Reports`, default `false`) and calls `withStableUids(...)` in `AllureReportGenerator.configuration()`.
3. Call sites:
   - `Allure2Plugin.convert`: the parameter is now `UnaryOperator<String>` (`context::uid`), and `dest.setUid(uidGenerator.apply(uidKey(result.getUuid())))`. `uidKey` maps a null or empty uuid to null (random uid).
   - `DefaultResultsVisitor.visitAttachmentFile`: uid from the file name, with the collision rule C-2 and the per-generation registry.
   - `ReportGenerator.generate`: makes one `StableAttachments` for the generation and gives it to each visitor.
   - `AttachmentsPlugin.aggregate`: writes each attachment source once (C-8).
   - Allure 1, JUnit, xUnit, TRX: unchanged.
4. Safety:
   - The hash is pure and thread-safe. The only shared state is the `StableAttachments` registry (C-2), guarded by a lock on the registry.
   - Default off: no change of behavior unless the flag is set.

## Structure

### Inheritance Relationships
1. `Context<Supplier<String>>` (existing interface) is implemented by `RandomUidContext`.
2. `StableUidContext` extends `RandomUidContext` (package `io.qameta.allure.context`, module `allure-plugin-api`).
3. `AllureProperties.Reports` gets one new field `stableUids`.

### Dependencies
1. `Allure2Plugin` and `DefaultResultsVisitor` call `Configuration.requireContext(RandomUidContext.class).uid(key)`.
2. `ConfigurationBuilder.build()` creates `StableUidContext` when the flag is on.
3. `AllureReportGenerator.configuration()` (server, `src/main/java/ru/iopump/qa/allure/helper/AllureReportGenerator.java`) reads `AllureProperties.reports().stableUids()` (null-safe: `allureProperties != null && ...`) and calls `ConfigurationBuilder.withStableUids`.
4. `ReportGenerator.generate` creates `DefaultResultsVisitor.StableAttachments` and passes it to each `DefaultResultsVisitor`.

### Layered Architecture
1. Plugin API module (`allure-plugin-api`): the uid contexts.
2. Generator module (`allure-generator`): the builder, `Allure2Plugin`, `DefaultResultsVisitor` (with the nested `StableAttachments`), `ReportGenerator`, `AttachmentsPlugin`.
3. Server (root project): the property and the call in `AllureReportGenerator`.
4. Exception handling: no new exception. A `NoSuchAlgorithmException` from `MessageDigest` (cannot happen for SHA-256 in a JDK) is wrapped in `IllegalStateException`. A collision with different content is reported with `ResultsVisitor.error(...)`, never thrown. `DefaultResultsVisitor.error(...)` is still a no-op.

## Operations

### Update Class - RandomUidContext (`allure-plugin-api/src/main/java/io/qameta/allure/context/RandomUidContext.java`)
1. Responsibility: random uids, and the keyed entry point.
2. Methods:
   - `public String uid(final String key)`: returns `getValue().get()` (the key is ignored).
   - `public boolean isStable()`: returns `false`.
3. Add `// Modified by allure-server` after the license header. Javadoc for both methods.
4. Constraint: `getValue()` and the constants stay unchanged.

### Create Class - StableUidContext (`allure-plugin-api/src/main/java/io/qameta/allure/context/StableUidContext.java`)
1. Responsibility: uid = hash of the key.
2. Methods:
   - `@Override public String uid(final String key)`: if `key == null` return `super.uid(null)`. Else `MessageDigest md = MessageDigest.getInstance("SHA-256")`, `byte[] d = md.digest(key.getBytes(StandardCharsets.UTF_8))`, build the hex string of `d[0..7]` (16 characters, lower case, with leading zeros). Catch `NoSuchAlgorithmException` and throw `IllegalStateException`.
   - `@Override public boolean isStable()`: returns `true`.
3. Same license header as the neighbours, plus the "Modified by allure-server" line (the file is new, in the fork).
4. Constraint: no static `MessageDigest` (not thread-safe).

### Update Class - ConfigurationBuilder (`allure-generator/src/main/java/io/qameta/allure/ConfigurationBuilder.java`)
1. Attribute: `private boolean stableUids;` (default `false`).
2. Methods:
   - `public ConfigurationBuilder withStableUids(final boolean stableUids)`: sets the field and returns `this`.
   - `build()`: always makes a copy of `extensions` (`configured`). If `stableUids` is true: `configured.removeIf(RandomUidContext.class::isInstance)`, `configured.add(0, new StableUidContext())`. The copy is wrapped as an unmodifiable list. The `extensions` field is not changed (a second `build()` call gives the same result). With the flag off, the list has the same content as before.
3. Add the "Modified by allure-server" line (check that it is not there yet). Add the import.

### Update Class - Allure2Plugin (`allure-generator/src/main/java/io/qameta/allure/allure2/Allure2Plugin.java`)
1. `readResults` passes `context::uid` (of `requireContext(RandomUidContext.class)`) to `convert` instead of `context.getValue()`.
2. `convert(final UnaryOperator<String> uidGenerator, ...)` (was `Supplier<String>`): `dest.setUid(uidGenerator.apply(uidKey(result.getUuid())))`.
3. New `private static String uidKey(final String uuid)`: returns null for a null or empty uuid, else the uuid. A null key gives a random uid.
4. Import `java.util.function.UnaryOperator` replaces `Supplier`. The marker line is added.

### Update Class - DefaultResultsVisitor (`allure-generator/src/main/java/io/qameta/allure/DefaultResultsVisitor.java`)
1. Attributes: `private final StableAttachments stable;` and the constant `KEY_SEPARATOR = "\0"`. New public static final nested class `StableAttachments` with `Map<String, Path> pathsByUid` and `Map<Path, Attachment> byPath` (plain `HashMap`s; the visitor locks the registry).
2. Constructors: `DefaultResultsVisitor(Configuration)` delegates to `DefaultResultsVisitor(Configuration, StableAttachments)` with a new registry. The second one is used by `ReportGenerator` (one registry for each generation).
3. `visitAttachmentFile(Path attachmentFile)`:
   - `context = requireContext(RandomUidContext.class)`. If `!context.isStable()`: `attachments.computeIfAbsent(file, f -> createAttachment(f, context.uid(null)))` (as before).
   - Else, in `synchronized (stable)`: return `attachments.get(path)` if present; else the shared `stable.byPath.get(path)` (also put in `attachments`); else `uid = context.uid(fileName)`; `existing = stable.pathsByUid.get(uid)`. No `existing`: `register(path, uid)`. Same content (`sameContent`): reuse `stable.byPath.get(existing)` for this path (put in `byPath` and `attachments`). Different content: `error(...)` with both paths, then `register(path, freeUid(context, name, path))`.
   - `register`: puts `uid -> path`, creates the Attachment with `createAttachment`, puts it in `byPath` and `attachments`.
   - `freeUid`: `base = name + "\0" + size`; `uid = context.uid(base)`; while the uid is in `pathsByUid`: `uid = context.uid(base + "\0" + n)`, n from 1.
   - `sameContent(a, b)`: `Files.mismatch(a, b) == -1L`; an `IOException` gives false.
   - `createAttachment(file, uid)` (static): the old body of the lambda (probe type, extension, `source = uid + extension`, size). `source` stays `uid + extension`, `setName` stays the real file name.
4. `error(...)` is not changed and is still a no-op.
5. The marker line is added (the nested class and the second constructor have a javadoc "Added by allure-server").

### Update Class - ReportGenerator (`allure-generator/src/main/java/io/qameta/allure/ReportGenerator.java`)
1. `readResults(Path, DefaultResultsVisitor.StableAttachments)` makes `new DefaultResultsVisitor(configuration, stable)`.
2. The private `generate(ReportStorage, ReportOutput, List<Path>)` makes one `StableAttachments` and maps each valid results directory with it.
3. The marker line is added if it is missing (check the file).

### Update Class - AttachmentsPlugin (`allure-generator/src/main/java/io/qameta/allure/core/AttachmentsPlugin.java`)
1. `aggregate`: a `Set<String> written`; for each launch, filter the entries with `written.add(entry.getValue().getSource())`, collect to a list, then write that list in a parallel stream with `storage.addDataFile(...)` as before. Same behavior with the flag on and off (C-8).
2. The marker line is added. Comment: "Two paths can map to one attachment (stable uids). Write each source once."

### Update Class - Server property (`src/main/java/ru/iopump/qa/allure/properties/AllureProperties.java`)
1. `Reports` gets `private final boolean stableUids` (the class uses Lombok getters; the accessor is `stableUids()` as used by `reports().stableUids()`).
2. Constructors: the no-argument one passes `false`; the three-argument one (kept for existing callers) delegates with `false`; the new four-argument one has `@ConstructorBinding` (the binding moved to it).
3. `src/main/resources/application.yaml`: `allure.reports.stable-uids: false`.

### Update Class - AllureReportGenerator (server, `src/main/java/ru/iopump/qa/allure/helper/AllureReportGenerator.java`)
1. In `configuration()`, the builder chain ends with `.withStableUids(allureProperties != null && allureProperties.reports().stableUids())`. The null check is for callers that build the generator without properties.
2. Bean wiring is unchanged.

### Update FORK.md (see C-7)
1. `allure-plugin-api/FORK.md`: the row `Source changes` (`RandomUidContext`: `uid(String)`, `isStable()`) and the row `Stable uids` (`StableUidContext`).
2. `allure-generator/FORK.md`: one row `Stable uids`: the flag, the context choice in `build()`, `Allure2Plugin`, `DefaultResultsVisitor` with the per-generation registry, `ReportGenerator`, `AttachmentsPlugin` (each source once), the collision rule, the known limit of C-2, that Allure 1, JUnit, xUnit and TRX stay random, that the same uuid in two results gives the same uid (the report can hold two results with that uid; the merge is left to W15), and that `DefaultResultsVisitor.error` does nothing.

### Create Tests
All tests are in the root project (`src/test/java`), because the modules have no test source set (C-7).
1. `src/test/java/io/qameta/allure/context/StableUidContextTest.java`: same key gives same uid; different keys give different uids; 16 lower-case hex characters; a known value; a null key gives a random uid; `RandomUidContext.uid(...)` ignores the key and `isStable()` is false.
2. `src/test/java/io/qameta/allure/StableUidsTest.java`: uses `ConfigurationBuilder.bundled().withStableUids(...)` and `ReportGenerator` with a zip output.
   - Same result set, two generations, flag on: same test uids, same zip entries, same attachment entries (this is the check of the acceptance criterion). The same holds with two results directories.
   - A retry (same `historyId`, different uuid) keeps two uids.
   - Flag off: the uids of two generations differ.
   - A result without uuid gets a random uid and does not fail.
   - Same-name attachment with the same content in two directories: one attachment is written once.
   - Same-name attachment with different content in two directories: both files are kept.
3. `src/test/java/io/qameta/allure/DefaultResultsVisitorStableUidTest.java`: same name and same content give one uid; same name and different content give two uids and one `error(...)` call (a test subclass records it); parallel calls with the same content give one uid; the same file twice gives the same Attachment.
4. `src/test/java/ru/iopump/qa/allure/properties/AllurePropertiesStableUidsTest.java`: `allure.reports.stable-uids` binds, and the default is `false`.
5. Not covered: there is no end-to-end test of `AllureReportGenerator` (the server class) with the flag on. `StableUidsTest` covers `ConfigurationBuilder` and `ReportGenerator`; the one line in `AllureReportGenerator.configuration()` is not run by a test with the flag on.
6. Check: `./gradlew build` (with the `-Porg.gradle.java.installations.paths=...` option of the environment). Result: 399 tests, 0 skipped, passed. The golden tests are green and unchanged.

## Norms
1. Fork rule: each changed Java file in `allure-generator/` and `allure-plugin-api/` has `// Modified by allure-server`, and an entry in the `FORK.md` of its module. A new file gets the marker too.
2. Style: follow the file style (final parameters, 4 spaces, existing license header). Use constants for the literals (`UID_HASH_BYTES_COUNT`, `KEY_SEPARATOR`, the nibble shift and mask).
3. Compatibility: no signature of a public method is removed or changed. `RandomUidContext.getValue()` stays. Tests that call old `AllureProperties` constructors still compile.
4. Exception handling: no new exception type. `IllegalStateException` for an impossible `NoSuchAlgorithmException`. Report data problems with `ResultsVisitor.error`.
5. Logging: no new log line in the hot path (the uid is made per result). The collision case calls `error(...)` (a no-op in `DefaultResultsVisitor` today).
6. Documentation: Javadoc on the new public methods; plain, short English (ASD-STE100) in comments and in `FORK.md`.
7. Tests: JUnit 5 and AssertJ, in the root project. Temp files in `@TempDir`.

## Safeguards
1. Functional: the same result set (same result uuids, same attachment file names) gives the same `data/test-cases/<uid>.json` names, the same attachment `source` names and the same history `uid` in two generations when the flag is on. The check is a test.
2. Functional: a retry (different uuid) keeps its own uid. The uid does not depend on `historyId` or on the result content.
3. Default: flag off gives the output as today. Golden tests are not changed and pass.
4. Performance: one SHA-256 of a short string per result and per attachment. No file reads except the rare collision case (C-2). No content hash.
5. Concurrency: the hash is pure. The `StableAttachments` registry is guarded by a lock on the registry. The result does not depend on the order of the parallel streams, except in the documented case of same name and different content (C-2).
6. Security: SHA-256 is used as a name generator, not as a secret. A uid does not hold the key. The uid is hex only, so it is safe in file names, in the zip entry names (`ReportOutput.checkName`) and in URLs.
7. Integration: only one uid context in the extension list when the flag is on. `useDefault()` and `empty()` still work. `requireContext(RandomUidContext.class)` finds `StableUidContext`.
8. Scope: Allure 1, JUnit, xUnit and TRX readers are not changed. The `ResultsVisitor` API is not changed. No change to the history code. The golden normalizer is not changed. The merge of results with the same uuid is not done in W06 (W15).
9. Native: no native build in this task. `MessageDigest` SHA-256 needs no reflection metadata. W16 checks the native result and confirms that `StableUidContext` needs no native metadata.
10. Data: the uid is exactly 16 lower-case hex characters for a non-null key. The attachment `source` is `uid + extension`.
