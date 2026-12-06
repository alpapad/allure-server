package ru.iopump.qa.allure.web;

import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;

import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * View model of one row of the runs grid at {@code /app/runs}. All text is prepared here, so the template has no
 * logic. The batches show as "done/expected", and expected is "?" when the client did not tell it.
 */
public record RunRow(
    String id,
    String path,
    String externalId,
    String status,
    String results,
    String batches,
    String updated,
    String liveUrl,
    String reportUrl,
    boolean canAbort,
    boolean canComplete
) {

    private static final DateTimeFormatter TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC);

    /** @param reportsDir value of {@code allure.reports.dir}, used for the link to the final report */
    public static RunRow from(RunEntity run, String reportsDir) {
        final RunStatus status = run.getStatus();
        final String expected = run.getExpectedBatches() <= 0 ? "?" : String.valueOf(run.getExpectedBatches());
        final String liveUrl = run.isLiveEnabled() && run.getLiveVersion() > 0 && status == RunStatus.OPEN
            ? "/allure/runs/" + run.getId() + "/" : "";
        final String reportUrl = run.getReportUuid() == null ? ""
            : "/" + trimSlashes(reportsDir) + "/" + run.getReportUuid() + "/";
        return new RunRow(
            run.getId().toString(),
            run.getPath(),
            run.getExternalId(),
            status.name(),
            String.valueOf(run.getResultCount()),
            run.getDoneBatches() + "/" + expected,
            run.getUpdatedAt() == null ? "" : TIME.format(run.getUpdatedAt()),
            liveUrl,
            reportUrl,
            status == RunStatus.OPEN || status == RunStatus.COMPLETING || status == RunStatus.FAILED,
            status == RunStatus.OPEN || status == RunStatus.FAILED);
    }

    private static String trimSlashes(String value) {
        if (value == null) {
            return "";
        }
        int from = 0;
        int to = value.length();
        while (from < to && value.charAt(from) == '/') {
            from++;
        }
        while (to > from && value.charAt(to - 1) == '/') {
            to--;
        }
        return value.substring(from, to);
    }
}
