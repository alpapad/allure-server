package ru.iopump.qa.allure.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static ru.iopump.qa.allure.helper.Util.join;

/**
 * Answer that describes a run (design 10.3).
 */
public record RunResponse(
    UUID runId,
    String path,
    String externalId,
    RunStatus status,
    int expectedBatches,
    int doneBatches,
    long files,
    long results,
    long bytes,
    String liveUrl,
    int liveVersion,
    Instant liveRenderedAt,
    UUID reportUuid,
    String reportUrl,
    int reportCount,
    String latestUrl,
    Instant createdAt,
    Instant lastFileAt,
    @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> warnings
) {

    /**
     * Maps a run. The URLs are built from the base URL that is stored with the run.
     *
     * @param reportsDir  value of {@code allure.reports.dir}
     * @param reportsPath value of {@code allure.reports.path}
     */
    public static RunResponse from(RunEntity run, List<String> warnings, String reportsDir, String reportsPath) {
        final String base = run.getBaseUrl();
        final String liveUrl = run.isLiveEnabled() && base != null
            ? join(base, "allure/runs", run.getId()) + "/"
            : null;
        final String reportUrl = run.getReportUuid() != null && base != null
            ? join(base, reportsDir, run.getReportUuid()) + "/"
            : null;
        final String latestUrl = base == null ? null : join(base, reportsPath, run.getPath());
        return new RunResponse(run.getId(), run.getPath(), run.getExternalId(), run.getStatus(),
            run.getExpectedBatches(), run.getDoneBatches(), run.getFileCount(), run.getResultCount(),
            run.getByteCount(), liveUrl, run.getLiveVersion(), run.getLiveRenderedAt(), run.getReportUuid(),
            reportUrl, run.getReportCount(), latestUrl, run.getCreatedAt(), run.getLastFileAt(),
            warnings == null ? List.of() : warnings);
    }
}
