package io.github.alpapad.allure.gradle;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Sends the files of the results folder that the server does not have. A file counts as sent when its line
 * {@code <name>\t<size>\t<lastModified>} is in a state file of the client jar
 * ({@code .allure-server-uploaded-<pid>}) or in the in-memory set of the caller.
 */
final class ResultsSync {

    static final String STATE_PREFIX = ".allure-server-uploaded-";
    private static final String STATE_FILE = STATE_PREFIX + "plugin";
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,199}");
    private static final long MAX_ZIP_BYTES = 5L * 1024 * 1024;
    private static final int MAX_ZIP_FILES = 500;
    private static final int TRIES = 3;

    private final RunClient client;
    private final Path dir;
    private final String batch;
    private final Path tempDir;
    private final Consumer<String> info;
    private final Consumer<String> warn;
    private boolean nameLogged;

    ResultsSync(final RunClient client, final Path dir, final String batch, final Path tempDir,
                final Consumer<String> info, final Consumer<String> warn) {
        this.client = client;
        this.dir = dir;
        this.batch = batch;
        this.tempDir = tempDir;
        this.info = info;
        this.warn = warn;
    }

    /** Sends all files that the state files do not list. Returns the number of files that the server took. */
    int syncMissing(final String runId) {
        final Set<String> known = loadState();
        return send(runId, candidates(known), known);
    }

    /** The files of the folder that are allowed by the name rules and are not in {@code known}. */
    List<Path> candidates(final Set<String> known) {
        final List<Path> files = new ArrayList<>();
        if (!Files.isDirectory(dir)) {
            return files;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir)) {
            for (Path file : stream) {
                if (Files.isRegularFile(file) && allowed(file.getFileName().toString()) && !known.contains(key(file))) {
                    files.add(file);
                }
            }
        } catch (IOException | RuntimeException e) {
            warn.accept("Allure server: cannot read " + dir + ": " + e);
        }
        files.sort(null);
        return files;
    }

    /** Sends the files and adds the key of each sent file to {@code known}. */
    int send(final String runId, final List<Path> files, final Set<String> known) {
        int sent = 0;
        final List<Path> group = new ArrayList<>();
        long bytes = 0;
        for (Path file : files) {
            final long size = sizeOf(file);
            if (size < 0) {
                continue;
            }
            if (size > MAX_ZIP_BYTES) {
                final Boolean ok = putWithRetry(runId, file);
                if (ok == null) {
                    return sent;
                }
                if (ok) {
                    remember(known, file);
                    sent++;
                }
                continue;
            }
            if (!group.isEmpty() && (bytes + size > MAX_ZIP_BYTES || group.size() >= MAX_ZIP_FILES)) {
                final int n = sendZip(runId, group, known);
                if (n < 0) {
                    return sent;
                }
                sent += n;
                group.clear();
                bytes = 0;
            }
            group.add(file);
            bytes += size;
        }
        if (!group.isEmpty()) {
            final int n = sendZip(runId, group, known);
            if (n > 0) {
                sent += n;
            }
        }
        return sent;
    }

    /** Returns the number of accepted files, or -1 when the sync must stop. */
    private int sendZip(final String runId, final List<Path> group, final Set<String> known) {
        Path zip = null;
        try {
            zip = Files.createTempFile(tempDir(), "allure-sync-", ".zip");
            try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream zos = new ZipOutputStream(out)) {
                for (Path file : group) {
                    zos.putNextEntry(new ZipEntry(file.getFileName().toString()));
                    Files.copy(file, zos);
                    zos.closeEntry();
                }
            }
            final Path body = zip;
            final RunClient.Result result = retry(() -> client.postArchive(runId, body, batch));
            if (result == null) {
                return -1;
            }
            if (result.status == 400 || result.status == 413) {
                warn.accept("Allure server: the server did not take a group of " + group.size() + " file(s): "
                    + result);
                return 0;
            }
            for (Path file : group) {
                if (!result.rejected.contains(file.getFileName().toString())) {
                    remember(known, file);
                }
            }
            if (!result.rejected.isEmpty()) {
                warn.accept("Allure server: the server rejected " + result.rejected);
            }
            return group.size() - result.rejected.size();
        } catch (IOException | RuntimeException e) {
            warn.accept("Allure server: cannot send files: " + e);
            return -1;
        } finally {
            if (zip != null) {
                try {
                    Files.deleteIfExists(zip);
                } catch (IOException | RuntimeException e) {
                    // A temp file that stays is not an error.
                }
            }
        }
    }

    /** True: sent. False: not accepted, go on. Null: stop the sync. */
    private Boolean putWithRetry(final String runId, final Path file) {
        final RunClient.Result result = retry(() -> client.putFile(runId, file.getFileName().toString(), file, batch));
        if (result == null) {
            return null;
        }
        if (!result.ok()) {
            warn.accept("Allure server: the server did not take " + file.getFileName() + ": " + result);
            return Boolean.FALSE;
        }
        return Boolean.TRUE;
    }

    /** Runs a call with the retry rules. Returns null after the warning for a failure. */
    private RunClient.Result retry(final java.util.function.Supplier<RunClient.Result> call) {
        RunClient.Result result = null;
        for (int attempt = 1; attempt <= TRIES; attempt++) {
            result = call.get();
            if (result.ok()) {
                return result;
            }
            if (result.isFinal()) {
                break;
            }
            if (attempt < TRIES) {
                try {
                    Thread.sleep(attempt * 1000L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (result.status == 400 || result.status == 413) {
            return result;
        }
        warn.accept("Allure server: file sync stopped: " + result);
        return null;
    }

    private boolean allowed(final String name) {
        if (name.startsWith(".") || "executor.json".equalsIgnoreCase(name) || "ci-executor.json".equalsIgnoreCase(name)) {
            return false;
        }
        if (!NAME.matcher(name).matches()) {
            if (!nameLogged) {
                nameLogged = true;
                info.accept("Allure server: files with a name that the server does not accept are not sent, "
                    + "for example " + name);
            }
            return false;
        }
        return true;
    }

    private Set<String> loadState() {
        final Set<String> keys = new HashSet<>();
        if (!Files.isDirectory(dir)) {
            return keys;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, STATE_PREFIX + "*")) {
            for (Path state : files) {
                try {
                    for (String line : Files.readAllLines(state, StandardCharsets.UTF_8)) {
                        final String[] parts = line.split("\t");
                        if (parts.length == 3 && !parts[0].isEmpty() && isNumber(parts[1]) && isNumber(parts[2])) {
                            keys.add(line);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    // Ignore a state file that cannot be read.
                }
            }
        } catch (IOException | RuntimeException e) {
            // A missing state only means that a file is sent again.
        }
        return keys;
    }

    /** Adds the key to the in-memory set and to the state file of the plugin. */
    private void remember(final Set<String> known, final Path file) {
        final String key = key(file);
        known.add(key);
        try {
            Files.writeString(dir.resolve(STATE_FILE), key + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException e) {
            // The state file is a help. A file that is not in it is only sent again.
        }
    }

    static String key(final Path file) {
        try {
            return file.getFileName() + "\t" + Files.size(file) + "\t" + Files.getLastModifiedTime(file).toMillis();
        } catch (IOException | RuntimeException e) {
            return file.getFileName() + "\t-1\t-1";
        }
    }

    private Path tempDir() throws IOException {
        Files.createDirectories(tempDir);
        return tempDir;
    }

    private static long sizeOf(final Path file) {
        try {
            return Files.size(file);
        } catch (IOException | RuntimeException e) {
            return -1;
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

    @Override
    public String toString() {
        return "ResultsSync[" + dir.toString().toLowerCase(Locale.ROOT) + "]";
    }
}
