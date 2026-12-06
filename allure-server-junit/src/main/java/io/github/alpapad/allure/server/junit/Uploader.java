package io.github.alpapad.allure.server.junit;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Pushes result files to a run of the server on one daemon thread. {@link #offer(List)} never blocks. The queue
 * holds names only, so memory is bounded. When the queue is full, the file stays in the results folder, which is
 * the spill. A failure never reaches the caller. This class does not import any Allure class.
 */
public final class Uploader {

    private static final System.Logger LOG = System.getLogger(Uploader.class.getName());

    private static final int QUEUE_CAPACITY = 10_000;
    private static final long NEVER_CONNECTED_FLUSH_SECONDS = 10;
    private static final int MAX_BATCH_NAMES = 500;
    private static final int FAILURES_BEFORE_CIRCUIT = 5;
    private static final long CIRCUIT_MILLIS = 60_000;
    private static final long MAX_BACKOFF_MILLIS = 60_000;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,199}");

    private static volatile Uploader replaced;

    /** What to do after a call. */
    private enum Outcome { DONE, RETRY, SKIP, STOP }

    /** A file as it was when it was sent. */
    private static final class Snapshot {
        final String name;
        final long size;
        final long lastModified;

        Snapshot(final String name, final long size, final long lastModified) {
            this.name = name;
            this.size = size;
            this.lastModified = lastModified;
        }
    }

    private static final class Holder {
        static final Uploader INSTANCE = new Uploader(UploaderConfig.fromEnvironment());
    }

    private final UploaderConfig config;
    private final ServerApi api;
    private final StateFile state;
    private final Set<String> sent = ConcurrentHashMap.newKeySet();
    private final ArrayBlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    /** Names that are in the queue, in a batch or in the list of big files. */
    private final AtomicInteger outstanding = new AtomicInteger();
    /** Names that are in flight. A name is in this set from the offer until the upload ends. */
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean dropWarned = new AtomicBoolean();
    private final Object startLock = new Object();
    private final List<Snapshot> snapshots = new ArrayList<>();

    private volatile boolean started;
    private volatile boolean stopped;
    private volatile boolean flushing;
    private volatile long circuitOpenUntil;
    private volatile Thread worker;
    private volatile String runId;
    private boolean outageWarned;

    /** Makes an uploader. A disabled configuration makes an uploader that does nothing. */
    public Uploader(final UploaderConfig config) {
        this.config = config;
        if (config.enabled()) {
            this.api = new ServerApi(config);
            this.state = new StateFile(config.resultsDir, ProcessHandle.current().pid());
        } else {
            this.api = null;
            this.state = null;
        }
        this.runId = config.runId;
    }

    /** The uploader of this JVM. It is made on the first call from the settings of the environment. */
    public static Uploader shared() {
        final Uploader other = replaced;
        return other != null ? other : Holder.INSTANCE;
    }

    /** Replaces the shared uploader. Only tests use this. Null restores the default. */
    static void replaceShared(final Uploader uploader) {
        replaced = uploader;
    }

    /** Queues the files for sending. It never blocks and never throws. */
    public void offer(final List<String> names) {
        try {
            if (!config.enabled() || stopped || names == null) {
                return;
            }
            ensureStarted();
            for (String name : names) {
                if (!accept(name) || !inFlight.add(name)) {
                    continue;
                }
                if (queue.offer(name)) {
                    outstanding.incrementAndGet();
                } else {
                    inFlight.remove(name);
                    if (dropWarned.compareAndSet(false, true)) {
                        LOG.log(System.Logger.Level.WARNING,
                            "Allure server: the upload queue is full. Files stay in {0} and the Gradle plugin "
                                + "sync uploads them.", config.resultsDir);
                    }
                }
            }
        } catch (Throwable t) {
            // A test must never fail because of the client.
        }
    }

    /**
     * Waits until all queued files are sent, or until the time ends, or until the server is not reachable.
     *
     * @return true when nothing is left to send
     */
    public boolean flush(final Duration timeout) {
        try {
            if (!config.enabled() || !started) {
                return true;
            }
            flushing = true;
            final long deadline = System.nanoTime() + timeout.toNanos();
            while (outstanding.get() > 0) {
                if (stopped || circuitOpenUntil > System.currentTimeMillis() || System.nanoTime() > deadline) {
                    return false;
                }
                Thread.sleep(20);
            }
            return !stopped;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Throwable t) {
            return false;
        } finally {
            flushing = false;
        }
    }

    /** Flushes for at most {@code flushTimeoutSeconds}, then stops the thread. It never throws. */
    public void close() {
        try {
            long waitSeconds = config.flushTimeoutSeconds;
            if (runId == null) {
                waitSeconds = Math.min(waitSeconds, NEVER_CONNECTED_FLUSH_SECONDS);
            }
            flush(Duration.ofSeconds(waitSeconds));
            stopped = true;
            final Thread thread = worker;
            if (thread != null) {
                thread.interrupt();
                thread.join(2000);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            // Ignore.
        }
    }

    private void ensureStarted() {
        if (started) {
            return;
        }
        synchronized (startLock) {
            if (started) {
                return;
            }
            sent.addAll(state.load());
            final Thread thread = new Thread(this::run, "allure-server-uploader");
            thread.setDaemon(true);
            worker = thread;
            thread.start();
            try {
                Runtime.getRuntime().addShutdownHook(new Thread(this::close, "allure-server-uploader-close"));
            } catch (IllegalStateException e) {
                // The JVM is already shutting down.
            }
            started = true;
        }
    }

    private boolean accept(final String name) {
        if (name == null || !NAME.matcher(name).matches()
            || "executor.json".equalsIgnoreCase(name) || "ci-executor.json".equalsIgnoreCase(name)) {
            return false;
        }
        final Path file = config.resultsDir.resolve(name);
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try {
            return !sent.contains(StateFile.key(name, Files.size(file), Files.getLastModifiedTime(file).toMillis()));
        } catch (IOException e) {
            return false;
        }
    }

    // ---- worker thread ----

    private void run() {
        final ArrayDeque<String> big = new ArrayDeque<>();
        final List<String> batch = new ArrayList<>();
        boolean single = false;
        int failures = 0;
        while (!stopped) {
            try {
                if (batch.isEmpty()) {
                    single = nextWork(batch, big);
                    if (batch.isEmpty()) {
                        continue;
                    }
                }
                final Outcome outcome = send(batch, single);
                switch (outcome) {
                    case DONE:
                        for (Snapshot s : snapshots) {
                            state.append(s.name, s.size, s.lastModified);
                            sent.add(StateFile.key(s.name, s.size, s.lastModified));
                        }
                        failures = 0;
                        outageWarned = false;
                        finish(batch);
                        break;
                    case SKIP:
                        LOG.log(System.Logger.Level.WARNING, "Allure server: {0} file(s) skipped", batch.size());
                        finish(batch);
                        break;
                    case STOP:
                        stop();
                        break;
                    default:
                        failures++;
                        sleep(failures >= FAILURES_BEFORE_CIRCUIT ? CIRCUIT_MILLIS : backoff(failures));
                        break;
                }
            } catch (InterruptedException e) {
                if (stopped) {
                    return;
                }
            } catch (Throwable t) {
                LOG.log(System.Logger.Level.DEBUG, "Allure server uploader error", t);
                try {
                    sleep(1000);
                } catch (InterruptedException e) {
                    // The loop checks the flag.
                }
            }
        }
    }

    /** Fills the batch. Returns true when the batch is one big file that goes alone. */
    private boolean nextWork(final List<String> batch, final ArrayDeque<String> big) throws InterruptedException {
        if (!big.isEmpty()) {
            batch.add(big.poll());
            return true;
        }
        final String first = queue.poll(200, TimeUnit.MILLISECONDS);
        if (first == null) {
            return false;
        }
        batch.add(first);
        if (sizeOf(first) > config.bigFileBytes) {
            return true;
        }
        long bytes = sizeOf(first);
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(config.batchMillis);
        while (bytes < config.batchBytes && batch.size() < MAX_BATCH_NAMES) {
            final long remainingMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            final String next = queue.poll(Math.max(0, Math.min(remainingMillis, 100)), TimeUnit.MILLISECONDS);
            if (next == null) {
                if (flushing || remainingMillis <= 0 || stopped) {
                    break;
                }
                continue;
            }
            if (sizeOf(next) > config.bigFileBytes) {
                big.add(next);
            } else {
                batch.add(next);
                bytes += sizeOf(next);
            }
        }
        return false;
    }

    private Outcome send(final List<String> batch, final boolean single) {
        snapshots.clear();
        final Outcome open = ensureRun();
        if (open != Outcome.DONE) {
            return open;
        }
        if (single) {
            final String name = batch.get(0);
            final Path file = config.resultsDir.resolve(name);
            final Snapshot snapshot = snapshotOf(name, file);
            if (snapshot == null) {
                return Outcome.DONE;
            }
            final ServerApi.Result result = api.putFile(runId, name, file);
            if (result.ok()) {
                snapshots.add(snapshot);
            }
            return classify(result, true);
        }
        Path zip = null;
        try {
            zip = Files.createTempFile("allure-server-batch-", ".zip");
            writeZip(zip, batch);
            if (snapshots.isEmpty()) {
                return Outcome.DONE;
            }
            final List<Snapshot> included = new ArrayList<>(snapshots);
            final ServerApi.Result result = api.postArchive(runId, zip);
            snapshots.clear();
            if (result.ok()) {
                snapshots.addAll(included);
            }
            return classify(result, true);
        } catch (IOException | RuntimeException e) {
            warnOutage("cannot build a batch: " + e);
            return Outcome.RETRY;
        } finally {
            ServerApi.deleteQuietly(zip);
        }
    }

    private void writeZip(final Path zip, final List<String> batch) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String name : batch) {
                final Path file = config.resultsDir.resolve(name);
                final Snapshot snapshot = snapshotOf(name, file);
                if (snapshot == null) {
                    continue;
                }
                try (InputStream in = Files.newInputStream(file)) {
                    out.putNextEntry(new ZipEntry(name));
                    in.transferTo(out);
                    out.closeEntry();
                    snapshots.add(snapshot);
                } catch (NoSuchFileException e) {
                    // The file was deleted after the check. Send the other files.
                }
            }
        }
    }

    private Snapshot snapshotOf(final String name, final Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return null;
            }
            return new Snapshot(name, Files.size(file), Files.getLastModifiedTime(file).toMillis());
        } catch (IOException e) {
            return null;
        }
    }

    private Outcome ensureRun() {
        if (runId != null) {
            return Outcome.DONE;
        }
        final ServerApi.Result result = api.openRun();
        if (result.ok()) {
            runId = result.text;
            return Outcome.DONE;
        }
        return classify(result, false);
    }

    private Outcome classify(final ServerApi.Result result, final boolean fileLevel) {
        if (result.ok()) {
            return Outcome.DONE;
        }
        final int status = result.status;
        if (status == 401 || status == 403 || status == 404 || status == 409) {
            LOG.log(System.Logger.Level.WARNING,
                "Allure server refused the upload ({0}). The client stops for this JVM.", result);
            return Outcome.STOP;
        }
        if (status == -1 || status >= 500 || status == 408 || status == 429) {
            warnOutage(result.toString());
            return Outcome.RETRY;
        }
        if (fileLevel) {
            return Outcome.SKIP;
        }
        LOG.log(System.Logger.Level.WARNING,
            "Allure server did not open the run ({0}). The client stops for this JVM.", result);
        return Outcome.STOP;
    }

    private void warnOutage(final String reason) {
        if (!outageWarned) {
            outageWarned = true;
            LOG.log(System.Logger.Level.WARNING,
                "Allure server is not reachable ({0}). The results stay in {1}. The client retries.",
                reason, config.resultsDir);
        }
    }

    private void finish(final List<String> batch) {
        outstanding.addAndGet(-batch.size());
        inFlight.removeAll(batch);
        batch.clear();
    }

    private void stop() {
        stopped = true;
        queue.clear();
        inFlight.clear();
        outstanding.set(0);
    }

    private long sizeOf(final String name) {
        try {
            return Files.size(config.resultsDir.resolve(name));
        } catch (IOException e) {
            return 0;
        }
    }

    private static long backoff(final int failures) {
        final long base = Math.min(MAX_BACKOFF_MILLIS, 1000L << Math.min(failures - 1, 6));
        return base + ThreadLocalRandom.current().nextLong(base / 4 + 1);
    }

    private void sleep(final long millis) throws InterruptedException {
        if (millis > 0 && !stopped) {
            if (millis >= CIRCUIT_MILLIS) {
                circuitOpenUntil = System.currentTimeMillis() + millis;
            }
            Thread.sleep(millis);
        }
    }
}
