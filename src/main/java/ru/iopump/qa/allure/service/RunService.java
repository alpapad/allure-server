package ru.iopump.qa.allure.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.model.PushResponse;
import ru.iopump.qa.allure.model.PushResponse.RejectedEntry;
import ru.iopump.qa.allure.model.RunOpenRequest;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.RunRepository;
import ru.iopump.qa.allure.service.RunFileStore.NamedSource;
import ru.iopump.qa.allure.service.RunFileStore.Staged;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.FileStore;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * The rules of the run API: open/join, status, limits, counters and abort.
 * <p>
 * No method of this class is {@code @Transactional}. Each database step is one short transaction of the
 * repository, and file I/O never runs inside a database transaction.
 * <p>
 * Order of a push: check the run -> copy the body to a temp file (counted) -> {@code store.stage} (read lock,
 * status check again, segment written) -> atomic counter update -> {@code store.commit}; or
 * {@code store.discard} when the counter update refuses. So a refused push leaves nothing visible.
 */
@Slf4j
@Service
public class RunService {

    private static final Pattern BATCH = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int MAX_PATH_SEGMENTS = 32;
    private static final int MAX_PATH_LENGTH = 255;
    private static final int MAX_EXTERNAL_ID = 128;
    private static final int MAX_EXECUTOR_INFO = 4000;
    private static final int MAX_LIST = 200;
    private static final EnumSet<RunStatus> OPEN_STATUSES = EnumSet.of(RunStatus.OPEN, RunStatus.COMPLETING);

    private final RunRepository repository;
    private final RunFileStore store;
    private final RunProperties properties;
    private final AllureProperties allureProperties;
    private final ObjectMapper objectMapper;

    public RunService(RunRepository repository, RunFileStore store, RunProperties properties,
                      AllureProperties allureProperties, ObjectMapper objectMapper) {
        this.repository = repository;
        this.store = store;
        this.properties = properties;
        this.allureProperties = allureProperties;
        this.objectMapper = objectMapper;
    }

    ///// OPEN / JOIN /////

    /**
     * Opens a run, or joins the run with the same path and external id. The first {@code expectedBatches} and
     * {@code executorInfo} win; a different later value only adds a warning. A join never re-opens a run.
     */
    public RunOpenResult openOrJoin(RunOpenRequest request, String principal, String baseUrl) {
        final String path = validatePath(request.getPath());
        final String externalId = request.getExternalId();
        if (externalId == null || externalId.isBlank() || externalId.length() > MAX_EXTERNAL_ID) {
            throw bad("externalId must not be blank and must have at most " + MAX_EXTERNAL_ID + " characters");
        }
        validateBatch(request.getBatch());
        final int expected = request.getExpectedBatches() == null ? 0 : request.getExpectedBatches();
        if (expected < 0) {
            throw bad("expectedBatches must not be negative");
        }
        final String executorInfo = executorInfoJson(request);

        final RunEntity existing = repository.findByPathAndExternalId(path, externalId).orElse(null);
        if (existing != null) {
            return join(existing, request, executorInfo);
        }
        if (repository.countByStatusIn(OPEN_STATUSES) >= properties.getMaxOpenRuns()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "too many open runs");
        }
        final Instant now = Instant.now();
        final RunEntity run = RunEntity.builder()
            .id(UUID.randomUUID())
            .path(path)
            .externalId(externalId)
            .status(RunStatus.OPEN)
            .expectedBatches(expected)
            .liveEnabled(Boolean.TRUE.equals(request.getLive()))
            .baseUrl(baseUrl)
            .executorInfo(executorInfo)
            .createdBy(principal)
            .createdAt(now)
            .updatedAt(now)
            .build();
        try {
            final RunEntity saved = repository.saveAndFlush(run);
            log.info("Run {} opened: path '{}', external id '{}', by '{}'", saved.getId(), path, externalId,
                principal);
            return new RunOpenResult(saved, true, List.of());
        } catch (DataIntegrityViolationException e) {
            // Another caller made the run first. The row is committed: read it in a new transaction.
            final RunEntity other = repository.findByPathAndExternalId(path, externalId).orElseThrow(() -> {
                log.error("Run '{}' / '{}' was refused as a duplicate but is not found", path, externalId, e);
                return new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "run cannot be opened");
            });
            return join(other, request, executorInfo);
        }
    }

    private RunOpenResult join(RunEntity run, RunOpenRequest request, String executorInfo) {
        if (run.getStatus().isDeadForPush()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "the run is " + run.getStatus());
        }
        final List<String> warnings = new ArrayList<>();
        if (request.getExpectedBatches() != null && request.getExpectedBatches() != run.getExpectedBatches()) {
            warnings.add("expectedBatches differs: kept " + run.getExpectedBatches());
        }
        if (executorInfo != null && !executorInfo.equals(run.getExecutorInfo())) {
            warnings.add("executorInfo differs: kept first");
        }
        log.debug("Run {} joined", run.getId());
        return new RunOpenResult(run, false, warnings);
    }

    ///// READ /////

    public RunEntity get(UUID id) {
        return repository.findById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found"));
    }

    /** Newest first, at most 200 rows. Each filter can be null. */
    public List<RunEntity> list(String path, String externalId, RunStatus status) {
        return repository.search(path, externalId, status, PageRequest.of(0, MAX_LIST));
    }

    ///// PUSH /////

    /** Stores one file. The body is read once. */
    public PushResponse pushOne(UUID id, String name, long declaredLength, InputStream body, String batch) {
        final RunFileNames.Checked checked = RunFileNames.validName(name);
        if (!checked.ok()) {
            throw bad("file name refused: " + checked.reason());
        }
        validateBatch(batch);
        final RunEntity run = get(id);
        ensureAcceptsFiles(run);
        loadCounters(id);
        if (declaredLength > properties.getMaxFileBytes()) {
            throw tooLarge("file is too large");
        }
        ensureDiskSpace(Math.max(declaredLength, 0));
        final List<Path> temps = new ArrayList<>();
        try {
            final Path temp = newTemp(temps);
            final long size = copyCounted(body, temp, properties.getMaxFileBytes());
            if (size < 0) {
                throw tooLarge("file is too large");
            }
            if (size == 0 && declaredLength > 0) {
                // The container already took the body (for example as form parameters). Do not store an empty file.
                log.warn("Run {}: the body of '{}' is empty but Content-Length is {}", id, name, declaredLength);
                throw bad("the request body is empty but Content-Length is " + declaredLength);
            }
            return stageAndCount(id, batch, List.of(new NamedSource(name, temp, size)));
        } finally {
            deleteAll(temps);
        }
    }

    /**
     * Stores the files of a multipart request: {@code file} parts and one zip {@code archive}. A file with a bad
     * name is returned in {@code rejected}; the rest is stored as one segment.
     */
    public PushResponse pushMany(UUID id, List<MultipartFile> files, MultipartFile archive, String batch) {
        validateBatch(batch);
        final RunEntity run = get(id);
        ensureAcceptsFiles(run);
        loadCounters(id);
        final List<MultipartFile> parts = files == null ? List.of() : files.stream()
            .filter(Objects::nonNull).toList();
        final boolean hasArchive = archive != null && !archive.isEmpty();
        if (parts.isEmpty() && !hasArchive) {
            throw bad("no file was sent");
        }
        long declared = 0;
        for (MultipartFile part : parts) {
            declared += part.getSize();
        }
        if (hasArchive) {
            declared += archive.getSize();
        }
        ensureDiskSpace(declared);

        final List<Path> temps = new ArrayList<>();
        final List<RejectedEntry> rejected = new ArrayList<>();
        final Map<String, NamedSource> accepted = new LinkedHashMap<>();
        try {
            for (MultipartFile part : parts) {
                addPart(part, temps, accepted, rejected);
            }
            if (hasArchive) {
                addArchive(archive, temps, accepted, rejected);
            }
            if (accepted.isEmpty()) {
                if (rejected.isEmpty()) {
                    throw bad("no file was sent");
                }
                log.warn("Run {}: all {} files of a push were rejected", id, rejected.size());
                throw bad("no file was accepted; first reason: " + rejected.get(0).reason());
            }
            if (!rejected.isEmpty()) {
                log.warn("Run {}: {} files of a push were rejected", id, rejected.size());
            }
            if (hasArchive) {
                // The check before the unpacking used the compressed size. Check again with the real size.
                ensureDiskSpace(accepted.values().stream().mapToLong(NamedSource::size).sum());
            }
            final PushResponse stored = stageAndCount(id, batch, new ArrayList<>(accepted.values()));
            return new PushResponse(stored.accepted(), stored.replaced(), stored.bytes(), rejected);
        } finally {
            deleteAll(temps);
        }
    }

    private void addPart(MultipartFile part, List<Path> temps, Map<String, NamedSource> accepted,
                         List<RejectedEntry> rejected) {
        final String original = part.getOriginalFilename();
        final String name = lastSegment(original);
        final RunFileNames.Checked checked = RunFileNames.validName(name);
        if (!checked.ok()) {
            rejected.add(new RejectedEntry(original, checked.reason()));
            return;
        }
        try (InputStream in = part.getInputStream()) {
            final Path temp = newTemp(temps);
            final long size = copyCounted(in, temp, properties.getMaxFileBytes());
            if (size < 0) {
                rejected.add(new RejectedEntry(original, "too large"));
                return;
            }
            accepted.put(name, new NamedSource(name, temp, size));
        } catch (IOException e) {
            throw ioFailure(e);
        }
    }

    private void addArchive(MultipartFile archive, List<Path> temps, Map<String, NamedSource> accepted,
                            List<RejectedEntry> rejected) {
        final long maxBytes = allureProperties.upload().maxUncompressedBytes();
        final long maxEntries = allureProperties.upload().maxEntries();
        long entries = 0;
        long total = 0;
        boolean any = false;
        try (ZipInputStream zip = new ZipInputStream(archive.getInputStream())) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                any = true;
                if (++entries > maxEntries) {
                    throw tooLarge("archive has too many entries");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                final RunFileNames.Checked checked = RunFileNames.entryName(entry.getName());
                // An entry is always read to the end and counted, also when its name is refused: a zip bomb must
                // stop at the limit and must not be inflated without a count.
                final long limit = Math.min(properties.getMaxFileBytes(), maxBytes - total);
                final Path temp = checked.ok() ? newTemp(temps) : null;
                final long size = copyCounted(zip, temp, limit);
                if (size < 0) {
                    throw tooLarge("archive entry or archive is too large when unpacked");
                }
                total += size;
                if (checked.ok()) {
                    accepted.put(checked.name(), new NamedSource(checked.name(), temp, size));
                } else {
                    rejected.add(new RejectedEntry(entry.getName(), checked.reason()));
                }
            }
        } catch (ZipException e) {
            throw bad("archive is not a valid zip");
        } catch (IOException e) {
            throw ioFailure(e);
        }
        if (!any) {
            throw bad("archive is not a valid zip or is empty");
        }
    }

    /**
     * Stage, counter update, then commit or discard. Closing the handle releases the read lock of the run.
     */
    private PushResponse stageAndCount(UUID id, String batch, List<NamedSource> entries) {
        try {
            return stageAndCountLocked(id, batch, entries);
        } catch (ResponseStatusException e) {
            if (e.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                // The run died while this push was running. An abort may have run before this push made a folder
                // or a manifest. The read lock is released here, so the delete can take the write lock.
                removeFilesOfDeadRun(id);
            }
            throw e;
        }
    }

    /** Deletes the folder and the manifest of a run that is ABORTED. Does nothing for another status. */
    private void removeFilesOfDeadRun(UUID id) {
        final RunStatus status = repository.findStatusById(id).orElse(null);
        if (status == RunStatus.ABORTED) {
            store.deleteRun(id);
        }
    }

    private PushResponse stageAndCountLocked(UUID id, String batch, List<NamedSource> entries) {
        // The status is read from the database, not from a cached entity: an abort that completed after the first
        // check must be seen here, under the read lock of the run.
        final Runnable recheck = () -> ensureAcceptsStatus(statusOf(id));
        final Staged staged;
        try {
            staged = store.stage(id, batch, entries, recheck);
        } catch (RunLimitException e) {
            log.warn("Run {}: {}", id, e.getMessage());
            throw tooLarge(e.getMessage());
        }
        boolean committed = false;
        try {
            final int updated = repository.addFiles(id, staged.newNames(), staged.newResults(), staged.bytes(),
                properties.getMaxFiles(), properties.getMaxBytes(), Instant.now());
            if (updated == 0) {
                throw refusal(id);
            }
            store.commit(staged);
            committed = true;
            return new PushResponse(entries.size(), staged.replaced(), staged.bytes(), List.of());
        } finally {
            if (!committed) {
                store.discard(staged);
            }
            staged.close();
        }
    }

    /** The counter update was refused: find the reason. */
    private ResponseStatusException refusal(UUID id) {
        final RunStatus status = repository.findStatusById(id).orElse(null);
        if (status == null) {
            return new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found");
        }
        if (status.isDeadForPush() || !status.acceptsFiles()) {
            return new ResponseStatusException(HttpStatus.CONFLICT, "the run is " + status);
        }
        log.warn("Run {}: a push passes the limit of files or bytes of the run", id);
        return tooLarge("run limit of files or bytes is reached");
    }

    /**
     * The one place that decides which status takes files. W08 replaces the last branch with the re-open of a
     * COMPLETED or FAILED run.
     */
    void ensureAcceptsFiles(RunEntity run) {
        ensureAcceptsStatus(run.getStatus());
    }

    private RunStatus statusOf(UUID id) {
        return repository.findStatusById(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "run not found"));
    }

    private void ensureAcceptsStatus(RunStatus status) {
        if (status.isDeadForPush()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "the run is " + status);
        }
        if (!status.acceptsFiles()) {
            // COMPLETED and FAILED runs do not exist before W08.
            throw new UnsupportedOperationException("re-open is added by W08");
        }
    }

    /** After a restart the counters are counted again from the segments, once for each run and process. */
    private void loadCounters(UUID id) {
        // The store calls this under the write lock of the run, before the manifest is visible. So no push can add
        // its counters between the counting and the update.
        store.ensureLoaded(id, counts -> {
            repository.setCounters(id, counts.files(), counts.results(), counts.bytes());
            log.info("Run {}: counters rebuilt from the segments: {} files, {} results, {} bytes", id,
                counts.files(), counts.results(), counts.bytes());
        });
    }

    ///// ABORT /////

    /**
     * Aborts the run and deletes its files. A second call returns the run again and deletes the files again, so a
     * delete that failed at the first call is tried once more.
     */
    public RunEntity abort(UUID id) {
        final RunEntity run = get(id);
        if (run.getStatus() == RunStatus.ABORTED) {
            store.deleteRun(id);
            return run;
        }
        final int changed = repository.casStatus(id, List.of(RunStatus.OPEN.name(), RunStatus.COMPLETING.name(),
            RunStatus.FAILED.name()), RunStatus.ABORTED.name(), Instant.now());
        if (changed == 0) {
            final RunEntity again = get(id);
            if (again.getStatus() == RunStatus.ABORTED) {
                store.deleteRun(id);
                return again;
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT, "the run is " + again.getStatus());
        }
        // The status is ABORTED now, so a new push is refused. This call waits for the running pushes.
        store.deleteRun(id);
        log.info("Run {} aborted", id);
        return get(id);
    }

    ///// LIMITS AND DISK /////

    /** Free space (and the total limit) must stay after a write of {@code needed} bytes. */
    void ensureDiskSpace(long needed) {
        final Path dir = properties.getDir();
        try {
            Path existing = dir.toAbsolutePath();
            while (existing != null && !Files.exists(existing)) {
                existing = existing.getParent();
            }
            if (existing != null) {
                final FileStore fileStore = Files.getFileStore(existing);
                if (fileStore.getUsableSpace() < safeAdd(properties.getMinFreeBytes(), needed)) {
                    throw new RunStorageFullException("Free space is below the limit for " + dir.toAbsolutePath());
                }
            }
        } catch (IOException e) {
            log.warn("Cannot read the free space of '{}': {}", dir.toAbsolutePath(), e.toString());
        }
        if (properties.getMaxTotalBytes() > 0) {
            final long used = repository.sumBytes(OPEN_STATUSES);
            if (safeAdd(used, needed) > properties.getMaxTotalBytes()) {
                throw new RunStorageFullException("The total limit of the run files is reached");
            }
        }
    }

    private static long safeAdd(long a, long b) {
        final long sum = a + b;
        return sum < 0 ? Long.MAX_VALUE : sum;
    }

    ///// HELPERS /////

    private String validatePath(List<String> path) {
        if (path == null || path.isEmpty()) {
            throw bad("path must not be empty");
        }
        if (path.size() > MAX_PATH_SEGMENTS) {
            throw bad("path must contain at most " + MAX_PATH_SEGMENTS + " segments");
        }
        for (String segment : path) {
            if (segment == null || segment.isBlank()) {
                throw bad("path segments must not be blank");
            }
            if (segment.equals(".") || segment.equals("..") || segment.chars().anyMatch(
                c -> c == '/' || c == '\\' || Character.isISOControl(c))) {
                throw bad("path segments must not be '.' or '..' and must not contain '/', '\\' or control characters");
            }
        }
        final String joined = String.join("/", path);
        if (joined.length() > MAX_PATH_LENGTH) {
            throw bad("path must have at most " + MAX_PATH_LENGTH + " characters");
        }
        return joined;
    }

    private static void validateBatch(String batch) {
        if (batch != null && !BATCH.matcher(batch).matches()) {
            throw bad("batch must match [A-Za-z0-9_-]{1,64}");
        }
    }

    private String executorInfoJson(RunOpenRequest request) {
        if (request.getExecutorInfo() == null) {
            return null;
        }
        final String json;
        try {
            json = objectMapper.writeValueAsString(request.getExecutorInfo());
        } catch (JacksonException e) {
            throw bad("executorInfo cannot be stored");
        }
        if (json.length() > MAX_EXECUTOR_INFO) {
            throw bad("executorInfo is too large");
        }
        return json;
    }

    private Path newTemp(List<Path> temps) {
        try {
            Files.createDirectories(properties.getTmpDir());
            final Path temp = Files.createTempFile(properties.getTmpDir(), "push-", ".tmp");
            temps.add(temp);
            return temp;
        } catch (IOException e) {
            throw ioFailure(e);
        }
    }

    /**
     * Copies the stream to the file and counts the bytes.
     *
     * @param target the file, or null to count and drop the bytes
     * @return the size, or -1 when the stream has more than {@code limit} bytes (the file is then not complete)
     */
    private long copyCounted(InputStream in, Path target, long limit) {
        final byte[] buffer = new byte[64 * 1024];
        long total = 0;
        try (var out = target == null ? OutputStream.nullOutputStream() : Files.newOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > limit) {
                    return -1;
                }
                out.write(buffer, 0, read);
            }
        } catch (IOException e) {
            throw ioFailure(e);
        }
        return total;
    }

    private static RuntimeException ioFailure(IOException e) {
        if (RunStorageFullException.isNoSpace(e)) {
            return new RunStorageFullException("No space left while a push was copied", e);
        }
        return new UncheckedIOException(e);
    }

    private static void deleteAll(List<Path> temps) {
        for (Path temp : temps) {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException e) {
                log.warn("Cannot delete the temp file '{}': {}", temp.toAbsolutePath(), e.toString());
            }
        }
    }

    private static String lastSegment(String original) {
        if (original == null) {
            return "";
        }
        final int cut = Math.max(original.lastIndexOf('/'), original.lastIndexOf('\\'));
        return cut >= 0 ? original.substring(cut + 1) : original;
    }

    private static ResponseStatusException bad(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException tooLarge(String reason) {
        return new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, reason);
    }
}
