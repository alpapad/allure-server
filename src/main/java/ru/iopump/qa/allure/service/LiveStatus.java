package ru.iopump.qa.allure.service;

import ru.iopump.qa.allure.entity.RunStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * The live state of a run for the HTTP layer.
 *
 * @param version          the newest live version that has a file, or 0
 * @param resultsInVersion the number of results in that version
 * @param resultsNow       the number of results of the run now
 * @param rendering        true while a live render of the run is queued or running
 * @param reportUuid       the final report of the run, or null
 * @param baseUrl          the base URL that is stored with the run, or null
 */
public record LiveStatus(RunStatus status, int version, Instant renderedAt, long resultsInVersion, long resultsNow,
                         boolean rendering, UUID reportUuid, String baseUrl) {
}
