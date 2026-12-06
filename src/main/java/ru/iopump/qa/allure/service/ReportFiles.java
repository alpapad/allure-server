package ru.iopump.qa.allure.service;

import org.apache.commons.io.FileUtils;
import ru.iopump.qa.allure.entity.ReportEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * The files of one report on disk. A generated report is the zip file {@code <uuid>.zip}. An uploaded report is
 * still a folder {@code <uuid>} until W05.
 *
 * <p>This class is a short-term helper. W05 replaces it with {@code ReportStore}. All methods take the
 * reports folder as the first argument.
 */
public final class ReportFiles {

    private static final String ZIP_SUFFIX = ".zip";
    private static final String TMP_SUFFIX = ".tmp";

    private ReportFiles() {
    }

    /** The zip file of a generated report. */
    public static Path zip(Path reportsDir, UUID uuid) {
        return reportsDir.resolve(uuid + ZIP_SUFFIX);
    }

    /** The folder of an uploaded report. */
    public static Path folder(Path reportsDir, UUID uuid) {
        return reportsDir.resolve(uuid.toString());
    }

    /** The size in KB: the zip when it exists, else the folder. */
    public static long sizeKB(Path reportsDir, UUID uuid) {
        final Path zip = zip(reportsDir, uuid);
        return ReportEntity.sizeKB(Files.exists(zip) ? zip : folder(reportsDir, uuid));
    }

    /**
     * Deletes the zip, a tmp file of the zip and the folder of a report. It is no error when a file does not
     * exist.
     *
     * @throws IOException when a file cannot be deleted
     */
    public static void delete(Path reportsDir, UUID uuid) throws IOException {
        final Path zip = zip(reportsDir, uuid);
        Files.deleteIfExists(zip);
        Files.deleteIfExists(zip.resolveSibling(zip.getFileName() + TMP_SUFFIX));
        FileUtils.deleteDirectory(folder(reportsDir, uuid).toFile());
    }

    /**
     * Like {@link #delete}, but it throws no exception.
     *
     * @return true when no file of the report is left
     */
    public static boolean deleteQuietly(Path reportsDir, UUID uuid) {
        try {
            delete(reportsDir, uuid);
        } catch (IOException | RuntimeException e) {
            // the check below tells what is left
        }
        final Path zip = zip(reportsDir, uuid);
        return Files.notExists(zip) && Files.notExists(folder(reportsDir, uuid));
    }
}
