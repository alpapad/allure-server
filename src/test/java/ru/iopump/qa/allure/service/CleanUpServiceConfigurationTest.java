package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import ru.iopump.qa.allure.entity.ReportEntity;
import ru.iopump.qa.allure.properties.CleanUpProperties;
import ru.iopump.qa.allure.repo.JpaReportRepository;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CleanUpServiceConfigurationTest {

    private final ReportStore store = mock(ReportStore.class);
    private final JpaReportRepository repository = mock(JpaReportRepository.class);

    private Runnable task(boolean dryRun) {
        final CleanUpProperties props = new CleanUpProperties(dryRun, LocalTime.MIDNIGHT, 0, List.of());
        final ScheduledTaskRegistrar registrar = new ScheduledTaskRegistrar();
        new CleanUpServiceConfiguration(store, props, repository, mock(ObjectMapper.class)).configureTasks(registrar);
        return registrar.getTriggerTaskList().get(0).getRunnable();
    }

    private ReportEntity oldReport() {
        return ReportEntity.builder().uuid(UUID.randomUUID()).path("p").url("u").active(true)
            .createdDateTime(LocalDateTime.now().minusDays(5)).build();
    }

    @Test
    @DisplayName("should delete the zip of an old report and sweep stale files")
    void deletesZip() {
        final ReportEntity old = oldReport();
        when(repository.findAllByCreatedDateTimeIsBefore(any())).thenReturn(List.of(old));
        when(store.deleteQuietly(old.getUuid())).thenReturn(true);

        task(false).run();

        verify(repository).delete(old);
        verify(store).deleteQuietly(old.getUuid());
        verify(store).sweepStale(false);
    }

    @Test
    @DisplayName("should delete nothing in a dry run, and sweep in a dry run")
    void dryRun() {
        final ReportEntity old = oldReport();
        when(repository.findAllByCreatedDateTimeIsBefore(any())).thenReturn(List.of(old));

        task(true).run();

        verify(repository, never()).delete(any());
        verify(store, never()).deleteQuietly(any());
        verify(store).sweepStale(true);
    }

    @Test
    @DisplayName("should not fail the trigger when the sweep fails")
    void sweepFailureIsLogged() {
        when(repository.findAllByCreatedDateTimeIsBefore(any())).thenReturn(List.of());
        when(store.sweepStale(anyBoolean())).thenThrow(new IllegalStateException("boom"));

        task(false).run();
    }
}
