package ru.iopump.qa.allure.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.properties.RunProperties;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** The pure rules of the live render. The time is an argument. */
class LiveRenderPolicyTest {

    private static final Instant T0 = Instant.parse("2026-12-06T10:00:00Z");
    private static final Duration WINDOW = Duration.ofSeconds(120);
    private final RunProperties.Live props = new RunProperties.Live();

    private static RunEntity.RunEntityBuilder dirtyRun() {
        return RunEntity.builder().id(UUID.randomUUID()).status(RunStatus.OPEN).liveEnabled(true).resultCount(3)
            .lastFileAt(T0);
    }

    @Test
    @DisplayName("should render a dirty run that a viewer looks at, the first render has no interval")
    void firstRender() {
        assertThat(LiveRenderPolicy.shouldRender(dirtyRun().build(), T0, T0, WINDOW, props)).isTrue();
    }

    @Test
    @DisplayName("should not render when the run is not OPEN, has no live, or has no result")
    void basicGates() {
        assertThat(LiveRenderPolicy.shouldRender(dirtyRun().status(RunStatus.COMPLETING).build(), T0, T0, WINDOW,
            props)).isFalse();
        assertThat(LiveRenderPolicy.shouldRender(dirtyRun().status(RunStatus.COMPLETED).build(), T0, T0, WINDOW,
            props)).isFalse();
        assertThat(LiveRenderPolicy.shouldRender(dirtyRun().liveEnabled(false).build(), T0, T0, WINDOW, props))
            .isFalse();
        assertThat(LiveRenderPolicy.shouldRender(dirtyRun().resultCount(0).build(), T0, T0, WINDOW, props)).isFalse();
    }

    @Test
    @DisplayName("should not render when nobody looks, or the look is older than the window (AC 1)")
    void noLookNoRender() {
        final RunEntity run = dirtyRun().build();

        assertThat(LiveRenderPolicy.shouldRender(run, null, T0, WINDOW, props)).isFalse();
        assertThat(LiveRenderPolicy.shouldRender(run, T0, T0.plusSeconds(120), WINDOW, props)).as("on the edge")
            .isTrue();
        assertThat(LiveRenderPolicy.shouldRender(run, T0, T0.plusSeconds(121), WINDOW, props)).isFalse();
    }

    @Test
    @DisplayName("should not render a clean run, and treat last_file_at equal to the render start as dirty")
    void dirty() {
        final RunEntity clean = dirtyRun().liveVersion(1).liveRenderedAt(T0.plusSeconds(10)).build();
        final RunEntity equal = dirtyRun().liveVersion(1).liveRenderedAt(T0).build();
        final RunEntity pushedAfter = dirtyRun().liveVersion(1).liveRenderedAt(T0).lastFileAt(T0.plusSeconds(1)).build();

        assertThat(LiveRenderPolicy.isDirty(clean)).isFalse();
        assertThat(LiveRenderPolicy.isDirty(equal)).isTrue();
        assertThat(LiveRenderPolicy.isDirty(pushedAfter)).isTrue();
        assertThat(LiveRenderPolicy.isDirty(dirtyRun().resultCount(0).build())).isFalse();
        assertThat(LiveRenderPolicy.shouldRender(clean, T0.plusSeconds(100), T0.plusSeconds(100), WINDOW, props))
            .isFalse();
    }

    @Test
    @DisplayName("should keep the minimum interval of 30 seconds")
    void minimumInterval() {
        final RunEntity run = dirtyRun().liveRenderedAt(T0).lastFileAt(T0.plusSeconds(5)).liveRenderMs(1000).build();

        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(10), T0.plusSeconds(10), WINDOW, props))
            .isFalse();
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(29), T0.plusSeconds(29), WINDOW, props))
            .isFalse();
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(31), T0.plusSeconds(31), WINDOW, props))
            .isTrue();
    }

    @Test
    @DisplayName("should use the adaptive interval of 3 times the last render time when it is longer")
    void adaptiveInterval() {
        final RunEntity run = dirtyRun().liveRenderedAt(T0).lastFileAt(T0.plusSeconds(5)).liveRenderMs(20_000)
            .build();

        assertThat(LiveRenderPolicy.nextAllowedStart(run, props)).isEqualTo(T0.plusSeconds(60));
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(59), T0.plusSeconds(59), WINDOW, props))
            .isFalse();
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(60), T0.plusSeconds(60), WINDOW, props))
            .isTrue();
    }

    @Test
    @DisplayName("should render again a run whose first render failed, after the interval from the failed attempt")
    void failedFirstRender() {
        final RunEntity run = dirtyRun().liveAttemptedAt(T0.plusSeconds(1)).liveRenderMs(500).build();

        assertThat(LiveRenderPolicy.isDirty(run)).isTrue();
        assertThat(LiveRenderPolicy.nextAllowedStart(run, props)).isEqualTo(T0.plusSeconds(31));
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(20), T0.plusSeconds(20), WINDOW, props))
            .isFalse();
        assertThat(LiveRenderPolicy.shouldRender(run, T0.plusSeconds(31), T0.plusSeconds(31), WINDOW, props))
            .isTrue();
    }

    @Test
    @DisplayName("should take the interval from the later of the publish time and the attempt time")
    void laterOfPublishAndAttempt() {
        final RunEntity run = dirtyRun().liveVersion(1).liveRenderedAt(T0).liveAttemptedAt(T0.plusSeconds(20))
            .lastFileAt(T0.plusSeconds(5)).build();

        assertThat(LiveRenderPolicy.nextAllowedStart(run, props)).isEqualTo(T0.plusSeconds(50));
    }

    @Test
    @DisplayName("should have no next start before the first render")
    void noNextStart() {
        assertThat(LiveRenderPolicy.nextAllowedStart(dirtyRun().build(), props)).isNull();
    }
}
