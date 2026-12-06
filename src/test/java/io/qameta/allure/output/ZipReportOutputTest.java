package io.qameta.allure.output;

import io.qameta.allure.ReportGenerationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ZipReportOutputTest {

    @Test
    void methodFollowsTheExtension(@TempDir Path dir) throws IOException {
        final Path zip = dir.resolve("r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            for (String name : List.of("a.png", "a.JPG", "dir/a.jpeg", "a.gif", "a.webp", "a.mp4", "a.webm", "a.ZIP",
                "a.gz", "a.json", "a.txt", "a.html", "noextension", "dir.png/file")) {
                out.put(name, ("data of " + name).getBytes(StandardCharsets.UTF_8));
            }
            out.commit();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (String stored : List.of("a.png", "a.JPG", "dir/a.jpeg", "a.gif", "a.webp", "a.mp4", "a.webm",
                "a.ZIP", "a.gz")) {
                assertThat(file.getEntry(stored).getMethod()).as(stored).isEqualTo(ZipEntry.STORED);
            }
            for (String deflated : List.of("a.json", "a.txt", "a.html", "noextension", "dir.png/file")) {
                assertThat(file.getEntry(deflated).getMethod()).as(deflated).isEqualTo(ZipEntry.DEFLATED);
            }
        }
    }

    @Test
    void dataEqualsInputForBytesAndFiles(@TempDir Path dir) throws IOException {
        final byte[] big = new byte[200_000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i * 31);
        }
        final Path storedFile = Files.write(dir.resolve("in.png"), big);
        final Path deflatedFile = Files.write(dir.resolve("in.txt"), big);
        final Path zip = dir.resolve("r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            out.put("bytes.png", big);
            out.put("bytes.txt", big);
            out.put("file.png", storedFile);
            out.put("file.txt", deflatedFile);
            out.commit();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            for (String name : List.of("bytes.png", "bytes.txt", "file.png", "file.txt")) {
                assertThat(file.getInputStream(file.getEntry(name)).readAllBytes()).as(name).isEqualTo(big);
            }
        }
    }

    @Test
    void zeroLengthEntriesAreValid(@TempDir Path dir) throws IOException {
        final Path emptyPng = Files.write(dir.resolve("e.png"), new byte[0]);
        final Path emptyTxt = Files.write(dir.resolve("e.txt"), new byte[0]);
        final Path zip = dir.resolve("r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            out.put("file.png", emptyPng);
            out.put("file.txt", emptyTxt);
            out.put("bytes.png", new byte[0]);
            out.put("bytes.txt", new byte[0]);
            out.commit();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertThat(Collections.list(file.entries())).hasSize(4);
            for (ZipEntry entry : Collections.list(file.entries())) {
                assertThat(entry.getSize()).as(entry.getName()).isZero();
                assertThat(file.getInputStream(entry).readAllBytes()).isEmpty();
            }
        }
    }

    @Test
    void throwPolicyRejectsADuplicate(@TempDir Path dir) {
        try (ZipReportOutput out = new ZipReportOutput(dir.resolve("r.zip"), DuplicatePolicy.THROW)) {
            out.put("a.json", new byte[] {1});

            assertThatThrownBy(() -> out.put("a.json", new byte[] {2}))
                .isInstanceOf(ReportGenerationException.class)
                .hasMessageContaining("a.json");
        }
    }

    @Test
    void aNameWithNulIsRejectedAsReportGenerationException(@TempDir Path dir) {
        try (ZipReportOutput out = new ZipReportOutput(dir.resolve("r.zip"), DuplicatePolicy.THROW)) {
            assertThatThrownBy(() -> out.put("a\u0000b.json", new byte[] {1}))
                .isInstanceOf(ReportGenerationException.class)
                .hasMessageContaining("invalid resource name");
        }
    }

    @Test
    void keepFirstKeepsTheFirstContent(@TempDir Path dir) throws IOException {
        final Path zip = dir.resolve("r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.KEEP_FIRST)) {
            out.put("a.json", "first".getBytes(StandardCharsets.UTF_8));
            out.put("a.json", "second".getBytes(StandardCharsets.UTF_8));
            out.commit();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertThat(Collections.list(file.entries())).hasSize(1);
            assertThat(new String(file.getInputStream(file.getEntry("a.json")).readAllBytes(), StandardCharsets.UTF_8))
                .isEqualTo("first");
        }
    }

    @Test
    void badNamesAreRejected(@TempDir Path dir) {
        try (ZipReportOutput out = new ZipReportOutput(dir.resolve("r.zip"), DuplicatePolicy.THROW)) {
            for (String name : List.of("../x", "/x", "a\\b", "a/../b", "", "a/./b", "a//b")) {
                assertThatThrownBy(() -> out.put(name, new byte[] {1}))
                    .as("name '" + name + "'")
                    .isInstanceOf(ReportGenerationException.class);
            }
        }
    }

    @Test
    void abortLeavesNoTmpAndNoTarget(@TempDir Path dir) {
        final Path zip = dir.resolve("r.zip");
        final ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW);
        out.put("a.json", new byte[] {1});
        assertThat(dir.resolve("r.zip.tmp")).exists();

        out.abort();
        out.abort();
        out.close();

        assertThat(dir.resolve("r.zip.tmp")).doesNotExist();
        assertThat(zip).doesNotExist();
    }

    @Test
    void closeWithoutCommitAborts(@TempDir Path dir) {
        try (ZipReportOutput out = new ZipReportOutput(dir.resolve("r.zip"), DuplicatePolicy.THROW)) {
            out.put("a.json", new byte[] {1});
        }

        assertThat(dir.resolve("r.zip.tmp")).doesNotExist();
        assertThat(dir.resolve("r.zip")).doesNotExist();
    }

    @Test
    void commitLeavesTheTargetAndNoTmp(@TempDir Path dir) {
        final Path zip = dir.resolve("sub/r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            out.put("a.json", new byte[] {1});
            out.commit();
            out.close();
        }

        assertThat(zip).isRegularFile();
        assertThat(zip.resolveSibling("r.zip.tmp")).doesNotExist();
    }

    @Test
    void useAfterCommitThrows(@TempDir Path dir) {
        final ZipReportOutput out = new ZipReportOutput(dir.resolve("r.zip"), DuplicatePolicy.THROW);
        out.put("a.json", new byte[] {1});
        out.commit();

        assertThatThrownBy(() -> out.put("b.json", new byte[] {1})).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(out::commit).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void manyEntries(@TempDir Path dir) throws IOException {
        final Path zip = dir.resolve("r.zip");
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            for (int i = 0; i < 5000; i++) {
                out.put("data/" + i + ".json", ("{\"i\":" + i + "}").getBytes(StandardCharsets.UTF_8));
            }
            out.commit();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertThat(file.size()).isEqualTo(5000);
        }
    }

    @Test
    void parallelPutsLoseNothing(@TempDir Path dir) throws Exception {
        final Path zip = dir.resolve("r.zip");
        final ExecutorService pool = Executors.newFixedThreadPool(8);
        try (ZipReportOutput out = new ZipReportOutput(zip, DuplicatePolicy.THROW)) {
            final List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < 8; t++) {
                final int thread = t;
                futures.add(pool.submit(() -> {
                    for (int i = 0; i < 200; i++) {
                        out.put("t" + thread + "/" + i + ".txt", ("v" + thread + "-" + i).getBytes(StandardCharsets.UTF_8));
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
            out.commit();
        } finally {
            pool.shutdownNow();
        }

        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertThat(file.size()).isEqualTo(1600);
            assertThat(new String(file.getInputStream(file.getEntry("t3/17.txt")).readAllBytes(), StandardCharsets.UTF_8))
                .isEqualTo("v3-17");
        }
    }
}
