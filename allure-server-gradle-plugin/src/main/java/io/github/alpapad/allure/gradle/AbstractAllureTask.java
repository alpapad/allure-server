package io.github.alpapad.allure.gradle;

import java.util.List;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;

/** Settings and helpers of the three tasks. A server problem is a warning, unless {@code failOnError} is true. */
public abstract class AbstractAllureTask extends DefaultTask {

    protected AbstractAllureTask() {
        setGroup("allure server");
    }

    @Input
    @Optional
    public abstract Property<String> getServerUrl();

    /** The token is a secret. It is never logged. */
    @Internal
    public abstract Property<String> getToken();

    @Input
    public abstract ListProperty<String> getReportPath();

    @Input
    @Optional
    public abstract Property<String> getExternalId();

    @Input
    @Optional
    public abstract Property<String> getBatch();

    @Input
    @Optional
    public abstract Property<Integer> getExpectedBatches();

    @Input
    public abstract Property<Boolean> getLive();

    @Internal
    public abstract DirectoryProperty getResultsDir();

    @Input
    public abstract Property<Boolean> getFailOnError();

    @Input
    public abstract Property<Integer> getCompleteWaitSeconds();

    /** True when the server URL, the token and the external id are set. */
    boolean active() {
        if (blank(getServerUrl()) || blank(getToken()) || blank(getExternalId())) {
            getLogger().lifecycle("{}: skipped: serverUrl, token and externalId are not all set", getPath());
            return false;
        }
        return true;
    }

    /** Creates the client. Returns null after a problem (for example an URL that is not valid). */
    RunClient client() {
        try {
            return new RunClient(getServerUrl().get(), getToken().get());
        } catch (RuntimeException e) {
            problem("cannot create the client: " + e);
            return null;
        }
    }

    /** Opens or joins the run. Returns the answer, or null after a problem. */
    RunClient.Result openRun(final RunClient client) {
        final List<String> path = getReportPath().getOrElse(List.of());
        if (path.isEmpty()) {
            problem("reportPath is not set");
            return null;
        }
        final RunClient.Result result;
        try {
            result = client.openRun(path, getExternalId().get(), getBatch().getOrNull(),
                getExpectedBatches().getOrNull(), getLive().getOrElse(true));
        } catch (RuntimeException e) {
            problem("cannot open the run: " + e);
            return null;
        }
        if (!result.ok()) {
            problem("cannot open the run: " + result);
            return null;
        }
        return result;
    }

    String batchName() {
        return getBatch().getOrElse("0");
    }

    void problem(final String message) {
        if (getFailOnError().getOrElse(false)) {
            throw new GradleException("Allure server: " + message);
        }
        getLogger().warn("Allure server: {}", message);
    }

    private static boolean blank(final Property<String> property) {
        return !property.isPresent() || property.get().isBlank();
    }
}
