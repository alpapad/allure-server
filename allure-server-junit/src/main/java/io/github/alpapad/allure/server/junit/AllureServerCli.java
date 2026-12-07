package io.github.alpapad.allure.server.junit;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Command line tool for CI jobs that cannot use JUnit or Gradle. Run it with
 * {@code java -jar allure-server-junit.jar <command>}. Commands: {@code watch}, {@code sync},
 * {@code batch-done} and {@code complete}. This class does not import any Allure class.
 * It has no static state: each command makes its own {@link Uploader} and {@link ServerApi}.
 */
public final class AllureServerCli {

    private static final long POLL_MILLIS = 2000;
    private static final int DEFAULT_WAIT_SECONDS = 120;
    private static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern STATUS = Pattern.compile("\"status\"\\s*:\\s*\"([A-Z_]+)\"");
    private static final Pattern REPORT_URL = Pattern.compile("\"reportUrl\"\\s*:\\s*\"([^\"]+)\"");
    private static final List<String> EXTERNAL_ID_VARIABLES =
        List.of("BITBUCKET_BUILD_NUMBER", "GITHUB_RUN_ID", "CI_PIPELINE_ID");
    private static final Set<String> VALUE_OPTIONS = Set.of("--url", "--token", "--path", "--external-id",
        "--batch", "--expected-batches", "--live", "--dir", "--stop-file", "--wait");
    private static final Set<String> FLAG_OPTIONS = Set.of("--fail-on-error");

    private AllureServerCli() {
    }

    public static void main(final String[] args) {
        final int code = run(args, System::getenv, System.out, System.err);
        if (shuttingDown()) {
            // A signal stopped the tool. System.exit would block inside the shutdown, so return.
            return;
        }
        System.exit(code);
    }

    /** True when the JVM is already shutting down. The probe hook is removed at once when it is added. */
    private static boolean shuttingDown() {
        final Thread probe = new Thread(() -> { });
        try {
            Runtime.getRuntime().addShutdownHook(probe);
            Runtime.getRuntime().removeShutdownHook(probe);
            return false;
        } catch (IllegalStateException e) {
            return true;
        }
    }

    /**
     * Runs one command. It never calls {@code System.exit}.
     *
     * @param env the source of the environment variables
     * @return 0 for success, 1 for a server problem with {@code --fail-on-error}, 2 for a usage error
     */
    public static int run(final String[] args, final Function<String, String> env, final PrintStream out,
                          final PrintStream err) {
        boolean failOnError = false;
        try {
            if (args == null || args.length == 0) {
                usage(err);
                return 2;
            }
            final String command = args[0];
            if ("--help".equals(command) || "-h".equals(command) || "help".equals(command)) {
                usage(out);
                return 0;
            }
            final Options options = parse(args);
            failOnError = options.flag("--fail-on-error");
            final Settings settings = settings(command, options, env);
            switch (command) {
                case "watch":
                    return watch(settings, options.value("--stop-file"), out, err);
                case "sync":
                    return sync(settings, out, err);
                case "batch-done":
                    return batchDone(settings, out, err);
                case "complete":
                    return complete(settings, waitSeconds(options), out, err);
                default:
                    throw new UsageException("unknown command: " + command);
            }
        } catch (UsageException e) {
            err.println("allure-server: " + e.getMessage());
            err.println("Run with --help to see the usage.");
            return 2;
        } catch (RuntimeException e) {
            err.println("allure-server: unexpected error: " + e);
            return failOnError ? 1 : 0;
        }
    }

    // ---- commands ----

    private static int sync(final Settings settings, final PrintStream out, final PrintStream err) {
        final boolean sent = syncFolder(settings, err);
        out.println("sync done: " + settings.dir);
        return sent || !settings.failOnError ? 0 : 1;
    }

    private static int batchDone(final Settings settings, final PrintStream out, final PrintStream err) {
        final boolean sent = syncFolder(settings, err);
        final ServerApi api = new ServerApi(settings.config());
        final ServerApi.Result open = api.openRun();
        boolean ok = sent;
        if (!open.ok()) {
            err.println("allure-server: cannot open the run: " + open);
            ok = false;
        } else {
            out.println("runId " + open.text);
            final ServerApi.Result done = api.batchDone(open.text, settings.batch);
            if (done.ok()) {
                out.println("batch " + settings.batch + " done" + describe(done.text));
            } else {
                err.println("allure-server: batch done failed: " + done);
                ok = false;
            }
        }
        return ok || !settings.failOnError ? 0 : 1;
    }

    private static int complete(final Settings settings, final int waitSeconds, final PrintStream out,
                                final PrintStream err) {
        final ServerApi api = new ServerApi(settings.config());
        final ServerApi.Result open = api.openRun();
        if (!open.ok()) {
            err.println("allure-server: cannot open the run: " + open);
            return settings.failOnError ? 1 : 0;
        }
        out.println("runId " + open.text);
        final ServerApi.Result done = api.complete(open.text, waitSeconds);
        if (!done.ok()) {
            err.println("allure-server: complete failed: " + done);
            return settings.failOnError ? 1 : 0;
        }
        out.println("complete" + describe(done.text));
        return 0;
    }

    private static int watch(final Settings settings, final String stopFileName, final PrintStream out,
                             final PrintStream err) {
        final Path stopFile = stopFileName == null ? null : Path.of(stopFileName);
        final AtomicBoolean stop = new AtomicBoolean();
        final CountDownLatch done = new CountDownLatch(1);
        final Thread hook = new Thread(() -> {
            stop.set(true);
            try {
                done.await(FLUSH_TIMEOUT.toMillis() + 10_000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "allure-server-cli-stop");
        boolean hookAdded = false;
        try {
            Runtime.getRuntime().addShutdownHook(hook);
            hookAdded = true;
        } catch (IllegalStateException e) {
            // The JVM is already shutting down.
        }
        final Uploader uploader = new Uploader(settings.config());
        out.println("watching " + settings.dir);
        boolean sent;
        try {
            final Map<String, String> previous = new HashMap<>();
            final Map<String, String> offered = new HashMap<>();
            while (!stop.get()) {
                final Map<String, String> current = signatures(settings.dir);
                final List<String> stable = new ArrayList<>();
                for (Map.Entry<String, String> entry : current.entrySet()) {
                    final String name = entry.getKey();
                    if (entry.getValue().equals(previous.get(name)) && !entry.getValue().equals(offered.get(name))) {
                        stable.add(name);
                        offered.put(name, entry.getValue());
                    }
                }
                uploader.offer(stable);
                previous.clear();
                previous.putAll(current);
                if (stopFile != null && Files.exists(stopFile)) {
                    break;
                }
                pause(stop);
            }
            uploader.offer(new ArrayList<>(signatures(settings.dir).keySet()));
            sent = uploader.flush(FLUSH_TIMEOUT);
        } finally {
            uploader.close();
            done.countDown();
            if (hookAdded) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // The JVM is already shutting down.
                }
            }
        }
        if (!sent) {
            err.println("allure-server: some files are not sent. They stay in " + settings.dir);
        }
        out.println("watch done");
        return sent || !settings.failOnError ? 0 : 1;
    }

    // ---- helpers ----

    /** Offers all files of the folder, waits, and closes the uploader. Returns false when a file is not sent. */
    private static boolean syncFolder(final Settings settings, final PrintStream err) {
        final Uploader uploader = new Uploader(settings.config());
        try {
            uploader.offer(new ArrayList<>(signatures(settings.dir).keySet()));
            final boolean sent = uploader.flush(FLUSH_TIMEOUT);
            if (!sent) {
                err.println("allure-server: some files are not sent. They stay in " + settings.dir);
            }
            return sent;
        } finally {
            uploader.close();
        }
    }

    /** Name to "size:lastModified" of each regular file in the folder. No recursion. */
    private static Map<String, String> signatures(final Path dir) {
        final Map<String, String> result = new HashMap<>();
        if (!Files.isDirectory(dir)) {
            return result;
        }
        try (Stream<Path> files = Files.list(dir)) {
            final List<Path> list = files.collect(Collectors.toList());
            for (Path file : list) {
                try {
                    if (Files.isRegularFile(file)) {
                        result.put(file.getFileName().toString(),
                            Files.size(file) + ":" + Files.getLastModifiedTime(file).toMillis());
                    }
                } catch (IOException e) {
                    // The file went away. The next scan finds the new state.
                }
            }
        } catch (IOException | RuntimeException e) {
            // A folder that cannot be listed now is tried again at the next scan.
        }
        return result;
    }

    private static void pause(final AtomicBoolean stop) {
        final long end = System.currentTimeMillis() + POLL_MILLIS;
        while (!stop.get() && System.currentTimeMillis() < end) {
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                stop.set(true);
            }
        }
    }

    private static String describe(final String body) {
        final StringBuilder text = new StringBuilder();
        final Matcher status = STATUS.matcher(body == null ? "" : body);
        if (status.find()) {
            text.append(" status ").append(status.group(1));
        }
        final Matcher url = REPORT_URL.matcher(body == null ? "" : body);
        if (url.find()) {
            text.append(" reportUrl ").append(url.group(1));
        }
        return text.toString();
    }

    private static int waitSeconds(final Options options) {
        final String value = options.value("--wait");
        if (value == null) {
            return DEFAULT_WAIT_SECONDS;
        }
        if (!value.matches("\\d{1,6}")) {
            throw new UsageException("--wait needs a number of seconds");
        }
        return Integer.parseInt(value);
    }

    private static Options parse(final String[] args) {
        final Map<String, String> values = new HashMap<>();
        final Set<String> flags = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            String name = args[i];
            String value = null;
            final int equals = name.indexOf('=');
            if (name.startsWith("--") && equals > 0) {
                value = name.substring(equals + 1);
                name = name.substring(0, equals);
            }
            if (FLAG_OPTIONS.contains(name) && value == null) {
                flags.add(name);
            } else if (VALUE_OPTIONS.contains(name)) {
                if (value == null) {
                    if (i + 1 >= args.length) {
                        throw new UsageException("option " + name + " needs a value");
                    }
                    value = args[++i];
                }
                values.put(name, value);
            } else {
                throw new UsageException("unknown option: " + name);
            }
        }
        return new Options(values, flags);
    }

    private static Settings settings(final String command, final Options options,
                                     final Function<String, String> env) {
        if (!Set.of("watch", "sync", "batch-done", "complete").contains(command)) {
            throw new UsageException("unknown command: " + command);
        }
        final String url = first(options.value("--url"), env.apply("ALLURE_SERVER_URL"));
        final String token = first(options.value("--token"), env.apply("ALLURE_SERVER_TOKEN"));
        final String path = first(options.value("--path"));
        String externalId = first(options.value("--external-id"));
        for (int i = 0; externalId == null && i < EXTERNAL_ID_VARIABLES.size(); i++) {
            externalId = first(env.apply(EXTERNAL_ID_VARIABLES.get(i)));
        }
        final String batch = first(options.value("--batch"), env.apply("BITBUCKET_PARALLEL_STEP"), "0");
        final String expected = first(options.value("--expected-batches"), env.apply("BITBUCKET_PARALLEL_STEP_COUNT"));
        require(url, "the server URL (--url or ALLURE_SERVER_URL)");
        require(token, "the API token (ALLURE_SERVER_TOKEN or --token)");
        require(path, "the report path (--path)");
        require(externalId, "the external id (--external-id or BITBUCKET_BUILD_NUMBER)");
        if (expected != null && !expected.matches("\\d{1,9}")) {
            throw new UsageException("--expected-batches needs a number");
        }
        final String liveValue = first(options.value("--live"), env.apply("ALLURE_SERVER_LIVE"));
        if (options.value("--live") != null && !"true".equalsIgnoreCase(liveValue)
            && !"false".equalsIgnoreCase(liveValue)) {
            throw new UsageException("--live needs true or false");
        }
        // An unknown value of the variable means true, as in UploaderConfig.
        final boolean live = !"false".equalsIgnoreCase(liveValue);
        final String dir = first(options.value("--dir"), "allure-results");
        return new Settings(url, token, path, externalId, batch, expected, live, Path.of(dir).toAbsolutePath(),
            options.flag("--fail-on-error"));
    }

    private static void require(final String value, final String what) {
        if (value == null) {
            throw new UsageException("missing " + what);
        }
    }

    private static String first(final String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static void usage(final PrintStream stream) {
        stream.println("Usage: java -jar allure-server-junit.jar <command> [options]");
        stream.println();
        stream.println("Commands:");
        stream.println("  watch [--stop-file FILE]  send result files while they are written, until FILE exists");
        stream.println("  sync                      send every file of the results folder");
        stream.println("  batch-done                sync, then tell the server that this batch is done");
        stream.println("  complete [--wait N]       complete the run and wait for the report (default 120 s)");
        stream.println();
        stream.println("Options (default in brackets):");
        stream.println("  --url URL                 server URL [ALLURE_SERVER_URL]");
        stream.println("  --token TOKEN             API token [ALLURE_SERVER_TOKEN]. Prefer the variable:");
        stream.println("                            a command line is visible in the process list");
        stream.println("  --path A/B                report path, required");
        stream.println("  --external-id ID          id of the CI build [BITBUCKET_BUILD_NUMBER, GITHUB_RUN_ID, CI_PIPELINE_ID]");
        stream.println("  --batch ID                batch id [BITBUCKET_PARALLEL_STEP, else 0]");
        stream.println("  --expected-batches N      number of batches [BITBUCKET_PARALLEL_STEP_COUNT]");
        stream.println("  --live true|false         open the run with a live report [ALLURE_SERVER_LIVE, else true]");
        stream.println("                            the server reads it only when the run is created");
        stream.println("  --dir DIR                 results folder [allure-results]");
        stream.println("  --fail-on-error           exit 1 when the server call fails. Without it the exit code is 0");
        stream.println();
        stream.println("Exit codes: 0 success, 1 server problem with --fail-on-error, 2 usage error.");
    }

    // ---- value classes ----

    private static final class UsageException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        UsageException(final String message) {
            super(message);
        }
    }

    private static final class Options {
        private final Map<String, String> values;
        private final Set<String> flags;

        Options(final Map<String, String> values, final Set<String> flags) {
            this.values = values;
            this.flags = flags;
        }

        String value(final String name) {
            return values.get(name);
        }

        boolean flag(final String name) {
            return flags.contains(name);
        }
    }

    private static final class Settings {
        private final String url;
        private final String token;
        private final String path;
        private final String externalId;
        private final String batch;
        private final String expectedBatches;
        private final boolean live;
        private final Path dir;
        private final boolean failOnError;

        Settings(final String url, final String token, final String path, final String externalId,
                 final String batch, final String expectedBatches, final boolean live, final Path dir,
                 final boolean failOnError) {
            this.url = url;
            this.token = token;
            this.path = path;
            this.externalId = externalId;
            this.batch = batch;
            this.expectedBatches = expectedBatches;
            this.live = live;
            this.dir = dir;
            this.failOnError = failOnError;
        }

        /** A new configuration for each command. Nothing is shared. */
        UploaderConfig config() {
            return UploaderConfig.builder()
                .url(url).token(token).path(path).externalId(externalId).batch(batch)
                .expectedBatches(expectedBatches).live(live).resultsDir(dir).build();
        }
    }
}
