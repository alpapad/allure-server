package ru.iopump.qa.allure.helper;

import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.Extension;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.core.AttachmentsPlugin;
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
import ru.iopump.qa.allure.properties.LiveMode;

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
 * <p>Two configurations exist. {@link LiveMode#FULL} copies each attachment into the zip (the bundled attachments
 * plugin). {@link LiveMode#INCREMENTAL} copies none: {@link LiveAttachmentsPlugin} writes a map of the sources.
 *
 * <p>Thread safety: the configurations are built once and are not changed. Each call of {@link #generate} makes its own
 * {@link ReportGenerator}, so two calls can run at the same time.
 */
@Slf4j
@Component
public class LiveReportGenerator {

    /** The ids of the plugins that export to other systems. A live report never exports. */
    static final Set<String> EXCLUDED_PLUGIN_IDS = Set.of("jira", "xray");

    private final Configuration fullConfiguration;
    private final Configuration incrementalConfiguration;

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
        this.fullConfiguration = build(plugins, title, LiveMode.FULL);
        this.incrementalConfiguration = build(plugins, title, LiveMode.INCREMENTAL);
    }

    private static Configuration build(List<Plugin> plugins, String title, LiveMode mode) {
        final ConfigurationBuilder builder = ConfigurationBuilder.bundled();
        final List<Extension> extensions = new ArrayList<>();
        if (mode == LiveMode.INCREMENTAL) {
            builder.withoutExtension(AttachmentsPlugin.class);
            extensions.add(new LiveAttachmentsPlugin());
        }
        extensions.add(new ExecutorCiPlugin());
        builder.withPlugins(plugins)
            .withExtensions(extensions)
            .withStableUids(true);
        if (StringUtils.isNotBlank(title)) {
            builder.withReportName(title);
        }
        return builder.build();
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
        return generate(zipFile, dirs, extraEntries, LiveMode.FULL);
    }

    /**
     * Same as {@link #generate(Path, List, Map)}, with the mode of the attachments. The call without a mode uses
     * {@link LiveMode#FULL}.
     */
    public Path generate(Path zipFile, List<Path> dirs, Map<String, byte[]> extraEntries, LiveMode mode) {
        try {
            final Path parent = zipFile.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        final ReportGenerator generator = new ReportGenerator(mode == LiveMode.INCREMENTAL ? incrementalConfiguration : fullConfiguration);
        try (ZipReportOutput out = new ZipReportOutput(zipFile, DuplicatePolicy.KEEP_FIRST)) {
            generator.generate(out, dirs);
            for (Map.Entry<String, byte[]> entry : extraEntries.entrySet()) {
                out.put(entry.getKey(), entry.getValue());
            }
            out.commit();
        }
        return zipFile;
    }

    /** The extensions of the full configuration. A test uses it to prove that no export or listener is in it. */
    List<Extension> extensions() {
        return fullConfiguration.getExtensions();
    }

    /** The plugins of the configuration. */
    List<Plugin> plugins() {
        return fullConfiguration.getPlugins();
    }
}
