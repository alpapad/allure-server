# W05: Serve reports from zips (D2)

## Requirements

Serve every report from its one zip file `<allure.reports.dir>/<uuid>.zip` (W04), so that `/allure/reports/<uuid>/**`, the "latest" redirect and the archive download work for generated and for uploaded reports. The zip is the only report storage: no report folder is ever served, and the code that exists only for folders is removed.

Boundary: a new deployment only (Q5). No packing job and no serving of old folder reports. The live-report cache policy is W09. No change to the security rules. No native build in this task (native metadata is edited as text only; W16 checks it).

### Decisions of this canvas

All decisions D-1 to D-14 of the analysis (`spdd/analysis/W05-serve-zip.md`) stay, with the change in D-9 that the orchestrator gave (see C-7). This canvas adds the following. Each one is "(orchestrator, unattended)" and was checked in the Spring 7.1.0 sources, the JDK 25 `ZipFile` source and the code of this repository.

- **C-1 The resolver gets an encoded path (verified).** With the default `PathPatternParser`, `ResourceHttpRequestHandler` passes the path **still percent-encoded** to the resolvers (`PathResourceResolver.encodeOrDecodeIfNecessary` decodes it with `UriUtils.decode` for exactly this reason). So `ReportArchiveResolver` must decode the path **once** with `UriUtils.decode(path, UTF_8)` (an `IllegalArgumentException` means 404), and only then test it. Without this, an attachment such as `my file.png` or a non-ASCII name is not found. The decoded name is tested with `ReportOutput.checkName` (rejects `..`, `%2e%2e` after decoding, backslash, NUL through `InvalidPathException`, empty, absolute, not normalized, and a trailing slash). The handler already refuses `..` and encoded `..` before the resolver runs. The resolver never builds a file path from the name.
- **C-2 The resolver is lazy (needed for the test slices).** Ten `@WebMvcTest` classes load `RedirectConfiguration` (it is a `WebMvcConfigurer`) but have no `ReportStore` bean. So `RedirectConfiguration` takes `ObjectProvider<ReportStore>`, and `ReportArchiveResolver` calls `provider.getObject()` in `resolveResource` only. The slices never serve a report, so they need no change.
- **C-3 One resolver, no fall-through (verified).** `ResourceChainRegistration.getResourceResolvers()` appends a default `PathResourceResolver` (and a webjars resolver when it is on the class path) when the chain has no `PathResourceResolver`. With no resource location these find nothing, but our resolver must not call `chain.resolveResource` at all: it returns its own result or `null`. `resolveUrlPath` returns `null` (no link generation for report content). The registration has no `addResourceLocations(...)`: the handler accepts an empty location list (verified in `afterPropertiesSet` and `initAllowedLocations`).
- **C-4 Range is correct for a custom `Resource` (verified).** `ResourceHttpRequestHandler.handleRequest` calls `HttpRange.resolveRanges`, then `HttpRange.toResourceRegions(ranges, resource)` (it calls `resource.contentLength()`), then `ResourceRegionHttpMessageConverter.write`. For one range this calls `getInputStream()` **once** and `StreamUtils.copyRange`, which calls `in.skip(start)` and throws `IOException` when `skip` returns less than `start`. For several ranges the converter opens a new stream when a region starts before the current position. The JDK `ZipFile.getInputStream` returns the raw `ZipFileInputStream` for a STORED entry, and its `skip` only moves `pos` and `rem` (`ZipFile.java` lines 346-350 and 957-975). So the stream that `ZipEntryResource` returns must forward `skip` and `read` to the JDK stream. No `BufferedInputStream` and no `ResourceRegion` code of our own. An invalid range gives `IllegalArgumentException` in Spring, which answers 416 with `Content-Range: bytes */<length>`. A DEFLATED entry works too (`InflaterInputStream.skip` inflates).
- **C-5 ETag, `Last-Modified`, cache (checked, D-1 stays).** `checkNotModified(etag, lastModified)` pads the ETag with quotes itself, so the generator returns the bare value `<crc hex>-<size>-<zip mtime millis>`. `Last-Modified` is `lastModified()` of the resource (the zip file time). No `Cache-Control` is set: the browser uses a heuristic from `Last-Modified`. W09 decides the policy for live reports.
- **C-6 Content type (checked, D-14 stays).** The handler asks `ServletContext.getMimeType(filename)` first, then `MediaTypeFactory`. `getFilename()` of the resource is the last segment of the entry name.
- **C-7 Stale sweep (orchestrator constraint, replaces D-9 where it differs).** `ReportStore.sweepStale(boolean dryRun)` deletes only these names, matched with a full-match, case-insensitive regex built from `PathUtil.UUID_PATTERN`: `<uuid>.zip.tmp`, `<uuid>` and `<uuid>_tmp`. A candidate must be older than one day (its own last-modified time, read without following links). A candidate is never deleted when `<uuid>.zip` exists (that uuid belongs to a complete report). A symbolic link is never followed or deleted. `history/` and every other name never match. Every deletion (and, in a dry run, every deletion that would happen) is logged with the full path: `info` for a tmp file, `warn` for a folder (the text starts with `Dry run: would delete` in a dry run). It runs at start-up (`ApplicationReadyEvent`, in `ReportStore`) and in the daily trigger of `CleanUpServiceConfiguration` (with `dryRun = cleanUpProperties.isDryRun()`). A failure is logged and never stops the start or the trigger.
- **C-8 The URL of `index.html` in `indexUrl` (orchestrator, unattended).** `JpaReportService.indexUrl` has the same defect as the redirect target: it builds a URL from the file path (`str(reportsDir.resolve(uuid))`). It becomes `join(baseUrl, cfg.reports().dir(), uuid, "index.html")`. For the default configuration and `baseUrl = "http://localhost:8080/"` the string is the same as before, so the W03/W04 tests do not change.
- **C-9 Archive endpoint (D-8 refined).** The check "row and zip exist" is in `JpaReportService.archive(String uuid)`, which returns the zip `Path`. The controller needs no new dependency, so `AllureReportControllerTest` only adds a stub for the service method. A malformed uuid gives 400 (the `@Pattern` rule of `deleteReport`); an unknown uuid or a missing zip gives 404 `ResponseStatusException`.
- **C-10 The uuid in the URL is lower-cased.** The regex accepts upper-case hex. File names use `UUID.toString()` (lower case) and a Linux file system is case-sensitive, so the resolver lower-cases the first segment before the lookup. It never uses `UUID.fromString` on the raw text (it accepts non-canonical input).
- **C-11 Limits of the handle cache (D-7 refined).** Constants `MAX_OPEN_FILES = 64` and `MAX_OPEN_ENTRIES = 1_000_000`. No property (it would cost a binding class). `ReportStore` has a package-private constructor with the two limits, for tests.
- **C-12 `BrandJsCopiesTest` is cut down, not deleted.** The CSS and script copy tests go (there is one copy now). The test that the plugin `favicon.svg` equals `static/icon.svg` stays, because `BrandingService` now copies that file into an uploaded report and the server UI uses `static/icon.svg`.
- **C-13 Two auth tests seed a zip.** `AllureContentAuthIntegrationTest` and `CustomReportsDirAuthIntegrationTest` seed a folder with a non-uuid name. A folder is not served any more, and a name that is not a uuid is 404. They seed `<random uuid>.zip` with an `index.html` entry (see Operations, Update Tests).
- **C-14 Known limits and changes (synced from the code).** (a) CHANGED: `<dir>/{uuid}` without the trailing slash is redirected to `<dir>/{uuid}/` and the query is kept. It is a view controller in `RedirectConfiguration.addViewControllers`, with the path pattern `{uuid:[0-9a-fA-F-]+}`, so the relative links of the report page resolve. (b) CHANGED, better than planned: an upload that fails at any step, also at the database commit after the pack, deletes its zip, tmp file and folder (`store.deleteQuietly(uuid)` in the `catch` of `uploadReport`), so no orphan `<uuid>.zip` stays. (c) Known limit: the cache holds one lock while it opens a zip (a few ms for 100,000 entries). (d) Known limit: the ETag and the size come from a lease that is taken at the request. If someone replaces a zip by hand, the CRC and size in the resource can differ from the fresh lease of the stream. Uuids are never reused and zips are immutable, so the server never does this.
- **C-15 Native metadata (D-13 stays).** Text edits only: delete the two `BrandingSweepConfiguration` entries and the two `brew-brand/...` resource globs from `reachability-metadata.json`, and the pattern `"brew-brand/*"` from `NativeImageHints`. The brand files are read from `plugins/zz-brew-brand-plugin/static/`, which `plugins/**` already covers. W16 checks the native result.
- **C-16 Names used by the code.** The executor file of an upload is `ci-executor.json` (`ExecutorCiPlugin.JSON_FILE_NAME`), not `executor.json`. `ReportStore.pack` joins the path elements of the relative name with `/` (not the platform separator). A request with an encoded traversal name (`%2e%2e`, `..%5C`, `%00`) is answered with 4xx (the handler or the resolver refuses it; the tests assert 4xx, not exactly 404).

## Entities

```mermaid
classDiagram
direction TB

class ReportStore {
    <<Component>>
    -Path reportsDir
    -ZipHandleCache cache
    +zipPath(UUID) Path
    +exists(UUID) boolean
    +sizeKB(UUID) long
    +openEntry(UUID, String entryName) Optional~ZipEntryResource~
    +pack(Path folder, UUID) Path
    +delete(UUID) void
    +deleteQuietly(UUID) boolean
    +deleteAll() void
    +sweepStale(boolean dryRun) List~Path~
    +sweepOnStartup()
}
class ZipHandleCache {
    <<package-private>>
    -int maxFiles
    -long maxEntries
    +acquire(Path zip) Lease
    +invalidate(Path zip)
    +closeAll()
}
class Lease {
    <<AutoCloseable>>
    +zip() ZipFile
    +lastModifiedMillis() long
    +close()
}
class ZipEntryResource {
    <<extends AbstractResource>>
    -Path zip
    -String entryName
    -long size
    -long crc
    -long zipMtime
    +exists() true
    +contentLength() size
    +lastModified() zipMtime
    +getFilename() last segment
    +getInputStream() InputStream
    +etag() String
}
class ReportArchiveResolver {
    <<ResourceResolver>>
    +resolveResource(request, path, locations, chain) Resource
    +resolveUrlPath(...) null
}
class RedirectConfiguration {
    +addViewControllers(registry)
    +addResourceHandlers(registry)
}
class JpaReportService {
    +archive(String uuid) Path
    +uploadReport(...) ReportEntity
    -redirectTarget(UUID) String
    -indexUrl(String, UUID) String
}
class CleanUpServiceConfiguration
class AllureReportController {
    +downloadArchive(String uuid) ResponseEntity~Resource~
}
class BrandingService {
    +applyBranding(Path folder)
}
class ReportOutput {
    <<interface, W04>>
}
class ZipReportOutput {
    <<W04>>
}

ReportStore --> ZipHandleCache : owns
ZipHandleCache "1" --> "0..64" Lease : hands out
ReportStore ..> ZipEntryResource : creates
ReportStore ..> ZipReportOutput : pack uses
ZipReportOutput ..|> ReportOutput
ReportArchiveResolver --> ReportStore : lazy, ObjectProvider
RedirectConfiguration --> ReportArchiveResolver : registers
JpaReportService --> ReportStore
JpaReportService --> BrandingService
CleanUpServiceConfiguration --> ReportStore
ZipEntryResource ..> ZipHandleCache : opens stream lazily
AllureReportController --> JpaReportService : archive()
```

Removed: `ReportFiles`, `BrandingSweepConfiguration`, `JpaReportService.backfillReportSize`, the folder walk of `ReportEntity.sizeKB`, the folder rule `getIndexHtml` of `RedirectConfiguration`, the `index.html` answer for a no-slash report URL (now a redirect, C-14a), `src/main/resources/brew-brand/`. No new entity or DTO. `ReportEntity`, `ReportResponse` and the database do not change.

## Approach

1. Serving:
   - Spring's `ResourceHttpRequestHandler` does the content type, `HEAD`, conditional requests and Range. We add one resolver and one `Resource` type; we write no Range code (C-4).
   - Pattern `join("/", cfg.reports().dir(), "**")` as now. `resourceChain(false)`, one `ReportArchiveResolver`, `setEtagGenerator`, no locations. The security patterns do not change.
   - Data flow: request -> handler -> resolver (decode once, split, validate) -> `ReportStore.openEntry` (lease, `getEntry`, metadata, release) -> `ZipEntryResource` -> Spring headers -> `getInputStream()` (new lease, closed with the stream).
   - The `Resource` holds only metadata, so nothing that holds a file handle is ever cached (design 5.4, D-2).
2. Handle cache:
   - `ZipHandleCache`: an access-ordered `LinkedHashMap<Path, Handle>` under one lock. A `Handle` has the `ZipFile`, the file time and size at open, the entry count, a use count and an `evicted` flag.
   - `acquire`: stat the file; a missing file removes the handle and throws `NoSuchFileException`; a changed time or size retires the old handle and opens a new one; then `refs++`. After an insert, retire the least recently used handles while the number of files is above 64 or the sum of entry counts is above 1,000,000, but never the handle just inserted (a single big zip is still opened).
   - Retire = remove from the map; close now when `refs == 0`, else set `evicted` and close when the last lease is released. So an eviction never breaks a stream in use.
3. Store and lifecycle:
   - `ReportStore` is the one place that knows the layout `<reportsDir>/<uuid>.zip`, `.zip.tmp`, the upload folder `<uuid>` and `<uuid>_tmp`. `delete` invalidates the cached handle first, then deletes the zip, the tmp file and any stray folder.
   - `pack` writes with the W04 `ZipReportOutput` (`KEEP_FIRST`): tmp file, STORED rule for already-compressed types, name check, fsync, atomic move. A report is complete only under its final name.
   - `sweepStale` per C-7.
4. Upload (Q6, D-4):
   - `unzipAndStore` (unchanged) -> index check -> `applyBranding(folder)` -> `addExecutionInfo(folder, ...)` -> `ReportStore.pack(folder, uuid)` -> size from the zip -> entity -> redirect -> `handleMaxHistory` -> save. The folder is deleted in `finally`. On any failure the zip, the tmp file and the folder are deleted.
   - `BrandingService` takes its three files from the brand plugin folder on the class path (D-3), so there is one copy of the brand files.
5. Redirect (D-5): one private `redirectTarget(UUID)` = `join(cfg.reports().dir(), uuid)` used in the three `mapRequestTo` calls. Same string for the default configuration. `ServeRedirectHelper` does not change.
6. Errors: no new exception type. A missing or invalid report content request is a 404 from the handler (`NoResourceFoundException`). The archive endpoint uses `ResponseStatusException`, handled by the existing `GlobalExceptionHandler`. A corrupt zip is logged at `warn` and is a 404. Messages never contain the server path.

## Structure

### Inheritance Relationships
1. `ZipEntryResource extends org.springframework.core.io.AbstractResource`.
2. `ReportArchiveResolver implements org.springframework.web.servlet.resource.ResourceResolver`.
3. `ZipHandleCache.Lease implements AutoCloseable` (its `close` does not throw a checked exception).
4. No new interface (D-12). No new exception class.

### Dependencies
1. `ReportStore` depends on `AllureProperties` (for `reports().dirPath()`) and on `io.qameta.allure.output.ZipReportOutput`, `DuplicatePolicy`, `ReportOutput` (W04), `ReportEntity.sizeKB`, `PathUtil.UUID_PATTERN`.
2. `ReportArchiveResolver` depends on `ObjectProvider<ReportStore>` only.
3. `RedirectConfiguration` depends on `AllureProperties`, the swagger path and `ObjectProvider<ReportStore>`.
4. `JpaReportService` gets `ReportStore` in its constructor (and keeps `BrandingService`, `HistoryService`, `ServeRedirectHelper`).
5. `CleanUpServiceConfiguration` replaces `AllureProperties` by `ReportStore` (it used the properties only for the folder).
6. `AllureReportController` depends on `JpaReportService.archive`.
7. `BrandingService` has no new dependency.

### Layered Architecture
1. Web layer: `RedirectConfiguration` (resource handler), `ReportArchiveResolver`, `AllureReportController.downloadArchive`, `ReportsWebController` (size from the stored column only).
2. Service layer: `JpaReportService` (upload, delete, retention, redirect, archive path), `CleanUpServiceConfiguration` (daily trigger).
3. Storage layer: `ReportStore`, `ZipHandleCache`, `ZipEntryResource`.
4. Generator module: `ZipReportOutput` (W04), unchanged.
5. Exception handling: `GlobalExceptionHandler` for the archive endpoint; the handler's 404 for content.

## Operations

Execution order: 1 to 12 in this order; the build and the tests last. Package for 1 to 4: `ru.iopump.qa.allure.service` (the package of the old `ReportFiles`), except the resolver.

### Create Component - `ZipHandleCache` (package-private final class)
1. Responsibility: a bounded LRU of open `java.util.zip.ZipFile` handles with use counts (Approach 2).
2. Attributes: `maxFiles: int`, `maxEntries: long`, `handles: LinkedHashMap<Path, Handle>` (access order), `lock: Object`, `openEntries: long`.
3. Methods:
   - `ZipHandleCache(int maxFiles, long maxEntries)`.
   - `Lease acquire(Path zip) throws IOException`
     - Logic: `synchronized (lock)`. Read `BasicFileAttributes` (`NoSuchFileException` -> `retire` the handle for this path if any, rethrow). Look up the handle by `zip.toAbsolutePath().normalize()`. If it exists and its time and size are equal, take it. Else retire it and open `new ZipFile(zip.toFile())`; a `ZipException` or `IOException` propagates (nothing is cached). Put it in the map (`openEntries += zipFile.size()`), then `evictOver(justInserted)`. `refs++`. Return a `Lease`.
   - `void invalidate(Path zip)`: under the lock, `retire` the handle of this path if any.
   - `void closeAll()`: under the lock, `retire` every handle.
   - private `retire(Handle)`: remove from the map, `openEntries -= entries`, `evicted = true`, `closeIfFree`.
   - private `evictOver(Handle keep)`: iterate the map from the eldest; while `handles.size() > maxFiles || openEntries > maxEntries`, retire the eldest that is not `keep`; stop when only `keep` is left.
   - private `release(Handle)`: under the lock, `refs--`, `closeIfFree`. `closeIfFree`: if `evicted && refs == 0` close the `ZipFile` and ignore an `IOException` (log at `debug`).
   - Package-private for tests: `int openFiles()`, `long openEntries()`, `int refs(Path)`.
4. `Lease`: `zip(): ZipFile`, `lastModifiedMillis(): long`, `length(): long`, `close()` (idempotent through an `AtomicBoolean`; calls `release`).
5. Constraints: no log of full paths above `debug`; no `jdk.zipfs`; no reflection.

### Create Resource - `ZipEntryResource` (public final class, package-private constructor)
1. Responsibility: metadata of one zip entry plus a lazy stream.
2. Attributes: `cache: ZipHandleCache`, `zip: Path`, `entryName: String`, `size: long`, `crc: long`, `zipMtime: long`.
3. Methods:
   - `exists()`: true. `isReadable()`: true. `isOpen()`: false. `isFile()`: false.
   - `contentLength()`: `size`. `lastModified()`: `zipMtime`.
   - `getFilename()`: text after the last `/` of `entryName`.
   - `getDescription()`: `"report entry [" + entryName + "]"` (no server path).
   - `etag()`: `Long.toHexString(crc) + "-" + size + "-" + zipMtime`.
   - `getInputStream() throws IOException`
     - Logic: `lease = cache.acquire(zip)`; `entry = lease.zip().getEntry(entryName)`; if `entry == null || entry.isDirectory()`, close the lease and throw `FileNotFoundException`. `in = lease.zip().getInputStream(entry)`. Return `new FilterInputStream(in)` whose `close()` is `try { super.close(); } finally { lease.close(); }` (idempotent). Do not override `skip`, `read` or `available`, and do not wrap in a buffer (C-4). If any step throws, close the lease before the exception leaves.
   - `getFile()`, `getURL()`, `getURI()`: the defaults of `AbstractResource` (throw `FileNotFoundException`). This is right: the entry has no file.
4. Constraints: the class never holds a `ZipFile` or a lease between calls.

### Create Component - `ReportStore` (`@Component`, final)
1. Responsibility: the one place that knows the report files (Approach 3).
2. Attributes: `reportsDir: Path`, `cache: ZipHandleCache`, `STALE_NAME: Pattern` (one case-insensitive regex, `(<uuid>)(\.zip\.tmp|_tmp)?`, matched with `matches()`; group 2 tells the kind), `STALE_AFTER = Duration.ofDays(1)`, constants `MAX_OPEN_FILES`, `MAX_OPEN_ENTRIES`.
3. Constructors: `@Autowired ReportStore(AllureProperties cfg)` = `this(cfg.reports().dirPath(), 64, 1_000_000)`; package-private `ReportStore(Path reportsDir, int maxFiles, long maxEntries)`.
4. Methods:
   - `Path zipPath(UUID uuid)`: `reportsDir.resolve(uuid + ".zip")`.
   - `boolean exists(UUID uuid)`: `Files.isRegularFile(zipPath(uuid))`.
   - `long sizeKB(UUID uuid)`: `ReportEntity.sizeKB(zipPath(uuid))`.
   - `Optional<ZipEntryResource> openEntry(UUID uuid, String entryName)`
     - Logic: acquire a lease on `zipPath(uuid)`; `NoSuchFileException` -> empty; other `IOException` (corrupt zip) -> `log.warn` (no stack trace above `debug`) and empty. `entry = getEntry(entryName)`; `null` or directory -> empty. Build the resource from `entry.getSize()`, `entry.getCrc()` and `lease.lastModifiedMillis()`. Close the lease in `finally`.
   - `Path pack(Path folder, UUID uuid) throws IOException`
     - Logic: `try (ZipReportOutput out = new ZipReportOutput(zipPath(uuid), DuplicatePolicy.KEEP_FIRST)) { first list the folder (Files.walk, no link following), keep regular files (`NOFOLLOW_LINKS`), sorted; then in the `try`: name = path elements of the relative path joined with `/`; out.put(name, file); out.commit(); }`; an `UncheckedIOException` from the output is unwrapped and its cause is thrown. The `try` closes with `abort` on failure, so no tmp file stays. Return the zip path. Do not close the cached handle here (a new zip has none).
   - `void delete(UUID uuid) throws IOException`: `cache.invalidate(zip)`; `Files.deleteIfExists(zip)`; `Files.deleteIfExists(<zip>.tmp)`; `FileUtils.deleteDirectory` for `<uuid>` and `<uuid>_tmp` (no error when missing).
   - `boolean deleteQuietly(UUID uuid)`: call `delete`, catch `IOException | RuntimeException`; return true when no zip, no tmp and no folder of this uuid is left. (The same contract as `ReportFiles.deleteQuietly`.)
   - `void deleteAll() throws IOException`: `cache.closeAll()`, then `FileUtils.deleteDirectory(reportsDir.toFile())`.
   - `List<Path> sweepStale(boolean dryRun)`: per C-7. List `reportsDir` (`Files.list`, return an empty list when the folder does not exist). For each entry whose name fully matches `<uuid>.zip.tmp`, `<uuid>` or `<uuid>_tmp` (regex from `PathUtil.UUID_PATTERN`, case-insensitive, `matches()`): read attributes with `NOFOLLOW_LINKS`; skip a symbolic link; skip when `lastModifiedTime` is newer than `now - 1 day`; skip when `zipPath(<uuid>)` exists; skip a name of the right form whose kind is wrong (a `<uuid>.zip.tmp` that is a folder, or a `<uuid>` that is a regular file). Delete a file with `Files.deleteIfExists`, a folder with `FileUtils.deleteDirectory`. Log each (C-7). Catch and log `IOException` for one entry and go on. Return the paths that were deleted (or would be).
   - `@EventListener(ApplicationReadyEvent.class) void sweepOnStartup()`: `try { sweepStale(false); } catch (RuntimeException e) { log.warn(...) }`; it logs one `info` line with the count when something was deleted.
5. Annotations: `@Component`, `@Slf4j`.
6. Constraints: no method builds a path from request text; only a `UUID` object and a validated entry name come in.

### Create Resolver - `ru.iopump.qa.allure.config.ReportArchiveResolver`
1. Responsibility: map `<uuid>/<entry>` to a `ZipEntryResource` (C-1, C-3, C-10).
2. Attributes: `store: ObjectProvider<ReportStore>`, `UUID_SEGMENT: Pattern` (`PathUtil.UUID_PATTERN`, case-insensitive).
3. Methods:
   - `Resource resolveResource(HttpServletRequest request, String requestPath, List<? extends Resource> locations, ResourceResolverChain chain)`
     - Logic: strip leading `/`; `decoded = UriUtils.decode(path, UTF_8)` (catch `IllegalArgumentException` -> `null`); split at the first `/`: `segment`, `rest` (no `/` at all: `rest = ""`). `segment` must match `UUID_SEGMENT` (else `null`); `uuid = UUID.fromString(segment.toLowerCase(Locale.ROOT))`. `rest` empty -> `"index.html"`. Else `ReportOutput.checkName(rest)` (catch `ReportGenerationException` -> `null`). Return `store.getObject().openEntry(uuid, rest).orElse(null)`. Never call `chain`.
   - `String resolveUrlPath(String resourcePath, List<? extends Resource> locations, ResourceResolverChain chain)`: return `null`.
4. Constraints: no filesystem access except through `ReportStore.openEntry`; a request such as `<uuid>/data/` (trailing slash) fails `checkName` and is 404.

### Update Configuration - `RedirectConfiguration`
1. Constructor adds `ObjectProvider<ReportStore> store`.
2. `addResourceHandlers`:
   ```java
   registry.addResourceHandler(join("/", cfg.reports().dir(), "**"))
       .setEtagGenerator(r -> r instanceof ZipEntryResource z ? z.etag() : null)
       .resourceChain(false)
       .addResolver(new ReportArchiveResolver(store));
   ```
   No `addResourceLocations`. Delete `getIndexHtml`, the anonymous `PathResourceResolver` and the imports `Files`, `Path`, `FileSystemResource`, `PathResourceResolver`, `SneakyThrows`, `IOException`, `Nonnull` and others that become unused.
3. Add the view controller of C-14a to `addViewControllers`. Update the Javadoc of the class where it speaks about the folder. The trailing slash filter and its comment stay.

### Update Service - `JpaReportService`
1. Constructor: add `ReportStore store` (keep the order: put it after `ServeRedirectHelper`). Field `store`. `getReportsDir()` stays.
2. `initRedirection`, `uploadReport`, `generateLocked`: `redirection.mapRequestTo(<path>, redirectTarget(uuid))`. Add `private String redirectTarget(UUID uuid) { return join(cfg.reports().dir(), uuid.toString()); }`. In `generateLocked` remove the comment "W05 serves the zip of this uuid".
3. `indexUrl` per C-8.
4. Replace every `ReportFiles` call: `clearAllHistory` and `deleteAllOlderThanDate` and `handleMaxHistory` -> `store.deleteQuietly(uuid)`; `internalDeleteByUUID` and `deleteByUuid` -> `store.delete(uuid)`; `deleteAll` -> `store.deleteAll()` (keep `getAll()` and `repository.deleteAll()` before it); `generateLocked` -> `store.zipPath(uuid)`, `store.deleteQuietly(uuid)` (two places), size `store.sizeKB(uuid)`. Update the Javadoc of `clearAllHistory` ("with their folders" -> "with their zip files").
5. Delete `backfillReportSize` and its Javadoc (D-11).
6. Add `public Path archive(@NonNull String uuid)`: `UUID id = UUID.fromString(uuid)`; `repository.findOneByUuid(id)` else `ResponseStatusException(NOT_FOUND, "Report '<uuid>' not found")`; `store.exists(id)` else the same 404 with "Report archive not found"; return `store.zipPath(id)`. It runs in a read transaction (the class is `@Transactional`).
7. `uploadReport` (keep `@SneakyThrows`):
   - `destination = resultService.unzipAndStore(stream, reportsDir)`; `uuid` from the folder name.
   - `try { index check (Preconditions, message unchanged); branding.applyBranding(destination); prevEntity; safeExecutorInfo = addExecutionInfo(destination, ...); store.pack(destination, uuid); build the entity with size = store.sizeKB(uuid); mapRequestTo; handleMaxHistory; saveAndFlush; prevEntity.setActive(false); return newEntity; } catch (Exception e) { store.deleteQuietly(uuid); throw e; } finally { FileUtils.deleteQuietly(destination.toFile()); }`.
   - Keep the comment that an upload writes no history rows (W03). Update the log line to "Report '{}' loaded as zip".
   - Order stays as now for the redirect and the save. The delete of the folder in `finally` runs after the pack.

### Update Entity - `ReportEntity.sizeKB(Path)` (D-10)
Return 0 for `null` or a missing path; for a regular file `Files.size(path) / 1024` (0 on `IOException`); for anything else 0. Remove the folder walk and the `FileUtils` import. Update the Javadoc ("the size of the zip file").

### Update Service - `CleanUpServiceConfiguration`
1. Replace the field `AllureProperties allureProperties` by `ReportStore reportStore` (constructor injection through `@RequiredArgsConstructor`); remove the import if unused.
2. `delete(report)`: `isDeleted = reportStore.deleteQuietly(report.getUuid())` (the dry-run branch stays). Update the comment ("zip, and the folder of an uploaded report" -> "the zip").
3. At the end of the trigger task (after the log of the results), call `reportStore.sweepStale(cleanUpProperties.isDryRun())` inside `try/catch (RuntimeException)` with a `log.warn`. The flag is `!cleanUpProperties.isNotDryRun()`.

### Update Controller - `AllureReportController`
Add:
```java
@Operation(summary = "Download the zip file of a report")
@ApiResponses({@ApiResponse(responseCode = "200"), @ApiResponse(responseCode = "404", description = "Report or zip not found")})
@GetMapping("/{uuid}/archive")
public ResponseEntity<Resource> downloadArchive(
    @Parameter(description = "UUID of the report", required = true)
    @PathVariable @NotBlank @Pattern(regexp = PathUtil.UUID_PATTERN) String uuid) {
    final Path zip = reportService.archive(uuid);
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(ZIP_MIME))
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(uuid + ".zip").build().toString())
        .lastModified(Files.getLastModifiedTime(zip).toInstant())
        .body(new FileSystemResource(zip));
}
```
The method declares `throws IOException` (the same style as `deleteReport`); the signature ends with `) throws IOException {`. No `@Cacheable`. Spring handles `Range` and `If-Modified-Since` for this `Resource` body. The route `/{uuid}/archive` does not clash with `DELETE /{uuid}` or `POST /{reportPath}`.

### Update Web Controller - `ReportsWebController`
`reportSizeBytes(entity)` returns `entity.getSize() * 1024L` (no call to the service). Update the Javadoc. Remove the unused import of `JpaReportService` only if nothing else uses it (the field is still used by `loadRows`).

### Update Service - `BrandingService` (D-3)
1. Constants: `CLASSPATH_ICON = "plugins/zz-brew-brand-plugin/static/favicon.svg"`, `CLASSPATH_CSS = ".../brew-brand.css"`, `CLASSPATH_JS = ".../brew-brand.js"` (same folder prefix).
2. The `HEAD_INJECTION` text, the marker file check and the idempotence stay. Update the Javadoc: remove the reference to `BrandingSweepConfiguration`; say that the files come from the brand plugin and that the service is used only by the upload.

### Delete
1. `src/main/java/ru/iopump/qa/allure/service/ReportFiles.java`.
2. `src/main/java/ru/iopump/qa/allure/config/BrandingSweepConfiguration.java` and `src/test/java/ru/iopump/qa/allure/config/BrandingSweepConfigurationTest.java`.
3. `src/main/resources/brew-brand/` (both files).
4. `NativeImageHints`: the pattern `"brew-brand/*"`. `reachability-metadata.json` (text edit, keep valid JSON and the commas): the two entries `BrandingSweepConfiguration` and `BrandingSweepConfiguration$$SpringCGLIB$$0` (from `"type": "ru.iopump.qa.allure.config.BrandingSweepConfiguration"` to the closing `},` before `CacheConfiguration`), and the two `glob` entries `brew-brand/brew-brand.css` and `brew-brand/brew-brand.js`. Keep the `BrandingService` entry. Validate the JSON with `python3 -I -c 'import json,sys; json.load(open(sys.argv[1]))' <file>`.

### Update Tests
Existing tests (the implementation runs the whole build and fixes only what this change breaks):
1. `JpaReportServiceHistoryTest`, `JpaReportServiceSaveFailureTest`: `ReportFiles.zip(dir, uuid)` -> `@Autowired ReportStore store` and `store.zipPath(uuid)`; the folder assertion `ReportFiles.folder(...)` -> `dir.resolve(uuid.toString())`.
2. `BrandingServiceTest`: expect the three files and the injection as now; the content comes from the plugin copy.
3. `BrandJsCopiesTest` per C-12.
4. `AllureContentAuthIntegrationTest`, `CustomReportsDirAuthIntegrationTest`: seed `<UUID.randomUUID()>.zip` (write it with `ZipOutputStream`: one `index.html` entry); the request path is `/<dir><uuid>/index.html`; clean up by deleting the zip. Keep every assertion (200 when open, 401 when locked).
5. `AllureReportControllerTest`: add the archive tests (below). `ReportsWebControllerTest`, `AlwaysOnAuthIntegrationTest`: fix what breaks (a test of `backfillReportSize` is removed).

New tests (JUnit 5, AssertJ, `@TempDir`):
1. `ZipHandleCacheTest`: (a) two `acquire` calls on one zip share one handle (`openFiles() == 1`, `refs == 2`); (b) with `maxFiles = 2` the third zip retires the least recently used handle; (c) with a small `maxEntries` the eviction is by entry count, and a single zip above the limit is still opened; (d) a handle that is retired while a stream is open stays readable, and is closed (a later read fails) only after the last `close`; (e) after the file is replaced (new time and size) `acquire` opens a new handle; (f) `invalidate` and a deleted file; (g) `Lease.close` twice releases once.
2. `ReportStoreTest`: `pack` of a folder with a `.txt`, a `.png`, a `.mp4` and a nested `data/x.json` -> a zip with these names, the `.png` and `.mp4` STORED and the others DEFLATED, no `.tmp`, no directory entries; `pack` of a folder with a bad name leaves no tmp file; `openEntry` for a present entry (size, CRC, mtime equal to the zip file time, filename), an absent entry, a directory-like name, a missing zip and a corrupt zip (all empty); `delete` removes the zip, the tmp file, the stray folders and closes the handle (open a stream first); `deleteQuietly` result; `deleteAll`; `sizeKB`.
3. `ReportStoreSweepTest` (C-7): with file times set by `Files.setLastModifiedTime`: an old `<uuid>.zip.tmp` is deleted; an old `<uuid>_tmp` and an old `<uuid>` folder are deleted; a 2-hour-old one stays; an old `<uuid>.zip.tmp` and an old `<uuid>` folder stay when `<uuid>.zip` exists; an old `history/` folder, `<uuid>.zip`, `x.zip.tmp`, `<uuid>.zip.tmp.bak`, `UUID-without-valid-version` names stay; a symbolic link named like a stale folder is not followed (skip the test when the file system has no links); a dry run deletes nothing and returns the paths; the log has one line for each deletion (use a `ListAppender`, or check the returned list when the logger test is not easy).
4. `ReportServingIntegrationTest` (`@SpringBootTest(webEnvironment = RANDOM_PORT)`, `@AutoConfigureMockMvc`, the property set of `AllureContentAuthIntegrationTest`, a private reports dir): seed a zip with `ZipReportOutput` (W04) containing `index.html`, `data/a.json`, `my file.txt`, `ü.txt`, `widgets/v.mp4` (STORED, 4,096 bytes with the pattern `i % 251`), `data/big.txt` (DEFLATED, repeated text) and `img/x.svg`. Tests:
   - AC 1: `GET .../v.mp4` with `Range: bytes=100-199` -> 206, `Content-Range: bytes 100-199/4096`, `Accept-Ranges` as Spring sets it, body equals bytes 100-199; `bytes=4000-` -> 206 with the tail; `bytes=5000-6000` -> 416 with `Content-Range: bytes */4096`; a two-range request -> 206 `multipart/byteranges`.
   - Range on a DEFLATED entry gives the right bytes.
   - `GET <uuid>/` and `GET <uuid>/index.html` -> 200 `text/html`, body equal to the entry; `GET <uuid>` (no slash) -> 302 to `<uuid>/`, query kept (C-14a).
   - Content types: `.json` -> `application/json`, `.svg` -> `image/svg+xml`, `.mp4` -> `video/mp4`, `.txt` -> `text/plain`.
   - `ETag` present and quoted; the same request with `If-None-Match` -> 304; `If-Modified-Since` equal to `Last-Modified` -> 304; `HEAD` -> 200 with `Content-Length` and no body.
   - `%20` and `%C3%BC` names resolve (C-1). 404 for: an unknown uuid, a missing entry, `<uuid>/data/` (folder name), `not-a-uuid/index.html`, a folder `<uuid>` with an `index.html` and no zip (not served).
   - 4xx (C-16) for `<uuid>/%2e%2e/%2e%2e/etc/passwd`, `<uuid>/..%5Cx`, `<uuid>/a%00b`.
   - Upper-case uuid in the URL resolves (C-10).
   - After the responses end, `cache.refs(zip) == 0` (checked through `ReportStore.delete`: the file is deleted and a later request is 404; no accessor).
   - A request after `ReportStore.delete(uuid)` -> 404.
5. `JpaReportServiceUploadTest` (`@SpringBootTest`, the property set of `JpaReportServiceSaveFailureTest`, a private reports dir): build a small built-report archive in memory (`index.html` with `</head>`, `data/x.json`, `widgets/v.mp4`) and upload it with `uploadReport` (also a variant with the files inside a nested `allure-report/` folder). AC 3: `<uuid>.zip` exists; no `<uuid>` folder, no `<uuid>_tmp`, no `*.tmp`; the zip has `index.html` with `brew-brand.css`, `brew-brand.js`, `rel="icon"`, the files `brew-brand.css`, `brew-brand.js`, `favicon.svg` in the root, and `ci-executor.json`; the entity `size` equals `store.sizeKB`; `GET /allure/reports/<uuid>/` -> 200 with the patched HTML; the "latest" URL `GET /allure/reports/<path>` -> 302 to `/allure/reports/<uuid>/index.html` -> 200 (this also covers the generated-report redirect: generate one report too and check the same chain). An archive without `index.html` -> `IllegalArgumentException` and nothing left on disk. A pack failure (spy `ReportStore.pack` to throw) leaves no zip, no tmp, no folder, no row.
6. Archive endpoint, `AllureReportControllerTest` (slice): `reportService.archive` stubbed to return a real temp zip -> 200, `Content-Type: application/zip`, `Content-Disposition` with `attachment` and `<uuid>.zip`, body equal to the file, `Last-Modified` present, `Range: bytes=0-9` -> 206; the stub throws `ResponseStatusException(NOT_FOUND)` -> 404 problem detail; `not-a-uuid` -> 400. And one integration check in `ReportServingIntegrationTest`: a real row and zip -> the bytes equal the file; an unknown uuid -> 404.
7. Delete and clean up (AC 2): in `JpaReportServiceHistoryTest` or a new `JpaReportServiceDeleteTest`: `deleteByUuid`, `internalDeleteByUUID`, `deleteAll`, `deleteAllOlderThanDate`, `clearAllHistory` (inactive reports), and `handleMaxHistory` each remove the zip (and an added `.zip.tmp`); an open stream on the zip before the delete does not block the delete. `CleanUpServiceConfiguration`: call the private `delete` through the trigger or reflection-free test of the extracted behavior: `reportStore.deleteQuietly` is called for an old report and not in dry run (use a mock `ReportStore` and a mock repository, or call the `Runnable` of the registered trigger task with a `ScheduledTaskRegistrar`).
8. `ReportEntityTest` (or add to an existing test): `sizeKB` of a file, a missing path, `null`, and a folder (0).
9. Redirect: a test that with `allure.reports.dir` absolute (a `@TempDir` path under a test property) `redirectTarget` still gives `/allure/reports/...` only when the property equals the URL prefix; since the URL prefix is the property itself, the test uses a custom relative dir (`CustomReportsDirAuthIntegrationTest` style) and checks that `mapRequestTo` is called with `join(dir, uuid)` (spy on `ServeRedirectHelper`). A second test checks the no-slash redirect of C-14a (302 to the slash URL, query kept). In MockMvc tests the `servletPath` of the request is set for the "latest" redirect.

### Run the checks
1. `./gradlew build -Porg.gradle.java.installations.paths=/home/alpapad/WORK/tools/sts-5.4.0.RELEASE/plugins/org.eclipse.justj.openjdk.hotspot.jre.full.linux.x86_64_25.0.4.v20260826-0822/jre` passes (JVM, all tests).
2. `git grep -n "ReportFiles\|BrandingSweep\|backfillReportSize\|brew-brand/" -- src` shows no match except the class name `BrandingService` constants for the plugin path and the tests that name the plugin folder.
3. No native build and no `-Pnative`, `nativeCompile` or `nativeTest` task (blocked until W16).

## Norms

1. Annotation standards: `@Component` for `ReportStore`; constructor injection only (no field `@Autowired`); `@Slf4j` for logs; Lombok `@NonNull` only where the neighbor code uses it. Spring configuration stays in `RedirectConfiguration`; no new `@Configuration` class.
2. Dependency injection: one public constructor for a Spring bean. Use `ObjectProvider` only for the lazy resolver (C-2) and say why in a one-line comment.
3. Exceptions: no new class. Storage code throws `IOException` (checked) to callers that already declare it, or returns `Optional`/`boolean` where "not found" is normal. A web request that finds nothing returns `null` from the resolver (404 by Spring). A service method for the archive uses `ResponseStatusException` as `deleteByUuid` does. `deleteQuietly` and the sweep catch `IOException | RuntimeException` and log.
4. Validation: report ids are checked with `PathUtil.UUID_PATTERN`; entry names with `ReportOutput.checkName`; no `UUID.fromString` on unchecked text.
5. Logging: `info` for a tmp file removed and for the start of a sweep with a result; `warn` for a stale folder removed, a corrupt zip and a failed sweep entry; `debug` for the cache open and close and for stack traces of lookups. Do not log the full path of a report file above `debug`, except the sweep lines that C-7 requires.
6. Documentation: Javadoc on `ReportStore`, `ZipHandleCache`, `ZipEntryResource` and `ReportArchiveResolver` (what, thread-safety, the rules of C-1 to C-4). Write in ASD-STE100 style. The README, the OpenAPI text for the archive and the docs of the stale sweep are W13.
7. Code style: Java 25; `java.util.zip` only (no `jdk.zipfs`); no reflection; no new dependency; no change in `build.gradle`; no comment that names a task number.

## Safeguards

1. Functional constraints:
   - A request for a uuid without a zip is 404; a folder `<reportsDir>/<uuid>` is never served.
   - A Range request on a STORED entry answers 206 with exactly the requested bytes (AC 1); an unsatisfiable range answers 416.
   - After a delete or a clean up no `<uuid>.zip`, `<uuid>.zip.tmp` or `<uuid>` folder is left (AC 2).
   - An uploaded report is stored as `<uuid>.zip` with the brand files, the patched `index.html` and `ci-executor.json`, and no folder or tmp file stays (AC 3).
   - The report page bytes served equal the bytes in the zip (no rewriting).
2. Performance constraints:
   - A Range read of a STORED entry does not read the skipped bytes (JDK `skip`); no buffering wrapper before `skip`.
   - Open handles at most 64 files and 1,000,000 entries in total (one handle may exceed the entry limit when it is alone).
   - A request does one `stat` and one lock round trip on the cache; no directory listing on the request path.
3. Security constraints:
   - The entry name from the URL is decoded once, checked by `ReportOutput.checkName`, and used only as an exact `ZipFile.getEntry` key. No file path is built from it. `..`, backslash, NUL, empty, absolute and trailing-slash names are 404.
   - The sweep deletes only strict-pattern names older than one day, never when `<uuid>.zip` exists, never a link, never `history/`, and logs every deletion (C-7).
   - `/allure/reports/**` and `/api/**` security rules do not change; the archive endpoint is under the `/api/**` rule.
   - Error text and descriptions do not show server paths.
4. Integration constraints:
   - The W04 zip format is read as written (STORED for the types in `STORED_EXTENSIONS`, no directory entries). `ZipReportOutput` and `AllureReportGenerator` do not change.
   - The "latest" redirect keeps the map and the URL form of `ServeRedirectHelper`; only the string source changes (same value for the default configuration).
   - The `POST /api/report/{reportPath}` contract (request, response, 400 for a bad archive) does not change.
   - The `@WebMvcTest` slices still start without a `ReportStore` bean (C-2).
5. Business rule constraints:
   - A report is complete only under its final name; an upload uses the same tmp-then-move rule as a generation.
   - Branding of an uploaded report equals the branding of a generated one.
   - An upload writes no history rows (W03).
6. Exception handling constraints:
   - The resolver and the store never throw to the handler for a bad name or a missing zip; they return `null` or empty.
   - A failed upload (index missing, branding, pack, save) leaves no zip, no tmp file and no folder.
   - A failed sweep entry does not stop the sweep, the start-up or the daily trigger.
7. Technical constraints:
   - No `jdk.zipfs`, no new library, no native build, no change to `build.gradle`.
   - A `ZipFile` is closed only when no lease uses it; a lease is closed with its stream, also when the client breaks the connection (the stream `close` runs in the converter `finally`).
   - Native metadata edits are text only, and the JSON stays valid.
8. Data constraints:
   - No database change, no new column, no migration. `ReportEntity.size` stays in KB; it is the zip size.
   - Report ids in file names are lower-case `UUID.toString()`.
9. API constraints:
   - New: `GET /api/report/{uuid}/archive` -> 200 `application/zip` with `Content-Disposition: attachment; filename="<uuid>.zip"`, `Last-Modified`, Range support; 400 for a malformed uuid; 404 for an unknown report or a missing zip.
   - Unchanged: `/allure/reports/**` URLs and the "latest" redirect; changed only in that they now serve zip content.
