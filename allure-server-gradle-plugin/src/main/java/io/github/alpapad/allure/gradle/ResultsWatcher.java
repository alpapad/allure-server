package io.github.alpapad.allure.gradle;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchService;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Pushes the files of the results folder while a test task runs. For tests that do not use the JUnit client.
 * A daemon thread scans the folder (a {@link WatchService} wakes it, a poll every 2 s is the fallback).
 * A file is sent when its size and time are equal on two reads 500 ms apart. A failure ends the thread
 * after one log line. It never fails the test task.
 */
final class ResultsWatcher {

    private static final System.Logger LOG = System.getLogger(ResultsWatcher.class.getName());

    private final RunClient client;
    private final Path dir;
    private final List<String> path;
    private final String externalId;
    private final String batch;
    private final Integer expectedBatches;
    private final boolean live;
    private final ResultsSync sync;
    private final Set<String> known = new HashSet<>();
    private volatile boolean running;
    private Thread thread;
    private String runId;

    ResultsWatcher(final RunClient client, final Path dir, final List<String> path, final String externalId,
                   final String batch, final Integer expectedBatches, final boolean live,
                   final ResultsSync sync) {
        this.client = client;
        this.dir = dir;
        this.path = path;
        this.externalId = externalId;
        this.batch = batch;
        this.expectedBatches = expectedBatches;
        this.live = live;
        this.sync = sync;
    }

    void start() {
        try {
            Files.createDirectories(dir);
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Allure server: watcher cannot start: " + e);
            return;
        }
        running = true;
        thread = new Thread(this::loop, "allure-server-watcher");
        thread.setDaemon(true);
        thread.start();
    }

    /** Ends the thread and scans the folder one last time. */
    void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            try {
                thread.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                scan();
            } catch (RuntimeException | InterruptedException e) {
                LOG.log(System.Logger.Level.WARNING, "Allure server: last scan failed: " + e);
            }
        }
    }

    private void loop() {
        try (WatchService watch = FileSystems.getDefault().newWatchService()) {
            dir.register(watch, StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_MODIFY);
            while (running) {
                watch.poll(2, TimeUnit.SECONDS);
                if (running) {
                    scan();
                }
            }
        } catch (InterruptedException e) {
            // stop() interrupts the thread.
        } catch (IOException | RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Allure server: watcher stopped: " + e);
        }
    }

    private synchronized void scan() throws InterruptedException {
        if (runId == null) {
            final RunClient.Result open = client.openRun(path, externalId, batch, expectedBatches, live);
            if (!open.ok()) {
                LOG.log(System.Logger.Level.WARNING, "Allure server: watcher cannot open the run: " + open);
                return;
            }
            runId = open.runId();
        }
        final List<Path> first = sync.candidates(known);
        if (first.isEmpty()) {
            return;
        }
        final Set<String> before = first.stream().map(ResultsSync::key).collect(Collectors.toSet());
        Thread.sleep(500);
        final List<Path> stable = first.stream().filter(f -> before.contains(ResultsSync.key(f)))
            .collect(Collectors.toList());
        sync.send(runId, stable, known);
    }
}
