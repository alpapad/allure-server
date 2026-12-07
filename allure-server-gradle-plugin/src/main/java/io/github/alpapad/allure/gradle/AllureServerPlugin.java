package io.github.alpapad.allure.gradle;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import org.gradle.api.Plugin;
import org.gradle.api.Project;
import org.gradle.api.plugins.JavaPlugin;
import org.gradle.api.provider.Provider;
import org.gradle.api.provider.ProviderFactory;
import org.gradle.api.tasks.TaskProvider;
import org.gradle.api.tasks.testing.Test;

/** Connects a CI build to a run of Allure Server. See {@link AllureServerExtension}. */
public class AllureServerPlugin implements Plugin<Project> {

    @Override
    public void apply(final Project project) {
        final AllureServerExtension ext = project.getExtensions().create("allureServer", AllureServerExtension.class);
        final ProviderFactory providers = project.getProviders();
        configureDefaults(project, ext, providers);

        final TaskProvider<AllureRunOpenTask> open = register(project, ext, "allureRunOpen", AllureRunOpenTask.class);
        final TaskProvider<AllureBatchDoneTask> batchDone =
            register(project, ext, "allureBatchDone", AllureBatchDoneTask.class);
        register(project, ext, "allureRunComplete", AllureRunCompleteTask.class);
        open.configure(t -> t.setDescription("Opens or joins the run on Allure Server"));
        batchDone.configure(t -> t.setDescription("Sends the missing files and batch done"));

        final Provider<WatcherService> watchers = project.getGradle().getSharedServices()
            .registerIfAbsent("allureServerWatchers", WatcherService.class, spec -> { });
        batchDone.configure(t -> {
            t.getWatchers().set(watchers);
            t.usesService(watchers);
        });

        project.getPlugins().withType(JavaPlugin.class, java -> {
            final Provider<Object> client = project.provider(() ->
                ext.enabled() && ext.getAddClient().get() && ext.getMode().get() == AllureServerExtension.Mode.LISTENER
                    ? project.getDependencies().create(ext.getClientNotation().get()) : null);
            project.getDependencies().addProvider("testRuntimeOnly", client);
        });

        project.getTasks().withType(Test.class).configureEach(test -> {
            // The list testTasks is read late (when the argument is made, when the graph is made and when the task
            // runs), because the allureServer block can come after this code.
            test.getJvmArgumentProviders().add(new AllureArgs(ext, () -> selected(ext, test)));
            test.usesService(watchers);
            test.finalizedBy((Callable<Object>) () -> selected(ext, test) ? List.of(batchDone) : List.of());
            test.doFirst(task -> {
                if (!ext.enabled() || !selected(ext, test)) {
                    return;
                }
                if (ext.getMode().get() == AllureServerExtension.Mode.LISTENER) {
                    // The token goes by the environment, not by the command line.
                    test.environment("ALLURE_SERVER_TOKEN", ext.getToken().get());
                } else {
                    try {
                        watchers.get().start(newWatcher(ext, test.getTemporaryDir().toPath(), test));
                    } catch (RuntimeException e) {
                        test.getLogger().warn("Allure server: watcher cannot start: {}", e.toString());
                    }
                }
            });
        });
    }

    /** True when {@code testTasks} is empty (all tasks) or has the name of the task. */
    static boolean selected(final AllureServerExtension ext, final Test test) {
        final List<String> names = ext.getTestTasks().getOrElse(List.of());
        return names.isEmpty() || names.contains(test.getName());
    }

    private static ResultsWatcher newWatcher(final AllureServerExtension ext, final java.nio.file.Path temp,
                                             final Test test) {
        final String batch = ext.getBatch().getOrElse("0");
        final java.nio.file.Path dir = ext.getResultsDir().get().getAsFile().toPath();
        final ResultsSync sync = new ResultsSync(new RunClient(ext.getServerUrl().get(), ext.getToken().get()), dir,
            batch, temp, test.getLogger()::info, message -> test.getLogger().warn(message));
        return new ResultsWatcher(new RunClient(ext.getServerUrl().get(), ext.getToken().get()), dir,
            ext.getReportPath().getOrElse(List.of()), ext.getExternalId().get(), batch,
            ext.getExpectedBatches().getOrNull(), ext.getLive().getOrElse(true), sync);
    }

    private static void configureDefaults(final Project project, final AllureServerExtension ext,
                                          final ProviderFactory providers) {
        ext.getServerUrl().convention(providers.environmentVariable("ALLURE_SERVER_URL"));
        ext.getToken().convention(providers.environmentVariable("ALLURE_SERVER_TOKEN"));
        ext.getExternalId().convention(providers.environmentVariable("BITBUCKET_BUILD_NUMBER")
            .orElse(providers.environmentVariable("GITHUB_RUN_ID"))
            .orElse(providers.environmentVariable("CI_PIPELINE_ID")));
        ext.getBatch().convention(providers.environmentVariable("BITBUCKET_PARALLEL_STEP").orElse("0"));
        ext.getExpectedBatches().convention(providers.environmentVariable("BITBUCKET_PARALLEL_STEP_COUNT")
            .filter(v -> v.trim().matches("\\d{1,9}")).map(v -> Integer.valueOf(v.trim())));
        ext.getLive().convention(!"false".equalsIgnoreCase(providers.environmentVariable("ALLURE_SERVER_LIVE").getOrElse("")));
        ext.getResultsDir().convention(project.getLayout().getBuildDirectory().dir("allure-results"));
        ext.getMode().convention(AllureServerExtension.Mode.LISTENER);
        ext.getFailOnError().convention(false);
        ext.getAddClient().convention(true);
        ext.getClientNotation().convention("io.github.alpapad:allure-server-junit:" + ownVersion());
        ext.getCompleteWaitSeconds().convention(120);
    }

    private static <T extends AbstractAllureTask> TaskProvider<T> register(final Project project,
            final AllureServerExtension ext, final String name, final Class<T> type) {
        return project.getTasks().register(name, type, task -> {
            task.getServerUrl().set(ext.getServerUrl());
            task.getToken().set(ext.getToken());
            task.getReportPath().set(ext.getReportPath());
            task.getExternalId().set(ext.getExternalId());
            task.getBatch().set(ext.getBatch());
            task.getExpectedBatches().set(ext.getExpectedBatches());
            task.getLive().set(ext.getLive());
            task.getResultsDir().set(ext.getResultsDir());
            task.getFailOnError().set(ext.getFailOnError());
            task.getCompleteWaitSeconds().set(ext.getCompleteWaitSeconds());
        });
    }

    private static String ownVersion() {
        try (InputStream in = AllureServerPlugin.class.getResourceAsStream("/allure-server-plugin.properties")) {
            if (in != null) {
                final Properties properties = new Properties();
                properties.load(in);
                return properties.getProperty("version", "+");
            }
        } catch (IOException | RuntimeException e) {
            // Use the open version.
        }
        return "+";
    }
}
