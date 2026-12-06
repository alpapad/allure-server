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

- [x] Range request on a STORED video answers 206 with the right bytes.
- [x] Delete and cleanup remove the zip.
- [x] An uploaded built report is stored as a zip, with branding, and is served.

## Checks

- `./gradlew build` (JVM, all tests) passes.
- No native build in this task.

## Decisions during the work

All decisions are dated 2026-12-06 (orchestrator, unattended).

- D-1 to D-12 of the analysis (`spdd/analysis/W05-serve-zip.md`), as refined by C-1 to C-15 of the canvas (`spdd/prompt/W05-serve-zip.md`), stay:
  - D-1 / C-5: ETag is `<crc hex>-<size>-<zip mtime>`; `Last-Modified` is the zip file time.
  - D-2: the `Resource` holds only metadata; no file handle is cached in it.
  - D-3 / C-12: one copy of the brand files, in the brand plugin; `BrandingService` reads them from there.
  - D-4: upload = unpack, brand, add executor info, pack into a zip, delete the folder.
  - D-5: one `redirectTarget(uuid)` builds the "latest" redirect target from the URL prefix.
  - D-7 / C-11: handle cache of at most 64 files and 1,000,000 entries.
  - D-8 / C-9: the archive check ("row and zip exist") is in `JpaReportService.archive`.
  - D-10: `ReportEntity.sizeKB` is the size of the zip file.
  - D-11: `backfillReportSize` is removed.
  - D-12: no new interface or exception class.
  - C-1 / C-10: the resolver decodes the path once and lower-cases the uuid.
  - C-2 / C-3: the resolver is lazy and never calls the chain.
  - C-4: no Range code of our own; the stream forwards `skip` to the JDK.
  - C-6 / D-14: content type comes from the Spring handler.
  - C-8: `indexUrl` is built from the URL prefix, not the file path.
  - C-13: two auth tests seed a zip.
  - C-15: native metadata is edited as text only; W16 checks it.
- The stale sweep deletes only strict-UUID names (`<uuid>.zip.tmp`, `<uuid>`, `<uuid>_tmp`) older than one day, never when `<uuid>.zip` exists, never a link, and never a live report's files.
- A report URL without the trailing slash redirects to the URL with the slash and keeps the query (replaces C-14a of the first canvas).
- The review findings on the cache lock (it is held while a zip is opened) and on manual zip replacement (size and CRC against a fresh lease) are accepted as known limits.
