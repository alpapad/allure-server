package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.helper.LiveReportGenerator;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.LiveMode;
import ru.iopump.qa.allure.properties.RunProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import ru.iopump.qa.allure.repo.RunRepository;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileStore;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static ru.iopump.qa.allure.helper.Util.join;

/**
 * The live render of an OPEN run: a viewer asks, and the service makes a new report version when the run has
 * new files. It makes no render when nobody looks, at most one render at a time for each run, and at most
 * {@code allure.run.live.max-concurrent} renders at a time over all runs.
 *
 * <p>The final render of a run never waits for a live render (W09, AC 3). The class holds none of the things
 * that the final path needs for a long time:
 * <ul>
 *   <li>It has its own executor. It never uses the executor of the completion.</li>
 *   <li>It never calls the completion service, never takes the locks of the completion, and never calls the
 *       final generator. It has its own generator.</li>
 *   <li>The read lock of the run file store is held only while the files are copied. The generation holds no
 *       lock and no database connection.</li>
 *   <li>It checks that the run is OPEN before the copy, after the generation and in the SQL of the publish. A
 *       render that finds a run that is not OPEN deletes its own zip and publishes nothing. The final path does
 *       not cancel or wait for a live render.</li>
 * </ul>
 *
 * <p>The only state that decides single-flight is the map of claims. A claim exists from the start signal
 * until the task ends, so it covers "queued" and "running". No method is {@code @Transactional}.
 *
 * <p>Thread safety: the class is thread safe.
 */
@Slf4j
@Service
public class LiveRenderService {

    private static final String RESULT_SUFFIX = "-result.json";
    private static final String EXECUTOR_FILE = "ci-executor.json";
    /** The zip entry that the banner of the live report reads. */
    static final String LIVE_RUN_FILE = "data/live-run.json";

    private final RunRepository runs;
    private final RunFileStore store;
    private final HistoryService history;
    private final JpaReportRepository reports;
    private final LiveReportGenerator generator;
    private final LiveVersionStore versions;
    private final LiveViewerRegistry viewers;
    private final ObjectMapper mapper;
    private final RunProperties properties;
    private final AllureProperties allureProperties;
    private final Clock clock;
    private final ExecutorService executor;

    /** One entry for each run that has a render queued or running. */
    private final ConcurrentHashMap<UUID, Boolean> claims = new ConcurrentHashMap<>();

    public LiveRenderService(RunRepository runs, RunFileStore store, HistoryService history,
                             JpaReportRepository reports, LiveReportGenerator generator, LiveVersionStore versions,
                             LiveViewerRegistry viewers, ObjectMapper mapper, RunProperties properties,
                             AllureProperties allureProperties, Clock clock,
                             @Qualifier("liveRenderExecutor") ExecutorService executor) {
        this.runs = runs;
        this.store = store;
        this.history = history;
        this.reports = reports;
        this.generator = generator;
        this.versions = versions;
        this.viewers = viewers;
        this.mapper = mapper;
        this.properties = properties;
        this.allureProperties = allureProperties;
        this.clock = clock;
        this.executor = executor;
    }

    ///// SIGNAL /////

    /**
     * A viewer asks for the live report of a run. For an OPEN run with live enabled the call records the look and
     * starts a render when the policy allows it. The call never waits for a render and writes nothing to the
     * database.
     *
     * @return the live state, or empty when the run does not exist or live is not enabled (nothing is recorded)
     */
    public Optional<LiveStatus> signal(UUID runId) {
        final RunEntity run = runs.findById(runId).orElse(null);
        if (run == null || !run.isLiveEnabled()) {
            return Optional.empty();
        }
        if (run.getStatus() == RunStatus.OPEN) {
            final Instant now = clock.instant();
            viewers.touch(runId, now);
            submitIfAllowed(run, now, Duration.ofSeconds(properties.getLive().getViewerWindowSeconds()));
        }
        return Optional.of(describe(run));
    }

    /** The live state of a run like {@link #signal}, but without a look and without a start. */
    public Optional<LiveStatus> status(UUID runId) {
        return runs.findById(runId).filter(RunEntity::isLiveEnabled).map(this::describe);
    }

    private LiveStatus describe(RunEntity run) {
        final int version = versions.latest(run.getId(), run.getLiveVersion()).orElse(0);
        return new LiveStatus(run.getStatus(), version, run.getLiveRenderedAt(),
            version == 0 ? 0 : run.getLiveResults(), run.getResultCount(), claims.containsKey(run.getId()),
            run.getReportUuid(), run.getBaseUrl());
    }

    ///// KEEP WARM /////

    @Scheduled(fixedDelayString = "${allure.run.live.keep-warm-interval-seconds:30}",
        initialDelayString = "${allure.run.live.keep-warm-interval-seconds:30}", timeUnit = TimeUnit.SECONDS)
    void scheduledKeepWarm() {
        keepWarm();
    }

    /**
     * The keep-warm mode: renders a dirty run again when a viewer looked inside the keep-warm window, also when
     * nobody asks now. It returns at once when the mode is off. It never renders a clean run.
     */
    public void keepWarm() {
        final RunProperties.Live live = properties.getLive();
        if (!live.isKeepWarm()) {
            return;
        }
        final Instant now = clock.instant();
        final Duration window = Duration.ofMinutes(live.getKeepWarmWindowMinutes());
        for (Map.Entry<UUID, Instant> look : viewers.snapshot().entrySet()) {
            if (Duration.between(look.getValue(), now).compareTo(window) > 0) {
                continue;
            }
            try {
                final RunEntity run = runs.findById(look.getKey()).orElse(null);
                if (run != null && run.isLiveEnabled() && run.getStatus() == RunStatus.OPEN) {
                    submitIfAllowed(run, now, window);
                }
            } catch (RuntimeException e) {
                log.warn("Run {}: the keep-warm check failed: {}", look.getKey(), e.toString());
            }
        }
        viewers.prune(now.minus(window));
    }

    ///// START /////

    private void submitIfAllowed(RunEntity run, Instant now, Duration window) {
        final UUID runId = run.getId();
        final Instant lastLook = viewers.lastLook(runId).orElse(null);
        if (!LiveRenderPolicy.shouldRender(run, lastLook, now, window, properties.getLive())) {
            log.debug("Run {}: no live render is needed now", runId);
            return;
        }
        if (claims.putIfAbsent(runId, Boolean.TRUE) != null) {
            log.debug("Run {}: a live render is queued or running", runId);
            return;
        }
        try {
            executor.execute(new RenderTask(runId, lastLook, window));
        } catch (RejectedExecutionException e) {
            claims.remove(runId);
            log.warn("Run {}: the live render executor refuses the task", runId);
        }
    }

    /** One queued render. The queue gives the task of the newest viewer first. */
    private final class RenderTask implements Runnable, Comparable<RenderTask> {
        private final UUID runId;
        private final Instant lastLook;
        private final Duration window;

        private RenderTask(UUID runId, Instant lastLook, Duration window) {
            this.runId = runId;
            this.lastLook = lastLook;
            this.window = window;
        }

        @Override
        public void run() {
            try {
                render(runId, lastLook, window);
            } catch (RuntimeException e) {
                log.error("Run {}: the live render stopped with an unexpected error", runId, e);
            } finally {
                claims.remove(runId);
            }
        }

        @Override
        public int compareTo(RenderTask other) {
            return other.lastLook.compareTo(lastLook);
        }
    }

    ///// RENDER /////

    private void render(UUID runId, Instant lastLook, Duration window) {
        Path dir = null;
        Path historyDir = null;
        Instant t0 = null;
        long startNanos = 0;
        int n = 0;
        boolean published = false;
        try {
            final RunEntity run = runs.findById(runId).orElse(null);
            if (run == null || run.getStatus() != RunStatus.OPEN || !run.isLiveEnabled()
                || run.getResultCount() <= 0) {
                log.info("Run {}: the live render is skipped, the run is not OPEN or has no result", runId);
                return;
            }
            t0 = clock.instant();
            // The policy was checked on a run read before the claim. Check it again on the fresh run.
            if (!LiveRenderPolicy.shouldRender(run, lastLook, t0, window, properties.getLive())) {
                log.debug("Run {}: the live render is skipped, the policy does not allow it now", runId);
                t0 = null;
                return;
            }
            startNanos = System.nanoTime();
            versions.sweepTmp(runId);
            n = Math.max(run.getLiveVersion(), versions.highestNumber(runId)) + 1;
            // The mode is read at each render.
            final LiveMode mode = properties.getLive().getMode();
            final boolean incremental = mode == LiveMode.INCREMENTAL;
            Files.createDirectories(properties.getTmpDir());
            dir = Files.createTempDirectory(properties.getTmpDir(), "live-" + runId + "-");
            if (incremental) {
                // Placeholders take no disk space on most file systems. Only the real copies count.
                ensureDiskSpace(0);
                final RunFileStore.Materialized copied = store.materialize(runId, dir, LiveRenderService::isRealCopy);
                ensureDiskSpace(copied.bytes());
            } else {
                ensureDiskSpace(run.getByteCount());
                store.materialize(runId, dir);
            }

            final RunEntity fresh = runs.findById(runId).orElse(run);
            final long results = countResults(dir);
            writeExecutorInfo(dir, fresh, n);

            final List<Path> dirs = new ArrayList<>();
            dirs.add(dir);
            historyDir = Files.createTempDirectory(properties.getTmpDir(), "live-history-" + runId + "-");
            writeHistory(fresh, historyDir).ifPresent(dirs::add);

            log.info("Run {}: live render of version {} starts, {} results", runId, n, results);
            versions.ensureDir(runId);
            final Path zip = versions.zipPath(runId, n);
            generator.generate(zip, dirs, Map.of(LIVE_RUN_FILE, liveRunJson(runId, n, results, t0)), mode);
            if (!Files.isRegularFile(zip)) {
                throw new IllegalStateException("the live generator made no zip file");
            }

            if (runs.findStatusById(runId).orElse(null) != RunStatus.OPEN) {
                log.info("Run {}: the run is not OPEN any more, the live version {} is deleted", runId, n);
                versions.delete(runId, n);
                return;
            }
            final long ms = elapsedMillis(startNanos);
            if (runs.publishLive(runId, n, t0, ms, results, lastLook) == 1) {
                published = true;
                final RunProperties.Live liveProps = properties.getLive();
                // Age retention is for the incremental mode only. In the full mode a viewer on a deleted version
                // is served from the newest version (the fallback), so the count bound is enough.
                versions.deleteOlder(runId, liveProps.getKeepVersions(),
                    incremental ? clock.instant().minus(Duration.ofMinutes(liveProps.getKeepMinutes())) : null);
                log.info("Run {}: live version {} is published, {} results, {} ms", runId, n, results, ms);
            } else {
                log.warn("Run {}: the publish of the live version {} changed nothing, the version is deleted", runId, n);
                versions.delete(runId, n);
            }
        } catch (RunStorageFullException e) {
            log.warn("Run {}: no room for a live render: {}", runId, e.getMessage());
            failed(runId, n, published, t0, startNanos);
        } catch (IOException | UncheckedIOException e) {
            log.warn("Run {}: the live render failed: {}", runId, e.toString());
            failed(runId, n, published, t0, startNanos);
        } catch (RuntimeException e) {
            log.error("Run {}: the live render failed", runId, e);
            failed(runId, n, published, t0, startNanos);
        } finally {
            if (dir != null) {
                deleteTree(dir);
            }
            if (historyDir != null) {
                deleteTree(historyDir);
            }
        }
    }

    private static final Set<String> GLOBAL_FILES = Set.of("categories.json", "executor.json", "ci-executor.json");
    private static final List<String> READ_SUFFIXES = List.of("-result.json", "-container.json", "-testsuite.json", ".xml", ".properties");

    /**
     * Incremental mode: true for a file that the generator reads in full: the results, the containers, the XML and
     * properties files, the global files, and each file in a folder (for example {@code history/}). Every other file
     * (an attachment) is a placeholder. The generator reads only the size and the first 1024 bytes of an attachment.
     * The measurement (W15) showed that a size rule (copy small files) costs the gain: the attachments of a real run
     * are small, and the copy of many small files is the cost.
     */
    public static boolean isRealCopy(RunFileStore.StoredFile file) {
        final String name = file.name();
        return GLOBAL_FILES.contains(name) || name.indexOf('/') >= 0
            || READ_SUFFIXES.stream().anyMatch(name::endsWith);
    }

    /** A failed render keeps the old version. It counts for the interval (live_attempted_at), so the failure is not repeated at once. The run stays dirty. */
    private void failed(UUID runId, int n, boolean published, Instant t0, long startNanos) {
        if (t0 == null) {
            return;
        }
        if (n > 0 && !published) {
            versions.delete(runId, n);
        }
        try {
            runs.touchLiveAttempt(runId, t0, elapsedMillis(startNanos));
        } catch (RuntimeException e) {
            log.warn("Run {}: the failed live render cannot be recorded: {}", runId, e.toString());
        }
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private static long countResults(Path dir) throws IOException {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(RESULT_SUFFIX) && Files.isRegularFile(p))
                .count();
        }
    }

    /** The content of {@code data/live-run.json}: the data that the banner shows. The status is for information. */
    private byte[] liveRunJson(UUID runId, int version, long results, Instant renderedAt) {
        final Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("runId", runId.toString());
        data.put("version", version);
        data.put("results", results);
        data.put("renderedAt", renderedAt.toString());
        data.put("status", RunStatus.OPEN.name());
        return mapper.writeValueAsBytes(data);
    }

    /** Writes the executor file. The report name has the mark "(live)". */
    private void writeExecutorInfo(Path dir, RunEntity run, int n) throws IOException {
        final ExecutorInfo info = RunExecutorInfos.toExecutorInfo(run, mapper, false);
        final String path = join("allure/runs", run.getId(), "v" + n) + "/";
        info.setReportUrl(StringUtils.isBlank(run.getBaseUrl()) ? "/" + path : join(run.getBaseUrl(), path) + "/");
        if (StringUtils.isBlank(info.getName())) {
            info.setName("Remote executor");
        }
        if (StringUtils.isBlank(info.getType())) {
            info.setType("CI");
        }
        final String name = StringUtils.isBlank(info.getReportName())
            ? run.getPath() + " #" + run.getExternalId()
            : info.getReportName();
        info.setReportName(name + " (live)");
        mapper.writerWithDefaultPrettyPrinter().writeValue(dir.resolve(EXECUTOR_FILE).toFile(), info);
    }

    /** The history of the path from the database. It is a read only call: a live render writes no history. */
    private Optional<Path> writeHistory(RunEntity run, Path historyDir) throws IOException {
        final Set<UUID> alive = reports.findByPathOrderByCreatedDateTimeDesc(run.getPath()).stream()
            .map(ReportEntity::getUuid).collect(Collectors.toSet());
        final String base = run.getBaseUrl();
        final String reportsDir = allureProperties.reports().dir();
        return history.writeSnapshot(run.getPath(),
            id -> alive.contains(id) ? JpaReportService.indexUrl(base, reportsDir, id) : null, historyDir);
    }

    private void ensureDiskSpace(long needed) throws IOException {
        Path existing = properties.getTmpDir().toAbsolutePath();
        while (existing != null && !Files.exists(existing)) {
            existing = existing.getParent();
        }
        if (existing == null) {
            return;
        }
        final FileStore fileStore = Files.getFileStore(existing);
        final long required = needed + properties.getMinFreeBytes();
        if (fileStore.getUsableSpace() < (required < 0 ? Long.MAX_VALUE : required)) {
            throw new RunStorageFullException("Free space is below the limit for a live render");
        }
    }

    private static void deleteTree(Path root) {
        if (!Files.exists(root)) {
            return;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path folder, IOException exc) throws IOException {
                    Files.delete(folder);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.warn("Cannot delete the folder '{}': {}", root.toAbsolutePath(), e.toString());
        }
    }
}
