package ru.iopump.qa.allure.service;

import tools.jackson.databind.JsonNode;

/**
 * The five history files that the generator wrote in the folder {@code history} of a report.
 *
 * @param historyJson        content of {@code history.json}: a map of {@code history_id} to statistic and items
 * @param historyTrend       content of {@code history-trend.json}: an array, newest first
 * @param durationTrend      content of {@code duration-trend.json}: an array, newest first
 * @param retryTrend         content of {@code retry-trend.json}: an array, newest first
 * @param categoriesTrend    content of {@code categories-trend.json}: an array, newest first
 * @param executorBuildOrder the {@code buildOrder} of the {@code executor.json} of the client (item 0 of the
 *                           history trend). It can be null.
 */
public record GeneratedHistory(JsonNode historyJson,
                               JsonNode historyTrend,
                               JsonNode durationTrend,
                               JsonNode retryTrend,
                               JsonNode categoriesTrend,
                               Long executorBuildOrder) {
}
