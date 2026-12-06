package ru.iopump.qa.allure.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;
import org.springframework.core.NativeDetector;
import ru.iopump.qa.allure.helper.plugin.AllureServerPlugin;
import ru.iopump.qa.allure.helper.plugin.BrandingPlugin;
import ru.iopump.qa.allure.helper.plugin.CustomReportMetaPlugin;
import ru.iopump.qa.allure.helper.plugin.YouTrackPlugin;
import ru.iopump.qa.util.ReflectionUtil;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Configuration
@ImportRuntimeHints(NativeImageHints.class)
public class SpringConfiguration {

    /**
     * The built-in {@link AllureServerPlugin}s are a fixed list. On the JVM the class path is also searched
     * for other implementations (for example plugin jars in {@code /ext}), as in earlier versions. A native
     * image cannot search the class path or load new classes, so it uses only the built-in plugins.
     */
    @Bean
    public Collection<AllureServerPlugin> allureServerPlugins() {
        final List<AllureServerPlugin> plugins = new ArrayList<>(builtInPlugins());
        if (!NativeDetector.inNativeImage()) {
            plugins.addAll(externalPlugins(plugins));
        }
        log.info("[ALLURE SERVER CONFIGURATION] Allure server plugins loaded: {}", plugins.stream().map(SpringConfiguration::name).toList());
        return Collections.unmodifiableList(plugins);
    }

    static List<AllureServerPlugin> builtInPlugins() {
        return List.of(new BrandingPlugin(), new CustomReportMetaPlugin(), new YouTrackPlugin());
    }

    private static List<AllureServerPlugin> externalPlugins(Collection<AllureServerPlugin> builtIn) {
        final Set<Class<?>> builtInTypes = builtIn.stream().map(Object::getClass).collect(Collectors.toSet());
        try {
            return ReflectionUtil.createImplementations(AllureServerPlugin.class, null).stream()
                .filter(plugin -> !builtInTypes.contains(plugin.getClass()))
                .map(AllureServerPlugin.class::cast)
                .toList();
        } catch (Throwable throwable) {
            log.error("Failed to load external allure server plugins. Only the built-in plugins will be applied", throwable);
            return List.of();
        }
    }

    private static String name(AllureServerPlugin plugin) {
        return plugin.getClass() + ":" + plugin.getName();
    }
}
