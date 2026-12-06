package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportStoreTest {

    @TempDir
    Path dir;

    private ReportStore store() {
        return new ReportStore(dir.resolve("reports"), 8, 1000);
    }

    @Test
    @DisplayName("should pack a folder into one zip with STORED media files and no directory entries")
    void packMakesZip() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        final Path folder = dir.resolve("src");
        Files.createDirectories(folder.resolve("data"));
        Files.writeString(folder.resolve("a.txt"), "aaaa".repeat(100));
        Files.write(folder.resolve("b.png"), new byte[]{1, 2, 3});
        Files.write(folder.resolve("c.mp4"), new byte[]{4, 5, 6});
        Files.writeString(folder.resolve("data/x.json"), "{\"a\":1}".repeat(50));

        final Path zip = store.pack(folder, uuid);

        assertThat(zip).isEqualTo(store.zipPath(uuid)).isRegularFile();
        assertThat(store.exists(uuid)).isTrue();
        try (ZipFile file = new ZipFile(zip.toFile())) {
            assertThat(file.stream().map(ZipEntry::getName)).containsExactlyInAnyOrder("a.txt", "b.png", "c.mp4", "data/x.json");
            assertThat(file.getEntry("b.png").getMethod()).isEqualTo(ZipEntry.STORED);
            assertThat(file.getEntry("c.mp4").getMethod()).isEqualTo(ZipEntry.STORED);
            assertThat(file.getEntry("a.txt").getMethod()).isEqualTo(ZipEntry.DEFLATED);
            assertThat(file.getEntry("data/x.json").getMethod()).isEqualTo(ZipEntry.DEFLATED);
        }
        try (Stream<Path> files = Files.list(zip.getParent())) {
            assertThat(files.map(p -> p.getFileName().toString())).noneMatch(n -> n.endsWith(".tmp"));
        }
    }

    @Test
    @DisplayName("should leave no tmp file when the pack fails")
    void packFailureLeavesNothing() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        final Path folder = dir.resolve("src");
        Files.createDirectories(folder);
        Files.writeString(folder.resolve("ok.txt"), "x");
        // a file name with a colon is a valid name on Linux; a backslash is not a valid entry name
        Files.writeString(folder.resolve("bad\\name.txt"), "x");

        assertThatThrownBy(() -> store.pack(folder, uuid)).isInstanceOf(RuntimeException.class);

        assertThat(store.zipPath(uuid)).doesNotExist();
        try (Stream<Path> files = Files.list(store.zipPath(uuid).getParent())) {
            assertThat(files).isEmpty();
        }
    }

    @Test
    @DisplayName("should open an entry with its size, CRC and time, and give empty for all other cases")
    void openEntry() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        final Map<String, String> entries = new LinkedHashMap<>();
        entries.put("index.html", "<html></html>");
        entries.put("data/a.json", "{}");
        ZipTestSupport.zip(store.zipPath(uuid), entries);

        final var resource = store.openEntry(uuid, "data/a.json").orElseThrow();

        assertThat(resource.contentLength()).isEqualTo(2);
        assertThat(resource.getFilename()).isEqualTo("a.json");
        assertThat(resource.lastModified()).isEqualTo(Files.getLastModifiedTime(store.zipPath(uuid)).toMillis());
        assertThat(resource.etag()).matches("[0-9a-f]+-2-\\d+");
        assertThat(resource.getDescription()).doesNotContain(dir.toString());
        try (InputStream in = resource.getInputStream()) {
            assertThat(new String(in.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("{}");
        }
        assertThat(store.openEntry(uuid, "missing.txt")).isEmpty();
        assertThat(store.openEntry(uuid, "data")).isEmpty();
        assertThat(store.openEntry(uuid, "data/")).isEmpty();
        assertThat(store.openEntry(UUID.randomUUID(), "index.html")).isEmpty();
        final UUID corrupt = UUID.randomUUID();
        Files.writeString(store.zipPath(corrupt), "no zip");
        assertThat(store.openEntry(corrupt, "index.html")).isEmpty();
    }

    @Test
    @DisplayName("should delete zip, tmp file and folders, also when a stream is open")
    void deleteRemovesAll() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        ZipTestSupport.zip(store.zipPath(uuid), Map.of("index.html", "x"));
        final Path reports = store.zipPath(uuid).getParent();
        Files.writeString(reports.resolve(uuid + ".zip.tmp"), "t");
        Files.createDirectories(reports.resolve(uuid.toString()));
        Files.createDirectories(reports.resolve(uuid + "_tmp"));
        try (InputStream open = store.openEntry(uuid, "index.html").orElseThrow().getInputStream()) {
            store.delete(uuid);
            assertThat(open.readAllBytes()).isEqualTo(new byte[]{'x'});
        }

        try (Stream<Path> files = Files.list(reports)) {
            assertThat(files).isEmpty();
        }
        assertThat(store.openEntry(uuid, "index.html")).isEmpty();
        // no error for a report that does not exist
        store.delete(uuid);
        assertThat(store.deleteQuietly(uuid)).isTrue();
    }

    @Test
    @DisplayName("should delete all files of the reports folder")
    void deleteAll() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        ZipTestSupport.zip(store.zipPath(uuid), Map.of("index.html", "x"));
        store.openEntry(uuid, "index.html");

        store.deleteAll();

        assertThat(store.zipPath(uuid).getParent()).doesNotExist();
    }

    @Test
    @DisplayName("should give the size of the zip in KB")
    void sizeKB() throws IOException {
        final ReportStore store = store();
        final UUID uuid = UUID.randomUUID();
        assertThat(store.sizeKB(uuid)).isZero();
        Files.createDirectories(store.zipPath(uuid).getParent());
        Files.write(store.zipPath(uuid), new byte[5 * 1024]);

        assertThat(store.sizeKB(uuid)).isEqualTo(5);
    }
}
