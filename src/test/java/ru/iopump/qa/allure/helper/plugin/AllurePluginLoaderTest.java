package ru.iopump.qa.allure.helper.plugin;

import io.qameta.allure.behaviors.BehaviorsPlugin;
import io.qameta.allure.core.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AllurePluginLoaderTest {

    private final AllurePluginLoader loader = new AllurePluginLoader(getClass().getClassLoader());

    @Test
    void bundledPluginGetsItsExtensionFromTheClassPathAndItsStaticFilesFromTheFolder(@TempDir Path dir) throws IOException {
        copy("plugins/behaviors-plugin/allure-plugin.yml", dir.resolve("allure-plugin.yml"));
        copy("plugins/behaviors-plugin/static/index.js", dir.resolve("static/index.js"));

        final Optional<Plugin> plugin = loader.loadPlugin(dir);

        assertThat(plugin).isPresent();
        assertThat(plugin.get().getConfig().getId()).isEqualTo("behaviors");
        assertThat(plugin.get().getExtensions()).singleElement().isInstanceOf(BehaviorsPlugin.class);
        assertThat(plugin.get().getPluginFiles()).containsKey("index.js");
    }

    @Test
    void staticOnlyPluginHasNoExtensions(@TempDir Path dir) throws IOException {
        copy("plugins/shadow-html-plugin/allure-plugin.yml", dir.resolve("allure-plugin.yml"));

        final Optional<Plugin> plugin = loader.loadPlugin(dir);

        assertThat(plugin).isPresent();
        assertThat(plugin.get().getConfig().getJsFiles()).containsExactly("index.js");
        assertThat(plugin.get().getExtensions()).isEmpty();
    }

    @Test
    void folderWithoutConfigurationIsNotAPlugin(@TempDir Path dir) {
        assertThat(loader.loadPlugin(dir)).isEmpty();
    }

    @Test
    void everyBundledExtensionHasAFactory() {
        AllurePluginLoader.BUNDLED_EXTENSIONS.forEach((name, factory) ->
            assertThat(factory.get().getClass().getName()).isEqualTo(name));
    }

    private static void copy(String resource, Path target) throws IOException {
        Files.createDirectories(target.getParent());
        try (InputStream in = AllurePluginLoaderTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertThat(in).as(resource).isNotNull();
            Files.copy(in, target);
        }
    }
}
