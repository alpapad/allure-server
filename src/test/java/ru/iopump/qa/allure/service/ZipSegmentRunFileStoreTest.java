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
    @DisplayName("should refuse a push over max-segments with a limit error and leave no segment")
    void maxSegments() throws IOException {
        properties.setMaxSegments(2);
        push("a", source("a.txt", "1"));
        push("b", source("b.txt", "2"));

        assertThatThrownBy(() -> store.stage(run, "c", List.of(source("c.txt", "3")), ACCEPT))
            .isInstanceOf(RunLimitException.class);
        assertThat(store.segmentCount(run)).isEqualTo(2);
        try (Stream<Path> files = Files.list(root.resolve("runs").resolve(run.toString()).resolve("segments"))) {
            assertThat(files.count()).isEqualTo(2);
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
}
