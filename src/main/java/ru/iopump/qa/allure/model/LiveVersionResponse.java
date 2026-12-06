package ru.iopump.qa.allure.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.service.LiveStatus;

import java.time.Instant;

import static ru.iopump.qa.allure.helper.Util.join;

/**
 * Answer of {@code GET /allure/runs/{id}/version.json}. The banner of the live report polls it (W10).
 *
 * @param status           the status of the run
 * @param version          the newest live version that has a file, or 0
 * @param renderedAt       the time of the last render start, or null
 * @param resultsInVersion the number of results in that version
 * @param resultsNow       the number of results of the run now
 * @param rendering        true while a live render of the run is queued or running
 * @param reportUrl        the URL of the final report when the run is COMPLETED, else null
 */
@JsonInclude(JsonInclude.Include.ALWAYS)
public record LiveVersionResponse(
    RunStatus status,
    int version,
    Instant renderedAt,
    long resultsInVersion,
    long resultsNow,
    boolean rendering,
    String reportUrl
) {

    /** @param reportsDir value of {@code allure.reports.dir} */
    public static LiveVersionResponse from(LiveStatus live, String reportsDir) {
        final String reportUrl = live.status() == RunStatus.COMPLETED && live.reportUuid() != null
            ? (live.baseUrl() == null ? "/" + join(reportsDir, live.reportUuid()) + "/"
            : join(live.baseUrl(), reportsDir, live.reportUuid()) + "/")
            : null;
        return new LiveVersionResponse(live.status(), live.version(), live.renderedAt(), live.resultsInVersion(),
            live.resultsNow(), live.rendering(), reportUrl);
    }
}
