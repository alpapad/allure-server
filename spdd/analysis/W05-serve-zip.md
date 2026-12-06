# SPDD Analysis: W05 Serve reports from zips (D2)

## Original Business Requirement

(Verbatim from `docs/design/incremental-tasks/W05-serve-zip.md`. There is no GitHub issue: issues are disabled.)

# W05: Serve reports from zips (D2)

**Depends on:** W04  
**Design:** `../incremental-runs.md`, Section 5, section 11, Q5, Q6  
**Estimate (agent time):** 10-15 min

## Scope

- `ReportStore` (zip only) and a resource resolver that serves `/allure/reports/<uuid>/**` from the zip.
- HTTP Range on STORED entries (seek to the entry data), ETag/Last-Modified, content types.
- A small LRU of open zip files.
- `GET /api/report/{uuid}/archive` download.
- Uploaded built reports (`POST /api/report/{reportPath}`, kept for clients) are packed into a zip (Q6).
- Delete, cleanup and size calculation work on zips.
- Remove the code that exists only for folder reports: folder serving, `BrandingSweepConfiguration`,
  `backfillReportSize`.

## Out of scope

- No serving of folder reports and no packing job (new deployment; the earlier W14 is removed).

## Acceptance criteria

- [ ] Range request on a STORED video answers 206 with the right bytes.
- [ ] Delete and cleanup remove the zip.
- [ ] An uploaded built report is stored as a zip, with branding, and is served.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

Carried from W04 (task context, verbatim): report URLs /allure/reports/<uuid>/ and the 'latest' redirect answer 404 for generated reports (zip only) - W05 must serve the zip and fix the redirect mapping (JpaReportService mapRequestTo, startup mapping); ReportFiles helper is replaced by ReportStore; sweep stale *.zip.tmp (W05 or W07); uploadReport still unzips to a folder and uses BrandingService - W05 packs it into a zip with branding.

Design decisions used (not opened again): Q5 (zip is the only storage, no folder serving, no packing job), Q6 (uploaded built report: unpack to a temp folder, apply the same steps, pack). Design 5.4 (resolver, `ZipEntryResource`, Range on STORED, ETag, LRU bounded by entry count, no `jdk.zipfs`, `resourceChain(false)`), 5.5 (`ReportStore`, removals).

## Domain Concept Identification

### Existing Concepts (from codebase, checked)

- **Report zip** (`<reportsDir>/<uuid>.zip`): written by W04 (`ZipReportOutput`), complete when closed. No folder. It is the only storage of a generated report. `reportsDir` is `allure.reports.dir` (default `allure/reports/`), also the URL prefix of the report content.
- **Report URL and resource handler**: `RedirectConfiguration.addResourceHandlers` registers `join("/", reports.dir, "**")` (default `/allure/reports/**`) with location `file:<reports.dir>`, `resourceChain(true)` and a `PathResourceResolver` whose fallback `getIndexHtml` returns the `index.html` of a folder (the folder rule). This is folder-only and is what W05 replaces. The trailing-slash filter (`UrlHandlerFilter`) does not touch `/allure/reports/**`, so relative plugin paths of the report page keep working.
- **"latest" redirect**: `ServeRedirectHelper` (`@GetMapping("${allure.reports.path}**")`, default `reports/`) keeps a map `reports/<path>` -> `/allure/reports/<uuid>/index.html`. `mapRequestTo(urlPath, staticResourcePath)` normalizes the target: slashes, a leading `/`, a trailing `/index.html`. It is called in three places in `JpaReportService`: `initRedirection` (`@PostConstruct`, active reports), `uploadReport` and `generateLocked`, each with `reportsDir.resolve(uuid.toString()).toString()`. Fact: for the default relative `allure.reports.dir` this string is already the right URL path, so the redirect works as soon as the zip is served. The mapping is a **file path used as a URL path**; it is wrong when `allure.reports.dir` is absolute or does not equal the URL prefix.
- **`ReportFiles`** (W04, static helper): `zip`, `folder`, `sizeKB`, `delete`, `deleteQuietly`. Used by `JpaReportService` (generate, delete paths, `backfillReportSize`) and by `CleanUpServiceConfiguration.delete`. W04 says `ReportStore` replaces it.
- **`ReportEntity.sizeKB(Path)`**: file size / 1024, or a folder walk (the folder branch is for uploaded folders only).
- **`backfillReportSize`** in `JpaReportService`, called by `ReportsWebController` (line about 215) for a row whose stored size is 0. It exists for old reports that had no stored size.
- **Upload path** `JpaReportService.uploadReport`: `ResultService.unzipAndStore(stream, reportsDir)` (zip-bomb limits, zip-slip check, flatten of a nested `allure-*` / `report*` folder, makes `<reportsDir>/<uuid>` and a `<uuid>_tmp`), the `index.html` check, `BrandingService.applyBranding(folder)`, `addExecutionInfo` (writes `executor.json` into the folder), entity build with `ReportEntity.sizeKB(folder)`, `mapRequestTo`, `handleMaxHistory`, save. An upload writes no history rows (W03 decision).
- **`BrandingService`** copies `brew-brand/brew-brand.css`, `brew-brand.js` and `static/icon.svg` into the folder and patches `index.html` (`HEAD_INJECTION`, `defer` script in head, relative `favicon.svg`). **`BrandingSweepConfiguration`** runs it on every folder at start-up. `BrandJsCopiesTest` keeps the folder copy and the plugin copy (`plugins/zz-brew-brand-plugin/static/`) in step.
- **Security**: `SecurityConfiguration` builds `reportContentPatterns` from `/allure/**` and `join("/", reports.dir, "**")`; `/api/**` has its own rule. A new `GET /api/report/{uuid}/archive` falls under the `/api/**` rule (open when `requireApiAuth` is false, else an authenticated non-guest). No change to the security config is needed for W05.
- **Cleanup**: `CleanUpServiceConfiguration` (`@EnableScheduling`, trigger task) calls `ReportFiles.deleteQuietly` in `delete(report)` (dry-run branch kept). `JpaReportService` delete paths (`deleteByUuid`, `internalDeleteByUUID`, `deleteAllOlderThanDate`, `clearAllHistory`, `handleMaxHistory`) also use `ReportFiles`.

### New Concepts Required

- **`ReportStore`** (zip only, a Spring bean): the one place that knows the report file layout. Operations: `exists`, `delete`, `sizeKB`, open an entry (name -> metadata + stream), `pack` of a folder into a zip with the W04 `ZipReportOutput`, the path of the zip for the archive download, and a sweep of stale temp files. It owns the open-zip LRU.
- **Open-zip LRU** (`ZipHandleCache`): open `java.util.zip.ZipFile` handles, bounded by the total entry count (design: 1,000,000) and not only by the file count, reference-counted so that an eviction never closes a handle with an open stream.
- **`ReportArchiveResolver` and `ZipEntryResource`**: a `ResourceResolver` for `/allure/reports/**` that maps `<uuid>/<entry>` to a zip entry; `<uuid>/` and `<uuid>` map to `index.html`. The resource carries metadata only (size, CRC, zip mtime, name) and opens the zip handle lazily in `getInputStream()`; closing the stream releases the handle.
- **Archive download** `GET /api/report/{uuid}/archive`: streams `<uuid>.zip` with `Content-Disposition: attachment`.
- **Upload pack step**: unzip to a temp folder (existing code), index check, branding, executor info, then pack into `<uuid>.zip`, then delete the temp folder.

### Key Business Rules

- The zip is the only report storage; a report folder is never served (Q5). A request for a uuid without a zip is 404.
- A report is complete when its zip exists under the final name (W04 atomic move). The upload pack step must use the same rule (`.zip.tmp` then atomic move), so a half-written upload is never served.
- Delete, cleanup, retention and a failed save remove the zip (and a stale `.tmp` file). The delete must also drop the cached handle for that zip.
- A zip entry name that comes from the URL must never leave the zip: only exact entry-name lookups, no filesystem path built from the URL.
- Branding of an uploaded report equals the branding of a generated one (sidebar brand, tab icon, brand CSS/JS).
- The report page itself must stay byte-identical to the zip content (no rewriting while serving).

## Strategic Approach

### Solution Direction

- Serve through Spring's `ResourceHttpRequestHandler` (content type from the file name, `Last-Modified`, `HEAD`, Range via `ResourceRegion`), with our own resolver and `Resource`. Spring's Range code opens the stream and skips; for a STORED entry the JDK `ZipFile` stream skips without reading (verified in the design), so a video seek is cheap. No own Range code.
- Replace `ReportFiles` by the `ReportStore` bean; inject it into `JpaReportService`, `CleanUpServiceConfiguration`, the resolver, the archive endpoint and the web controller.
- The upload keeps its steps and adds a last step "pack". The folder is a temporary working copy only.
- Remove folder-only code: `getIndexHtml` folder walk, `BrandingSweepConfiguration` (and its test and its native metadata entries), `backfillReportSize` (and its call in `ReportsWebController`), the folder branch of `ReportEntity.sizeKB`, `ReportFiles`, and the folder copy `brew-brand/` of the brand files (see D-3).
- Data flow: `GET /allure/reports/<uuid>/x` -> resource handler -> `ReportArchiveResolver` -> `ReportStore.openEntry` -> `ZipEntryResource` -> Spring (headers, Range) -> `getInputStream()` -> lazy handle from the LRU.

### Key Design Decisions

All of these are decisions "(orchestrator, unattended)" unless a source is named.

- **D-1 ETag (orchestrator, unattended).** Use `ResourceHandlerRegistration.setEtagGenerator` (verified: it exists in spring-webmvc 7.1.0, together with `setUseLastModified`). The ETag is built from CRC-32, size and the zip mtime, and is read from the metadata of the `ZipEntryResource`; it is quoted by Spring. `Last-Modified` is the zip file time. The entry time inside the zip is the generation time and is not used. Reason: the zip is immutable after commit (W04), so these values are stable and cheap. No cache-control change now (W09 decides the live-report policy).
- **D-2 Resource chain (orchestrator, unattended).** `resourceChain(false)` and one resolver (the design says never to cache a `Resource` that holds a handle). The `Resource` holds only metadata. `resourceChain(true)` is removed because its unbounded map would grow (and would hold stale entries after a delete).
- **D-3 Upload branding: one copy of the brand files (orchestrator, unattended).** The W04 canvas says W05 deletes the folder copy. `BrandingService` stays (needed for the upload), but it reads the brand files from the plugin folder `plugins/zz-brew-brand-plugin/static/` (css, js, `favicon.svg`) in place of `brew-brand/` and `static/icon.svg`. The plugin JS finds its icon next to the script (`document.currentScript.src`) and sets the tab icon at run time, so putting the three files in the report root and keeping the `index.html` patch works. The injected `<link rel="icon">`, stylesheet and script tags stay as they are. `src/main/resources/brew-brand/` and `BrandJsCopiesTest` are deleted. Alternative rejected: keep both copies (drift risk, the W04 canvas says to remove it). Alternative rejected: make the brand part of the pack step with other code (a second branding logic).
- **D-4 Upload temp folder and pack (orchestrator, unattended).** Q6 is followed. `unzipAndStore` unpacks into `<reportsDir>/<uuid>` as now (no change to its limits, zip-slip check or flatten). `uploadReport` then: index check, `applyBranding`, `addExecutionInfo`, `ReportStore.pack(folder, uuid)` (writes `<uuid>.zip.tmp` with `ZipOutputStream`-based `ZipReportOutput`, `KEEP_FIRST`, so STORED/DEFLATED rules, name check and atomic move are the W04 ones), and always deletes the folder in `finally`. The size is taken from the zip. On any failure the zip, the tmp file and the folder are deleted. Reason: reuse of W04 code; no new zip writer. The folder is visible under `reportsDir` only for the time of the request and is not served. Alternative rejected: a new temp root `allure/tmp/` now (W07 introduces it; this would create a second convention, and `unzipAndStore` already takes the root as a parameter, so W07 can change it).
- **D-5 Redirect mapping (orchestrator, unattended).** Build the redirect target from the **URL**, not the file path: `join(cfg.reports().dir(), uuid)` (the same normalization as the resource handler pattern and as the report URL in `ReportEntity`), in the three call sites, through one private method `redirectTarget(uuid)` in `JpaReportService`. For the default config the string is unchanged. Remove the W04 comment "W05 serves the zip of this uuid". `ServeRedirectHelper` does not change. Reason: this is the "fix the redirect mapping" item; it also removes a latent bug for a non-default `allure.reports.dir`.
- **D-6 Zip existence for the redirect at start-up (orchestrator, unattended).** `initRedirection` maps every active report as now. A report whose zip is missing gives a 404 at the target, not at the redirect. No check at start-up (a check would cost a file system call for each report and the list is small). Not a blocking question.
- **D-7 Handle LRU (orchestrator, unattended).** A bounded LRU keyed by the zip path. The bound is the sum of entry counts (`ZipFile.size()`), default 1,000,000 (design), and a maximum of 64 open files (own proposal, for file descriptors). Both are constants with a property override `allure.reports.zip-cache.max-entries` and `max-files` only if it costs no extra class; otherwise constants (a task for the implementation: choose the simpler). Reference count: `acquire` increments, the stream `close()` decrements; the eviction marks the handle "evicted" and closes it when the count reaches 0. A handle for a zip that was deleted or replaced (mtime or size changed) is dropped. `ReportStore.delete` closes and removes the handle first (needed on file systems that block the delete of an open file; safe on Linux).
- **D-8 Archive endpoint (orchestrator, unattended).** `GET /api/report/{uuid}/archive` in `AllureReportController`: `uuid` validated with the same `PathUtil.UUID_PATTERN` as `deleteReport`; 404 (`ResponseStatusException`) when the zip does not exist; `ResponseEntity<Resource>` with `application/zip`, `Content-Disposition: attachment; filename="<uuid>.zip"`, and a `FileSystemResource` so that Spring also does Range and `Last-Modified`. No `@Cacheable`. Reason: simple and uses the same zip file. A link to it in the UI is not part of W05 (W10 and the UI tasks decide).
- **D-9 Sweep of stale files (orchestrator, unattended).** `ReportStore.sweepStale()` deletes in `reportsDir`: `*.zip.tmp` and a `<uuid>`/`<uuid>_tmp` folder, older than one day, matched by a strict pattern (`uuid.zip.tmp`, `uuid`, `uuid_tmp`). It never touches `history/` (the W03 temporary history snapshots, a folder with the name `history`, not a uuid). It runs once at start-up (`ApplicationReadyEvent`, in `ReportStore` itself, not in a new configuration class) and in the daily cleanup trigger of `CleanUpServiceConfiguration`. This answers "W05 or W07": W05 (it is a few lines and has the same risk class as the upload pack). No setting.
- **D-10 `ReportEntity.sizeKB` (orchestrator, unattended).** Keep the signature (tests use it). Remove the folder walk: a regular file gives `Files.size / 1024`; everything else gives 0. `ReportStore.sizeKB(uuid)` calls it for the zip.
- **D-11 `backfillReportSize` removal (orchestrator, unattended).** `ReportsWebController` uses the stored `size` only (a stored 0 shows as 0 KB, since every new report has its size from W04 and from the upload). The method, its Javadoc and its test are removed. Reason: Q5/5.5 (new deployment).
- **D-12 `ReportFiles` removal (orchestrator, unattended).** Deleted. Its tests (`ReportFiles.zip` use in `JpaReportServiceHistoryTest`, `JpaReportServiceSaveFailureTest`) use `ReportStore.zipPath(uuid)`. `ReportStore` is a plain `@Component` with `AllureProperties` in the constructor (the same `reportsDir` source as `JpaReportService`), not an interface plus one implementation. Reason: the design lists an interface, but with one implementation and no test double need an interface adds a type for no gain; the class is named `ReportStore` as the design says. (If a test needs a double, the tests can use a real store on a temp folder.)
- **D-13 Native image metadata (orchestrator, unattended).** The reachability metadata JSON has entries for `BrandingSweepConfiguration` (and its CGLIB class). They are deleted with the class. New classes in the packages already covered by the AOT/hints need no entry; W16 verifies. No native build here.
- **D-14 Content types (orchestrator, unattended).** Spring's default media type mapping by file extension is used (`MediaTypeFactory`). The report uses `.json`, `.js`, `.css`, `.html`, `.png`, `.svg`, `.mp4`, `.webm`, `.txt`, `.xml`. An unknown extension is `application/octet-stream`. A test checks `index.html`, a `.json` and a `.svg`.

### Alternatives Considered

- **Own servlet/controller for `/allure/reports/**` with own Range code**: rejected; Spring's handler gives Range, HEAD, conditional requests and content types for free, and the design chose it.
- **Spring zip file system (`jdk.zipfs`)**: rejected by design (native image).
- **Hold one `ZipFile` per `Resource` for the request**: rejected; the handle must be lazy and ref-counted, or a eviction would close a handle in use.
- **Keep the `ReportStore` interface with two implementations (zip and folder)**: rejected by Q5.
- **Store the uploaded zip as is**: rejected by Q6 (flatten, branding, executor info).

## Risk & Gap Analysis

### Requirement Ambiguities (all settled, not blocking)

- "ReportStore (zip only)" interface or class: class (D-12).
- "Fix the redirect mapping": the string is already right for the default config; the fix is to build it from the URL (D-5).
- "Sweep `*.zip.tmp`: W05 or W07": W05 (D-9).
- "Uploaded built reports are packed with branding": the branding is applied to the folder before the pack (D-4); the single copy of brand files is the plugin copy (D-3).
- "Size calculation works on zips": `ReportEntity.sizeKB` for a file (D-10).

### Edge Cases

- A request for `/allure/reports/<uuid>` (no slash) or `<uuid>/`: `index.html` entry. A request for a "folder" inside the zip (`<uuid>/data/`): 404 (the zip has no directory entries).
- `<uuid>` that is not a valid uuid, a missing zip, `..`, `%2e%2e`, a backslash, an empty entry name, an entry name with NUL: 404, no filesystem access built from the name. The resolver takes the first path segment as the uuid (strict UUID pattern) and the rest as an exact entry name (`ReportOutput.checkName` rule).
- A report that is deleted while a download or video stream is open: on Linux the open handle keeps working; the LRU closes it on release. A request after the delete: 404.
- Range on a DEFLATED entry (small text file): works (skip inflates); Range on a STORED video: the main case. `Range` past the end: Spring answers 416. `If-None-Match` with the ETag: 304. `HEAD`: no body.
- Two concurrent requests for the same zip: reads on one `ZipFile` are `synchronized` inside the JDK (design 5.4); acceptable.
- The zip is replaced under the same name (W09 live versions will not do that; W08 re-open might regenerate): the LRU entry is keyed by path and checks mtime and size on `acquire`; a changed file reopens the handle. ETag uses the zip mtime, so a changed zip changes the ETag.
- Upload: an archive with no `index.html` (400 as now, nothing left on disk); an archive where `index.html` is in a nested `report*` folder (flatten by `unzipAndStore`, as now); an upload that fails in the pack (the folder, the tmp and the zip are removed); two uploads at the same time (different uuids, no shared file).
- A very large upload (many files): the pack reads from the folder, one pass per file (a STORED file twice, W04); the cost is one unpack and one pack (design Q6).
- `deleteAll` removes the whole `reportsDir` as now (with the handles closed first: `ReportStore.closeAll()` before the delete, or `deleteAll` goes through the store).
- Windows file locks: out of scope, but closing the handle before the delete makes it work.
- `clearAllHistory` and the history snapshot folder `reportsDir/history/<uuid>` (W03): the sweep and any "folder" logic must not remove `history/`.
- Existing deployments with folder reports: none (Q5). Such a folder is never served and, if it has a uuid name and is older than one day, the sweep removes it (D-9). That is acceptable for a new deployment and is logged at `warn`.

### Technical Risks

- **Spring Range with a non-file `Resource`**: `ResourceRegionHttpMessageConverter` calls `getInputStream()`, `skip`, then copies the range, and needs `contentLength()`. If `getInputStream()` is called twice per request the handle is acquired twice; the ref count handles this. Mitigation: a test with a real STORED entry and `Range: bytes=...` that compares the bytes, and a test that the ref count is back to 0 after the response.
- **`ZipFile` stream `skip` for STORED**: verified in the design for JDK 25 (about `ZipFile.java` lines 346-350 and 957). The Java version in use is 25. A test that reads a late range of a large STORED entry and checks the time or the bytes read is optional; the bytes check is required.
- **ETag generator contract**: `setEtagGenerator` gets the `Resource`; the function must return null for a non-zip resource (the handler also serves nothing else on this path). Mitigation: the function checks `instanceof ZipEntryResource`.
- **Entry count bound and memory**: 100,000 entries cost about 10 MB per handle (design). The bound by entry count protects the heap. A single zip bigger than the bound is still opened (the cache holds at least one handle).
- **File descriptor exhaustion**: the 64-file bound (D-7).
- **Resolver and Spring Security path matching**: unchanged patterns; the existing report-content gate stays.
- **`UrlHandlerFilter` / URL decoding**: the resource handler decodes the path before the resolver; the resolver must still validate the result (done in "Edge Cases").
- **Branding from the plugin folder files**: the plugin JS evaluates `document.currentScript.src` at the top. With the `defer` attribute `currentScript` is still set during the execution of that script, so the HEAD injection (`defer`) works. A test must check the injected report in the browser-less way (the tags and the files in the zip); the real run is checked in W16 or by hand.
- **Test setup**: the existing tests that build a report folder by hand or that expect a folder after an upload (`AllureReportControllerTest`, `JpaReportService*Test`, `BrandingSweepConfigurationTest`, `ReportsWebControllerTest`, `BrandingServiceTest`, `AlwaysOnAuthIntegrationTest`) change. The implementation runs the whole build and fixes only what the change breaks.

### Acceptance Criteria Coverage

| AC# | Description | Addressable? | Gaps/Notes |
|-----|-------------|--------------|------------|
| 1 | Range request on a STORED video answers 206 with the right bytes | Yes | A test report zip with an `.mp4` (STORED by W04) of a few KB with a known byte pattern; `MockMvc` or `TestRestTemplate` with `Range: bytes=100-199`; assert 206, `Content-Range`, the 100 bytes. Add a `DEFLATED` `.txt` Range test and a `416` test. |
| 2 | Delete and cleanup remove the zip | Yes | Delete by uuid, delete all, delete older than a date, `clearAllHistory` (inactive), `handleMaxHistory`, and `CleanUpServiceConfiguration.delete` (dry run keeps the zip). The open handle is closed (the test opens an entry stream before the delete). The tmp file is removed too. |
| 3 | An uploaded built report is stored as a zip, with branding, and is served | Yes | Upload a built report archive (an existing test fixture or a small zip with `index.html`); assert `<uuid>.zip` exists, no folder, no tmp, the zip has `index.html` with the brand `link`/`script` tags and the three brand files in the root, `executor.json`, and a GET of `/allure/reports/<uuid>/` answers 200 with the patched HTML. |

Further checks (not ACs, from the scope list): ETag and `304`; `Last-Modified`; content types (D-14); the archive download (200, bytes equal to the zip file, 404 for an unknown uuid, 400 or 404 for a bad uuid); the "latest" redirect ends in a 200 on the zip (GET `/allure/reports/<path>` -> 302 -> 200); the removed classes are gone and the context starts; the stale-file sweep removes old `*.zip.tmp` and leaves `history/` and young files; `./gradlew build` with the Java option from the task context passes. No native build.

### Follow-ups outside W05

- W13 docs: the archive endpoint, the stale sweep and that an uploaded report is repacked; the README text about `CustomReportMetaPlugin` (from W04).
- W16: native check of `ZipFile` use, the resolver, the removed metadata entries and the brand plugin files.
- W07 may move temp folders to `allure/tmp/` (the `unzipAndStore` root parameter allows it).
- Not measured: the LRU hit rate and the first-byte time of a video seek; a later task may measure them.

## Open questions

None. Each point that the design and the task do not settle is recorded above as a decision "(orchestrator, unattended)" (D-1 to D-14).
