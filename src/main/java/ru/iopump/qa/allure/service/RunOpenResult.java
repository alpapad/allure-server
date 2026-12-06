package ru.iopump.qa.allure.service;

import ru.iopump.qa.allure.entity.RunEntity;

import java.util.List;

/**
 * Result of open/join.
 *
 * @param run      the run
 * @param created  true when this call made the run
 * @param warnings differences between this request and the stored run
 */
public record RunOpenResult(RunEntity run, boolean created, List<String> warnings) {
}
