package ru.iopump.qa.allure.service;

import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import ru.iopump.qa.allure.properties.RunProperties;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Stores the files of a run as zip segments: {@code <dir>/<runId>/segments/<seq>-<batch>.zip}. Each push is one
 * segment. It is written with {@link ZipReportOutput} (tmp file, fsync, atomic move). An in-memory manifest maps
 * a name to the entry of the segment that has it. The entry with the highest {@code seq} wins (last write wins).
 * <p>
 * Locks: a push holds the read lock of its run from {@link #stage} until its handle is closed. {@link #deleteRun}
 * takes the write lock. So pushes of one run run in parallel, and an abort waits for them.
 * <p>
 * The counters of a push are known before the database update, from the manifest. Two parallel pushes of the
 * same new name can both count it as new. So a counter can be too high by the number of such races. The counters
 * are limits, not accounts. {@link #ensureLoaded} counts them exactly from the segments after a restart.
 * <p>
 * There is no compaction: the segments of a run only grow. {@code allure.run.max-segments} bounds them.
 * W08 adds the compaction. A single server instance is assumed: the locks and the manifests are in memory.
 */
@Slf4j
@Service
public class ZipSegmentRunFileStore implements RunFileStore {

    private static final Pattern SEGMENT_NAME = Pattern.compile("(\\d+)-.*\\.zip");
    private static final String SEGMENTS = "segments";

    private final RunProperties properties;
    private final Map<UUID, Manifest> manifests = new ConcurrentHashMap<>();
    private final Map<UUID, ReentrantReadWriteLock> locks = new ConcurrentHashMap<>();

    public ZipSegmentRunFileStore(RunProperties properties) {
        this.properties = properties;
    }

    /** One name in the manifest. */
    private record Entry(int seq, long size, long crc, Path segment) {
    }

    /** The manifest of one run. Access to {@code entries} is synchronized on the manifest. */
    private static final class Manifest {
        private final Map<String, Entry> entries = new HashMap<>();
        private final AtomicInteger seq = new AtomicInteger();
        private final AtomicInteger segments = new AtomicInteger();
    }

    private final class StagedSegment implements Staged {
        private final UUID runId;
        private final int seq;
        private final Path segment;
        private final Map<String, Entry> written;
        private final long bytes;
        private final int newNames;
        private final int newResults;
        private final int replaced;
        private final ReentrantReadWriteLock.ReadLock lock;
        private final AtomicBoolean released = new AtomicBoolean();

        private StagedSegment(UUID runId, int seq, Path segment, Map<String, Entry> written, long bytes,
                              int newNames, int newResults, int replaced, ReentrantReadWriteLock.ReadLock lock) {
            this.runId = runId;
            this.seq = seq;
            this.segment = segment;
            this.written = written;
            this.bytes = bytes;
            this.newNames = newNames;
            this.newResults = newResults;
            this.replaced = replaced;
            this.lock = lock;
        }

        @Override
        public int newNames() {
            return newNames;
        }

        @Override
        public int newResults() {
            return newResults;
        }

        @Override
        public int replaced() {
            return replaced;
        }

        @Override
        public long bytes() {
            return bytes;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                lock.unlock();
            }
        }
    }

    @PostConstruct
    void init() {
        try {
            Files.createDirectories(properties.getDir());
            Files.createDirectories(properties.getTmpDir());
        } catch (IOException e) {
            log.warn("Cannot create the run folders '{}' and '{}': {}", properties.getDir().toAbsolutePath(),
                properties.getTmpDir().toAbsolutePath(), e.toString());
        }
        sweepStale();
    }

    @Override
    public void ensureLoaded(UUID runId, Consumer<RunCounts> onLoaded) {
        if (manifests.containsKey(runId)) {
            return;
        }
        final ReentrantReadWriteLock lock = lockOf(runId);
        lock.writeLock().lock();
        try {
            if (manifests.containsKey(runId)) {
                return;
            }
            final Manifest manifest = loadManifest(runId);
            final RunCounts counted = counts(manifest, runId);
            if (counted.segments() > 0) {
                onLoaded.accept(counted);
            }
            // The manifest becomes visible only after the counters are set.
            manifests.put(runId, manifest);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** True when this process holds the manifest of the run in memory. Used by tests. */
    boolean hasManifest(UUID runId) {
        return manifests.containsKey(runId);
    }

    @Override
    public Staged stage(UUID runId, String batch, List<NamedSource> entries, Runnable recheck) {
        final ReentrantReadWriteLock.ReadLock lock = lockOf(runId).readLock();
        lock.lock();
        boolean staged = false;
        try {
            recheck.run();
            final Manifest manifest = manifest(runId);
            if (manifest.segments.incrementAndGet() > properties.getMaxSegments()) {
                manifest.segments.decrementAndGet();
                throw new RunLimitException("too many pushes for this run; send more files in each call");
            }
            final int seq = manifest.seq.incrementAndGet();
            final Path segment = segmentDir(runId).resolve(String.format("%06d-%s.zip", seq,
                batch == null ? "-" : batch));
            final Map<String, Entry> written;
            final long bytes;
            try {
                writeSegment(segment, entries);
                written = readSegment(segment, seq);
                bytes = Files.size(segment);
            } catch (IOException | RuntimeException e) {
                manifest.segments.decrementAndGet();
                deleteQuietly(segment);
                deleteQuietly(segment.resolveSibling(segment.getFileName() + ".tmp"));
                if (RunStorageFullException.isNoSpace(e)) {
                    throw new RunStorageFullException("No space left while writing " + segment.toAbsolutePath(), e);
                }
                if (e instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new UncheckedIOException((IOException) e);
            }
            int newNames = 0;
            int newResults = 0;
            int replaced = 0;
            synchronized (manifest) {
                for (String name : written.keySet()) {
                    if (manifest.entries.containsKey(name)) {
                        replaced++;
                    } else {
                        newNames++;
                        if (RunFileNames.isResult(name)) {
                            newResults++;
                        }
                    }
                }
            }
            staged = true;
            return new StagedSegment(runId, seq, segment, written, bytes, newNames, newResults, replaced, lock);
        } finally {
            if (!staged) {
                lock.unlock();
            }
        }
    }

    @Override
    public void commit(Staged staged) {
        final StagedSegment segment = (StagedSegment) staged;
        final Manifest manifest = manifest(segment.runId);
        synchronized (manifest) {
            for (Map.Entry<String, Entry> entry : segment.written.entrySet()) {
                final Entry present = manifest.entries.get(entry.getKey());
                if (present == null || present.seq() < segment.seq) {
                    manifest.entries.put(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    @Override
    public void discard(Staged staged) {
        final StagedSegment segment = (StagedSegment) staged;
        deleteQuietly(segment.segment);
        final Manifest manifest = manifests.get(segment.runId);
        if (manifest != null) {
            manifest.segments.decrementAndGet();
        }
    }

    @Override
    public Optional<StoredFile> find(UUID runId, String name) {
        final Manifest manifest = manifest(runId);
        synchronized (manifest) {
            return Optional.ofNullable(manifest.entries.get(name))
                .map(e -> new StoredFile(name, e.size(), e.crc(), e.seq(), e.segment()));
        }
    }

    @Override
    public Set<String> names(UUID runId) {
        final Manifest manifest = manifest(runId);
        synchronized (manifest) {
            return Set.copyOf(manifest.entries.keySet());
        }
    }

    @Override
    public int segmentCount(UUID runId) {
        return manifest(runId).segments.get();
    }

    @Override
    public void deleteRun(UUID runId) {
        final ReentrantReadWriteLock lock = lockOf(runId);
        lock.writeLock().lock();
        try {
            manifests.remove(runId);
            final Path runDir = properties.getDir().resolve(runId.toString());
            deleteTree(runDir);
        } finally {
            lock.writeLock().unlock();
            locks.remove(runId, lock);
        }
    }

    @Override
    public void sweepStale() {
        final Path dir = properties.getDir();
        if (Files.isDirectory(dir)) {
            try {
                Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (file.getFileName().toString().endsWith(".zip.tmp")) {
                            deleteLogged(file);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                log.warn("Sweep of the runs folder '{}' failed: {}", dir.toAbsolutePath(), e.toString());
            }
        }
        final Path tmp = properties.getTmpDir();
        if (Files.isDirectory(tmp)) {
            final List<Path> children;
            try (Stream<Path> list = Files.list(tmp)) {
                children = list.toList();
            } catch (IOException e) {
                log.warn("Sweep of the tmp folder '{}' failed: {}", tmp.toAbsolutePath(), e.toString());
                return;
            }
            for (Path child : children) {
                deleteTree(child);
                log.info("Sweep deleted '{}'", child.toAbsolutePath());
            }
        }
    }

    /** Opens one entry of a segment. Closing the stream closes the zip file. */
    static InputStream openEntry(Path segment, String name) throws IOException {
        final ZipFile zip = new ZipFile(segment.toFile());
        try {
            final ZipEntry entry = zip.getEntry(name);
            if (entry == null) {
                throw new IOException("Entry '" + name + "' is not in " + segment.getFileName());
            }
            return new FilterInputStream(zip.getInputStream(entry)) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        zip.close();
                    }
                }
            };
        } catch (IOException | RuntimeException e) {
            zip.close();
            throw e;
        }
    }

    ///// PRIVATE /////

    private ReentrantReadWriteLock lockOf(UUID runId) {
        return locks.computeIfAbsent(runId, id -> new ReentrantReadWriteLock());
    }

    private Path segmentDir(UUID runId) {
        return properties.getDir().resolve(runId.toString()).resolve(SEGMENTS);
    }

    private Manifest manifest(UUID runId) {
        return manifests.computeIfAbsent(runId, this::loadManifest);
    }

    private static void writeSegment(Path segment, List<NamedSource> entries) {
        final ZipReportOutput output = new ZipReportOutput(segment, DuplicatePolicy.THROW);
        try {
            for (NamedSource entry : entries) {
                output.put(entry.name(), entry.file());
            }
            output.commit();
        } catch (RuntimeException e) {
            output.abort();
            throw e;
        }
    }

    /** Reads the central directory of a segment. A STORED or DEFLATED entry has its size and CRC there. */
    private static Map<String, Entry> readSegment(Path segment, int seq) throws IOException {
        final Map<String, Entry> result = new LinkedHashMap<>();
        try (ZipFile zip = new ZipFile(segment.toFile())) {
            final Enumeration<? extends ZipEntry> all = zip.entries();
            while (all.hasMoreElements()) {
                final ZipEntry entry = all.nextElement();
                if (!entry.isDirectory()) {
                    result.put(entry.getName(), new Entry(seq, entry.getSize(), entry.getCrc(), segment));
                }
            }
        }
        return result;
    }

    /** Builds the manifest from the segments on the disk, in the order of their numbers. */
    private Manifest loadManifest(UUID runId) {
        final Manifest manifest = new Manifest();
        final Path dir = segmentDir(runId);
        if (!Files.isDirectory(dir)) {
            return manifest;
        }
        final List<Path> segments = new ArrayList<>();
        try (Stream<Path> list = Files.list(dir)) {
            list.filter(p -> SEGMENT_NAME.matcher(p.getFileName().toString()).matches()).forEach(segments::add);
        } catch (IOException e) {
            log.warn("Cannot list the segments '{}': {}", dir.toAbsolutePath(), e.toString());
            return manifest;
        }
        segments.sort((a, b) -> Integer.compare(seqOf(a), seqOf(b)));
        for (Path segment : segments) {
            final int seq = seqOf(segment);
            manifest.segments.incrementAndGet();
            manifest.seq.accumulateAndGet(seq, Math::max);
            try {
                for (Map.Entry<String, Entry> entry : readSegment(segment, seq).entrySet()) {
                    final Entry present = manifest.entries.get(entry.getKey());
                    if (present == null || present.seq() < seq) {
                        manifest.entries.put(entry.getKey(), entry.getValue());
                    }
                }
            } catch (IOException | RuntimeException e) {
                log.warn("Segment '{}' cannot be read and is skipped: {}", segment.toAbsolutePath(), e.toString());
            }
        }
        return manifest;
    }

    private RunCounts counts(Manifest manifest, UUID runId) {
        long bytes = 0;
        final Path dir = segmentDir(runId);
        if (Files.isDirectory(dir)) {
            try (Stream<Path> list = Files.list(dir)) {
                for (Path p : list.filter(x -> SEGMENT_NAME.matcher(x.getFileName().toString()).matches()).toList()) {
                    bytes += Files.size(p);
                }
            } catch (IOException e) {
                log.warn("Cannot count the bytes of '{}': {}", dir.toAbsolutePath(), e.toString());
            }
        }
        synchronized (manifest) {
            final long results = manifest.entries.keySet().stream().filter(RunFileNames::isResult).count();
            return new RunCounts(manifest.entries.size(), results, bytes, manifest.segments.get());
        }
    }

    private static int seqOf(Path segment) {
        final Matcher matcher = SEGMENT_NAME.matcher(segment.getFileName().toString());
        if (!matcher.matches()) {
            return 0;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    private void deleteLogged(Path file) {
        try {
            Files.deleteIfExists(file);
            log.info("Sweep deleted '{}'", file.toAbsolutePath());
        } catch (IOException e) {
            log.warn("Sweep cannot delete '{}': {}", file.toAbsolutePath(), e.toString());
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            log.warn("Cannot delete '{}': {}", file.toAbsolutePath(), e.toString());
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("Cannot delete the folder '{}': {}; a new abort of the run deletes it again",
                root.toAbsolutePath(), e.toString());
        }
    }
}
