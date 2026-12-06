package ru.iopump.qa.allure.service;

import ru.iopump.qa.allure.entity.RunEntity;
import ru.iopump.qa.allure.entity.RunStatus;
import ru.iopump.qa.allure.properties.RunProperties;

import java.time.Duration;
import java.time.Instant;

/**
 * The rules that decide if a live render starts. All methods are pure: the time is an argument. A call changes
 * nothing, holds no lock and reads no database.
 *
 * <p>The render starts only when all of these are true, in this order: the run is OPEN, live is enabled, the run
 * has a result, the run is dirty (a file arrived since the last render started), a viewer looked inside the
 * window, and the interval since the last render start has passed.
 *
 * <p>Thread safety: the class has no state.
 */
public final class LiveRenderPolicy {

    private LiveRenderPolicy() {
    }

    /**
     * True when a live render must start now.
     *
     * @param lastLook the time of the last look, or null when nobody looked
     * @param window   how long a look counts
     */
    public static boolean shouldRender(RunEntity run, Instant lastLook, Instant now, Duration window,
                                       RunProperties.Live props) {
        if (run.getStatus() != RunStatus.OPEN || !run.isLiveEnabled() || run.getResultCount() <= 0) {
            return false;
        }
        if (!isDirty(run)) {
            return false;
        }
        if (lastLook == null || Duration.between(lastLook, now).compareTo(window) > 0) {
            return false;
        }
        final Instant next = nextAllowedStart(run, props);
        return next == null || !now.isBefore(next);
    }

    /**
     * True when the run has a result that the last published version did not show. The render time is taken before
     * the copy of the files, so a push that arrives later has {@code last_file_at} at or after it. A run with no
     * published version and a result is always dirty.
     */
    public static boolean isDirty(RunEntity run) {
        if (run.getResultCount() <= 0) {
            return false;
        }
        final Instant rendered = run.getLiveRenderedAt();
        if (rendered == null || run.getLiveVersion() == 0) {
            // No version is published: a failed attempt does not make the run clean.
            return true;
        }
        return run.getLastFileAt() != null && !run.getLastFileAt().isBefore(rendered);
    }

    /**
     * The first time when the next render may start: the last render start (published or failed, the later one)
     * plus the larger of the minimum interval and the adaptive part (factor times the last render time). Null when
     * no render was made.
     */
    public static Instant nextAllowedStart(RunEntity run, RunProperties.Live props) {
        final Instant last = lastStart(run);
        if (last == null) {
            return null;
        }
        final long min = Duration.ofSeconds(props.getMinIntervalSeconds()).toMillis();
        final long adaptive = (long) props.getAdaptiveFactor() * Math.max(0L, run.getLiveRenderMs());
        return last.plusMillis(Math.max(min, adaptive));
    }

    private static Instant lastStart(RunEntity run) {
        final Instant rendered = run.getLiveRenderedAt();
        final Instant attempted = run.getLiveAttemptedAt();
        if (rendered == null || attempted == null) {
            return rendered == null ? attempted : rendered;
        }
        return attempted.isAfter(rendered) ? attempted : rendered;
    }
}
