package io.github.alpapad.allure.server.junit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The list of files that the server accepted, one file for each JVM:
 * {@code <resultsDir>/.allure-server-uploaded-<pid>}. A line is {@code <name>\t<size>\t<lastModified>}.
 * Forks of one batch read the files of each other, so a file is not sent twice.
 */
final class StateFile {

    static final String PREFIX = ".allure-server-uploaded-";

    private final Path dir;
    private final Path file;

    StateFile(final Path dir, final long pid) {
        this.dir = dir;
        this.file = dir.resolve(PREFIX + pid);
    }

    /** Key of a file version. It is the same text as a line of the state file. */
    static String key(final String name, final long size, final long lastModified) {
        return name + '\t' + size + '\t' + lastModified;
    }

    /** Reads the lines of all state files of the folder. A bad line is ignored. */
    Set<String> load() {
        final Set<String> keys = new HashSet<>();
        if (!Files.isDirectory(dir)) {
            return keys;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, PREFIX + "*")) {
            for (Path state : files) {
                readLines(state, keys);
            }
        } catch (IOException | RuntimeException e) {
            // A missing state only means that a file can be sent again.
        }
        return keys;
    }

    private static void readLines(final Path state, final Set<String> keys) {
        try {
            final List<String> lines = Files.readAllLines(state, StandardCharsets.UTF_8);
            for (String line : lines) {
                final String[] parts = line.split("\t");
                if (parts.length == 3 && !parts[0].isEmpty() && isNumber(parts[1]) && isNumber(parts[2])) {
                    keys.add(line);
                }
            }
        } catch (IOException | RuntimeException e) {
            // Ignore a state file that cannot be read.
        }
    }

    private static boolean isNumber(final String text) {
        try {
            Long.parseLong(text);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /** Adds a line and writes it to the disk. */
    void append(final String name, final long size, final long lastModified) {
        try {
            Files.write(file, (key(name, size, lastModified) + '\n').getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            // The file is only an optimization. Ignore the error.
        }
    }
}
