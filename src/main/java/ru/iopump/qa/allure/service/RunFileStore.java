package ru.iopump.qa.allure.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The files of the runs. One push is one segment. The order of a push is: {@link #stage} (the segment is
 * written, the manifest does not change) -> the counter update in the database -> {@link #commit} (the manifest
 * changes) or {@link #discard} (the segment is deleted). The staged handle keeps the read lock of the run until
 * it is closed, so an abort (the write lock) waits for the running pushes.
 */
public interface RunFileStore {

    /** One file to store: its name, a temporary file with the content, and the size. */
    record NamedSource(String name, Path file, long size) {
    }

    /** The result of {@link #materialize}: the commit counter of the snapshot, and the size of the extracted files. */
    record Materialized(long commitCount, int files, long bytes) {
    }

    /** Counters that are counted from the segments of a run on the disk. */
    record RunCounts(long files, long results, long bytes, int segments) {
    }

    /** A file of a run. */
    record StoredFile(String name, long size, long crc, int seq, Path segment) {

        /** Opens the content. Close the stream to release the zip file. */
        public InputStream open() throws IOException {
            return ZipSegmentRunFileStore.openEntry(segment, name);
        }
    }

    /** A written segment that is not yet in the manifest. Close it after commit or discard. */
    interface Staged extends AutoCloseable {
        /** Names that the manifest did not have when the segment was staged. */
        int newNames();

        /** New names that end in {@code -result.json}. */
        int newResults();

        /** Names that the manifest had already. */
        int replaced();

        /** Size of the segment file. */
        long bytes();

        /** Releases the read lock of the run. A second call does nothing. */
        @Override
        void close();
    }

    /**
     * Loads the manifest of the run from the segments when this process did not load it before.
     *
     * @return the counted counters when the manifest was loaded now and the run has segments, else empty
     */
    default Optional<RunCounts> ensureLoaded(UUID runId) {
        final java.util.concurrent.atomic.AtomicReference<RunCounts> result =
            new java.util.concurrent.atomic.AtomicReference<>();
        ensureLoaded(runId, counts -> {
            if (counts.segments() > 0) {
                result.set(counts);
            }
        });
        return Optional.ofNullable(result.get());
    }

    /**
     * Loads the manifest of the run when this process did not load it before. The loading and the callback run
     * under the write lock of the run, before the manifest is visible. So no push can add counters between the
     * counting and the {@code onLoaded} call.
     *
     * @param onLoaded called once with the counted counters (also when the run has no segment, so that the counters
     *                 of a run with deleted files become 0)
     */
    void ensureLoaded(UUID runId, java.util.function.Consumer<RunCounts> onLoaded);

    /**
     * Writes one segment with the entries. The names must be unique and valid.
     *
     * @param recheck called under the read lock. It throws when the run does not take files any more.
     * @throws RunStorageFullException  when the disk is full
     */
    Staged stage(UUID runId, String batch, List<NamedSource> entries, Runnable recheck);

    /** Puts the entries of a staged segment into the manifest. A higher segment number wins. */
    void commit(Staged staged);

    /** Deletes a staged segment. */
    void discard(Staged staged);

    /** Finds a file by name. The newest segment wins. */
    Optional<StoredFile> find(UUID runId, String name);

    /** All names of the run. */
    Set<String> names(UUID runId);

    /** Number of segments of the run. */
    int segmentCount(UUID runId);

    /** Deletes all files of the run and forgets its manifest. It waits for the running pushes. It can run again. */
    void deleteRun(UUID runId);

    /**
     * Deletes all files of the run like {@link #deleteRun}, but only when {@code condition} is true. The condition
     * runs under the write lock of the run, so no push runs at the same time. Use it with a fresh read of the
     * database.
     *
     * @return true when the files were deleted
     */
    boolean deleteRunIf(UUID runId, java.util.function.BooleanSupplier condition);

    /**
     * Writes one base segment {@code base-<seq>.zip} with the newest entry of each name, points the manifest to it
     * and deletes the older segments. It takes the write lock of the run, so it waits for the running pushes and
     * the pushes wait for it. Call it only when the caller does not hold the read lock of the run. A failure is
     * logged and deletes nothing. It does nothing when the run has at most one segment file.
     */
    void compact(UUID runId);

    /**
     * Extracts the newest entry of each name into {@code targetDir}. It takes the read lock, so a compaction waits
     * and pushes go on. The manifest is read once, so the result is one snapshot.
     */
    Materialized materialize(UUID runId, Path targetDir);

    /**
     * Same as {@link #materialize(UUID, Path)}, but only the files for which {@code realCopy} is true get their
     * content. Every other file is a placeholder: a file of the same size whose first 1024 bytes are the first
     * bytes of the content. {@link Materialized#bytes()} counts the bytes of the real copies only.
     */
    Materialized materialize(UUID runId, Path targetDir, java.util.function.Predicate<StoredFile> realCopy);

    /**
     * Number of commits since the manifest was loaded; 0 when it is not loaded. The call waits for the running
     * pushes (it takes the write lock for a moment), so a push that has passed its counter update is counted.
     */
    long commitCount(UUID runId);

    /** Drops the manifest from the memory. The files stay. A later call loads the manifest again. */
    void unload(UUID runId);

    /** The ids of the run folders on the disk (folders whose name is a UUID). */
    Set<UUID> runIds();

    /** Deletes the stale temporary files. Call it when nothing writes. */
    void sweepStale();
}
