package ru.iopump.qa.allure.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ru.iopump.qa.allure.helper.LiveReportGenerator;
import ru.iopump.qa.allure.service.RunTestClockConfiguration;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** With {@code max-concurrent} 2 two runs render at the same time, a third waits, and one run never renders twice. */
@SpringBootTest
@Import(RunTestClockConfiguration.class)
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:h2:mem:live-two-slots-test;DB_CLOSE_DELAY=-1;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH",
    "spring.flyway.enabled=true",
    "spring.jpa.hibernate.ddl-auto=validate",
    "allure.reports.dir=build/live-two-slots-test/reports/",
    "allure.run.idle-sweep-interval-seconds=1000000",
    "allure.run.retention-interval-minutes=1000000",
    "allure.run.live.keep-warm-interval-seconds=1000000",
    "allure.run.live.max-concurrent=2",
    "gg.jte.development-mode=false",
    "gg.jte.use-precompiled-templates=true"
})
class LiveRenderTwoSlotsTest extends LiveRenderTestBase {

    @MockitoBean
    private LiveReportGenerator generator;

    @BeforeEach
    void setUp() {
        cleanDatabase();
    }

    private UUID runWithResult() {
        final UUID id = openLive().getId();
        pushResult(id);
        clock.advance(Duration.ofSeconds(1));
        return id;
    }

    @Test
    @DisplayName("should run at most 2 renders at the same time over 3 runs, and at most 1 for each run")
    void twoSlots() throws Exception {
        final Gate gate = new Gate();
        gate.install(generator);
        final UUID a = runWithResult();
        final UUID b = runWithResult();
        final UUID c = runWithResult();

        for (int i = 0; i < 5; i++) {
            live.signal(a);
        }
        live.signal(b);
        live.signal(c);

        assertThat(gate.awaitEntered(10)).isTrue();
        assertThat(gate.awaitEntered(10)).isTrue();
        assertThat(gate.entered.tryAcquire(1, TimeUnit.SECONDS)).as("the third run waits").isFalse();
        assertThat(gate.current.get()).isEqualTo(2);

        gate.release.countDown();
        waitUntilIdle(a);
        waitUntilIdle(b);
        waitUntilIdle(c);

        assertThat(gate.calls.get()).as("one render for each run").isEqualTo(3);
        assertThat(gate.max.get()).isEqualTo(2);
    }
}
