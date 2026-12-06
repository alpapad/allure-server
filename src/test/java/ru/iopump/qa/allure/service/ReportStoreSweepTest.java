package ru.iopump.qa.allure.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

/** The rules of {@link ReportStore#sweepStale(boolean)}. */
class ReportStoreSweepTest {

    private static final Instant OLD = Instant.now().minus(Duration.ofDays(3));

    @TempDir
    Path dir;
    private Path reports;
    private ReportStore store;
    private ListAppender<ILoggingEvent> appender;

    @BeforeEach
    void setUp() throws IOException {
        reports = Files.createDirectories(dir.resolve("reports"));
        store = new ReportStore(reports, 8, 1000);
        appender = new ListAppender<>();
        appender.start();
        ((Logger) LoggerFactory.getLogger(ReportStore.class)).addAppender(appender);
    }

    @AfterEach
    void tearDown() {
        ((Logger) LoggerFactory.getLogger(ReportStore.class)).detachAppender(appender);
    }

    private Path file(String name, Instant time) throws IOException {
        final Path file = Files.writeString(reports.resolve(name), "x");
        Files.setLastModifiedTime(file, FileTime.from(time));
        return file;
    }

    private Path folder(String name, Instant time) throws IOException {
        final Path folder = Files.createDirectories(reports.resolve(name));
        Files.writeString(folder.resolve("index.html"), "x");
        Files.setLastModifiedTime(folder, FileTime.from(time));
        return folder;
    }

    @Test
    @DisplayName("should delete an old tmp file and old folders, and log each deletion")
    void deletesOldCandidates() throws IOException {
        final UUID a = UUID.randomUUID();
        final UUID b = UUID.randomUUID();
        final UUID c = UUID.randomUUID();
        final Path tmp = file(a + ".zip.tmp", OLD);
        final Path tmpFolder = folder(b + "_tmp", OLD);
        final Path plainFolder = folder(c.toString(), OLD);

        assertThat(store.sweepStale(false)).containsExactlyInAnyOrder(tmp, tmpFolder, plainFolder);

        assertThat(tmp).doesNotExist();
        assertThat(tmpFolder).doesNotExist();
        assertThat(plainFolder).doesNotExist();
        assertThat(appender.list).hasSize(3);
        assertThat(appender.list).anySatisfy(e -> {
            assertThat(e.getLevel().toString()).isEqualTo("INFO");
            assertThat(e.getFormattedMessage()).contains(tmp.toString());
        });
        assertThat(appender.list).anySatisfy(e -> {
            assertThat(e.getLevel().toString()).isEqualTo("WARN");
            assertThat(e.getFormattedMessage()).contains(plainFolder.toString());
        });
    }

    @Test
    @DisplayName("should keep a candidate that is only two hours old")
    void keepsYoungCandidates() throws IOException {
        final Instant young = Instant.now().minus(Duration.ofHours(2));
        final Path tmp = file(UUID.randomUUID() + ".zip.tmp", young);
        final Path folder = folder(UUID.randomUUID().toString(), young);

        assertThat(store.sweepStale(false)).isEmpty();

        assertThat(tmp).exists();
        assertThat(folder).exists();
    }

    @Test
    @DisplayName("should keep the candidates of a uuid that has a zip")
    void keepsCandidatesOfCompleteReport() throws IOException {
        final UUID uuid = UUID.randomUUID();
        file(uuid + ".zip", OLD);
        final Path tmp = file(uuid + ".zip.tmp", OLD);
        final Path folder = folder(uuid.toString(), OLD);

        assertThat(store.sweepStale(false)).isEmpty();

        assertThat(tmp).exists();
        assertThat(folder).exists();
    }

    @Test
    @DisplayName("should never touch other names")
    void keepsOtherNames() throws IOException {
        final UUID uuid = UUID.randomUUID();
        final Path history = folder("history", OLD);
        final Path zip = file(uuid + ".zip", OLD);
        final Path notUuid = file("x.zip.tmp", OLD);
        final Path backup = file(uuid + ".zip.tmp.bak", OLD);
        final Path badVersion = folder("12345678-1234-9234-8234-123456789012", OLD);
        final Path tmpFolderAsFile = file(UUID.randomUUID().toString(), OLD);
        final Path tmpAsFolder = folder(UUID.randomUUID() + ".zip.tmp", OLD);

        assertThat(store.sweepStale(false)).isEmpty();

        assertThat(history).exists();
        assertThat(zip).exists();
        assertThat(notUuid).exists();
        assertThat(backup).exists();
        assertThat(badVersion).exists();
        assertThat(tmpFolderAsFile).exists();
        assertThat(tmpAsFolder).exists();
        assertThat(appender.list).isEmpty();
    }

    @Test
    @DisplayName("should not follow or delete a symbolic link")
    void keepsSymbolicLinks() throws IOException {
        final Path target = folder("target-folder", OLD);
        final Path link = reports.resolve(UUID.randomUUID().toString());
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            assumeThat(false).as("no symbolic links on this file system").isTrue();
        }
        Files.setLastModifiedTime(target, FileTime.from(OLD));

        assertThat(store.sweepStale(false)).isEmpty();

        assertThat(link).exists();
        assertThat(target.resolve("index.html")).exists();
    }

    @Test
    @DisplayName("should delete nothing in a dry run, and return the paths")
    void dryRun() throws IOException {
        final Path tmp = file(UUID.randomUUID() + ".zip.tmp", OLD);
        final Path folder = folder(UUID.randomUUID().toString(), OLD);

        assertThat(store.sweepStale(true)).containsExactlyInAnyOrder(tmp, folder);

        assertThat(tmp).exists();
        assertThat(folder).exists();
        assertThat(appender.list).hasSize(2);
    }

    @Test
    @DisplayName("should give an empty list when the reports folder does not exist")
    void missingFolder() {
        assertThat(new ReportStore(dir.resolve("none"), 8, 1000).sweepStale(false)).isEmpty();
    }
}
