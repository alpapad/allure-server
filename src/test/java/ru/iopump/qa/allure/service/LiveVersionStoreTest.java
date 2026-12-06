package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.iopump.qa.allure.properties.RunProperties;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The live version files on the disk. */
class LiveVersionStoreTest {

    @TempDir
    Path dir;
    private LiveVersionStore store;
    private final UUID run = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        final RunProperties properties = new RunProperties();
        properties.setDir(dir);
        store = new LiveVersionStore(properties);
    }

    private void zip(int n, String content) throws IOException {
        store.ensureDir(run);
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(store.zipPath(run, n)))) {
            out.putNextEntry(new ZipEntry("index.html"));
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
    }

    @Test
    @DisplayName("should build the path only from the run id and the version number")
    void paths() {
        assertThat(store.zipPath(run, 3)).isEqualTo(dir.resolve(run.toString()).resolve("live").resolve("v3.zip"));
    }

    @Test
    @DisplayName("should find the highest version that has a file and is not above the pointer")
    void latest() throws IOException {
        assertThat(store.latest(run, 5)).isEmpty();
        assertThat(store.highestNumber(run)).isZero();
        zip(1, "one");
        zip(2, "two");
        zip(4, "four");
        Files.writeString(store.liveDir(run).resolve("v9.zip.tmp"), "x");
        Files.writeString(store.liveDir(run).resolve("notes.txt"), "x");

        assertThat(store.latest(run, 4)).hasValue(4);
        assertThat(store.latest(run, 3)).as("a lost file gives the version before").hasValue(2);
        assertThat(store.latest(run, 0)).isEmpty();
        assertThat(store.highestNumber(run)).isEqualTo(4);
    }

    @Test
    @DisplayName("should keep the newest versions only")
    void deleteOlder() throws IOException {
        zip(1, "one");
        zip(2, "two");
        zip(3, "three");

        store.deleteOlder(run, 2);

        assertThat(store.zipPath(run, 1)).doesNotExist();
        assertThat(store.zipPath(run, 2)).exists();
        assertThat(store.zipPath(run, 3)).exists();
    }

    @Test
    @DisplayName("should remove the tmp files, and with a limit only the old ones")
    void sweepTmp() throws IOException {
        zip(1, "one");
        final Path old = Files.writeString(store.liveDir(run).resolve("v2.zip.tmp"), "x");
        final Path fresh = Files.writeString(store.liveDir(run).resolve("v3.zip.tmp"), "x");
        Files.setLastModifiedTime(old, java.nio.file.attribute.FileTime.from(Instant.now().minusSeconds(7200)));

        store.sweepTmp(run, Instant.now().minusSeconds(3600));

        assertThat(old).doesNotExist();
        assertThat(fresh).exists();
        store.sweepTmp(run);
        assertThat(fresh).doesNotExist();
        assertThat(store.zipPath(run, 1)).exists();
    }

    @Test
    @DisplayName("should open an entry of a version, and give empty for a missing file or entry")
    void openEntry() throws IOException {
        zip(1, "<html>one</html>");

        try (InputStream in = store.openEntry(run, 1, "index.html").orElseThrow().getInputStream()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("<html>one</html>");
        }
        assertThat(store.openEntry(run, 1, "missing.json")).isEmpty();
        assertThat(store.openEntry(run, 2, "index.html")).isEmpty();
        assertThat(store.openEntry(UUID.randomUUID(), 1, "index.html")).isEmpty();
    }
}
