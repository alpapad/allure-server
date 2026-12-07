package ru.iopump.qa.allure.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import ru.iopump.qa.allure.properties.RunProperties;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The live report versions on the disk: {@code <run dir>/<runId>/live/v<n>.zip}. A zip exists only when it is
 * complete (the writer moves it from {@code .tmp}). A version never changes after it exists.
 *
 * <p>Final-render rule (W09, AC 3): the store holds no lock of the run file store and no lock that the
 * completion needs. It has its own cache of open zip files ({@link ZipHandleCache}).
 *
 * <p>The store builds a path only from a {@link UUID} and an {@code int}. No request text becomes a file path.
 *
 * <p>Thread safety: the store is thread safe.
 */
@Slf4j
@Component
public final class LiveVersionStore {

    static final String LIVE_DIR = "live";
    private static final int MAX_OPEN_FILES = 16;
    private static final long MAX_OPEN_ENTRIES = 1_000_000L;
    private static final Pattern VERSION_NAME = Pattern.compile("v([0-9]{1,9})\\.zip");

    private final Path runsDir;
    private final ZipHandleCache cache = new ZipHandleCache(MAX_OPEN_FILES, MAX_OPEN_ENTRIES);
    private final List<RemovalListener> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    /**
     * Gets told when a version file is deleted. The live attachments use it to forget the map of a version. A
     * listener must not throw and must not call back into the store.
     */
    interface RemovalListener {
        /** One version of a run was deleted. */
        void versionRemoved(UUID runId, int version);

        /** All versions of a run were deleted. */
        void runRemoved(UUID runId);
    }

    void addRemovalListener(RemovalListener listener) {
        listeners.add(listener);
    }

    @Autowired
    public LiveVersionStore(RunProperties properties) {
        this.runsDir = properties.getDir();
    }

    /** The folder of the live versions of a run. */
    public Path liveDir(UUID runId) {
        return runsDir.resolve(runId.toString()).resolve(LIVE_DIR);
    }

    /** The zip file of a version. */
    public Path zipPath(UUID runId, int n) {
        return liveDir(runId).resolve("v" + n + ".zip");
    }

    /** Creates the folder of the live versions. */
    public Path ensureDir(UUID runId) throws IOException {
        return Files.createDirectories(liveDir(runId));
    }

    /** The version numbers that have a zip file, from the lowest to the highest. */
    private List<Integer> numbers(UUID runId) {
        final Path dir = liveDir(runId);
        final List<Integer> result = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> list = Files.list(dir)) {
            list.forEach(file -> {
                final Matcher matcher = VERSION_NAME.matcher(file.getFileName().toString());
                if (matcher.matches()) {
                    try {
                        result.add(Integer.parseInt(matcher.group(1)));
                    } catch (NumberFormatException e) {
                        // not a version name
                    }
                }
            });
        } catch (IOException e) {
            log.warn("Run {}: the live folder cannot be listed: {}", runId, e.toString());
        }
        Collections.sort(result);
        return result;
    }

    /** The highest number of a version file, or 0. The next version is one more, so a number is never reused. */
    public int highestNumber(UUID runId) {
        final List<Integer> numbers = numbers(runId);
        return numbers.isEmpty() ? 0 : numbers.get(numbers.size() - 1);
    }

    /**
     * The highest version that has a file and is not above {@code pointer}. A lost file gives the version before.
     */
    public OptionalInt latest(UUID runId, int pointer) {
        return numbers(runId).stream().mapToInt(Integer::intValue).filter(n -> n <= pointer).max();
    }

    /** Finds one entry of a version. Empty when the file or the entry does not exist. */
    public Optional<ZipEntryResource> openEntry(UUID runId, int n, String entryName) {
        return ZipEntries.open(cache, zipPath(runId, n), entryName, "Live zip of run '" + runId + "'");
    }

    /** Deletes all version files except the newest {@code keep}. The open handles are closed first. */
    public void deleteOlder(UUID runId, int keep) {
        deleteOlder(runId, keep, null);
    }

    /**
     * Deletes each version file that is not among the newest {@code keep} and, when {@code notAfter} is not null,
     * was last changed before {@code notAfter}. The open handles are closed first. A younger version stays, so a
     * viewer on an older version keeps its report for a while.
     */
    public void deleteOlder(UUID runId, int keep, Instant notAfter) {
        final List<Integer> numbers = numbers(runId);
        for (int i = 0; i < numbers.size() - Math.max(keep, 1); i++) {
            final int number = numbers.get(i);
            final Path zip = zipPath(runId, number);
            if (notAfter != null && !isOlder(zip, notAfter)) {
                continue;
            }
            cache.invalidate(zip);
            deleteQuietly(zip);
            listeners.forEach(l -> l.versionRemoved(runId, number));
        }
    }

    /** Deletes one version file. An empty live folder is removed too. */
    public void delete(UUID runId, int n) {
        final Path zip = zipPath(runId, n);
        cache.invalidate(zip);
        deleteQuietly(zip);
        listeners.forEach(l -> l.versionRemoved(runId, n));
        removeDirIfEmpty(runId);
    }

    /**
     * Deletes each version file and each {@code *.tmp} file of a run, and the live folder. The open handles are
     * closed first. It is best effort: a failure is logged and ignored. A file that a running render writes
     * later is deleted by that render.
     */
    public void deleteAll(UUID runId) {
        try {
            for (int n : numbers(runId)) {
                cache.invalidate(zipPath(runId, n));
                deleteQuietly(zipPath(runId, n));
            }
            sweepTmp(runId);
            removeDirIfEmpty(runId);
        } catch (RuntimeException e) {
            log.warn("Run {}: the live versions cannot be deleted: {}", runId, e.toString());
        } finally {
            listeners.forEach(l -> l.runRemoved(runId));
        }
    }

    private void removeDirIfEmpty(UUID runId) {
        try {
            Files.deleteIfExists(liveDir(runId));
        } catch (DirectoryNotEmptyException e) {
            // A version or a tmp file is there: the folder stays.
        } catch (IOException e) {
            log.warn("Run {}: the live folder cannot be deleted: {}", runId, e.toString());
        }
    }

    /**
     * Deletes each {@code *.tmp} file of the live folder. Call it only while no render of the run runs: a render
     * that runs writes such a file.
     */
    public void sweepTmp(UUID runId) {
        sweepTmp(runId, null);
    }

    /**
     * Deletes each {@code *.tmp} file of the live folder that did not change since {@code limit}. A render that
     * runs writes its file all the time, so the file is newer than the limit and stays.
     */
    public void sweepTmp(UUID runId, Instant limit) {
        final Path dir = liveDir(runId);
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(file -> file.getFileName().toString().endsWith(".tmp"))
                .filter(file -> limit == null || isOlder(file, limit))
                .forEach(this::deleteQuietly);
        } catch (IOException e) {
            log.warn("Run {}: the live folder cannot be swept: {}", runId, e.toString());
        }
    }

    private static boolean isOlder(Path file, Instant limit) {
        try {
            return Files.getLastModifiedTime(file).toInstant().isBefore(limit);
        } catch (IOException e) {
            return false;
        }
    }

    private void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("The live file '{}' cannot be deleted: {}", file.getFileName(), e.toString());
        }
    }
}
