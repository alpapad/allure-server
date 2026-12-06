package ru.iopump.qa.allure.service;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import com.google.common.base.Preconditions;
import io.qameta.allure.entity.ExecutorInfo;
import jakarta.annotation.Nullable;
import jakarta.annotation.PostConstruct;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.NonNull;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import ru.iopump.qa.allure.config.BrandingService;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.helper.AllureReportGenerator;
import ru.iopump.qa.allure.helper.ServeRedirectHelper;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

import static java.util.Optional.ofNullable;
import static org.apache.commons.io.FileUtils.deleteQuietly;
import static ru.iopump.qa.allure.helper.ExecutorCiPlugin.JSON_FILE_NAME;
import static ru.iopump.qa.allure.helper.Util.join;
import static ru.iopump.qa.allure.service.PathUtil.str;

@Component
@Slf4j
@Transactional
public class JpaReportService {

    @Getter
    private final Path reportsDir;
    private final AllureProperties cfg;
    private final ObjectMapper objectMapper;
    private final AllureReportGenerator reportGenerator;
    private final ServeRedirectHelper redirection;
    private final JpaReportRepository repository;
    private final ResultService resultService;
    private final BrandingService branding;
    private final HistoryService history;
    private final TransactionTemplate transaction;

    /** One lock for each path (one server instance). It serializes the final generations of a path. */
    private final ConcurrentHashMap<String, ReentrantLock> pathLocks = new ConcurrentHashMap<>();

    private final AtomicBoolean init = new AtomicBoolean();

    public JpaReportService(AllureProperties cfg,
                            ObjectMapper objectMapper,
                            JpaReportRepository repository,
                            AllureReportGenerator reportGenerator,
                            ServeRedirectHelper redirection,
                            ResultService resultService,
                            BrandingService branding,
                            HistoryService history,
                            PlatformTransactionManager transactionManager
    ) {
        this.reportsDir = cfg.reports().dirPath();
        this.cfg = cfg;
        this.objectMapper = objectMapper;
        this.repository = repository;
        this.reportGenerator = reportGenerator;
        this.redirection = redirection;
        this.resultService = resultService;
        this.branding = branding;
        this.history = history;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @PostConstruct
    protected void initRedirection() {
        repository.findByActiveTrue().forEach(
            e -> redirection.mapRequestTo(join(cfg.reports().path(), e.getPath()), reportsDir.resolve(e.getUuid().toString()).toString())
        );
    }

    /**
     * Deletes all history rows (trend and test history) of all paths, and the inactive reports with their
     * folders. The folders of the active reports stay.
     *
     * @return the deleted inactive reports
     */
    // Limit (single instance, best effort): this method takes no path lock. A generation that runs at the same
    // time can commit its history rows just after the delete. Those rows stay until the next call.
    public Collection<ReportEntity> clearAllHistory() {
        history.deleteAll();

        final Collection<ReportEntity> entitiesInactive = repository.deleteByActiveFalse();

        // delete the folders of the inactive reports
        entitiesInactive
            .forEach(e -> ReportFiles.deleteQuietly(reportsDir, e.getUuid()));

        return entitiesInactive;
    }

    public void internalDeleteByUUID(UUID uuid) throws IOException {
        repository.deleteById(uuid);
        ReportFiles.delete(reportsDir, uuid);
    }

    /**
     * Delete a single report by UUID. Fails with HTTP 404 if the report does not exist.
     *
     * @param uuid report UUID as string (validated by caller)
     * @return the deleted entity
     * @throws ResponseStatusException 404 if the report is not found
     * @throws IOException             if the report directory cannot be removed
     */
    public ReportEntity deleteByUuid(@NonNull String uuid) throws IOException {
        final UUID id = UUID.fromString(uuid);
        final ReportEntity entity = repository.findOneByUuid(id)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Report '" + uuid + "' not found"));
        repository.deleteById(id);
        ReportFiles.delete(reportsDir, id);
        log.info("Report '{}' deleted", id);
        return entity;
    }

    public Collection<ReportEntity> deleteAll() throws IOException {
        var res = getAll();
        repository.deleteAll();
        FileUtils.deleteDirectory(reportsDir.toFile());
        return res;
    }

    public Collection<ReportEntity> deleteAllOlderThanDate(LocalDateTime date) {
        final Collection<ReportEntity> res = repository.findAllByCreatedDateTimeIsBefore(date);
        res.forEach(e -> {
            repository.deleteById(e.getUuid());
            ReportFiles.deleteQuietly(reportsDir, e.getUuid());
        });
        return res;
    }

    public Collection<ReportEntity> getAll() {
        return repository.findAll(Sort.by("createdDateTime").descending());
    }

    /**
     * On-disk size (bytes) for a legacy report whose persisted {@link ReportEntity#getSize()} is
     * unset (zero). Computed once via a directory walk and backfilled so subsequent renders read
     * the persisted value instead of walking the report directory again. Callers with a non-zero
     * persisted size should use it directly and never reach here.
     *
     * @param uuid report UUID as string
     * @return size in bytes, or 0 when the report or its directory is gone
     */
    public long backfillReportSize(@NonNull String uuid) {
        final UUID id = UUID.fromString(uuid);
        return repository.findOneByUuid(id)
            .map(entity -> {
                final long computedKb = ReportFiles.sizeKB(reportsDir, id);
                if (computedKb > 0L) {
                    entity.setSize(computedKb);
                    repository.saveAndFlush(entity);
                }
                return computedKb * 1024L;
            })
            .orElse(0L);
    }

    @SneakyThrows
    public ReportEntity uploadReport(@NonNull String reportPath,
                                     @NonNull InputStream archiveInputStream,
                                     @Nullable ExecutorInfo executorInfo,
                                     String baseUrl) {

        // New report destination and entity — unzip pre-built report archive into the reports dir
        // (uploadReport consumes an already-generated Allure report, not raw results).
        final Path destination = resultService.unzipAndStore(archiveInputStream, reportsDir);
        final UUID uuid = UUID.fromString(destination.getFileName().toString());
        final boolean hasIndex;
        try (var paths = Files.list(destination)) {
            hasIndex = paths.anyMatch(path -> path.getFileName().toString().equals("index.html"));
        }
        Preconditions.checkArgument(hasIndex, "Uploaded archive is not an Allure Report");

        // Uploaded reports skip generation, so branding is applied here to match generated reports
        // instead of waiting for the next startup sweep. Idempotent (marker-file guarded).
        branding.applyBranding(destination);

        // Find prev report if present
        final Optional<ReportEntity> prevEntity = repository.findByPathOrderByCreatedDateTimeDesc(reportPath)
            .stream()
            .findFirst();

        // Add CI executor information
        var safeExecutorInfo = addExecutionInfo(
            destination,
            executorInfo,
            indexUrl(baseUrl, uuid),
            uuid
        );

        log.info("Report '{}' loaded", destination);

        // An uploaded report writes no history rows (decision of the user, W03). It is shown as it is.
        // Only a generation of the server makes history.

        // New report entity
        final ReportEntity newEntity = ReportEntity.builder()
            .uuid(uuid)
            .path(reportPath)
            .createdDateTime(LocalDateTime.now(ZoneOffset.UTC))
            .url(join(baseUrl, cfg.reports().dir(), uuid.toString()) + "/")
            .level(prevEntity.map(e -> e.getLevel() + 1).orElse(0L))
            .active(true)
            .size(ReportEntity.sizeKB(destination))
            .buildUrl(
                // Взять Build Url
                ofNullable(safeExecutorInfo.getBuildUrl())
                    // Or Build Name
                    .or(() -> ofNullable(safeExecutorInfo.getBuildName()))
                    // Or Executor Name
                    .or(() -> ofNullable(safeExecutorInfo.getName()))
                    // Or Executor Type
                    .orElse(safeExecutorInfo.getType())
            )
            .build();

        // Add request mapping
        redirection.mapRequestTo(newEntity.getPath(), reportsDir.resolve(uuid.toString()).toString());

        // Persist
        handleMaxHistory(newEntity);
        repository.saveAndFlush(newEntity);

        // Disable prev report
        prevEntity.ifPresent(e -> e.setActive(false));

        return newEntity;
    }

    /**
     * Generates a report. This is a FINAL generation: it always writes history. W09 adds the live flag that
     * skips the save.
     *
     * <p>The method does not run in a transaction. The save of the report and of its history has its own
     * transaction, and it ends before the lock of the path is released. So the next generation of the path
     * reads the committed history.
     */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ReportEntity generate(@NonNull String reportPath,
                                 @NonNull List<Path> resultDirs,
                                 boolean clearResults,
                                 @Nullable ExecutorInfo executorInfo,
                                 String baseUrl
    ) throws IOException {
        // Preconditions
        Preconditions.checkArgument(!resultDirs.isEmpty());
        resultDirs.forEach(i -> Preconditions.checkArgument(Files.exists(i), "Result '%s' doesn't exist", i));

        final ReentrantLock lock = pathLocks.computeIfAbsent(reportPath, key -> new ReentrantLock());
        lock.lock();
        try {
            return generateLocked(reportPath, resultDirs, clearResults, executorInfo, baseUrl);
        } finally {
            lock.unlock();
        }
    }

    private ReportEntity generateLocked(String reportPath,
                                        List<Path> resultDirs,
                                        boolean clearResults,
                                        @Nullable ExecutorInfo executorInfo,
                                        String baseUrl
    ) throws IOException {
        // New report destination and entity
        final UUID uuid = UUID.randomUUID();

        // Find prev report if present
        final Collection<ReportEntity> pathReports = repository.findByPathOrderByCreatedDateTimeDesc(reportPath);
        final Optional<ReportEntity> prevEntity = pathReports.stream().findFirst();

        // New report: one zip file, no folder
        final Path destination = ReportFiles.zip(reportsDir, uuid);

        // Add CI executor information
        var safeExecutorInfo = addExecutionInfo(
            resultDirs.get(0),
            executorInfo,
            indexUrl(baseUrl, uuid),
            uuid
        );

        var reportUrl = join(baseUrl, cfg.reports().dir(), uuid.toString()) + "/";
        final Set<UUID> alive = pathReports.stream().map(ReportEntity::getUuid).collect(Collectors.toSet());
        final GeneratedHistory generated;
        Optional<Path> snapshot = Optional.empty();
        try {
            // The history of the path comes from the database. A report that is gone has no link.
            snapshot = history.writeSnapshot(
                reportPath,
                id -> alive.contains(id) ? indexUrl(baseUrl, id) : null,
                reportsDir.resolve("history").resolve(uuid.toString())
            );

            // Add the history to the results if it exists
            final List<Path> resultDirsToGenerate = new ArrayList<>(resultDirs);
            snapshot.ifPresent(resultDirsToGenerate::add);

            // Generate new report with history
            reportGenerator.generate(destination, resultDirsToGenerate, reportUrl);

            log.info("Report '{}' generated according to results '{}'", destination, resultDirsToGenerate);

            // The history that the generator computed. A missing file fails the generation.
            generated = history.readGenerated(destination);
        } catch (RuntimeException e) {
            // A failed generation leaves no zip (the generator already removed its tmp file)
            ReportFiles.deleteQuietly(reportsDir, uuid);
            throw e;
        } finally {

            // Delete tmp history
            snapshot.ifPresent(h -> deleteQuietly(h.toFile()));
            if (clearResults) {
                resultDirs.forEach(r -> deleteQuietly(r.toFile()));
            }
        }

        // New report entity
        final ReportEntity newEntity = ReportEntity.builder()
            .uuid(uuid)
            .path(reportPath)
            .createdDateTime(LocalDateTime.now(ZoneOffset.UTC))
            .url(reportUrl)
            .level(prevEntity.map(e -> e.getLevel() + 1).orElse(0L))
            .active(true)
            .size(ReportEntity.sizeKB(destination))
            .buildUrl(
                // Взять Build Url
                ofNullable(safeExecutorInfo.getBuildUrl())
                    // Or Build Name
                    .or(() -> ofNullable(safeExecutorInfo.getBuildName()))
                    // Or Executor Name
                    .or(() -> ofNullable(safeExecutorInfo.getName()))
                    // Or Executor Type
                    .orElse(safeExecutorInfo.getType())
            )
            .build();

        // Persist: the report and its history in one transaction
        try {
            transaction.executeWithoutResult(status -> {
                repository.saveAndFlush(newEntity);
                history.saveFinalBuild(newEntity, generated, safeExecutorInfo);

                // Disable prev report
                prevEntity.flatMap(e -> repository.findOneByUuid(e.getUuid())).ifPresent(e -> e.setActive(false));
            });
        } catch (RuntimeException e) {
            // Nothing is committed, so the new zip is an orphan. The old reports and the mapping stay as they were.
            ReportFiles.deleteQuietly(reportsDir, uuid);
            throw e;
        }

        // After the commit: the mapping and the retention of the old reports
        // W05 serves the zip of this uuid
        redirection.mapRequestTo(newEntity.getPath(), reportsDir.resolve(uuid.toString()).toString());
        final long levelBefore = newEntity.getLevel();
        handleMaxHistory(newEntity);
        if (newEntity.getLevel() != levelBefore) {
            repository.findOneByUuid(uuid).ifPresent(e -> {
                e.setLevel(newEntity.getLevel());
                repository.save(e);
            });
        }

        return newEntity;
    }

    ///// PRIVATE /////

    //region Private
    private void handleMaxHistory(ReportEntity created) {
        var max = cfg.reports().historyLevel();

        if (created.getLevel() >= max) { // Check reports count in history
            // Get all sorted reports
            var allReports = repository.findByPathOrderByCreatedDateTimeDesc(created.getPath()).stream()
                .filter(e -> !e.getUuid().equals(created.getUuid()))
                .toList();

            // If size more than max history
            if (allReports.size() >= max) {
                log.info("Current report count '{}' exceed max history report count '{}'",
                    allReports.size(),
                    max
                );

                // Delete last after max history
                final var toDelete = allReports.stream().skip(max).toList();
                toDelete.forEach(e -> {
                    log.info("Report '{}' will be deleted", e);
                    ReportFiles.deleteQuietly(reportsDir, e.getUuid());
                    repository.delete(e);
                });

                // Update level (safety)
                created.setLevel(Math.max(created.getLevel() - (long) toDelete.size(), 0L));
            }
        }
    }

    /** The URL of {@code index.html} of a report. The same string is in the {@code executor.json}. */
    private String indexUrl(String baseUrl, UUID uuid) {
        return baseUrl + str(reportsDir.resolve(uuid.toString())) + "/index.html";
    }

    @NotNull
    private ExecutorInfo addExecutionInfo(Path resultPathWithInfo,
                                          ExecutorInfo executor,
                                          String reportUrl,
                                          UUID uuid) throws IOException {

        var executorInfo = ofNullable(executor).orElse(new ExecutorInfo());
        executorInfo.setReportUrl(reportUrl);

        if (StringUtils.isBlank(executorInfo.getName())) {
            executorInfo.setName("Remote executor");
        }
        if (StringUtils.isBlank(executorInfo.getType())) {
            executorInfo.setType("CI");
        }
        if (StringUtils.isBlank(executorInfo.getReportName())) {
            executorInfo.setName("Allure server generated " + LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        }
        if (StringUtils.isBlank(executorInfo.getReportName())) {
            executorInfo.setReportName(uuid.toString());
        }
        final ObjectWriter writer = objectMapper.writerWithDefaultPrettyPrinter();
        final Path executorPath = resultPathWithInfo.resolve(JSON_FILE_NAME);
        writer.writeValue(executorPath.toFile(), executorInfo);
        log.info("Executor information added to '{}' : {}", executorPath, executorInfo);
        return executorInfo;
    }
    //endregion
}
