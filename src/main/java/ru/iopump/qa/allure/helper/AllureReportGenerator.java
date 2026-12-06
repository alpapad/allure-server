package ru.iopump.qa.allure.helper;

import io.qameta.allure.Aggregator2;
import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.Extension;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.ReportStorage;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.core.LaunchResults;
import io.qameta.allure.core.Plugin;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import ru.iopump.qa.allure.helper.plugin.AllurePluginLoader;
import ru.iopump.qa.allure.helper.plugin.AllureServerPlugin;
import ru.iopump.qa.allure.properties.AllureProperties;
import ru.iopump.qa.allure.properties.TmsProperties;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Component
@Slf4j
public final class AllureReportGenerator {

    /** List of the files in src/main/resources/plugins, written by the Gradle task allurePluginIndex. */
    public static final String PLUGIN_INDEX = "META-INF/allure-server/plugins.idx";

    private final Collection<AllureServerPlugin> listeners;
    private final AllureProperties allureProperties;
    private final TmsProperties tmsProperties;
    private final ReportGenerator delegate;
    private final BeanFactory beanFactory;
    private final AggregatorGrabber aggregatorGrabber = new AggregatorGrabber();
    private final Extension ciExecutor = new ExecutorCiPlugin();

    public AllureReportGenerator(@NonNull Collection<AllureServerPlugin> listeners, AllureProperties allureProperties, TmsProperties tmsProperties, BeanFactory beanFactory) {
        this.listeners = listeners;
        this.allureProperties = allureProperties;
        this.tmsProperties = tmsProperties;
        this.beanFactory = beanFactory;
        this.delegate = new ReportGenerator(configuration());
    }

    private Configuration configuration() {
        return ConfigurationBuilder
            .bundled()
            .withPlugins(loadPlugins())
            .withExtensions(List.of(aggregatorGrabber, ciExecutor))
            .build();
    }

    ///// PRIVATE /////

    private static String pluginRelPath(String string) {
        return StringUtils.substringAfterLast(string, "plugins/");
    }

    @SneakyThrows
    private static List<Plugin> loadPlugins() {
        final Path pluginsDirectory = Optional.ofNullable(System.getProperty("allure.plugins.directory"))
            .map(Paths::get)
            .filter(Files::isDirectory)
            .orElseGet(AllureReportGenerator::extractDefaultPlugin);

        log.info("Found plugins directory {}", pluginsDirectory);
        final AllurePluginLoader loader = new AllurePluginLoader(AllureReportGenerator.class.getClassLoader());
        try (Stream<Path> pluginDirs = Files.list(pluginsDirectory)) {
            return pluginDirs
                .filter(Files::isDirectory)
                .sorted()
                .map(loader::loadPlugin)
                .flatMap(Optional::stream)
                .peek(p -> log.info("Found {} plugin", p.getConfig()))
                .collect(Collectors.toList());
        }
    }

    /**
     * Copies the bundled plugin folders from the class path to {@code allure/plugins}. The build writes
     * the list of files to {@value #PLUGIN_INDEX}, because a native image cannot search the class path
     * with a pattern. Without the list (for example a run from an IDE without Gradle) the class path is
     * searched as before.
     */
    private static Path extractDefaultPlugin() {
        final Path to = Paths.get("allure/plugins");
        final ClassLoader classLoader = AllureReportGenerator.class.getClassLoader();
        try (InputStream index = classLoader.getResourceAsStream(PLUGIN_INDEX)) {
            if (index == null) {
                return extractDefaultPluginByPattern(to);
            }
            final List<String> files = new String(index.readAllBytes(), StandardCharsets.UTF_8).lines()
                .map(String::strip)
                .filter(StringUtils::isNotEmpty)
                .toList();
            for (String file : files) {
                try (InputStream content = classLoader.getResourceAsStream("plugins/" + file)) {
                    if (content == null) {
                        log.warn("Plugin file {} is in {} but not on the class path", file, PLUGIN_INDEX);
                        continue;
                    }
                    FileUtils.copyInputStreamToFile(content, to.resolve(file).toFile());
                }
            }
            return to;
        } catch (Exception exception) {
            throw new IllegalStateException("Error default plugins loading from resources '/plugins/**'", exception);
        }
    }

    private static Path extractDefaultPluginByPattern(Path to) throws IOException {
        final Resource[] resources = new PathMatchingResourcePatternResolver().getResources("/plugins/**");
        for (Resource resource : resources) {
            Path targetItem = to.resolve(pluginRelPath(resource.getURL().getPath()));
            if (resource.exists() && resource.isReadable()) {
                FileUtils.copyInputStreamToFile(resource.getInputStream(), targetItem.toFile());
            }
        }
        return to;
    }

    public Path generate(Path outputDirectory, List<Path> resultsDirectories, String reportUrl) {
        var ctx = new PluginContext(reportUrl);

        var effectiveListeners = listeners.stream()
            .filter(it -> {
                if (it.isEnabled(ctx))
                    return true;
                log.info("[PLUGIN] Plugin '{} : {}' is disabled", it.getName(), it.getClass().getName());
                return false;
            })
            .toList();

        effectiveListeners.parallelStream()
            .forEach(listener -> evaluateListener(() -> listener.onGenerationStart(resultsDirectories, ctx), listener.getName(), "before generation"));

        final Collection<LaunchResults> launchesResults;
        synchronized (aggregatorGrabber) {
            delegate.generate(outputDirectory, resultsDirectories);
            launchesResults = aggregatorGrabber.launchesResults();
        }

        effectiveListeners.parallelStream()
            .forEach(listener -> evaluateListener(() -> listener.onGenerationFinish(outputDirectory, launchesResults, ctx), listener.getName(), "after generation"));

        return outputDirectory;
    }

    @Getter
    @RequiredArgsConstructor
    private class PluginContext implements AllureServerPlugin.Context {

        private final String reportUrl;

        @Override
        public AllureProperties getAllureProperties() {
            return allureProperties;
        }

        @Override
        public TmsProperties tmsProperties() {
            return tmsProperties;
        }

        @Override
        public BeanFactory beanFactory() {
            return beanFactory;
        }
    }

    private static void evaluateListener(Runnable runnable, String name, String stage) {
        try {
            runnable.run();
            log.info("Listener '{}' {} executed successfully", name, stage);
        } catch (Exception ex) {
            log.error("Error in listener '{}'", name, ex);
        }
    }

    private static class AggregatorGrabber implements Aggregator2 {

        private Collection<LaunchResults> launchesResults = Collections.emptyList();

        private Collection<LaunchResults> launchesResults() {
            return launchesResults.stream().toList();
        }

        @Override
        public void aggregate(Configuration configuration, List<LaunchResults> launchesResults, ReportStorage storage) {
            this.launchesResults = launchesResults;
        }
    }
}
