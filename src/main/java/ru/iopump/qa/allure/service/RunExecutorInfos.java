package ru.iopump.qa.allure.service;

import io.qameta.allure.entity.ExecutorInfo;
import lombok.extern.slf4j.Slf4j;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.model.RunOpenRequest;
import tools.jackson.databind.ObjectMapper;

/**
 * Makes the {@link ExecutorInfo} of a report from the executor info that is stored with a run. The final report
 * and the live render use it, so the conversion exists once.
 *
 * <p>Thread safety: the class has no state.
 */
@Slf4j
final class RunExecutorInfos {

    private RunExecutorInfos() {
    }

    /**
     * Converts the stored JSON text of a run. A text that cannot be read is ignored.
     *
     * @param incomplete when true, the report name gets the mark {@link RunCompletionService#INCOMPLETE_MARK}
     */
    static ExecutorInfo toExecutorInfo(RunEntity run, ObjectMapper mapper, boolean incomplete) {
        final ExecutorInfo info = new ExecutorInfo();
        if (run.getExecutorInfo() != null && !run.getExecutorInfo().isBlank()) {
            try {
                final RunOpenRequest.ExecutorInfo stored =
                    mapper.readValue(run.getExecutorInfo(), RunOpenRequest.ExecutorInfo.class);
                info.setName(stored.getName());
                info.setType(stored.getType());
                info.setBuildName(stored.getBuildName());
                info.setBuildUrl(stored.getBuildUrl());
                info.setReportName(stored.getReportName());
            } catch (RuntimeException e) {
                log.warn("Run {}: the stored executor info cannot be read and is ignored: {}", run.getId(),
                    e.toString());
            }
        }
        if (incomplete) {
            final String base = info.getReportName() == null || info.getReportName().isBlank()
                ? run.getPath() + " #" + run.getExternalId()
                : info.getReportName();
            info.setReportName(base + RunCompletionService.INCOMPLETE_MARK);
        }
        return info;
    }
}
