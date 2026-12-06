package ru.iopump.qa.allure.helper.plugin;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.qameta.allure.Extension;
import io.qameta.allure.PluginConfiguration;
import io.qameta.allure.behaviors.BehaviorsPlugin;
import io.qameta.allure.core.Plugin;
import io.qameta.allure.jira.JiraExportPlugin;
import io.qameta.allure.junitxml.JunitXmlPlugin;
import io.qameta.allure.packages.PackagesPlugin;
import io.qameta.allure.plugin.DefaultPlugin;
import io.qameta.allure.plugin.DefaultPluginLoader;
import io.qameta.allure.trx.TrxPlugin;
import io.qameta.allure.xctest.XcTestPlugin;
import io.qameta.allure.xray.XrayTestRunExportPlugin;
import io.qameta.allure.xunitxml.XunitXmlPlugin;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NativeDetector;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Loads the Allure report plugins from a plugins folder (one sub folder for each plugin, with
 * {@code allure-plugin.yml} and an optional {@code static} folder).
 *
 * <p>The Allure {@link DefaultPluginLoader} loads the extension classes of a plugin from the jars in
 * the plugin folder with a new {@code URLClassLoader}. A native image cannot load classes at run time,
 * so this loader makes the extensions of the bundled plugins with their constructors: the classes of the
 * bundled plugins are compiled into the {@code allure-generator} project. The static files are still read
 * from the plugin folder.
 *
 * <p>An extension class that is not bundled is loaded from the application class loader. If that is not
 * possible, the JVM falls back to the Allure {@link DefaultPluginLoader} (jars in the plugin folder). A
 * native image cannot do this fallback, so it skips that extension and logs an error.
 */
@Slf4j
public final class AllurePluginLoader {

    /** The extensions of the plugins in src/main/resources/plugins, by class name. */
    static final Map<String, Supplier<Extension>> BUNDLED_EXTENSIONS = Map.of(
        BehaviorsPlugin.class.getName(), BehaviorsPlugin::new,
        PackagesPlugin.class.getName(), PackagesPlugin::new,
        JiraExportPlugin.class.getName(), JiraExportPlugin::new,
        XrayTestRunExportPlugin.class.getName(), XrayTestRunExportPlugin::new,
        JunitXmlPlugin.class.getName(), JunitXmlPlugin::new,
        TrxPlugin.class.getName(), TrxPlugin::new,
        XcTestPlugin.class.getName(), XcTestPlugin::new,
        XunitXmlPlugin.class.getName(), XunitXmlPlugin::new
    );

    private static final String PLUGIN_CONFIGURATION = "allure-plugin.yml";

    private final ObjectMapper yamlMapper = new ObjectMapper(new YAMLFactory());
    private final ClassLoader classLoader;

    public AllurePluginLoader(ClassLoader classLoader) {
        this.classLoader = classLoader;
    }

    /**
     * Loads the plugin in the given folder.
     *
     * @return the plugin, or empty when the folder has no readable {@code allure-plugin.yml}
     */
    public Optional<Plugin> loadPlugin(Path pluginDirectory) {
        final Optional<PluginConfiguration> configuration = readConfiguration(pluginDirectory);
        if (configuration.isEmpty()) {
            return Optional.empty();
        }
        final List<Extension> extensions = new ArrayList<>();
        for (String extensionClass : configuration.get().getExtensions()) {
            final Optional<Extension> extension = createExtension(extensionClass);
            if (extension.isEmpty()) {
                return loadWithAllureLoader(pluginDirectory);
            }
            extensions.add(extension.get());
        }
        return Optional.of(new DefaultPlugin(configuration.get(), extensions, pluginDirectory));
    }

    private Optional<PluginConfiguration> readConfiguration(Path pluginDirectory) {
        final Path file = pluginDirectory.resolve(PLUGIN_CONFIGURATION);
        if (Files.notExists(file)) {
            log.warn("Invalid plugin directory {}: no {}", pluginDirectory, PLUGIN_CONFIGURATION);
            return Optional.empty();
        }
        try (InputStream is = Files.newInputStream(file)) {
            return Optional.of(yamlMapper.readValue(is, PluginConfiguration.class));
        } catch (IOException e) {
            log.error("Could not read plugin configuration {}", file, e);
            return Optional.empty();
        }
    }

    private Optional<Extension> createExtension(String className) {
        final Supplier<Extension> bundled = BUNDLED_EXTENSIONS.get(className);
        if (bundled != null) {
            return Optional.of(bundled.get());
        }
        try {
            final Class<?> type = Class.forName(className, true, classLoader);
            return Optional.of((Extension) type.getDeclaredConstructor().newInstance());
        } catch (ReflectiveOperationException | LinkageError | ClassCastException e) {
            log.debug("Extension class {} is not on the application class path", className, e);
            return Optional.empty();
        }
    }

    private Optional<Plugin> loadWithAllureLoader(Path pluginDirectory) {
        if (NativeDetector.inNativeImage()) {
            log.error("Plugin {} has an extension class that is not in the native image. A native image cannot "
                + "load classes from plugin jars. Skip this plugin", pluginDirectory);
            return Optional.empty();
        }
        log.info("Load plugin {} from the jars in its folder", pluginDirectory);
        return new DefaultPluginLoader().loadPlugin(classLoader, pluginDirectory);
    }
}
