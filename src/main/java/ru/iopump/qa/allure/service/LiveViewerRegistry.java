package ru.iopump.qa.allure.service;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The last look of a viewer at a live run, in memory. A viewer that polls often must not write the database, so
 * the look is only a map entry. A restart loses the map: the next look sets it again.
 *
 * <p>Final-render rule (W09, AC 3): the class holds no lock that another part of the server needs. It only uses a
 * concurrent map.
 *
 * <p>Thread safety: the class is thread safe.
 */
@Component
public class LiveViewerRegistry {

    /** The map is pruned at each Nth call of {@link #touch}, so it stays small. */
    private static final int PRUNE_EVERY = 256;
    /** An entry older than this time (seconds) is removed by the automatic prune. */
    private static final long AUTO_PRUNE_SECONDS = 24L * 3600;

    private final ConcurrentHashMap<UUID, Instant> looks = new ConcurrentHashMap<>();
    private final AtomicInteger touches = new AtomicInteger();

    /** Records a look. An older value never replaces a newer one. */
    public void touch(UUID runId, Instant now) {
        looks.merge(runId, now, (old, fresh) -> fresh.isAfter(old) ? fresh : old);
        if (touches.incrementAndGet() % PRUNE_EVERY == 0) {
            prune(now.minusSeconds(AUTO_PRUNE_SECONDS));
        }
    }

    /** The time of the last look, or empty when nobody looked since the start. */
    public Optional<Instant> lastLook(UUID runId) {
        return Optional.ofNullable(looks.get(runId));
    }

    /** Forgets a run. */
    public void forget(UUID runId) {
        looks.remove(runId);
    }

    /** Removes each entry that is older than {@code before}. */
    public void prune(Instant before) {
        looks.values().removeIf(look -> look.isBefore(before));
    }

    /** A copy of all looks. */
    public Map<UUID, Instant> snapshot() {
        return new HashMap<>(looks);
    }
}
