package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.service.RunFileStore.NamedSource;
import ru.iopump.qa.allure.service.RunFileStore.RunCounts;
import ru.iopump.qa.allure.service.RunFileStore.Staged;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipSegmentRunFileStoreTest {

    private static final Runnable ACCEPT = () -> {
    };

    @TempDir
    Path root;

    private RunProperties properties;
    private ZipSegmentRunFileStore store;
    private final UUID run = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        properties = new RunProperties();
        properties.setDir(root.resolve("runs"));
        properties.setTmpDir(root.resolve("tmp"));
        store = new ZipSegmentRunFileStore(properties);
        store.init();
    }

    private NamedSource source(String name, String content) throws IOException {
        final Path file = Files.createTempFile(root, "src-", ".tmp");
        Files.writeString(file, content);
        return new NamedSource(name, file, Files.size(file));
    }

    private String read(UUID id, String name) throws IOException {
        final var stored = store.find(id, name).orElseThrow();
        try (var in = stored.open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void push(String batch, NamedSource... entries) {
        try (Staged staged = store.stage(run, batch, List.of(entries), ACCEPT)) {
            store.commit(staged);
        }
    }

    @Test
    @DisplayName("should store a segment, find the file and count new names and results")
    void stageCommit() throws IOException {
        try (Staged staged = store.stage(run, "b1",
            List.of(source("a-result.json", "{}"), source("a.txt", "hello")), ACCEPT)) {
            assertThat(staged.newNames()).isEqualTo(2);
            assertThat(staged.newResults()).isEqualTo(1);
            assertThat(staged.replaced()).isZero();
            assertThat(store.names(run)).isEmpty();
            store.commit(staged);
        }

        assertThat(store.names(run)).containsExactlyInAnyOrder("a-result.json", "a.txt");
        assertThat(read(run, "a.txt")).isEqualTo("hello");
        assertThat(store.segmentCount(run)).isEqualTo(1);
        assertThat(root.resolve("runs").resolve(run.toString()).resolve("segments").resolve("000001-b1.zip"))
            .isRegularFile();
    }

    @Test
    @DisplayName("should use - as the batch part of the segment name when there is no batch")
    void noBatch() throws IOException {
        push(null, source("a.txt", "x"));

        assertThat(root.resolve("runs").resolve(run.toString()).resolve("segments").resolve("000001--.zip"))
            .isRegularFile();
    }

    @Test
    @DisplayName("should keep the file of the highest seq: the last write wins")
    void lastWriteWins() throws IOException {
        push("a", source("a.txt", "first"));
        try (Staged staged = store.stage(run, "b", List.of(source("a.txt", "second")), ACCEPT)) {
            assertThat(staged.replaced()).isEqualTo(1);
            assertThat(staged.newNames()).isZero();
            store.commit(staged);
        }

        assertThat(read(run, "a.txt")).isEqualTo("second");
        assertThat(store.find(run, "a.txt").orElseThrow().seq()).isEqualTo(2);
    }

    @Test
    @DisplayName("should keep the higher seq also when the commits happen in reverse order")
    void reverseCommitOrder() throws IOException {
        final Staged low = store.stage(run, "l", List.of(source("a.txt", "low")), ACCEPT);
        final Staged high = store.stage(run, "h", List.of(source("a.txt", "high")), ACCEPT);
        try {
            store.commit(high);
            store.commit(low);
        } finally {
            low.close();
            high.close();
        }

        assertThat(read(run, "a.txt")).isEqualTo("high");
    }

    @Test
    @DisplayName("should call the load callback before the manifest is visible and hold the write lock then")
    void loadCallbackBeforeManifestVisible() throws IOException {
        push("a", source("a.txt", "one"));
        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        final boolean[] visibleInCallback = {true};

        other.ensureLoaded(run, counts -> visibleInCallback[0] = other.hasManifest(run));

        assertThat(visibleInCallback[0]).as("manifest hidden while the counters are set").isFalse();
        assertThat(other.hasManifest(run)).isTrue();
    }

    @Test
    @DisplayName("should delete the files of a run again when deleteRun runs a second time")
    void deleteRunIdempotent() throws IOException {
        push("a", source("a.txt", "one"));
        store.deleteRun(run);
        Files.createDirectories(root.resolve("runs").resolve(run.toString()).resolve("segments"));
        Files.writeString(root.resolve("runs").resolve(run.toString()).resolve("segments").resolve("x.zip"), "x");

        store.deleteRun(run);

        assertThat(root.resolve("runs").resolve(run.toString())).doesNotExist();
    }

    @Test
    @DisplayName("should delete the files with deleteRunIf only when the condition is true under the lock")
    void deleteRunIf() throws IOException {
        push("a", source("a.txt", "one"));

        assertThat(store.deleteRunIf(run, () -> false)).isFalse();
        assertThat(root.resolve("runs").resolve(run.toString())).exists();
        assertThat(store.deleteRunIf(run, () -> true)).isTrue();
        assertThat(root.resolve("runs").resolve(run.toString())).doesNotExist();
    }

    @Test
    @DisplayName("should rebuild the same manifest from the segments after a restart, with exact counts")
    void reload() throws IOException {
        push("a", source("a.txt", "one"), source("x-result.json", "{}"));
        push("b", source("a.txt", "two"), source("c.txt", "three"));
        final var before = store.find(run, "a.txt").orElseThrow();

        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        final Optional<RunCounts> counts = other.ensureLoaded(run);

        assertThat(other.names(run)).containsExactlyInAnyOrder("a.txt", "x-result.json", "c.txt");
        final var after = other.find(run, "a.txt").orElseThrow();
        assertThat(after.seq()).isEqualTo(before.seq());
        assertThat(after.size()).isEqualTo(before.size());
        assertThat(after.crc()).isEqualTo(before.crc());
        assertThat(counts).isPresent();
        assertThat(counts.get().files()).isEqualTo(3);
        assertThat(counts.get().results()).isEqualTo(1);
        assertThat(counts.get().segments()).isEqualTo(2);
        assertThat(counts.get().bytes()).isPositive();
        assertThat(other.ensureLoaded(run)).as("loaded only once").isEmpty();
        // the next push after the restart gets a higher seq
        try (Staged staged = other.stage(run, "c", List.of(source("a.txt", "three")), ACCEPT)) {
            other.commit(staged);
        }
        assertThat(other.find(run, "a.txt").orElseThrow().seq()).isEqualTo(3);
    }

    @Test
    @DisplayName("should not read a .zip.tmp file and should skip a corrupt segment")
    void tmpAndCorrupt() throws IOException {
        push("a", source("a.txt", "one"));
        final Path segments = root.resolve("runs").resolve(run.toString()).resolve("segments");
        Files.writeString(segments.resolve("000002-x.zip.tmp"), "half written");
        Files.writeString(segments.resolve("000003-bad.zip"), "this is not a zip");

        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        other.ensureLoaded(run);

        assertThat(other.names(run)).containsExactly("a.txt");
        assertThat(other.segmentCount(run)).as("the corrupt segment still counts for the limit").isEqualTo(2);
    }

    @Test
    @DisplayName("should delete a staged segment on discard and leave the manifest unchanged")
    void discard() throws IOException {
        final Staged staged = store.stage(run, "d", List.of(source("a.txt", "x")), ACCEPT);
        store.discard(staged);
        staged.close();

        assertThat(store.names(run)).isEmpty();
        assertThat(store.segmentCount(run)).isZero();
        try (Stream<Path> files = Files.list(root.resolve("runs").resolve(run.toString()).resolve("segments"))) {
            assertThat(files.toList()).isEmpty();
        }
    }

    @Test
    @DisplayName("should release the read lock when the recheck fails")
    void recheckFails() throws IOException {
        assertThatThrownBy(() -> store.stage(run, "a", List.of(source("a.txt", "1")), () -> {
            throw new IllegalStateException("aborted");
        })).isInstanceOf(IllegalStateException.class);

        // the write lock can be taken: no read lock is left
        store.deleteRun(run);
    }

    @Test
    @DisplayName("should delete the run folder and the manifest on deleteRun")
    void deleteRun() throws IOException {
        push("a", source("a.txt", "x"));

        store.deleteRun(run);

        assertThat(root.resolve("runs").resolve(run.toString())).doesNotExist();
        assertThat(store.names(run)).isEmpty();
    }

    @Test
    @DisplayName("should delete every .zip.tmp under the runs folder and everything in the tmp folder at sweep")
    void sweepStale() throws IOException {
        push("a", source("a.txt", "x"));
        final Path segments = root.resolve("runs").resolve(run.toString()).resolve("segments");
        final Path staleTmp = segments.resolve("000009-x.zip.tmp");
        Files.writeString(staleTmp, "x");
        final Path staleUpload = root.resolve("tmp").resolve("push-1.tmp");
        Files.writeString(staleUpload, "x");
        Files.createDirectories(root.resolve("tmp").resolve("sub"));
        Files.writeString(root.resolve("tmp").resolve("sub").resolve("f"), "x");

        store.sweepStale();

        assertThat(staleTmp).doesNotExist();
        assertThat(staleUpload).doesNotExist();
        assertThat(root.resolve("tmp").resolve("sub")).doesNotExist();
        assertThat(segments.resolve("000001-a.zip")).isRegularFile();
    }

    @Test
    @DisplayName("should not fail at sweep when the folders do not exist")
    void sweepMissingFolders() {
        properties.setDir(root.resolve("none"));
        properties.setTmpDir(root.resolve("none-tmp"));

        new ZipSegmentRunFileStore(properties).sweepStale();
    }

    @Test
    @DisplayName("should write a readable zip with the size and CRC in the manifest")
    void readableSegment() throws IOException {
        push("a", source("a.json", "{\"a\":1}"));

        final var stored = store.find(run, "a.json").orElseThrow();
        try (ZipFile zip = new ZipFile(stored.segment().toFile())) {
            assertThat(zip.size()).isEqualTo(1);
            assertThat(zip.getEntry("a.json").getCrc()).isEqualTo(stored.crc());
        }
        assertThat(stored.size()).isEqualTo(7);
    }

    private Path segments() {
        return root.resolve("runs").resolve(run.toString()).resolve("segments");
    }

    private List<String> segmentNames() throws IOException {
        try (Stream<Path> files = Files.list(segments())) {
            return files.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    @DisplayName("should compact the segments into one base segment, keep the newest content, and keep the seq of the next push")
    void compact() throws IOException {
        push("a", source("a.txt", "one"), source("b.txt", "b"));
        push("b", source("a.txt", "two"));
        push("c", source("c.txt", "c"));

        store.compact(run);

        assertThat(segmentNames()).containsExactly("base-000003.zip");
        assertThat(store.segmentCount(run)).isEqualTo(1);
        assertThat(store.names(run)).containsExactlyInAnyOrder("a.txt", "b.txt", "c.txt");
        assertThat(read(run, "a.txt")).isEqualTo("two");
        push("d", source("a.txt", "three"));
        assertThat(segmentNames()).containsExactly("000004-d.zip", "base-000003.zip");
        assertThat(read(run, "a.txt")).isEqualTo("three");
        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        assertThat(other.ensureLoaded(run).orElseThrow().files()).isEqualTo(3);
        assertThat(other.names(run)).containsExactlyInAnyOrder("a.txt", "b.txt", "c.txt");
        assertThat(otherRead(other, "a.txt")).isEqualTo("three");
        assertThat(otherRead(other, "b.txt")).isEqualTo("b");
    }

    private String otherRead(ZipSegmentRunFileStore other, String name) throws IOException {
        try (var in = other.find(run, name).orElseThrow().open()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("should do nothing when the run has one segment or no folder")
    void compactNoop() throws IOException {
        store.compact(run);
        push("a", source("a.txt", "one"));
        store.compact(run);

        assertThat(segmentNames()).containsExactly("000001-a.zip");
    }

    @Test
    @DisplayName("should load a run after a crash between the rename of the base and the deletes, and delete the old segments")
    void crashAfterBaseRename() throws IOException {
        push("a", source("a.txt", "one"));
        push("b", source("a.txt", "two"), source("b.txt", "b"));
        final Path copy = Files.createDirectories(root.resolve("saved"));
        try (Stream<Path> files = Files.list(segments())) {
            for (Path file : files.toList()) {
                Files.copy(file, copy.resolve(file.getFileName()));
            }
        }
        store.compact(run);
        // the crash: the base exists and the old segments are still there
        for (Path file : Files.list(copy).toList()) {
            Files.copy(file, segments().resolve(file.getFileName()));
        }

        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        final RunCounts counts = other.ensureLoaded(run).orElseThrow();

        assertThat(counts.files()).isEqualTo(2);
        assertThat(counts.segments()).isEqualTo(1);
        assertThat(segmentNames()).containsExactly("base-000002.zip");
        assertThat(otherRead(other, "a.txt")).isEqualTo("two");
    }

    @Test
    @DisplayName("should keep every file when 300 pushes run in parallel with compactions, with no deadlock")
    void parallelPushesAndCompaction() throws Exception {
        final int total = 300;
        final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        final java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        final Thread compactor = new Thread(() -> {
            while (!stop.get()) {
                store.compact(run);
            }
        });
        compactor.start();
        try {
            final List<java.util.concurrent.Future<?>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < total; i++) {
                final NamedSource src = source("f" + i + ".txt", "v" + i);
                futures.add(pool.submit(() -> push("p", src)));
            }
            for (java.util.concurrent.Future<?> future : futures) {
                future.get(120, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            stop.set(true);
            compactor.join(60_000);
            pool.shutdownNow();
        }
        assertThat(compactor.isAlive()).isFalse();

        store.compact(run);

        assertThat(store.names(run)).hasSize(total);
        assertThat(store.segmentCount(run)).isEqualTo(1);
        assertThat(segmentNames()).hasSize(1);
        assertThat(read(run, "f299.txt")).isEqualTo("v299");
        final ZipSegmentRunFileStore other = new ZipSegmentRunFileStore(properties);
        assertThat(other.ensureLoaded(run).orElseThrow().files()).isEqualTo(total);
    }

    @Test
    @DisplayName("should extract the newest entry of each name, give the commit count, and extract again after an unload")
    void materialize() throws IOException {
        push("a", source("a.txt", "one"), source("r-result.json", "{}"));
        push("b", source("a.txt", "two"));
        final Path target = Files.createDirectories(root.resolve("snap"));

        final RunFileStore.Materialized snapshot = store.materialize(run, target);

        assertThat(snapshot.files()).isEqualTo(2);
        assertThat(snapshot.commitCount()).isEqualTo(2);
        assertThat(Files.readString(target.resolve("a.txt"))).isEqualTo("two");
        assertThat(Files.readString(target.resolve("r-result.json"))).isEqualTo("{}");
        assertThat(store.commitCount(run)).isEqualTo(2);
        push("c", source("c.txt", "c"));
        assertThat(store.commitCount(run)).isEqualTo(3);

        store.unload(run);

        assertThat(store.commitCount(run)).isZero();
        final Path again = Files.createDirectories(root.resolve("snap2"));
        assertThat(store.materialize(run, again).files()).isEqualTo(3);
        assertThat(Files.readString(again.resolve("a.txt"))).isEqualTo("two");
    }

    @Test
    @DisplayName("should list the run folders by their UUID names")
    void runIds() throws IOException {
        push("a", source("a.txt", "one"));
        Files.createDirectories(root.resolve("runs").resolve("not-a-uuid"));

        assertThat(store.runIds()).containsExactly(run);
    }
}
