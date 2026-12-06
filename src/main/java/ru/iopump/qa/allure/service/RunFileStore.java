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
        ensureLoaded(runId, result::set);
        return Optional.ofNullable(result.get());
    }

    /**
     * Loads the manifest of the run when this process did not load it before. The loading and the callback run
     * under the write lock of the run, before the manifest is visible. So no push can add counters between the
     * counting and the {@code onLoaded} call.
     *
     * @param onLoaded called once with the counted counters when the run has segments
     */
    void ensureLoaded(UUID runId, java.util.function.Consumer<RunCounts> onLoaded);

    /**
     * Writes one segment with the entries. The names must be unique and valid.
     *
     * @param recheck called under the read lock. It throws when the run does not take files any more.
     * @throws RunLimitException        when the run has too many segments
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

    /** Deletes the stale temporary files. Call it when nothing writes. */
    void sweepStale();
}
