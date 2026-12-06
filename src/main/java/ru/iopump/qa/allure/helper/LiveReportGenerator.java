package ru.iopump.qa.allure.helper;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.Extension;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.Configuration;
import io.qameta.allure.core.Plugin;
import io.qameta.allure.output.DuplicatePolicy;
import io.qameta.allure.output.ZipReportOutput;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import ru.iopump.qa.allure.properties.AllureProperties;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Makes the zip of one live report. It is separate from {@link AllureReportGenerator}.
 *
 * <p>What the live generator does not do (W09, AC 3 and design D5): it has no listener and no export plugin
 * (the plugins with the ids {@code jira} and {@code xray} are not loaded), it never writes history, and it never
 * takes the global lock of the final generator ({@code aggregatorGrabber}). It does not call
 * {@link AllureReportGenerator#generate}. So a live render never makes a final render wait.
 *
 * <p>Stable test uids are always on, so a viewer keeps the open test when a new version loads.
 *
 * <p>Thread safety: the configuration is built once and is not changed. Each call of {@link #generate} makes its own
 * {@link ReportGenerator}, so two calls can run at the same time.
 */
@Slf4j
@Component
public class LiveReportGenerator {

    /** The ids of the plugins that export to other systems. A live report never exports. */
    static final Set<String> EXCLUDED_PLUGIN_IDS = Set.of("jira", "xray");

    private final Configuration configuration;

    @Autowired
    public LiveReportGenerator(AllureProperties allureProperties) {
        this(allureProperties, List.of());
    }

    /** The extra plugins are the extension point for the banner of the next task (W10). */
    LiveReportGenerator(AllureProperties allureProperties, List<Plugin> extraPlugins) {
        final Resource logo = allureProperties == null ? null : allureProperties.logo();
        final String title = allureProperties == null ? null : allureProperties.title();
        final List<Plugin> plugins = new ArrayList<>();
        for (Plugin plugin : AllureReportGenerator.loadPlugins(logo, true)) {
            if (plugin.getConfig() != null && EXCLUDED_PLUGIN_IDS.contains(plugin.getConfig().getId())) {
                log.debug("The plugin '{}' is not used in a live report", plugin.getConfig().getId());
                continue;
            }
            plugins.add(plugin);
        }
        plugins.addAll(extraPlugins);
        final ConfigurationBuilder builder = ConfigurationBuilder
            .bundled()
            .withPlugins(plugins)
            .withExtensions(List.of(new ExecutorCiPlugin()))
            .withStableUids(true);
        if (StringUtils.isNotBlank(title)) {
            builder.withReportName(title);
        }
        this.configuration = builder.build();
    }

    /**
     * Generates the live report of the given results into one zip file. The zip is written as
     * {@code <zipFile>.tmp} and moved to {@code zipFile} when it is complete. A failed generation leaves neither
     * file.
     *
     * @param zipFile the zip file to make; its folder is made when it does not exist
     * @param dirs    the folders with the results (and the history files)
     * @return the zip file
     */
    public Path generate(Path zipFile, List<Path> dirs) {
        return generate(zipFile, dirs, Map.of());
    }

    /**
     * Same as {@link #generate(Path, List)}, and adds the extra entries to the zip before it is complete. The banner
     * reads one of them ({@code data/live-run.json}).
     *
     * @param extraEntries the name and the content of each extra zip entry
     */
    public Path generate(Path zipFile, List<Path> dirs, Map<String, byte[]> extraEntries) {
        try {
            final Path parent = zipFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        final ReportGenerator generator = new ReportGenerator(configuration);
        try (ZipReportOutput out = new ZipReportOutput(zipFile, DuplicatePolicy.KEEP_FIRST)) {
            generator.generate(out, dirs);
            for (Map.Entry<String, byte[]> entry : extraEntries.entrySet()) {
                out.put(entry.getKey(), entry.getValue());
            }
            out.commit();
        }
        return zipFile;
    }

    /** The extensions of the configuration. A test uses it to prove that no export or listener is in it. */
    List<Extension> extensions() {
        return configuration.getExtensions();
    }

    /** The plugins of the configuration. */
    List<Plugin> plugins() {
        return configuration.getPlugins();
    }
}
