package io.github.alpapad.allure.gradle;

import java.util.ArrayList;
import java.util.List;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.process.CommandLineArgumentProvider;

/**
 * System properties for the test JVMs. The names are the names that {@code UploaderConfig} of the client jar
 * reads. The report path is one string, segments joined with a slash. The token goes by the environment variable ALLURE_SERVER_TOKEN, set on the test task.
 */
public class AllureArgs implements CommandLineArgumentProvider {

    private final AllureServerExtension extension;
    private final java.util.function.BooleanSupplier selected;

    public AllureArgs(final AllureServerExtension extension) {
        this(extension, () -> true);
    }

    /** The task of this provider gets the arguments only when {@code selected} is true (see {@code testTasks}). */
    public AllureArgs(final AllureServerExtension extension, final java.util.function.BooleanSupplier selected) {
        this.extension = extension;
        this.selected = selected;
    }

    @Input
    @Optional
    public String getUrl() {
        return extension.getServerUrl().getOrNull();
    }

    @Input
    @Optional
    public String getPath() {
        return String.join("/", extension.getReportPath().getOrElse(List.of()));
    }

    @Input
    @Optional
    public String getExternalId() {
        return extension.getExternalId().getOrNull();
    }

    @Input
    @Optional
    public String getBatch() {
        return extension.getBatch().getOrNull();
    }

    @Input
    @Optional
    public Integer getExpectedBatches() {
        return extension.getExpectedBatches().getOrNull();
    }

    @Input
    public boolean isLive() {
        return extension.getLive().getOrElse(true);
    }

    @Input
    @Optional
    public String getResultsDirPath() {
        return extension.getResultsDir().isPresent()
            ? extension.getResultsDir().get().getAsFile().getAbsolutePath() : null;
    }

    @Input
    public String getMode() {
        return extension.getMode().get().name();
    }

    /** The token is a secret: not an up-to-date input, not a cache key. */
    @Internal
    public String getToken() {
        return extension.getToken().getOrNull();
    }

    @Override
    public Iterable<String> asArguments() {
        final List<String> args = new ArrayList<>();
        if (!extension.enabled() || !selected.getAsBoolean()) {
            return args;
        }
        if (extension.getMode().get() == AllureServerExtension.Mode.WATCHER) {
            args.add("-Dallure.server.enabled=false");
            return args;
        }
        args.add("-Dallure.server.url=" + getUrl());
        if (!getPath().isEmpty()) {
            args.add("-Dallure.server.path=" + getPath());
        }
        args.add("-Dallure.server.externalId=" + getExternalId());
        if (getBatch() != null) {
            args.add("-Dallure.server.batch=" + getBatch());
        }
        if (getExpectedBatches() != null) {
            args.add("-Dallure.server.expectedBatches=" + getExpectedBatches());
        }
        args.add("-Dallure.server.live=" + isLive());
        if (getResultsDirPath() != null) {
            args.add("-Dallure.results.directory=" + getResultsDirPath());
        }
        return args;
    }
}
