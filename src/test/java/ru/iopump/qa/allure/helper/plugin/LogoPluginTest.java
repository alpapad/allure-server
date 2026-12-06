package ru.iopump.qa.allure.helper.plugin;

import io.qameta.allure.core.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class LogoPluginTest {

    private final AllurePluginLoader loader = new AllurePluginLoader(getClass().getClassLoader());

    @Test
    void anotherPluginAndANullLogoGiveTheSamePlugin(@TempDir Path dir) throws IOException {
        final Plugin logoPlugin = customLogoPlugin(dir);
        final Plugin other = plugin(dir.resolve("other"), "shadow-html-plugin", List.of("allure-plugin.yml"));

        assertThat(LogoPlugin.wrap(other, new ClassPathResource("static/icon.svg"))).isSameAs(other);
        assertThat(LogoPlugin.wrap(logoPlugin, null)).isSameAs(logoPlugin);
    }

    @Test
    void customLogoPluginGetsTheLogoAndNewStyles(@TempDir Path dir) throws IOException {
        final Plugin logoPlugin = customLogoPlugin(dir);

        final Plugin wrapped = LogoPlugin.wrap(logoPlugin, new ClassPathResource("static/icon.svg"));

        assertThat(wrapped).isInstanceOf(LogoPlugin.class);
        assertThat(wrapped.getConfig()).isSameAs(logoPlugin.getConfig());
        assertThat(wrapped.getExtensions()).isEqualTo(logoPlugin.getExtensions());
        final Map<String, Path> files = wrapped.getPluginFiles();
        assertThat(files).containsKeys("custom-logo.svg", "styles.css", "icon.svg");
        assertThat(Files.readString(files.get("styles.css"))).contains("url('icon.svg')").contains("!important");
        assertThat(files.get("icon.svg")).isRegularFile();
        assertThat(files.get("custom-logo.svg")).isEqualTo(logoPlugin.getPluginFiles().get("custom-logo.svg"));
    }

    @Test
    void thePluginsFolderIsNotChanged(@TempDir Path dir) throws IOException {
        final Plugin logoPlugin = customLogoPlugin(dir);
        final Path styles = dir.resolve("custom-logo/static/styles.css");
        final String before = Files.readString(styles);

        final Plugin wrapped = LogoPlugin.wrap(logoPlugin, new ClassPathResource("static/icon.svg"));
        wrapped.getPluginFiles();

        assertThat(Files.readString(styles)).isEqualTo(before);
        assertThat(dir.resolve("custom-logo/static/icon.svg")).doesNotExist();
        assertThat(wrapped.getPluginFiles().get("styles.css")).isNotEqualTo(styles);
    }

    @Test
    void twoGenerationsAtOnceReadTheSameFiles(@TempDir Path dir) throws Exception {
        final Plugin wrapped = LogoPlugin.wrap(customLogoPlugin(dir), new ClassPathResource("static/icon.svg"));
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final List<Future<String>> futures = java.util.stream.IntStream.range(0, 8)
                .mapToObj(i -> pool.submit(() -> Files.readString(wrapped.getPluginFiles().get("styles.css"))))
                .toList();
            for (Future<String> future : futures) {
                assertThat(future.get()).contains("icon.svg");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aLogoNamedStylesCssIsStoredAsLogoPng(@TempDir Path dir) throws IOException {
        final Resource logo = new ByteArrayResource("png".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "styles.css";
            }
        };

        final Plugin wrapped = LogoPlugin.wrap(customLogoPlugin(dir), logo);

        final Map<String, Path> files = wrapped.getPluginFiles();
        assertThat(files).containsKey("logo.png");
        assertThat(Files.readString(files.get("styles.css"))).contains("url('logo.png')");
        assertThat(files.get("logo.png")).hasContent("png");
    }

    @Test
    void aLogoNameWithQuoteAndParenthesisGetsASafeName(@TempDir Path dir) throws IOException {
        final Resource logo = new ByteArrayResource("png".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "a');x(.svg";
            }
        };

        final Plugin wrapped = LogoPlugin.wrap(customLogoPlugin(dir), logo);

        final Map<String, Path> files = wrapped.getPluginFiles();
        assertThat(files).containsKey("logo.svg").doesNotContainKey("a');x(.svg");
        assertThat(Files.readString(files.get("styles.css"))).contains("url('logo.svg')");
        assertThat(files.get("logo.svg")).hasContent("png");
    }

    @Test
    void aNullFileNameGivesTheDefaultName(@TempDir Path dir) throws IOException {
        final Plugin wrapped = LogoPlugin.wrap(customLogoPlugin(dir), new ByteArrayResource(new byte[] {1, 2}));

        assertThat(wrapped.getPluginFiles()).containsKey("logo.png");
    }

    private Plugin customLogoPlugin(Path dir) throws IOException {
        return plugin(dir.resolve("custom-logo"), "custom-logo-plugin",
            List.of("allure-plugin.yml", "static/styles.css", "static/custom-logo.svg"));
    }

    private Plugin plugin(Path target, String pluginFolder, List<String> files) throws IOException {
        for (String file : files) {
            final Path to = target.resolve(file);
            Files.createDirectories(to.getParent());
            try (InputStream in = getClass().getClassLoader().getResourceAsStream("plugins/" + pluginFolder + "/" + file)) {
                assertThat(in).as(file).isNotNull();
                Files.copy(in, to);
            }
        }
        return loader.loadPlugin(target).orElseThrow();
    }
}
