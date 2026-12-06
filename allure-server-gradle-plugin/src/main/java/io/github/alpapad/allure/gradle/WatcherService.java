package io.github.alpapad.allure.gradle;

import java.util.ArrayList;
import java.util.List;
import org.gradle.api.services.BuildService;
import org.gradle.api.services.BuildServiceParameters;

/**
 * Holds the started watchers of the build. Gradle closes the service at the end of the build, also after a
 * failure, so no watcher thread stays in the daemon. A watcher never fails the build.
 */
public abstract class WatcherService implements BuildService<BuildServiceParameters.None>, AutoCloseable {

    private final List<ResultsWatcher> watchers = new ArrayList<>();

    /** Starts the watcher and keeps it until {@link #stopAll()} or {@link #close()}. */
    synchronized void start(final ResultsWatcher watcher) {
        watchers.add(watcher);
        watcher.start();
    }

    /** Stops all watchers, each with a final scan. */
    synchronized void stopAll() {
        final List<ResultsWatcher> copy = new ArrayList<>(watchers);
        watchers.clear();
        for (ResultsWatcher watcher : copy) {
            try {
                watcher.stop();
            } catch (RuntimeException e) {
                System.getLogger(WatcherService.class.getName()).log(System.Logger.Level.WARNING,
                    "Allure server: watcher stop failed: " + e);
            }
        }
    }

    @Override
    public void close() {
        stopAll();
    }
}
