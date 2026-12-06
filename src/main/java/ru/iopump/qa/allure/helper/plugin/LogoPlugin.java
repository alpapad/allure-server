package ru.iopump.qa.allure.helper.plugin;

import io.qameta.allure.Extension;
import io.qameta.allure.PluginConfiguration;
import io.qameta.allure.core.Plugin;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Shows a custom logo in a report. It wraps the loaded {@code custom-logo} plugin and adds the logo file and a
 * new {@code styles.css} to the files of the plugin.
 *
 * <p>The two files are in a private temporary folder. The folder of the plugins is not changed, because
 * several generations (and several Spring contexts in a test JVM) read the same plugin folder. The files are
 * written once, before the first generation, and are only read after that.
 */
@Slf4j
public final class LogoPlugin implements Plugin {

    public static final String PLUGIN_ID = "custom-logo";
    static final String STYLES_CSS = "styles.css";
    static final String DEFAULT_LOGO_NAME = "logo.png";

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern SAFE_EXTENSION = Pattern.compile("\\.[A-Za-z0-9]{1,10}");

    private final Plugin wrapped;
    private final Path logoFile;
    private final String logoName;
    private final Path stylesFile;

    LogoPlugin(Plugin wrapped, Path logoFile, String logoName, Path stylesFile) {
        this.wrapped = wrapped;
        this.logoFile = logoFile;
        this.logoName = logoName;
        this.stylesFile = stylesFile;
    }

    /**
     * Wraps the plugin when it is the {@code custom-logo} plugin and a readable logo is set.
     *
     * @param wrapped a loaded plugin
     * @param logo    the logo of {@code allure.logo}, or null
     * @return the wrapper, or the same plugin when the logo does not apply (or cannot be read)
     */
    public static Plugin wrap(Plugin wrapped, Resource logo) {
        if (logo == null || wrapped.getConfig() == null || !PLUGIN_ID.equals(wrapped.getConfig().getId())) {
            return wrapped;
        }
        try {
            if (!logo.isReadable()) {
                return wrapped;
            }
            final String logoName = logoName(logo.getFilename());
            final Path folder = Files.createTempDirectory("allure-logo-");
            final Path logoFile = folder.resolve(logoName);
            final Path stylesFile = folder.resolve(STYLES_CSS);
            folder.toFile().deleteOnExit();
            logoFile.toFile().deleteOnExit();
            stylesFile.toFile().deleteOnExit();
            Files.write(logoFile, logo.getContentAsByteArray());
            Files.writeString(stylesFile, css(logoName), StandardCharsets.UTF_8);
            log.info("Custom logo {} is used", logoName);
            return new LogoPlugin(wrapped, logoFile, logoName, stylesFile);
        } catch (IOException | RuntimeException e) {
            log.warn("Custom logo cannot be read, the default logo is used", e);
            return wrapped;
        }
    }

    /** Tells if the plugin is the plugin that shows the logo. */
    public static boolean isLogoPlugin(Plugin plugin) {
        return plugin.getConfig() != null && PLUGIN_ID.equals(plugin.getConfig().getId());
    }

    private static String logoName(String filename) {
        final String name = filename == null ? null : filename.strip();
        if (name == null || name.isEmpty() || STYLES_CSS.equals(name) || name.contains("/") || name.contains("\\")) {
            return DEFAULT_LOGO_NAME;
        }
        final String fileName = Path.of(name).getFileName().toString();
        if (SAFE_NAME.matcher(fileName).matches()) {
            return fileName;
        }
        // The name goes into a CSS url(). Use the default name and keep a safe extension.
        final int dot = fileName.lastIndexOf('.');
        final String extension = dot >= 0 ? fileName.substring(dot) : "";
        return SAFE_EXTENSION.matcher(extension).matches() ? "logo" + extension : DEFAULT_LOGO_NAME;
    }

    private static String css(String logoName) {
        return """
            .side-nav__brand {
                  background: url('%s') no-repeat left center !important;
                  padding-left: 200px !important;
                  margin-left: 10px;
            }
            """.formatted(logoName);
    }

    @Override
    public PluginConfiguration getConfig() {
        return wrapped.getConfig();
    }

    @Override
    @Deprecated
    public void unpackReportStatic(Path outputDirectory) throws IOException {
        wrapped.unpackReportStatic(outputDirectory);
    }

    @Override
    public Map<String, Path> getPluginFiles() {
        final Map<String, Path> files = new HashMap<>(wrapped.getPluginFiles());
        files.put(STYLES_CSS, stylesFile);
        files.put(logoName, logoFile);
        return Collections.unmodifiableMap(files);
    }

    @Override
    public List<Extension> getExtensions() {
        return wrapped.getExtensions();
    }
}
