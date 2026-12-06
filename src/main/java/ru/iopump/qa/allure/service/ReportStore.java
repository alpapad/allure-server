package ru.iopump.qa.allure.service;

import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ReportOutput;
import io.qameta.allure.output.ZipReportOutput;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.properties.AllureProperties;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

/**
 * The one place that knows the report files on disk. A report is one zip file {@code <uuid>.zip} in the
 * reports folder. The store also knows the temporary names: {@code <uuid>.zip.tmp} (a zip that is written),
 * and the folders {@code <uuid>} and {@code <uuid>_tmp} (the unpacked upload).
 *
 * <p>Thread safety: the store is thread safe. Open zip files are shared through a bounded cache
 * ({@link ZipHandleCache}). The store never builds a file path from request text: only a {@link UUID} and an
 * entry name that is used as an exact key in the zip come in.
 */
@Slf4j
@Component
public final class ReportStore {

    private static final int MAX_OPEN_FILES = 64;
    private static final long MAX_OPEN_ENTRIES = 1_000_000L;
    private static final Duration STALE_AFTER = Duration.ofDays(1);

    private static final Pattern STALE_NAME = Pattern.compile(
        "(" + PathUtil.UUID_PATTERN + ")(\\.zip\\.tmp|_tmp)?", Pattern.CASE_INSENSITIVE);

    private final Path reportsDir;
    private final ZipHandleCache cache;

    @Autowired
    public ReportStore(AllureProperties cfg) {
        this(cfg.reports().dirPath(), MAX_OPEN_FILES, MAX_OPEN_ENTRIES);
    }

    ReportStore(Path reportsDir, int maxFiles, long maxEntries) {
        this.reportsDir = reportsDir;
        this.cache = new ZipHandleCache(maxFiles, maxEntries);
    }

    /** The zip file of a report. */
    public Path zipPath(UUID uuid) {
        return reportsDir.resolve(uuid + ".zip");
    }

    /** True when the zip file of the report exists. */
    public boolean exists(UUID uuid) {
        return Files.isRegularFile(zipPath(uuid));
    }

    /** The size of the zip file in KB. */
    public long sizeKB(UUID uuid) {
        return ReportEntity.sizeKB(zipPath(uuid));
    }

    /**
     * Finds one entry of a report.
     *
     * @param entryName the exact name of the entry, tested by the caller
     * @return the entry, or empty when the zip file, or the entry, does not exist or the zip file is corrupt
     */
    public Optional<ZipEntryResource> openEntry(UUID uuid, String entryName) {
        final Path zip = zipPath(uuid);
        try (ZipHandleCache.Lease lease = cache.acquire(zip)) {
            final ZipEntry entry = lease.zip().getEntry(entryName);
            if (entry == null || entry.isDirectory()) {
                return Optional.empty();
            }
            return Optional.of(new ZipEntryResource(cache, zip, entryName, entry.getSize(), entry.getCrc(),
                lease.lastModifiedMillis()));
        } catch (NoSuchFileException e) {
            return Optional.empty();
        } catch (IOException e) {
            log.warn("Report zip of '{}' cannot be read: {}", uuid, e.toString());
            log.debug("Report zip read failure", e);
            return Optional.empty();
        }
    }

    /**
     * Packs a folder into the zip file of a report. The zip file is written under a tmp name and moved when it is
     * complete, so no incomplete zip is ever visible. On failure no tmp file stays.
     *
     * @return the zip file
     * @throws IOException when the folder cannot be read or the zip cannot be written
     */
    public Path pack(Path folder, UUID uuid) throws IOException {
        final Path zip = zipPath(uuid);
        final List<Path> files;
        try (Stream<Path> walk = Files.walk(folder)) {
            files = walk
                .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                .sorted()
                .toList();
        }
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.KEEP_FIRST)) {
            for (Path file : files) {
                out.put(entryName(folder, file), file);
            }
            out.commit();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
        return zip;
    }

    private static String entryName(Path folder, Path file) {
        final List<String> parts = new ArrayList<>();
        folder.relativize(file).forEach(part -> parts.add(part.toString()));
        return String.join("/", parts);
    }

    /**
     * Deletes the zip file, a tmp file and the folders of a report. It is no error when a file does not exist.
     * An open handle of the zip file is closed first (or when its last stream ends).
     *
     * @throws IOException when a file cannot be deleted
     */
    public void delete(UUID uuid) throws IOException {
        final Path zip = zipPath(uuid);
        cache.invalidate(zip);
        Files.deleteIfExists(zip);
        Files.deleteIfExists(tmpPath(uuid));
        FileUtils.deleteDirectory(reportsDir.resolve(uuid.toString()).toFile());
        FileUtils.deleteDirectory(reportsDir.resolve(uuid + "_tmp").toFile());
    }

    /**
     * Like {@link #delete}, but it throws no exception.
     *
     * @return true when no file of the report is left
     */
    public boolean deleteQuietly(UUID uuid) {
        try {
            delete(uuid);
        } catch (IOException | RuntimeException e) {
            log.debug("Report files of '{}' cannot be deleted", uuid, e);
        }
        return Files.notExists(zipPath(uuid))
            && Files.notExists(tmpPath(uuid))
            && Files.notExists(reportsDir.resolve(uuid.toString()))
            && Files.notExists(reportsDir.resolve(uuid + "_tmp"));
    }

    /**
     * Deletes the reports folder with all its files.
     *
     * @throws IOException when a file cannot be deleted
     */
    public void deleteAll() throws IOException {
        cache.closeAll();
        FileUtils.deleteDirectory(reportsDir.toFile());
    }

    private Path tmpPath(UUID uuid) {
        return reportsDir.resolve(uuid + ".zip.tmp");
    }

    /**
     * Deletes the leftovers of a failed write or upload: {@code <uuid>.zip.tmp}, {@code <uuid>} and
     * {@code <uuid>_tmp}. A candidate is deleted only when it is older than one day, when no {@code <uuid>.zip}
     * exists, and when it is not a symbolic link. No other name is touched. Each deletion is logged with the
     * full path.
     *
     * @param dryRun when true, nothing is deleted
     * @return the paths that were deleted (or would be deleted in a dry run)
     */
    public List<Path> sweepStale(boolean dryRun) {
        final List<Path> result = new ArrayList<>();
        if (!Files.isDirectory(reportsDir)) {
            return result;
        }
        final Instant limit = Instant.now().minus(STALE_AFTER);
        final List<Path> candidates;
        try (Stream<Path> list = Files.list(reportsDir)) {
            candidates = list.toList();
        } catch (IOException e) {
            log.warn("Sweep of the reports folder failed: {}", e.toString());
            return result;
        }
        for (Path candidate : candidates) {
            try {
                if (sweepOne(candidate, limit, dryRun)) {
                    result.add(candidate);
                }
            } catch (IOException | RuntimeException e) {
                log.warn("Sweep cannot delete '{}': {}", candidate, e.toString());
            }
        }
        return result;
    }

    private boolean sweepOne(Path candidate, Instant limit, boolean dryRun) throws IOException {
        final Matcher matcher = STALE_NAME.matcher(candidate.getFileName().toString());
        if (!matcher.matches()) {
            return false;
        }
        final String suffix = matcher.group(2);
        final BasicFileAttributes attrs = Files.readAttributes(candidate, BasicFileAttributes.class,
            LinkOption.NOFOLLOW_LINKS);
        if (attrs.isSymbolicLink() || attrs.lastModifiedTime().toInstant().isAfter(limit)) {
            return false;
        }
        final boolean tmpFile = ".zip.tmp".equals(suffix);
        if (tmpFile ? !attrs.isRegularFile() : !attrs.isDirectory()) {
            return false;
        }
        final UUID uuid = UUID.fromString(matcher.group(1).toLowerCase(Locale.ROOT));
        if (Files.exists(zipPath(uuid))) {
            return false;
        }
        if (tmpFile) {
            log.info("{}Stale tmp file '{}'", dryRun ? "Dry run: would delete " : "Delete ", candidate);
        } else {
            log.warn("{}Stale report folder '{}'", dryRun ? "Dry run: would delete " : "Delete ", candidate);
        }
        if (!dryRun) {
            if (tmpFile) {
                Files.deleteIfExists(candidate);
            } else {
                FileUtils.deleteDirectory(candidate.toFile());
            }
        }
        return true;
    }

    /** Sweeps stale files once at start. A failure is logged and does not stop the start. */
    @EventListener(ApplicationReadyEvent.class)
    void sweepOnStartup() {
        try {
            final List<Path> deleted = sweepStale(false);
            if (!deleted.isEmpty()) {
                log.info("Start-up sweep removed {} stale report file(s)", deleted.size());
            }
        } catch (RuntimeException e) {
            log.warn("Start-up sweep of the reports folder failed: {}", e.toString());
        }
    }
}
