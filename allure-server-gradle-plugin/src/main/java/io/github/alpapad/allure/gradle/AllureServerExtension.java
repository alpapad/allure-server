package io.github.alpapad.allure.gradle;

import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/** The {@code allureServer} extension. The plugin is inert until server URL, token and external id are set. */
public abstract class AllureServerExtension {

    /** How the results reach the server. */
    public enum Mode {
        /** The client jar in the test JVM pushes the files. */
        LISTENER,
        /** A thread of the plugin pushes the files. For tests that do not use JUnit. */
        WATCHER
    }

    /** URL of the server. Default: environment variable {@code ALLURE_SERVER_URL}. */
    public abstract Property<String> getServerUrl();

    /** API token. Default: environment variable {@code ALLURE_SERVER_TOKEN}. */
    public abstract Property<String> getToken();

    /** Report path, for example {@code ['e2e', 'main']}. */
    public abstract ListProperty<String> getReportPath();

    /** Id of the CI run. Default: first set of the CI build number variables. */
    public abstract Property<String> getExternalId();

    /** Batch name. Default: {@code BITBUCKET_PARALLEL_STEP}, else {@code 0}. */
    public abstract Property<String> getBatch();

    /** Number of batches that the run waits for. Default: {@code BITBUCKET_PARALLEL_STEP_COUNT}. */
    public abstract Property<Integer> getExpectedBatches();

    /**
     * When true (the default), the run is opened with a live report. The server reads it only when the run is
     * created. Environment variable {@code ALLURE_SERVER_LIVE}: the value {@code false} gives false.
     */
    public abstract Property<Boolean> getLive();

    /**
     * Names of the {@code Test} tasks that the plugin handles, for example {@code ['journeyCheck']}. Default: an empty
     * list, which means all {@code Test} tasks. A name that matches no task is ignored.
     */
    public abstract ListProperty<String> getTestTasks();

    /** Folder of the Allure results. Default: {@code build/allure-results}. */
    public abstract DirectoryProperty getResultsDir();

    /** Default: {@link Mode#LISTENER}. */
    public abstract Property<Mode> getMode();

    /** When true, a server problem fails the build. Default: false. */
    public abstract Property<Boolean> getFailOnError();

    /** When true, the client jar goes to {@code testRuntimeOnly} (listener mode). Default: true. */
    public abstract Property<Boolean> getAddClient();

    /** Dependency notation of the client jar. */
    public abstract Property<Object> getClientNotation();

    /** Seconds that {@code allureRunComplete} waits for the server. Default: 120. */
    public abstract Property<Integer> getCompleteWaitSeconds();

    /** True when server URL, token and external id are all set and not blank. */
    public boolean enabled() {
        return present(getServerUrl()) && present(getToken()) && present(getExternalId());
    }

    private static boolean present(final Property<String> property) {
        return property.isPresent() && !property.get().isBlank();
    }
}
