package ru.iopump.qa.allure.service;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectWriter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.tuple.Pair;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.properties.CleanUpProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Optional;
import java.util.stream.Collectors;

import static java.lang.String.format;

@Configuration
@Lazy(false)
@Slf4j
@RequiredArgsConstructor
@EnableScheduling
public class CleanUpServiceConfiguration implements SchedulingConfigurer {

    private final ReportStore reportStore;
    private final CleanUpProperties cleanUpProperties;
    private final JpaReportRepository repository;
    private final ObjectMapper objectMapper;

    private static String print(Collection<Pair<ReportEntity, Boolean>> removedReports) {
        return removedReports.stream().map(pair ->
            format("CleanUpResult(id=%s, path=%s, create=%s, age=%sd, isDeleted=%s)",
                pair.getKey().getUuid(),
                pair.getKey().getPath(),
                pair.getKey().getCreatedDateTime(),
                Duration.between(
                    pair.getKey().getCreatedDateTime(),
                    LocalDateTime.now()
                ).toDays(),
                pair.getValue())
        ).collect(Collectors.joining(", "));
    }

    @PostConstruct
    void init() {
        final ObjectWriter prettyWriter = objectMapper.writerWithDefaultPrettyPrinter();

        log.info("[ALLURE SERVER CONFIGURATION] CleanUp policy settings:\n{}", prettyWriter.writeValueAsString(cleanUpProperties));
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.addTriggerTask(() -> {
            if (log.isInfoEnabled()) {
                log.info("CleanUp started ...");
                log.info("CleanUp parameters: " + cleanUpProperties);
            }

            final Collection<ReportEntity> candidatesCleanUp = repository
                .findAllByCreatedDateTimeIsBefore(cleanUpProperties.getClosestEdgeDate());

            if (log.isDebugEnabled()) {
                log.debug("CleanUp. All reports: " + repository.findAll().stream()
                    .map(e -> e.getUuid() + " " + e.getPath() + " " + e.getCreatedDateTime())
                    .collect(Collectors.joining(", ", "[", "]"))
                );

                log.debug("CleanUp. Candidates to clean up: " + candidatesCleanUp.stream()
                    .map(e -> e.getUuid() + " " + e.getPath() + " " + e.getCreatedDateTime())
                    .collect(Collectors.joining(", ", "[", "]"))
                );
            }

            final Collection<Pair<ReportEntity, Boolean>> processedReports = candidatesCleanUp.stream()
                .map(report ->
                    cleanUpProperties.getPaths().stream()
                        // Есть ли среди настроек paths для данного отчета
                        .filter(path -> report.getPath().equals(path.getPath())).findFirst()
                        // Если отчет подпадает под правила paths, то найти правило и использовать
                        .map(path -> {
                            if (report.getCreatedDateTime().isBefore(path.getEdgeDate()))
                                // Если отчет создан до крайней даты, то удалять
                                return delete(report);
                            else
                                // Оставить если младше
                                return Pair.of(report, false);
                        })
                        // Если отчет не подпадает под правила paths, то использовать общее правило ageDays
                        .orElseGet(() -> {
                            if (report.getCreatedDateTime().isBefore(cleanUpProperties.getEdgeDate()))
                                // Если отчет создан до крайней даты, то удалять
                                return delete(report);
                            else
                                // Оставить если младше
                                return Pair.of(report, false);
                        })
                ).toList();

            if (log.isInfoEnabled()) log.info("CleanUp finished with results: " + print(processedReports));

            // Remove the leftovers of failed writes and uploads. A failure does not stop the trigger.
            try {
                reportStore.sweepStale(!cleanUpProperties.isNotDryRun());
            } catch (RuntimeException e) {
                log.warn("CleanUp sweep of stale report files failed: {}", e.toString());
            }

        }, triggerContext -> {

            final LocalDate nextDate = Optional.ofNullable(triggerContext.lastScheduledExecutionTime())
                // Если триггер уже срабатывал, то прибавить день
                .map(date -> date.toInstant().atZone(ZoneId.systemDefault()).toLocalDate().plusDays(1))
                // Если триггер не срабатывал, то взять текущий день
                .orElse(LocalDate.now());

            final LocalTime nextTime = cleanUpProperties.getTime();

            // Следующее срабатывание из даты и времени из настроек
            final LocalDateTime nextDateTime = LocalDateTime.of(nextDate, nextTime);

            if (log.isInfoEnabled()) log.info("Next CleanUp scheduled at {}", nextDateTime);

            return nextDateTime.atZone(ZoneId.systemDefault()).toInstant();
        });
    }

    private Pair<ReportEntity, Boolean> delete(ReportEntity report) {
        // Удаление из БД
        if (cleanUpProperties.isNotDryRun()) repository.delete(report);
        // Удалить файл отчета (zip) и сохранить результат
        final boolean isDeleted;
        if (cleanUpProperties.isNotDryRun())
            isDeleted = reportStore.deleteQuietly(report.getUuid());
        else
            isDeleted = true;

        return Pair.of(report, isDeleted);
    }
}
